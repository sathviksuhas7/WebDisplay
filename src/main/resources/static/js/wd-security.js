/*
 * Security features in the dashboards:
 *   customer      - transfer with Scam Shield questions and one-time code, Security Center, "This wasn't me"
 *   bank-manager  - transfer risk review queue, frozen accounts
 *   admin         - transfer limits / sign-in lock settings, locked sign-ins
 *
 * Loaded with data-context-path like the other shared scripts. Everything that
 * comes from the server is escaped before it is put into the page.
 */
(function () {
    "use strict";

    var script = document.currentScript;
    var CTX = (script && script.getAttribute("data-context-path")) || "";
    var API = CTX + "/api";

    function $(id) { return document.getElementById(id); }

    function csrf() {
        var m = document.querySelector('meta[name="csrf-token"]');
        return m ? m.content : "";
    }

    function esc(value) {
        return String(value == null ? "" : value).replace(/[&<>"']/g, function (c) {
            return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
        });
    }

    function rupees(value) {
        var n = Number(value);
        if (!isFinite(n)) return "-";
        return n.toLocaleString("en-IN", { style: "currency", currency: "INR" });
    }

    /** fetch wrapper: never throws for HTTP errors, returns {status, ok, data}. */
    async function call(url, options) {
        options = options || {};
        var headers = Object.assign({}, options.headers || {});
        if (options.body) headers["Content-Type"] = "application/json";
        if (options.method && options.method !== "GET") headers["X-CSRF-TOKEN"] = csrf();
        var response = await fetch(url, Object.assign({}, options, { credentials: "same-origin", headers: headers }));
        var text = await response.text();
        var data = null;
        try { data = text ? JSON.parse(text) : null; } catch (e) { data = text; }
        return { status: response.status, ok: response.ok, data: data };
    }

    function errorText(res) {
        if (res.status === 401) return "Your session has expired. Please sign in again.";
        if (res.status === 403 && res.data && res.data.message === "PASSWORD_CHANGE_REQUIRED") {
            window.location.href = CTX + "/change-password";
            return "Please set a new password first.";
        }
        if (res.data && typeof res.data === "object") return res.data.message || res.data.error || ("Request failed (" + res.status + ")");
        return (typeof res.data === "string" && res.data.length < 300 && res.data) || ("Request failed (" + res.status + ")");
    }

    // Shows a status line. The element keeps its own base class; only ok/err change.
    // (An earlier version rewrote the class and, on the second message, picked up the
    // admin page's hidden ".message" style, so every other message disappeared.)
    function setMsg(el, text, ok) {
        if (!el) return;
        if (!el.hasAttribute("data-base-class")) {
            el.setAttribute("data-base-class",
                el.className.replace(/\b(ok|err|wd-flash)\b/g, " ").replace(/\s+/g, " ").trim() || "wd-msg");
        }
        el.textContent = text || "";
        el.className = el.getAttribute("data-base-class") + (text ? (ok ? " ok" : " err") : "");
        if (text) {
            void el.offsetWidth;            // restart the highlight even if the text is the same
            el.classList.add("wd-flash");
        }
    }

    function clock() {
        return new Date().toLocaleTimeString("en-IN", { hour: "2-digit", minute: "2-digit", second: "2-digit" });
    }

    function newKey() {
        if (window.crypto && crypto.randomUUID) return crypto.randomUUID();
        // randomUUID needs HTTPS or localhost; getRandomValues works everywhere.
        var a = new Uint8Array(16);
        crypto.getRandomValues(a);
        return Array.prototype.map.call(a, function (b) { return ("0" + b.toString(16)).slice(-2); }).join("");
    }

    // ================================================================ customer: transfer

    var pending = null;     // the transfer waiting for its one-time code
    var countdown = null;

    function otpBox(show) {
        var box = $("transferOtpBox");
        if (box) box.hidden = !show;
        if (!show && countdown) { clearInterval(countdown); countdown = null; }
    }

    // ---------------------------------------------------------------- TrustCircle: waiting for approval (sender)

    var trustPoll = null;
    var trustSending = false;
    var trustSendPromise = null;      // the automatic re-send after approval, while it is in flight

    function trustBox(show) {
        var box = $("trustWaitBox");
        if (box) box.hidden = !show;
        if (!show && trustPoll) { clearInterval(trustPoll); trustPoll = null; }
    }

    /** The server asked for the trusted person's approval (HTTP 428, code TRUSTED_APPROVAL_REQUIRED). */
    function showTrustWait(data) {
        if (!pending) return;
        pending.trustWaitId = data.approvalId;
        otpBox(false);
        scamBox(false);
        renderTrustWait(data);
        trustBox(true);
        if (trustPoll) clearInterval(trustPoll);
        trustPoll = setInterval(pollTrust, 5000);
        if (data.status === "APPROVED") onTrustApproved(data);
    }

    function renderTrustWait(d) {
        var t = $("trustWaitText");
        if (!t) return;
        var left = Number(d.secondsLeft) || 0;
        var line;
        if (d.status === "APPROVED") {
            line = esc(d.trustedName) + " approved. Completing your payment...";
        } else if (d.seen) {
            line = "Waiting for <strong>" + esc(d.trustedName) + "</strong> to approve. Time left: "
                + Math.floor(left / 60) + " min " + (left % 60) + " s";
        } else {
            line = "We have asked <strong>" + esc(d.trustedName) + "</strong> to approve. "
                + "Their one hour starts when they open WebDisplay.";
        }
        t.innerHTML = "<strong>" + rupees(d.amount) + "</strong> to " + esc(d.recipientName || "")
            + " (" + esc(d.recipientAccount) + ")<br>" + line;
    }

    async function pollTrust() {
        if (!pending || !pending.trustWaitId) { trustBox(false); return; }
        var res = await call(API + "/customer/trust-circle/approvals/" + encodeURIComponent(pending.trustWaitId));
        if (!res.ok || !pending) return;              // a passing network error: keep waiting
        renderTrustWait(res.data);
        var st = res.data.status;
        if (st === "APPROVED") onTrustApproved(res.data);
        else if (st === "REJECTED") stopTrust(res.data.trustedName + " declined this payment. It was not sent.");
        else if (st === "EXPIRED") stopTrust("No answer from " + res.data.trustedName + " in time. The payment was not sent.");
        else if (st === "CANCELLED") stopTrust("The approval request was cancelled. The payment was not sent.");
    }

    /** Approved: send the same transfer again (same request ID) with the approval. */
    function onTrustApproved(d) {
        if (trustSending || !pending || pending.trustCancelling) return trustSendPromise;
        trustSendPromise = resendApproved(d);
        return trustSendPromise;
    }

    async function resendApproved(d) {
        trustSending = true;
        try {
            if (trustPoll) { clearInterval(trustPoll); trustPoll = null; }
            pending.trustedApprovalId = d.approvalId;
            var next = await send();
            if (!pending) return;
            if (next.ok) { trustBox(false); await finish(next); return; }
            if (pending.trustCancelling) return;            // the customer pressed Cancel meanwhile
            trustBox(false);
            if (handle428(next)) return;
            stopTransfer(errorText(next));
        } finally {
            trustSending = false;
            trustSendPromise = null;
        }
    }

    /** Ends the flow with a success-style message (balances are refreshed by the page). */
    async function finishWithMessage(text) {
        var p = pending;
        pending = null;
        otpBox(false);
        scamBox(false);
        trustBox(false);
        if (p && p.onSuccess) await p.onSuccess({ message: text });
        loadSecurityCenter();
        loadTrustCircle();
    }

    function stopTrust(text) {
        trustBox(false);
        stopTransfer(text);
        loadTrustCircle();
    }

    /**
     * Cancel button. Only says "no money was sent" when the server confirms the
     * cancellation. If the approval was already used (the payment went through a
     * moment earlier), the customer is told exactly that.
     */
    async function cancelTrustWait() {
        if (!pending || !pending.trustWaitId) { stopTrust("Transfer cancelled. No money was sent."); return; }
        pending.trustCancelling = true;                        // no automatic re-send from now on
        if (trustPoll) { clearInterval(trustPoll); trustPoll = null; }
        var button = $("trustWaitCancel");
        if (button) button.disabled = true;
        try {
            // A re-send already in flight must finish first (however long it takes),
            // so the answer below is final. Never cancel while a request is in flight.
            if (trustSendPromise) {
                setMsg($("trustWaitText"), "Your trusted person approved and the payment is being completed. Please wait...", true);
                try { await trustSendPromise; } catch (e) { /* network error: checked below */ }
            }
            // The payment completed meanwhile: the page already shows the result. Nothing to cancel.
            if (!pending) return;
            var ids = [pending.trustWaitId];
            if (pending.trustedApprovalId && ids.indexOf(pending.trustedApprovalId) < 0) ids.push(pending.trustedApprovalId);
            var used = false, failed = null;
            for (var j = 0; j < ids.length; j++) {
                var res = await call(API + "/customer/trust-circle/approvals/" + encodeURIComponent(ids[j]) + "/cancel",
                    { method: "POST", body: "{}" });
                if (res.ok) continue;
                var st = await call(API + "/customer/trust-circle/approvals/" + encodeURIComponent(ids[j]));
                var s = st.ok && st.data ? st.data.status : null;
                if (s === "USED") used = true;
                else if (s !== "REJECTED" && s !== "EXPIRED" && s !== "CANCELLED") failed = errorText(res);
            }
            if (used) {
                await finishWithMessage("Too late to cancel: the payment had already been approved and sent. "
                    + "Check your transaction history.");
            } else if (failed) {
                stopTrust("We could not confirm the cancellation (" + failed + "). Please check your transaction history.");
            } else {
                stopTrust("Transfer cancelled. No money was sent.");
            }
        } finally {
            if (button) button.disabled = false;
        }
    }

    // ---------------------------------------------------------------- TrustCircle panel (Security tab)

    var trustChallenges = {};

    async function loadTrustCircle() {
        var body = $("trustCircleBody");
        if (!body) return;
        var res = await call(API + "/customer/trust-circle");
        if (!res.ok) { body.innerHTML = "<p>" + esc(errorText(res)) + "</p>"; return; }
        renderTrustCircle(res.data);
    }

    function tcStateLine(r) {
        var name = "<strong>" + esc(r.trustedName) + "</strong>";
        var amt = rupees(r.threshold);
        switch (r.state) {
            case "INVITED": return "Invitation sent to " + name + " for payments above " + amt + ". Waiting for them to accept.";
            case "ACTIVATING": return name + " accepted. TrustCircle starts on " + esc(r.activatesAt) + " (24-hour safety period).";
            case "ACTIVE": return name + " approves your payments above " + amt + ".";
            case "STEPPED_DOWN": return name + " stepped down. Payments above " + amt
                + " are paused until you choose a new trusted person or remove TrustCircle.";
            default: return esc(r.state);
        }
    }

    function renderTrustCircle(d) {
        var body = $("trustCircleBody");
        if (!body) return;
        var html = "";
        var mine = d.myCircle || [];
        var canInvite = !mine.some(function (r) { return r.state !== "STEPPED_DOWN"; });

        html += '<div class="wd-tc-card"><h3>Your trusted person</h3>';
        if (!mine.length) html += '<p class="wd-small">No one yet. Payments go through as usual.</p>';
        mine.forEach(function (r) {
            html += '<p class="wd-tc-line wd-tc-' + esc(r.state) + '">' + tcStateLine(r) + "</p>";
            if (r.pendingThreshold) html += '<p class="wd-small">Amount changes to ' + rupees(r.pendingThreshold)
                + " on " + esc(r.pendingThresholdAt) + ".</p>";
            if (r.removalAt) html += '<p class="wd-small">TrustCircle ends on ' + esc(r.removalAt) + ".</p>";
            html += '<div class="wd-inline-form">';
            if (r.state === "INVITED") {
                html += '<button type="button" class="wd-secondary" data-tc="cancel-invite">Cancel invitation</button>';
            }
            if ((r.state === "ACTIVE" || r.state === "ACTIVATING") && !r.removalAt) {
                html += '<input id="tcNewThreshold" type="number" min="' + esc(d.minThreshold) + '" step="1" placeholder="New amount">'
                    + '<button type="button" data-tc="threshold">Change amount (after 24 h)</button>';
            }
            if ((r.state === "ACTIVE" || r.state === "ACTIVATING" || r.state === "STEPPED_DOWN") && !r.removalAt) {
                html += '<button type="button" class="wd-danger" data-tc="remove">Remove TrustCircle (after 24 h)</button>';
            }
            if (r.pendingThreshold || r.removalAt) {
                html += '<button type="button" class="wd-secondary" data-tc="cancel-change">Cancel this change</button>';
            }
            html += "</div>";
        });
        if (canInvite) {
            html += '<div class="wd-inline-form"><input id="tcAccount" maxlength="30" placeholder="Their account number">'
                + '<input id="tcThreshold" type="number" min="' + esc(d.minThreshold) + '" step="1" placeholder="Approve payments above (Rs)">'
                + '<button type="button" data-tc="invite">Invite</button></div>'
                + '<p class="wd-small">Your trusted person must be a WebDisplay customer aged 18+, with an ID document approved by '
                + "the bank and a phone number different from yours. They see the payment they are asked about, never your balance. "
                + "Any change (starting, the amount, removing) takes effect after 24 hours.</p>";
        }
        html += "</div>";

        var prot = d.protecting || [];
        if (prot.length) {
            html += '<div class="wd-tc-card"><h3>People who trust you</h3>';
            prot.forEach(function (r) {
                var who = "<strong>" + esc(r.customerName) + "</strong>";
                if (r.state === "INVITED") {
                    html += "<p>" + who + " asked you to approve their payments above " + rupees(r.threshold) + ".</p>"
                        + '<div class="wd-inline-form"><button type="button" data-tc="accept" data-id="' + esc(r.id) + '">Accept</button>'
                        + '<button type="button" class="wd-secondary" data-tc="decline" data-id="' + esc(r.id) + '">Decline</button></div>';
                } else {
                    html += "<p>You approve " + who + "'s payments above " + rupees(r.threshold)
                        + (r.state === "ACTIVATING" ? " (starts " + esc(r.activatesAt) + ")" : "") + ".</p>"
                        + '<div class="wd-inline-form"><button type="button" class="wd-secondary" data-tc="step-down" data-id="'
                        + esc(r.id) + '">Step down</button></div>';
                }
            });
            html += "</div>";
        }

        html += '<div id="trustRequestsList"></div>';

        var sent = d.myRequests || [];
        if (sent.length) {
            html += '<div class="wd-tc-card"><h3>Your recent approval requests</h3><table class="wd-table"><tbody>';
            sent.forEach(function (a) {
                html += "<tr><td>" + rupees(a.amount) + " to " + esc(a.recipientName || "") + " (" + esc(a.recipientAccount)
                    + ")</td><td>" + esc(a.trustedName) + '</td><td><span class="wd-status ' + esc(a.status) + '">'
                    + esc(a.status) + "</span></td></tr>";
            });
            html += "</tbody></table></div>";
        }
        body.className = "";
        body.innerHTML = html;
        renderTrustRequests(d.requestsForMe || []);
    }

    function renderTrustRequests(list) {
        var banner = $("trustRequestBanner");
        if (banner) {
            if (list.length) {
                // Every request returned here has started its one-hour clock, so every one is shown.
                banner.innerHTML = list.map(function (a) {
                    return "<div><strong>" + esc(a.fromName) + "</strong> asks you to approve " + rupees(a.amount)
                        + " to " + esc(a.recipientName || "") + " (" + Math.floor((Number(a.secondsLeft) || 0) / 60) + " min left)</div>";
                }).join("") + '<button type="button" id="trustBannerReview">Review</button>';
                banner.hidden = false;
            } else {
                banner.hidden = true;
                banner.innerHTML = "";
            }
        }
        var el = $("trustRequestsList");
        if (!el) return;
        if (!list.length) { el.innerHTML = ""; return; }
        var html = '<div class="wd-tc-card wd-tc-requests"><h3>Waiting for your approval</h3>';
        list.forEach(function (a) {
            var id = esc(a.approvalId);
            var left = Number(a.secondsLeft) || 0;
            html += '<div class="wd-tc-request"><p><strong>' + esc(a.fromName) + "</strong> wants to pay <strong>"
                + rupees(a.amount) + "</strong> to " + esc(a.recipientName || "") + " (" + esc(a.recipientAccount) + ")."
                + '<br><span class="wd-small">Asked ' + esc(a.requestedAt) + ". Decide within " + Math.floor(left / 60)
                + " min. If you don't answer, the payment is not sent.</span></p>"
                + '<p class="wd-small">If you think they are being pressured or scammed, decline and call them.</p>'
                + '<div class="wd-inline-form">';
            if (trustChallenges[a.approvalId]) {
                html += '<input id="tcCode_' + id + '" maxlength="6" inputmode="numeric" placeholder="6-digit code">'
                    + '<button type="button" data-tc="approve" data-id="' + id + '">Confirm approval</button>';
            } else {
                html += '<button type="button" data-tc="send-code" data-id="' + id + '">Approve</button>';
            }
            html += '<button type="button" class="wd-danger" data-tc="reject" data-id="' + id + '">Decline</button></div></div>';
        });
        el.innerHTML = html + "</div>";
    }

    async function pollTrustRequests() {
        if (document.visibilityState === "hidden") return;
        if (!$("trustRequestBanner")) return;
        var res = await call(API + "/customer/trust-circle/requests");
        if (res.ok) renderTrustRequests(res.data || []);
    }

    async function trustAction(action, id) {
        var msg = $("trustCircleMessage");
        var url = API + "/customer/trust-circle";
        var body = {};
        switch (action) {
            case "invite":
                url += "/invite";
                body = { accountNumber: ($("tcAccount") || {}).value, threshold: ($("tcThreshold") || {}).value };
                break;
            case "cancel-invite": url += "/invite/cancel"; break;
            case "threshold": url += "/threshold"; body = { threshold: ($("tcNewThreshold") || {}).value }; break;
            case "remove":
                if (!confirm("Remove TrustCircle? It ends after 24 hours.")) return;
                url += "/remove"; break;
            case "cancel-change": url += "/pending-change/cancel"; break;
            case "accept": url += "/relationships/" + encodeURIComponent(id) + "/accept"; break;
            case "decline": url += "/relationships/" + encodeURIComponent(id) + "/decline"; break;
            case "step-down":
                if (!confirm("Stop being their trusted person? Their large payments will be paused until they choose someone else.")) return;
                url += "/relationships/" + encodeURIComponent(id) + "/step-down"; break;
            case "send-code": url += "/requests/" + encodeURIComponent(id) + "/send-code"; break;
            case "approve":
                url += "/requests/" + encodeURIComponent(id) + "/approve";
                body = { challengeId: trustChallenges[id], otp: (($("tcCode_" + id) || {}).value || "").trim() };
                break;
            case "reject":
                if (!confirm("Decline this payment? It will not be sent.")) return;
                url += "/requests/" + encodeURIComponent(id) + "/reject"; break;
            default: return;
        }
        var res = await call(url, { method: "POST", body: JSON.stringify(body) });
        if (!res.ok) {
            setMsg(msg, errorText(res), false);
            if (action === "approve" || action === "send-code" || action === "reject") loadTrustCircle();
            return;
        }
        if (action === "send-code") {
            trustChallenges[id] = res.data.challengeId;
            setMsg(msg, "Code sent to " + res.data.sentTo + ".", true);
            pollTrustRequests();
            return;
        }
        if (action === "approve" || action === "reject") {
            delete trustChallenges[id];
            setMsg(msg, res.data.message, true);
            loadTrustCircle();
            loadSecurityCenter();
            return;
        }
        setMsg(msg, "Saved.", true);
        renderTrustCircle(res.data);
        loadSecurityCenter();
    }

    // ---------------------------------------------------------------- Scam Shield

    function scamBox(show) {
        var box = $("scamCheckBox");
        if (box) box.hidden = !show;
    }

    function hideScamStop() {
        var stop = $("scamStopBox");
        if (stop) { stop.hidden = true; stop.innerHTML = ""; }
    }

    /** The server asked the safety questions (HTTP 428, code SCAM_CHECK_REQUIRED). */
    function showScamCheck(data) {
        pending.scamQuestionsId = data.checkId;
        pending.scamCheckId = null;
        otpBox(false);
        hideScamStop();
        var reasons = $("scamCheckReasons");
        if (reasons) reasons.innerHTML = (data.reasons || []).map(function (r) { return "<li>" + esc(r) + "</li>"; }).join("");
        var warning = $("scamCheckWarning");
        if (warning) warning.textContent = data.warning || "";
        var list = $("scamCheckQuestions");
        if (list) {
            list.innerHTML = (data.questions || []).map(function (q, i) {
                var name = "scamQ_" + esc(q.id);
                return '<fieldset class="wd-scam-q"><legend>' + (i + 1) + ". " + esc(q.text) + "</legend>"
                    + '<label><input type="radio" name="' + name + '" value="yes" data-q="' + esc(q.id) + '"> Yes</label>'
                    + '<label><input type="radio" name="' + name + '" value="no" data-q="' + esc(q.id) + '"> No</label>'
                    + "</fieldset>";
            }).join("");
        }
        setMsg($("scamCheckMessage"), "", true);
        scamBox(true);
    }

    /** Payment stopped after a "Yes": explain the scam, show the helpline. */
    function showScamStop(data) {
        var stop = $("scamStopBox");
        if (!stop) return;
        var html = "<h3>" + esc(data.message || "We stopped this payment to protect you.") + "</h3>";
        (data.explanations || []).forEach(function (e) {
            html += "<p><strong>" + esc(e.title) + ".</strong> " + esc(e.explanation) + "</p>";
        });
        html += '<p class="wd-scam-call"><strong>Hang up now.</strong> Do not send money to anyone who is pressuring you. '
            + "Call the national cybercrime helpline <strong>" + esc(data.helpline || "1930") + "</strong> or report at "
            + '<a href="' + esc(data.reportUrl || "https://cybercrime.gov.in") + '" target="_blank" rel="noopener noreferrer">'
            + esc(data.reportUrl || "https://cybercrime.gov.in") + "</a>.</p>"
            + '<p class="wd-small">For your safety, payments to new recipients are paused for '
            + esc(data.coolingOffMinutes || 30) + " minutes. Payments to people you have paid before still work. "
            + "Our team has been alerted and may call you.</p>";
        stop.innerHTML = html;
        stop.hidden = false;
    }

    /** Handles HTTP 428: either the safety questions or the one-time code. True if handled. */
    function handle428(res) {
        if (res.status !== 428 || !res.data) return false;
        if (res.data.code === "SCAM_CHECK_REQUIRED" || res.data.scamCheckRequired) { trustBox(false); showScamCheck(res.data); return "scam"; }
        if (res.data.code === "TRUSTED_APPROVAL_REQUIRED" || res.data.trustedApprovalRequired) { showTrustWait(res.data); return "trust"; }
        if (res.data.code === "OTP_REQUIRED" || res.data.otpRequired) { scamBox(false); trustBox(false); showOtpRequest(res.data); return "otp"; }
        return false;
    }

    function stopTransfer(text) {
        var p = pending;
        pending = null;
        otpBox(false);
        scamBox(false);
        trustBox(false);
        if (p && p.onError) p.onError(text);
    }

    async function submitScamCheck() {
        if (!pending || !pending.scamQuestionsId) return;
        var answers = {};
        var missing = false;
        var list = $("scamCheckQuestions");
        var ids = [];
        if (list) list.querySelectorAll("input[type=radio][value=yes]").forEach(function (r) { ids.push(r.getAttribute("data-q")); });
        ids.forEach(function (id) {
            var chosen = list.querySelector('input[name="scamQ_' + id + '"]:checked');
            if (!chosen) missing = true;
            else answers[id] = chosen.value === "yes";
        });
        if (missing || !ids.length) {
            setMsg($("scamCheckMessage"), "Please answer every question with Yes or No.", false);
            return;
        }
        var button = $("scamCheckSubmit");
        if (button) button.disabled = true;
        try {
            var res = await call(API + "/customer/scam-check", {
                method: "POST", body: JSON.stringify({ checkId: pending.scamQuestionsId, answers: answers })
            });
            if (!res.ok) { stopTransfer(errorText(res)); return; }
            if (res.data.result === "BLOCKED") {
                scamBox(false);
                showScamStop(res.data);
                stopTransfer("Payment stopped for your safety. No money was sent.");
                loadSecurityCenter();
                return;
            }
            // PASSED: send the same transfer again (same request ID) with the answered check.
            pending.scamCheckId = res.data.scamCheckId;
            scamBox(false);
            var next = await send();
            if (next.ok) { await finish(next); return; }
            if (handle428(next)) return;
            stopTransfer(errorText(next));
        } finally {
            if (button) button.disabled = false;
        }
    }

    function startCountdown(seconds) {
        if (countdown) clearInterval(countdown);
        var end = Date.now() + seconds * 1000;
        function tick() {
            var left = Math.max(0, Math.round((end - Date.now()) / 1000));
            var t = $("transferOtpTimer");
            if (t) t.textContent = left > 0
                ? "Code expires in " + Math.floor(left / 60) + ":" + ("0" + (left % 60)).slice(-2)
                : "This code has expired. Press \"Send a new code\".";
            if (left <= 0 && countdown) { clearInterval(countdown); countdown = null; }
        }
        tick();
        countdown = setInterval(tick, 1000);
    }

    function showOtpRequest(data) {
        pending.challengeId = data.challengeId;
        var list = $("transferOtpReasons");
        if (list) list.innerHTML = (data.reasons || []).map(function (r) { return "<li>" + esc(r) + "</li>"; }).join("");
        var sent = $("transferOtpSentTo");
        if (sent) sent.textContent = data.sentTo || "your registered phone";
        var input = $("transferOtpInput");
        if (input) { input.value = ""; }
        setMsg($("transferOtpMessage"), "", true);
        otpBox(true);
        startCountdown(data.expiresInSeconds || 300);
        if (input) input.focus();
    }

    async function send(extra) {
        var body = { recipientAccountNumber: pending.recipient, amount: pending.amount };
        // The answered safety check goes with every retry of this transfer (it is
        // only used up when the money actually moves).
        if (pending.scamCheckId) body.scamCheckId = pending.scamCheckId;
        // TrustCircle: the trusted person's approval for this exact transfer (used up only when money moves).
        if (pending.trustedApprovalId) body.trustedApprovalId = pending.trustedApprovalId;
        if (extra) Object.assign(body, extra);
        return call(API + "/accounts/" + encodeURIComponent(pending.senderId) + "/transfer", {
            method: "PUT",
            headers: { "Idempotency-Key": pending.key },
            body: JSON.stringify(body)
        });
    }

    async function finish(res) {
        var p = pending;
        pending = null;
        otpBox(false);
        scamBox(false);
        trustBox(false);
        if (p && p.onSuccess) await p.onSuccess(res.data || {});
        loadSecurityCenter();
    }

    /** Called by the dashboard's Confirm Transfer button after its own checks. */
    async function startTransfer(options) {
        pending = {
            senderId: options.senderId,
            recipient: options.recipient,
            amount: String(options.amount),
            key: newKey(),                     // the same key for every retry of THIS transfer
            onSuccess: options.onSuccess,
            onError: options.onError
        };
        hideScamStop();
        var res = await send();
        var asked = handle428(res);
        if (asked) return asked;
        if (res.ok) { await finish(res); return "done"; }
        var p = pending;
        pending = null;
        if (p.onError) p.onError(errorText(res));
        return "error";
    }

    async function confirmTransferOtp() {
        if (!pending) return;
        var input = $("transferOtpInput");
        var code = input ? input.value.trim() : "";
        if (!/^\d{6}$/.test(code)) {
            setMsg($("transferOtpMessage"), "Enter the 6-digit code.", false);
            return;
        }
        var button = $("transferOtpConfirm");
        if (button) button.disabled = true;
        setMsg($("transferOtpMessage"), "Confirming...", true);
        try {
            var res = await send({ otpChallengeId: pending.challengeId, otp: code });
            if (res.ok) { await finish(res); return; }
            if (handle428(res)) return;
            var code2 = res.data && res.data.errorCode;
            setMsg($("transferOtpMessage"), errorText(res), false);
            if (code2 === "OTP_TOO_MANY_ATTEMPTS" || code2 === "OTP_EXPIRED" || code2 === "OTP_NOT_FOUND") {
                if (input) input.value = "";
            } else if (code2 && code2.indexOf("OTP_") !== 0) {
                // Not a code problem (limit, frozen, funds...): stop the transfer.
                var p = pending;
                pending = null;
                otpBox(false);
                if (p.onError) p.onError(errorText(res));
            }
        } finally {
            if (button) button.disabled = false;
        }
    }

    async function resendTransferOtp() {
        if (!pending) return;
        setMsg($("transferOtpMessage"), "Sending a new code...", true);
        var res = await send();
        var asked = handle428(res);
        if (asked === "otp") {
            setMsg($("transferOtpMessage"), "A new code was sent.", true);
        } else if (asked) {
            // safety questions again (e.g. the answered check expired)
        } else if (res.ok) {
            await finish(res);
        } else {
            setMsg($("transferOtpMessage"), errorText(res), false);
        }
    }

    function cancelTransferOtp(message) {
        if (!pending) return;
        var p = pending;
        pending = null;
        otpBox(false);
        scamBox(false);
        trustBox(false);
        if (p.onError) p.onError(message || "Transfer cancelled. No money was sent.");
    }

    // ================================================================ customer: Security Center

    function eventItem(e) {
        return '<li><span class="wd-dot ' + esc(e.severity) + '"></span>'
            + '<div><strong>' + esc(e.title) + '</strong>'
            + '<div class="wd-meta">' + esc(e.device) + ' &middot; IP ' + esc(e.ip) + '</div></div>'
            + '<span class="wd-when">' + esc(e.when) + '</span></li>';
    }

    async function loadSecurityCenter() {
        var body = $("securityCenterBody");
        if (!body) return;
        var res = await call(API + "/customer/security/overview");
        if (!res.ok) {
            body.className = "empty";
            body.textContent = "Security information is not available right now: " + errorText(res);
            return;
        }
        var o = res.data;
        var frozen = (o.accounts || []).filter(function (a) { return a.transfersFrozen; });
        renderAlert(o, frozen);
        renderLimitsHint(o);

        var html = '<div class="wd-grid">';
        html += '<div class="wd-tile"><h4>Previous visit</h4>' + (o.previousVisit
            ? '<p>' + esc(o.previousVisit.when) + '</p><p class="wd-small">' + esc(o.previousVisit.device)
            + ' &middot; IP ' + esc(o.previousVisit.ip) + '</p>'
            : '<p>First visit</p>') + '</div>';
        html += '<div class="wd-tile"><h4>Failed sign-ins since then</h4><p>' + esc(o.failedAttemptsSincePreviousVisit) + '</p>'
            + '<p class="wd-small">' + (o.failedAttemptsSincePreviousVisit > 0 ? 'Someone typed your username with a wrong password.' : 'None. All good.') + '</p></div>';
        html += '<div class="wd-tile"><h4>Per transfer / per day</h4><p>' + rupees(o.limits.perTransferLimit) + '</p>'
            + '<p class="wd-small">' + rupees(o.limits.dailyLimit) + ' per day &middot; code needed from ' + rupees(o.limits.otpThreshold) + '</p></div>';
        (o.accounts || []).forEach(function (a) {
            var used = Number(a.sentToday) || 0;
            var pct = Math.min(100, Math.round(used * 100 / (Number(o.limits.dailyLimit) || 1)));
            html += '<div class="wd-tile"><h4>' + esc(a.accountNumber) + (a.transfersFrozen ? ' &middot; FROZEN' : '') + '</h4>'
                + '<p>' + rupees(a.remainingToday) + '</p><p class="wd-small">left today (sent ' + rupees(a.sentToday) + ')</p>'
                + '<div class="wd-meter" aria-label="daily limit used"><span style="width:' + pct + '%"></span></div></div>';
        });
        html += '</div>';
        html += '<h3>Recent activity</h3>';
        html += (o.timeline && o.timeline.length)
            ? '<ul class="wd-timeline">' + o.timeline.map(eventItem).join("") + '</ul>'
            : '<p class="empty">No activity yet.</p>';
        body.className = "";
        body.innerHTML = html;
    }

    function renderAlert(o, frozen) {
        var el = $("securityAlert");
        if (!el) return;
        var notice = o.securityNotice
            ? '<div><strong>Security notice</strong>' + esc(o.securityNotice) + '</div>' : '';
        if (notice && !frozen.length && !(o.failedAttemptsSincePreviousVisit > 0)) {
            el.className = "wd-alert wd-alert-info";
            el.innerHTML = notice;
            el.hidden = false;
            return;
        }
        if (frozen.length) {
            el.className = "wd-alert wd-alert-danger";
            el.innerHTML = '<div><strong>Outgoing transfers are frozen</strong>'
                + esc(frozen[0].frozenReason ? "Reason: " + frozen[0].frozenReason + ". " : "")
                + 'Our team will contact you. You can still view your accounts.</div>' + notice;
            el.hidden = false;
        } else if (o.failedAttemptsSincePreviousVisit > 0) {
            el.className = "wd-alert wd-alert-warning";
            el.innerHTML = '<div><strong>' + esc(o.failedAttemptsSincePreviousVisit)
                + ' failed sign-in attempt' + (o.failedAttemptsSincePreviousVisit === 1 ? '' : 's')
                + ' on your username since your last visit</strong>If this was not you, review your activity.</div>'
                + '<button type="button" id="securityAlertReview">Review activity</button>' + notice;
            el.hidden = false;
            $("securityAlertReview").addEventListener("click", function () {
                var s = $("securityCenterSection");
                if (s) s.scrollIntoView({ behavior: "smooth" });
            });
        } else {
            el.hidden = true;
        }
    }

    function renderLimitsHint(o) {
        var hint = $("transferLimitsHint");
        if (!hint || !o.limits) return;
        var account = (o.accounts || [])[0];
        hint.textContent = "Limits: " + rupees(o.limits.perTransferLimit) + " per transfer, "
            + rupees(o.limits.dailyLimit) + " per day"
            + (account ? " (" + rupees(account.remainingToday) + " left today)" : "")
            + ". A one-time code is needed for a first transfer to someone and from "
            + rupees(o.limits.otpThreshold) + ".";
    }

    async function reportNotMe() {
        var ok = confirm("This will immediately freeze outgoing transfers, ask you to set a new password "
            + "and open an urgent ticket with our team. Continue?");
        if (!ok) return;
        var button = $("notMeButton");
        if (button) button.disabled = true;
        var note = $("notMeNote") ? $("notMeNote").value.trim() : "";
        var res = await call(API + "/customer/security/not-me", { method: "POST", body: JSON.stringify({ note: note }) });
        if (res.ok) {
            setMsg($("notMeMessage"), res.data.message + " Redirecting...", true);
            setTimeout(function () { window.location.href = res.data.nextStep || (CTX + "/change-password"); }, 2500);
        } else {
            setMsg($("notMeMessage"), errorText(res), false);
            if (button) button.disabled = false;
        }
    }

    // ================================================================ bank manager

    var showingOpen = true;

    async function loadRiskReviews(open) {
        if (typeof open === "boolean") showingOpen = open;
        var list = $("riskReviewList");
        if (!list) return;
        var res = await call(API + "/risk/reviews?status=" + (showingOpen ? "OPEN" : "CLOSED"));
        if (!res.ok) { list.innerHTML = '<p class="empty">' + esc(errorText(res)) + '</p>'; return; }
        var count = $("riskOpenCount");
        if (count) count.textContent = res.data.openCount + " open";
        var rows = res.data.reviews || [];
        if (!rows.length) {
            list.innerHTML = '<p class="empty">' + (showingOpen ? "No transfers are waiting for review." : "Nothing closed yet.") + '</p>';
            return;
        }
        var html = '<table class="wd-table"><thead><tr><th>When / reference</th><th>From &rarr; To</th><th>Amount</th>'
            + '<th>Risk</th><th>Why it was flagged</th><th>' + (showingOpen ? "Decision" : "Outcome") + '</th></tr></thead><tbody>';
        rows.forEach(function (r) {
            html += '<tr><td>' + esc(r.createdAt) + '<br><span class="wd-small">' + esc(r.referenceNumber) + '</span></td>'
                + '<td>' + esc(r.senderName) + '<br><span class="wd-small">' + esc(r.senderAccountNumber) + '</span><br>&rarr; '
                + esc(r.recipientName) + '<br><span class="wd-small">' + esc(r.recipientAccountNumber) + '</span></td>'
                + '<td><strong>' + rupees(r.amount) + '</strong>' + (r.otpVerified ? '<br><span class="wd-small">code verified</span>' : '') + '</td>'
                + '<td><span class="wd-score ' + (r.riskScore >= 70 ? 'high' : 'mid') + '">' + esc(r.riskScore) + '</span></td>'
                + '<td><ul class="wd-reasons">' + (r.reasons || []).map(function (x) { return '<li>' + esc(x) + '</li>'; }).join("") + '</ul></td>';
            if (showingOpen) {
                html += '<td><div class="wd-inline-form"><input id="riskNote' + esc(r.id) + '" maxlength="500" placeholder="Note (how you checked)">'
                    + '<button type="button" data-risk="clear" data-id="' + esc(r.id) + '">Looks fine</button>'
                    + '<button type="button" class="wd-danger" data-risk="escalate" data-id="' + esc(r.id) + '">Suspicious: freeze sender</button></div></td>';
            } else {
                html += '<td><span class="wd-status ' + esc(r.status) + '">' + esc(r.status) + '</span><br>'
                    + '<span class="wd-small">' + esc(r.reviewedBy) + ', ' + esc(r.reviewedAt) + '</span><br>' + esc(r.reviewNote) + '</td>';
            }
            html += '</tr>';
        });
        list.innerHTML = html + '</tbody></table>';
    }

    async function decideReview(id, action) {
        var note = $("riskNote" + id) ? $("riskNote" + id).value.trim() : "";
        if (action === "escalate" && !confirm("Freeze outgoing transfers on the sender's account?")) return;
        var res = await call(API + "/risk/reviews/" + encodeURIComponent(id) + "/" + action, {
            method: "POST", body: JSON.stringify({ note: note })
        });
        setMsg($("riskMessage"), res.ok ? (action === "clear" ? "Marked as fine." : "Escalated; the sender's transfers are frozen.") : errorText(res), res.ok);
        if (res.ok) { loadRiskReviews(); loadFrozen(); }
    }

    // ---------------------------------------------------------------- bank manager: Scam Shield alerts

    var showingScamOpen = true;

    async function loadScamAlerts(open) {
        if (typeof open === "boolean") showingScamOpen = open;
        var list = $("scamAlertsList");
        if (!list) return;
        var res = await call(API + "/risk/scam-alerts?status=" + (showingScamOpen ? "OPEN" : "CLOSED"));
        if (!res.ok) { list.innerHTML = '<p class="empty">' + esc(errorText(res)) + '</p>'; return; }
        var count = $("scamOpenCount");
        if (count) count.textContent = res.data.openCount + " open";
        var rows = res.data.alerts || [];
        if (!rows.length) {
            list.innerHTML = '<p class="empty">' + (showingScamOpen ? "No customers have answered Yes to the safety questions." : "Nothing closed yet.") + '</p>';
            return;
        }
        var html = '<table class="wd-table"><thead><tr><th>When</th><th>From &rarr; To</th><th>Amount</th>'
            + '<th>Customer answered Yes to</th><th>Restriction</th><th>' + (showingScamOpen ? "Decision" : "Outcome") + '</th></tr></thead><tbody>';
        rows.forEach(function (a) {
            html += '<tr><td>' + esc(a.createdAt) + '</td>'
                + '<td>' + esc(a.senderName) + '<br><span class="wd-small">' + esc(a.senderAccountNumber) + '</span><br>&rarr; '
                + esc(a.recipientName || "-") + '<br><span class="wd-small">' + esc(a.recipientAccountNumber) + '</span></td>'
                + '<td><strong>' + rupees(a.amount) + '</strong><br><span class="wd-small">not sent</span></td>'
                + '<td><ul class="wd-reasons">' + (a.answeredYes || []).map(function (x) { return '<li>' + esc(x) + '</li>'; }).join("") + '</ul></td>'
                + '<td>' + (a.coolingActive ? 'New recipients paused until ' + esc(a.coolingUntil) : 'No longer restricting') + '</td>';
            if (showingScamOpen) {
                html += '<td><div class="wd-inline-form"><input id="scamNote' + esc(a.id) + '" maxlength="500" placeholder="Note (who you spoke to, what they said)">'
                    + '<button type="button" data-scam="clear" data-id="' + esc(a.id) + '">Customer is safe: lift</button>'
                    + '<button type="button" class="wd-danger" data-scam="escalate" data-id="' + esc(a.id) + '">Freeze sender</button></div></td>';
            } else {
                html += '<td><span class="wd-status ' + esc(a.status) + '">' + esc(a.status) + '</span><br>'
                    + '<span class="wd-small">' + esc(a.reviewedBy) + ', ' + esc(a.reviewedAt) + '</span><br>' + esc(a.reviewNote) + '</td>';
            }
            html += '</tr>';
        });
        list.innerHTML = html + '</tbody></table>';
    }

    async function decideScamAlert(id, action) {
        var note = $("scamNote" + id) ? $("scamNote" + id).value.trim() : "";
        if (action === "escalate" && !confirm("Freeze outgoing transfers on this customer's account?")) return;
        var res = await call(API + "/risk/scam-alerts/" + encodeURIComponent(id) + "/" + action, {
            method: "POST", body: JSON.stringify({ note: note })
        });
        setMsg($("scamMessage"), res.ok ? (action === "clear" ? "Alert closed; this restriction is lifted." : "Escalated; the sender's transfers are frozen.") : errorText(res), res.ok);
        if (res.ok) { loadScamAlerts(); loadFrozen(); }
    }

    async function loadRefused() {
        var list = $("refusedAttemptsList");
        if (!list) return;
        var res = await call(API + "/risk/refused-attempts");
        if (!res.ok) { list.innerHTML = '<p class="empty">' + esc(errorText(res)) + '</p>'; return; }
        if (!res.data.length) { list.innerHTML = '<p class="empty">No refused attempts in the last 24 hours.</p>'; return; }
        var html = '<table class="wd-table"><thead><tr><th>When</th><th>Customer</th><th>What happened</th><th>IP</th></tr></thead><tbody>';
        res.data.forEach(function (r) {
            html += '<tr><td>' + esc(r.when) + '</td><td>' + esc(r.customer) + '</td><td><strong>' + esc(r.kind)
                + '</strong><br><span class="wd-small">' + esc(r.details) + '</span></td><td>' + esc(r.ip) + '</td></tr>';
        });
        list.innerHTML = html + '</tbody></table>';
    }

    async function loadFrozen() {
        var list = $("frozenAccountsList");
        if (!list) return;
        var res = await call(API + "/risk/frozen-accounts");
        if (!res.ok) { list.innerHTML = '<p class="empty">' + esc(errorText(res)) + '</p>'; return; }
        if (!res.data.length) { list.innerHTML = '<p class="empty">No accounts are frozen.</p>'; return; }
        var html = '<table class="wd-table"><thead><tr><th>Account</th><th>Reason</th><th>Since</th><th>Restore</th></tr></thead><tbody>';
        res.data.forEach(function (a) {
            html += '<tr><td>' + esc(a.accountHolderName) + '<br><span class="wd-small">' + esc(a.accountNumber) + '</span></td>'
                + '<td>' + esc(a.reason) + '</td><td>' + esc(a.frozenAt) + '</td>'
                + '<td><div class="wd-inline-form"><input id="unfreezeNote' + esc(a.accountId) + '" maxlength="500" placeholder="How was the customer verified?">'
                + '<button type="button" data-unfreeze="' + esc(a.accountId) + '" data-account-number="' + esc(a.accountNumber)
                + '">Restore transfers</button></div></td></tr>';
        });
        list.innerHTML = html + '</tbody></table>';
    }

    async function unfreeze(accountId, accountNumber) {
        var note = $("unfreezeNote" + accountId) ? $("unfreezeNote" + accountId).value.trim() : "";
        var res = await call(API + "/risk/frozen-accounts/unfreeze", {
            method: "POST", body: JSON.stringify({ accountNumber: accountNumber, note: note })
        });
        setMsg($("frozenMessage"), res.ok ? res.data.message : errorText(res), res.ok);
        if (res.ok) loadFrozen();
    }

    // ================================================================ admin

    var SETTING_FIELDS = ["perTransferLimit", "dailyLimit", "otpThreshold", "reviewThreshold", "loginMaxAttempts", "loginLockMinutes"];

    async function loadAdminSettings() {
        var res = await call(API + "/admin/security/settings");
        if (!res.ok) { setMsg($("securitySettingsMessage"), errorText(res), false); return; }
        SETTING_FIELDS.forEach(function (f) {
            var input = $("sec_" + f);
            if (input) input.value = res.data[f];
        });
    }

    var SETTING_LABELS = {
        "transfer.per_transaction_limit": "Maximum per transfer",
        "transfer.daily_limit": "Maximum per day",
        "transfer.otp_threshold": "One-time code from",
        "transfer.review_threshold": "Staff review from",
        "login.max_failed_attempts": "Failed sign-ins before lock",
        "login.lock_minutes": "First lock duration (minutes)"
    };

    async function saveAdminSettings() {
        var button = $("saveSecuritySettings");
        var msg = $("securitySettingsMessage");
        var body = {};
        SETTING_FIELDS.forEach(function (f) {
            var input = $("sec_" + f);
            if (input) body[f] = input.value.trim();
        });
        if (button) button.disabled = true;
        setMsg(msg, "Saving...", true);
        try {
            var res = await call(API + "/admin/security/settings", { method: "PUT", body: JSON.stringify(body) });
            if (!res.ok) {
                setMsg(msg, "Not saved: " + errorText(res), false);
                return;
            }
            var changes = (res.data.changes || []).map(function (c) {
                var parts = String(c).split(": ");
                return (SETTING_LABELS[parts[0]] || parts[0]) + " " + (parts[1] || "").replace("->", "\u2192");
            });
            setMsg(msg, changes.length
                ? "Saved at " + clock() + ". Changed: " + changes.join("; ") + "."
                : "Nothing changed (the values are the same as before). Checked at " + clock() + ".", true);
            loadAdminSettings();
        } finally {
            if (button) button.disabled = false;
        }
    }

    async function loadLocked() {
        var list = $("lockedLoginsList");
        if (!list) return;
        var res = await call(API + "/admin/security/locked-logins");
        if (!res.ok) { list.innerHTML = '<p>' + esc(errorText(res)) + '</p>'; return; }
        if (!res.data.length) { list.innerHTML = '<p class="wd-small">No usernames are locked right now.</p>'; return; }
        var html = '<table class="wd-table"><thead><tr><th>Username</th><th>Locked until</th><th>Lock #</th>'
            + '<th>Last failed attempt</th><th></th></tr></thead><tbody>';
        res.data.forEach(function (r) {
            html += '<tr><td>' + esc(r.username) + '</td><td>' + esc(r.lockedUntil) + '</td><td>' + esc(r.lockNumber) + '</td>'
                + '<td>' + esc(r.lastFailedAt) + '<br><span class="wd-small">IP ' + esc(r.lastFailedIp) + '</span></td>'
                + '<td><button type="button" data-unlock="' + esc(r.username) + '">Unlock</button></td></tr>';
        });
        list.innerHTML = html + '</tbody></table>';
    }

    async function unlock(username) {
        if (!confirm("Lift the sign-in lock for '" + username + "'? Only do this after confirming the person's identity.")) return;
        var res = await call(API + "/admin/security/locked-logins/unlock", { method: "POST", body: JSON.stringify({ username: username }) });
        setMsg($("lockedLoginsMessage"), res.ok ? res.data.message : errorText(res), res.ok);
        if (res.ok) loadLocked();
    }

    // ================================================================ admin: incident response

    var SEVERITY_TEXT = { CRITICAL: "Critical", HIGH: "High", MEDIUM: "Medium" };

    async function loadIncidentStatus() {
        var banner = $("incidentBanner");
        var res = await call(API + "/admin/incident/status");
        if (!res.ok || !banner) return;
        var d = res.data, parts = [];
        if (d.openAlerts > 0) {
            parts.push('<div><strong>' + esc(d.openAlerts) + ' open security alert' + (d.openAlerts === 1 ? '' : 's')
                + ' (highest: ' + esc(SEVERITY_TEXT[d.highestSeverity] || d.highestSeverity) + ')</strong>'
                + esc(d.latestTitle) + '</div>');
        }
        if (d.emergency && d.emergency.active) {
            var on = [];
            if (d.emergency.pauseAllTransfers) on.push("all transfers paused");
            if (d.emergency.pauseNewRecipients) on.push("new recipients paused");
            if (d.emergency.otpAllTransfers) on.push("code for every transfer");
            if (d.emergency.strictLogin) on.push("strict sign-in");
            parts.push('<div><strong>Emergency Security Mode is ON</strong>' + esc(on.join(", ")) + '</div>');
        }
        if (!parts.length) { banner.hidden = true; return; }
        banner.className = "wd-alert " + (d.openAlerts > 0 && d.highestSeverity !== "MEDIUM" ? "wd-alert-danger" : "wd-alert-warning");
        banner.innerHTML = parts.join("") + '<button type="button" id="incidentBannerOpen">Open Incident Response</button>';
        banner.hidden = false;
        $("incidentBannerOpen").addEventListener("click", function () {
            var tab = document.getElementById("wd-tab-incident");
            if (tab) tab.click();
        });
        renderBackup(d.backup);
    }

    function renderBackup(b) {
        var el = $("backupStatus");
        if (!el || !b) return;
        el.className = "wd-alert " + (!b.monitored ? "wd-alert-info" : b.stale ? "wd-alert-danger" : "wd-alert-ok");
        el.innerHTML = '<div><strong>' + esc(!b.monitored ? "Not monitored" : b.stale ? "Action needed" : "OK")
            + '</strong>' + esc(b.message) + (b.file ? '<br><span class="wd-small">' + esc(b.file) + '</span>' : '') + '</div>';
    }

    var alertsOpenOnly = true;
    async function loadAlerts(openOnly) {
        if (typeof openOnly === "boolean") alertsOpenOnly = openOnly;
        var list = $("alertsList");
        if (!list) return;
        var res = await call(API + "/admin/incident/alerts?status=" + (alertsOpenOnly ? "OPEN" : "ALL"));
        if (!res.ok) { list.innerHTML = '<p>' + esc(errorText(res)) + '</p>'; return; }
        if (!res.data.length) {
            list.innerHTML = '<p class="wd-small">' + (alertsOpenOnly ? "No open alerts." : "No alerts yet.") + '</p>';
            return;
        }
        var html = '<table class="wd-table"><thead><tr><th>Severity</th><th>Alert</th><th>Seen</th><th></th></tr></thead><tbody>';
        res.data.forEach(function (a) {
            html += '<tr><td><span class="wd-sev wd-sev-' + esc(a.severity) + '">' + esc(SEVERITY_TEXT[a.severity] || a.severity)
                + '</span></td><td><strong>' + esc(a.title) + '</strong><br><span class="wd-small">' + esc(a.details) + '</span></td>'
                + '<td>' + esc(a.firstSeenAt) + '<br><span class="wd-small">last ' + esc(a.lastSeenAt) + '</span></td><td>'
                + (a.status === "OPEN"
                    ? '<button type="button" data-ack="' + esc(a.id) + '">Acknowledge</button>'
                    : '<span class="wd-small">Acknowledged by ' + esc(a.acknowledgedBy) + '<br>' + esc(a.acknowledgedAt) + '</span>')
                + '</td></tr>';
        });
        list.innerHTML = html + '</tbody></table>';
    }

    async function acknowledgeAlert(id) {
        var note = prompt("Optional note (what you did about it):", "") ;
        if (note === null) return;
        var res = await call(API + "/admin/incident/alerts/" + encodeURIComponent(id) + "/acknowledge",
            { method: "POST", body: JSON.stringify({ note: note }) });
        setMsg($("alertsMessage"), res.ok ? res.data.message : errorText(res), res.ok);
        loadAlerts(); loadIncidentStatus();
    }

    async function checkAlertsNow() {
        var res = await call(API + "/admin/incident/alerts/check-now", { method: "POST", body: "{}" });
        setMsg($("alertsMessage"), res.ok ? res.data.message : errorText(res), res.ok);
        loadAlerts(); loadIncidentStatus();
    }

    var EM_FIELDS = ["pauseAllTransfers", "pauseNewRecipients", "otpAllTransfers", "strictLogin"];

    function fillEmergency(d) {
        EM_FIELDS.forEach(function (f) { var el = $("em_" + f); if (el) el.checked = !!d[f]; });
        if ($("em_customerNotice")) $("em_customerNotice").value = d.customerNotice || "";
    }

    async function loadEmergency() {
        var res = await call(API + "/admin/incident/emergency");
        if (res.ok) fillEmergency(res.data);
    }

    async function saveEmergency(allOff) {
        var body = {};
        if (allOff) {
            if (!confirm("Turn Emergency Security Mode off and return to normal?")) return;
            body.allOff = true;
        } else {
            EM_FIELDS.forEach(function (f) { body[f] = !!($("em_" + f) && $("em_" + f).checked); });
            body.customerNotice = $("em_customerNotice") ? $("em_customerNotice").value.trim() : "";
            if (body.pauseAllTransfers && !confirm("Pause ALL transfers for every customer?")) return;
        }
        var res = await call(API + "/admin/incident/emergency", { method: "PUT", body: JSON.stringify(body) });
        if (!res.ok) { setMsg($("emergencyMessage"), "Not applied: " + errorText(res), false); return; }
        fillEmergency(res.data);
        setMsg($("emergencyMessage"), (res.data.changes && res.data.changes.length)
            ? "Applied at " + clock() + ". " + res.data.changes.join("; ") + "."
            : "Nothing changed (checked at " + clock() + ").", true);
        loadIncidentStatus();
    }

    function val(id) { return $(id) ? $(id).value.trim() : ""; }

    async function accessAction(path, body, confirmText) {
        if (confirmText && !confirm(confirmText)) return;
        var res = await call(API + "/admin/incident/" + path, { method: "POST", body: JSON.stringify(body) });
        setMsg($("accessControlMessage"), res.ok ? res.data.message : errorText(res), res.ok);
        if (res.ok) loadBlocks();
    }

    async function signOutEveryone() {
        var typed = prompt("This signs out every customer and staff member except you.\nType SIGN OUT EVERYONE to confirm:");
        if (typed === null) return;
        accessAction("sessions/sign-out-everyone", { confirm: typed.trim() });
    }

    async function loadBlocks() {
        var list = $("blocksList");
        if (!list) return;
        var res = await call(API + "/admin/incident/blocks");
        if (!res.ok) { list.innerHTML = '<p>' + esc(errorText(res)) + '</p>'; return; }
        var html = '';
        if (res.data.users.length) {
            html += '<h4>Blocked accounts</h4><table class="wd-table"><thead><tr><th>Username</th><th>Until</th><th>Reason</th><th></th></tr></thead><tbody>';
            res.data.users.forEach(function (u) {
                html += '<tr><td>' + esc(u.username) + ' <span class="wd-small">(' + esc(u.role) + ')</span></td><td>' + esc(u.blockedUntil)
                    + '</td><td>' + esc(u.reason) + '</td><td><button type="button" data-unblock-user="' + esc(u.username) + '">Unblock</button></td></tr>';
            });
            html += '</tbody></table>';
        }
        if (res.data.ips.length) {
            html += '<h4>Blocked IP addresses</h4><table class="wd-table"><thead><tr><th>IP</th><th>Until</th><th>Reason</th><th></th></tr></thead><tbody>';
            res.data.ips.forEach(function (b) {
                html += '<tr><td>' + esc(b.ip) + '</td><td>' + esc(b.blockedUntil) + '</td><td>' + esc(b.reason)
                    + '<br><span class="wd-small">by ' + esc(b.blockedBy) + '</span></td><td><button type="button" data-unblock-ip="'
                    + esc(b.ip) + '">Unblock</button></td></tr>';
            });
            html += '</tbody></table>';
        }
        list.innerHTML = html || '<p class="wd-small">No accounts or IP addresses are blocked.</p>';
    }

    // ================================================================ wiring

    function on(id, event, fn) {
        var el = $(id);
        if (el) el.addEventListener(event, fn);
    }

    document.addEventListener("DOMContentLoaded", function () {
        var dashboard = document.body && document.body.getAttribute("data-dashboard");

        if (dashboard === "customer") {
            on("transferOtpConfirm", "click", confirmTransferOtp);
            on("transferOtpResend", "click", resendTransferOtp);
            on("transferOtpCancel", "click", function () { cancelTransferOtp(); });
            on("transferOtpInput", "keydown", function (e) { if (e.key === "Enter") confirmTransferOtp(); });
            on("scamCheckSubmit", "click", submitScamCheck);
            on("scamCheckCancel", "click", function () { cancelTransferOtp(); });
            // Any change to the transfer makes the code invalid (it is bound to the exact transfer).
            ["transferAmount", "recipientAccountNumber", "senderAccount"].forEach(function (id) {
                on(id, "input", function () { if (pending) cancelTransferOtp("Transfer details changed. Please confirm the transfer again."); });
                on(id, "change", function () { if (pending) cancelTransferOtp("Transfer details changed. Please confirm the transfer again."); });
            });
            on("notMeButton", "click", reportNotMe);
            loadSecurityCenter();
            // TrustCircle
            on("trustWaitCancel", "click", cancelTrustWait);
            on("trustCircleSection", "click", function (e) {
                var b = e.target.closest("button[data-tc]");
                if (b) trustAction(b.getAttribute("data-tc"), b.getAttribute("data-id"));
            });
            on("trustRequestBanner", "click", function (e) {
                if (!e.target.closest("#trustBannerReview")) return;
                var tab = document.getElementById("wd-tab-security");
                if (tab) tab.click();
                var sec = $("trustCircleSection");
                if (sec) sec.scrollIntoView({ behavior: "smooth", block: "start" });
            });
            loadTrustCircle();
            setInterval(pollTrustRequests, 15000);
            // Opening the Security tab always shows fresh data (e.g. an invitation sent meanwhile).
            document.addEventListener("click", function (e) {
                if (e.target.closest("#wd-tab-security")) { loadSecurityCenter(); loadTrustCircle(); }
            });
        }

        if (dashboard === "bank-manager") {
            on("riskShowOpen", "click", function () { loadRiskReviews(true); loadRefused(); });
            on("riskShowClosed", "click", function () { loadRiskReviews(false); });
            on("scamShowOpen", "click", function () { loadScamAlerts(true); });
            on("scamShowClosed", "click", function () { loadScamAlerts(false); });
            on("scamAlertsList", "click", function (e) {
                var b = e.target.closest("button[data-scam]");
                if (b) decideScamAlert(b.getAttribute("data-id"), b.getAttribute("data-scam"));
            });
            on("riskReviewList", "click", function (e) {
                var b = e.target.closest("button[data-risk]");
                if (b) decideReview(b.getAttribute("data-id"), b.getAttribute("data-risk"));
            });
            on("frozenAccountsList", "click", function (e) {
                var b = e.target.closest("button[data-unfreeze]");
                if (b) unfreeze(b.getAttribute("data-unfreeze"), b.getAttribute("data-account-number"));
            });
            loadRiskReviews(true);
            loadScamAlerts(true);
            loadFrozen();
            loadRefused();
        }

        if (dashboard === "admin") {
            on("saveSecuritySettings", "click", saveAdminSettings);
            on("refreshLockedLogins", "click", loadLocked);
            on("lockedLoginsList", "click", function (e) {
                var b = e.target.closest("button[data-unlock]");
                if (b) unlock(b.getAttribute("data-unlock"));
            });
            loadAdminSettings();
            loadLocked();

            on("alertsShowOpen", "click", function () { loadAlerts(true); });
            on("alertsShowAll", "click", function () { loadAlerts(false); });
            on("alertsCheckNow", "click", checkAlertsNow);
            on("alertsList", "click", function (e) {
                var b = e.target.closest("button[data-ack]");
                if (b) acknowledgeAlert(b.getAttribute("data-ack"));
            });
            on("saveEmergencyMode", "click", function () { saveEmergency(false); });
            on("emergencyAllOff", "click", function () { saveEmergency(true); });
            on("ac_signOutUser", "click", function () {
                accessAction("sessions/sign-out-user", { username: val("ac_signOutUsername") });
            });
            on("ac_signOutEveryone", "click", signOutEveryone);
            on("ac_blockUser", "click", function () {
                accessAction("blocks/users", { username: val("ac_blockUsername"), minutes: val("ac_blockUserMinutes"),
                    reason: val("ac_blockUserReason") }, "Block '" + val("ac_blockUsername") + "' and sign them out?");
            });
            on("ac_blockIpButton", "click", function () {
                accessAction("blocks/ips", { ip: val("ac_blockIp"), minutes: val("ac_blockIpMinutes"),
                    reason: val("ac_blockIpReason") }, "Block every request from " + val("ac_blockIp") + "?");
            });
            on("blocksList", "click", function (e) {
                var u = e.target.closest("button[data-unblock-user]");
                if (u) accessAction("blocks/users/unblock", { username: u.getAttribute("data-unblock-user") },
                    "Unblock '" + u.getAttribute("data-unblock-user") + "'? Only after confirming their identity.");
                var i = e.target.closest("button[data-unblock-ip]");
                if (i) accessAction("blocks/ips/unblock", { ip: i.getAttribute("data-unblock-ip") }, "Unblock " + i.getAttribute("data-unblock-ip") + "?");
            });
            loadIncidentStatus();
            loadAlerts(true);
            loadEmergency();
            loadBlocks();
            setInterval(function () {
                if (document.visibilityState === "visible") { loadIncidentStatus(); loadAlerts(); }
            }, 30000);
        }
    });

    window.WDSecurity = {
        startTransfer: startTransfer,
        loadSecurityCenter: loadSecurityCenter
    };
})();
