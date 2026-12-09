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
                tabs.checkOnOpen(Number(body.timeoutSeconds));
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
     * The tab that signs in gets a mark in sessionStorage (deleted by the browser
     * when that tab closes). Every open tab also keeps an entry in a shared list
     * in localStorage, refreshed every 30 s and removed when the tab closes.
     *
     * A page that opens WITHOUT the mark looks at the shared list:
     *  - another tab's entry is recent  -> it is just another tab; it takes the mark
     *    and nobody is signed out (works even if that tab is frozen by the browser);
     *  - no recent entry                -> every tab was closed: real sign-out.
     * If anything is unclear (storage blocked, no logout form, ...) it does nothing,
     * and the normal session timeout applies. It never signs anyone out by mistake.
     */
    const tabs = (function () {
        const MARK = "webdisplay.signedInTab";
        const LIST = "webdisplay.openTabs";
        const TRIED = "webdisplay.signOutTried";
        // A fresh id for EVERY page load, kept only in memory. (Not in sessionStorage:
        // "Duplicate tab" copies sessionStorage, so two tabs could share one id.)
        const tabId = Date.now().toString(36) + Math.random().toString(36).slice(2, 10);

        function read() {
            try { return JSON.parse(localStorage.getItem(LIST) || "{}") || {}; } catch (e) { return {}; }
        }
        function write(list) {
            try { localStorage.setItem(LIST, JSON.stringify(list)); } catch (e) { /* storage unavailable */ }
        }
        function touch() {
            if (redirecting) return;
            const list = read();
            list[tabId] = Date.now();
            write(list);
        }
        function remove() {
            const list = read();
            delete list[tabId];
            write(list);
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

        function checkOnOpen(timeoutSeconds) {
            let hasMark;
            try {
                hasMark = sessionStorage.getItem(MARK) === "1";
            } catch (e) {
                return; // storage blocked: do nothing
            }

            if (!hasMark) {
                const windowMs = Math.max(60, timeoutSeconds > 0 ? timeoutSeconds : 7200) * 1000;
                const now = Date.now();
                const list = read();
                const anotherTabOpen = Object.keys(list).some(function (id) {
                    return id !== tabId && now - Number(list[id]) < windowMs;
                });
                if (!anotherTabOpen) {
                    if (signOut()) return;
                }
                try { sessionStorage.setItem(MARK, "1"); } catch (e) { /* ignore */ }
            }

            touch();
            window.setInterval(touch, 30000);
            document.addEventListener("visibilitychange", function () {
                if (document.visibilityState === "visible") touch();
            });
            window.addEventListener("pagehide", remove);
            window.addEventListener("pageshow", function (e) { if (e.persisted) touch(); });
        }

        // A tab that is ALREADY signed in registers itself the moment the page loads,
        // before any network call, so a tab opened right after it always sees it.
        try {
            if (sessionStorage.getItem(MARK) === "1") touch();
        } catch (e) { /* storage unavailable */ }

        return { checkOnOpen: checkOnOpen };
    })();

    window.addEventListener("pageshow", verifySession);
    document.addEventListener("visibilitychange", function () {
        if (document.visibilityState === "visible") verifySession();
    });
    window.setInterval(verifySession, 60000);
    verifySession();
})();
