/*
 * Security features in the dashboards:
 *   customer      - transfer with one-time code, Security Center, "This wasn't me"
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
        var res = await send();
        if (res.status === 428 && res.data && res.data.otpRequired) {
            showOtpRequest(res.data);
            return "otp";
        }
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
            if (res.status === 428 && res.data && res.data.otpRequired) { showOtpRequest(res.data); return; }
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
        if (res.status === 428 && res.data && res.data.otpRequired) {
            showOtpRequest(res.data);
            setMsg($("transferOtpMessage"), "A new code was sent.", true);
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
        if (frozen.length) {
            el.className = "wd-alert wd-alert-danger";
            el.innerHTML = '<div><strong>Outgoing transfers are frozen</strong>'
                + esc(frozen[0].frozenReason ? "Reason: " + frozen[0].frozenReason + ". " : "")
                + 'Our team will contact you. You can still view your accounts.</div>';
            el.hidden = false;
        } else if (o.failedAttemptsSincePreviousVisit > 0) {
            el.className = "wd-alert wd-alert-warning";
            el.innerHTML = '<div><strong>' + esc(o.failedAttemptsSincePreviousVisit)
                + ' failed sign-in attempt' + (o.failedAttemptsSincePreviousVisit === 1 ? '' : 's')
                + ' on your username since your last visit</strong>If this was not you, review your activity.</div>'
                + '<button type="button" id="securityAlertReview">Review activity</button>';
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
            // Any change to the transfer makes the code invalid (it is bound to the exact transfer).
            ["transferAmount", "recipientAccountNumber", "senderAccount"].forEach(function (id) {
                on(id, "input", function () { if (pending) cancelTransferOtp("Transfer details changed. Please confirm the transfer again."); });
                on(id, "change", function () { if (pending) cancelTransferOtp("Transfer details changed. Please confirm the transfer again."); });
            });
            on("notMeButton", "click", reportNotMe);
            loadSecurityCenter();
        }

        if (dashboard === "bank-manager") {
            on("riskShowOpen", "click", function () { loadRiskReviews(true); loadRefused(); });
            on("riskShowClosed", "click", function () { loadRiskReviews(false); });
            on("riskReviewList", "click", function (e) {
                var b = e.target.closest("button[data-risk]");
                if (b) decideReview(b.getAttribute("data-id"), b.getAttribute("data-risk"));
            });
            on("frozenAccountsList", "click", function (e) {
                var b = e.target.closest("button[data-unfreeze]");
                if (b) unfreeze(b.getAttribute("data-unfreeze"), b.getAttribute("data-account-number"));
            });
            loadRiskReviews(true);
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
        }
    });

    window.WDSecurity = {
        startTransfer: startTransfer,
        loadSecurityCenter: loadSecurityCenter
    };
})();
