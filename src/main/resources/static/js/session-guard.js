(function () {
    "use strict";

    const script = document.currentScript;
    const contextPath = script && script.dataset.contextPath ? script.dataset.contextPath : "";
    const loginUrl = contextPath + "/login?expired=true";
    const replacedUrl = contextPath + "/login?replaced=true";
    const heartbeatUrl = contextPath + "/api/session/heartbeat";
    let checking = false;
    let redirecting = false;
    let firstCheckDone = false;

    async function verifySession() {
        if (checking || redirecting || document.visibilityState === "hidden") return;
        checking = true;
        try {
            const response = await fetch(heartbeatUrl, {
                method: "GET",
                credentials: "same-origin",
                cache: "no-store",
                headers: { "Accept": "application/json", "Cache-Control": "no-cache" }
            });
            if (response.status === 401 || response.status === 403) {
                redirecting = true;
                let replaced = false;
                try { replaced = (await response.json()).message === "SESSION_REPLACED"; } catch (e) { /* not JSON */ }
                window.location.replace(replaced ? replacedUrl : loginUrl);
                return;
            }
            if (!response.ok) return;
            const body = await response.json();
            if (body.message !== "SESSION_ACTIVE") {
                redirecting = true;
                window.location.replace(loginUrl);
                return;
            }
            if (!firstCheckDone) {
                firstCheckDone = true;
                tabs.checkOnOpen();
            }
        } catch (error) {
            // A temporary network failure must not log out a user. The next
            // visibility change or interval will retry the check.
        } finally {
            checking = false;
        }
    }

    /*
     * Sign out when the site was CLOSED and opened again.
     *
     * A page opened from OUTSIDE the site (typed address, bookmark, outside link,
     * reopened tab) asks the other open WebDisplay tabs "is anyone here?" over a
     * BroadcastChannel and waits 2.5 seconds:
     *  - an open, signed-in tab answers -> it is just another tab: nobody is signed out;
     *  - nobody answers                 -> every tab was closed: real sign-out.
     * Refresh, Back/Forward and links inside the app never trigger the check.
     *
     * Works the same in every browser: it does not depend on the browser reporting
     * a closed tab, or on what it keeps in sessionStorage (Safari keeps both stale).
     * A tab the browser has frozen cannot answer, so opening the site from outside
     * then signs out too: an extra sign-in, never a session left open.
     * No BroadcastChannel (very old browsers) or no logout form: nothing happens and
     * the normal session timeout applies.
     */
    const tabs = (function () {
        const TRIED = "webdisplay.signOutTried";
        const WAIT_MS = 2500;   // time for a slow-waking background tab to answer
        const channel = ("BroadcastChannel" in window) ? new BroadcastChannel("webdisplay.tabs") : null;

        // Left over from the previous version of this check.
        try {
            localStorage.removeItem("webdisplay.openTabs");
            sessionStorage.removeItem("webdisplay.signedInTab");
        } catch (e) { /* storage unavailable */ }

        function openedFromOutside() {
            const nav = performance.getEntriesByType ? performance.getEntriesByType("navigation")[0] : null;
            const type = nav ? nav.type : "navigate";
            if (type === "reload" || type === "back_forward") return false;
            try {
                return !document.referrer || new URL(document.referrer).origin !== window.location.origin;
            } catch (e) {
                return true;
            }
        }

        // A tab answers only once it is known to be legitimately open, so two tabs
        // reopened together cannot vouch for each other.
        let established = !openedFromOutside();
        if (channel) {
            channel.onmessage = function (e) {
                if (e.data && e.data.type === "ping" && established && !redirecting) {
                    channel.postMessage({ type: "pong", to: e.data.from });
                }
            };
        }

        function signOut() {
            const form = document.querySelector('form[action$="/logout"]');
            if (!form) return false;     // no way to sign out cleanly here: leave it to the timeout
            // Try only ONCE per tab: if the sign-out is ever sent back to a signed-in page
            // (for example while a password change is required), stop instead of looping.
            try {
                if (sessionStorage.getItem(TRIED) === "1") return false;
                sessionStorage.setItem(TRIED, "1");
            } catch (e) {
                return false;
            }
            redirecting = true;
            form.submit();               // real sign-out: the server session ends
            return true;
        }

        function checkOnOpen() {
            if (established) {
                try { sessionStorage.removeItem(TRIED); } catch (e) { /* ignore */ }
                return;
            }
            if (!channel) {
                established = true;
                return;
            }
            const me = Date.now().toString(36) + Math.random().toString(36).slice(2, 10);
            let answered = false;
            const listen = function (e) {
                if (e.data && e.data.type === "pong" && e.data.to === me) answered = true;
            };
            channel.addEventListener("message", listen);
            channel.postMessage({ type: "ping", from: me });
            window.setTimeout(function () {
                channel.removeEventListener("message", listen);
                if (answered) {
                    established = true;
                    try { sessionStorage.removeItem(TRIED); } catch (e) { /* ignore */ }
                } else if (!signOut()) {
                    established = true;
                }
            }, WAIT_MS);
        }

        return { checkOnOpen: checkOnOpen };
    })();

    window.addEventListener("pageshow", verifySession);
    document.addEventListener("visibilitychange", function () {
        if (document.visibilityState === "visible") verifySession();
    });
    window.setInterval(verifySession, 60000);
    verifySession();
})();
