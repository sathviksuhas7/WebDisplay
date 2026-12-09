<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <title>MyBank - Login</title>

    <style>
        body {
            font-family: Arial, sans-serif;
            background: #f4f6f9;
            display: flex;
            justify-content: center;
            align-items: center;
            min-height: 100vh;
            margin: 0;
        }

        .login-container {
            background: white;
            padding: 35px;
            width: 350px;
            border-radius: 10px;
            box-shadow: 0 4px 15px rgba(0,0,0,0.1);
        }

        h2 {
            text-align: center;
            color: #1e293b;
        }

        input { width:100%; padding:12px; margin:10px 0; box-sizing:border-box; border:1px solid #ccc; border-radius:5px; }

        button {
            width: 100%;
            padding: 12px;
            background: #2563eb;
            color: white;
            border: none;
            border-radius: 5px;
            cursor: pointer;
        }

        button:hover {
            background: #1d4ed8;
        }

        .message {
            text-align: center;
            margin-top: 15px;
        }

        .error {
            color: red;
        }

        .success {
            color: green;
        }

        .message.error, .message.success, .message.info {
            padding: 10px 12px;
            border-radius: 6px;
        }
        .message.error { background: #fef2f2; color: #b91c1c; }
        .message.success { background: #f0fdf4; color: #15803d; }
        .message.info { background: #eff6ff; color: #1d4ed8; }
    </style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/numeric-inputs.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
    <script src="${pageContext.request.contextPath}/js/numeric-inputs.js" defer></script>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/password-toggle.css">
    <script src="${pageContext.request.contextPath}/js/password-toggle.js" defer></script>
</head>

<body>

<div class="login-container">

    <h2>MyBank Login</h2>

    <form action="${pageContext.request.contextPath}/login"
          method="post" id="loginForm">
        <input type="hidden" name="csrfToken" value="${sessionScope.csrfToken}">
        <input type="text"
               name="username"
               placeholder="Enter Username"
               autocomplete="username"
               id="loginUsername"
               value="<%= request.getAttribute("username") == null ? "" : org.springframework.web.util.HtmlUtils.htmlEscape((String) request.getAttribute("username")) %>"
               <%= request.getAttribute("username") == null || ((String) request.getAttribute("username")).isBlank() ? "autofocus" : "" %>
               required>

        <%-- After a failed sign-in the username is kept and the password is empty:
             put the cursor straight in the password box. --%>
        <input type="password" id="loginPassword" name="password"
               placeholder="Enter Password" autocomplete="current-password"
               <%= request.getAttribute("username") == null || ((String) request.getAttribute("username")).isBlank() ? "" : "autofocus" %>
               required>

        <button type="submit">Login</button>

    </form>

    <div class="message error" role="alert" ${empty error ? 'hidden' : ''}>${error}</div>
    <div class="message success" role="status" ${param.logout == null ? 'hidden' : ''}>You have been logged out successfully.</div>
    <div class="message info" role="status" ${param.expired == null || param.logout != null || not empty error ? 'hidden' : ''}>Your session has ended. Please log in again.</div>
    <div class="message info" role="status" ${param.replaced == null || param.logout != null || not empty error ? 'hidden' : ''}>You were signed out because your account was used to sign in somewhere else. If this wasn't you, change your password after signing in.</div>

</div>

<script>
    // A new sign-in always starts on each dashboard's first tab: forget the tab
    // remembered from the previous sign-in in this browser tab.
    try {
        for (var i = sessionStorage.length - 1; i >= 0; i--) {
            var k = sessionStorage.key(i);
            if (k && k.indexOf("webdisplay.tab.") === 0) sessionStorage.removeItem(k);
        }
    } catch (e) { /* storage unavailable: nothing to forget */ }

    // Mark THIS browser tab as the one signing in. The mark lives only as long as
    // the tab (sessionStorage), so session-guard.js can tell a reopened site from
    // a tab that is still open. See session-guard.js.
    (function () {
        var form = document.getElementById("loginForm");
        if (!form) return;
        form.addEventListener("submit", function () {
            try {
                sessionStorage.setItem("webdisplay.signedInTab", "1");
                sessionStorage.removeItem("webdisplay.signOutTried");
            } catch (e) { /* storage unavailable */ }
        });
    })();

    // After a failed sign-in (username kept, error shown): clear any password the
    // browser put back and focus the password box. Nothing else on the form changes,
    // so the CSRF token, lockout and rate limiting work exactly as before.
    // Runs after DOMContentLoaded, i.e. after the deferred password-toggle.js has
    // wrapped the field (moving an element in the page drops its focus).
    (function () {
        function focusPassword() {
            var user = document.getElementById("loginUsername");
            var pass = document.getElementById("loginPassword");
            if (!user || !pass || !user.value) return;
            pass.value = "";
            pass.focus();
        }
        if (document.readyState === "loading") {
            document.addEventListener("DOMContentLoaded", focusPassword);
        } else {
            focusPassword();
        }
    })();

    (function () {
        "use strict";

        var homeUrl = "${pageContext.request.contextPath}/";

        // Keep one guard entry after the login page. If Back reaches any older
        // failed-login form, leave the login history instead of cycling through it.
        try {
            window.history.replaceState({ webdisplayLogin: true }, "", window.location.href);
            window.history.pushState({ webdisplayLoginGuard: true }, "", window.location.href);
        } catch (e) {
            // History state may be unavailable in restricted browser contexts.
        }

        window.addEventListener("popstate", function () {
            window.location.replace(homeUrl);
        });

        // Never restore a stale login form from the back-forward cache.
        window.addEventListener("pageshow", function (event) {
            if (event.persisted) {
                window.location.replace(homeUrl);
            }
        });
    })();
</script>
</body>
</html>