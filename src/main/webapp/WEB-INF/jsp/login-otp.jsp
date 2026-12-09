<%@ page contentType="text/html;charset=UTF-8" %>
<%@ page import="org.springframework.web.util.HtmlUtils" %>
<%!
    private static String esc(Object o) { return o == null ? "" : HtmlUtils.htmlEscape(String.valueOf(o)); }
%>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <title>MyBank - Verify sign-in</title>
    <style>
        body { font-family: Arial, sans-serif; background: #f4f6f9; display: flex; justify-content: center;
               align-items: center; min-height: 100vh; margin: 0; }
        .login-container { background: white; padding: 35px; width: 350px; border-radius: 10px;
                           box-shadow: 0 4px 15px rgba(0,0,0,0.1); }
        h2 { text-align: center; color: #1e293b; margin-bottom: 6px; }
        p.hint { text-align: center; color: #475569; font-size: 14px; margin: 0 0 14px; }
        input[type=text] { width:100%; padding:12px; margin:10px 0; box-sizing:border-box; border:1px solid #ccc;
                           border-radius:5px; font-size: 20px; letter-spacing: 6px; text-align: center; }
        label.remember { display: flex; gap: 8px; align-items: center; font-size: 14px; color: #334155; margin: 6px 0 12px; }
        button { width: 100%; padding: 12px; background: #2563eb; color: white; border: none; border-radius: 5px; cursor: pointer; }
        button:hover { background: #1d4ed8; }
        button.link { background: none; color: #2563eb; padding: 6px; width: auto; }
        button.link:disabled { color: #94a3b8; cursor: default; }
        .row { display: flex; justify-content: space-between; align-items: center; margin-top: 12px; font-size: 14px; }
        .row a { color: #475569; }
        .message { text-align: center; margin-top: 15px; padding: 10px 12px; border-radius: 6px; }
        .message.error { background: #fef2f2; color: #b91c1c; }
        .message.info { background: #eff6ff; color: #1d4ed8; }
    </style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
</head>
<body>
<div class="login-container">
    <h2>Verify it's you</h2>
    <p class="hint">Enter the 6-digit code sent to <strong><%= esc(request.getAttribute("sentTo")) %></strong>.
        It is valid for 5 minutes.</p>

    <form action="${pageContext.request.contextPath}/login/verify" method="post" id="otpForm">
        <input type="hidden" name="csrfToken" value="<%= esc(session.getAttribute("csrfToken")) %>">
        <input type="text" name="code" id="otpCode" inputmode="numeric" pattern="[0-9]{6}" maxlength="6"
               autocomplete="one-time-code" placeholder="••••••" autofocus required>
        <% if (Boolean.TRUE.equals(request.getAttribute("isCustomer"))) { %>
        <label class="remember"><input type="checkbox" name="rememberDevice" value="1">
            Remember this device for 90 days (don't tick on a shared computer)</label>
        <% } %>
        <button type="submit">Verify and sign in</button>
    </form>

    <div class="row">
        <a href="${pageContext.request.contextPath}/login">Back to sign-in</a>
        <form action="${pageContext.request.contextPath}/login/verify/resend" method="post" style="margin:0">
            <input type="hidden" name="csrfToken" value="<%= esc(session.getAttribute("csrfToken")) %>">
            <button type="submit" class="link" id="resendBtn"
                    data-wait="<%= esc(request.getAttribute("resendIn")) %>">Send a new code</button>
        </form>
    </div>

    <div class="message error" role="alert" <%= request.getAttribute("otpError") == null ? "hidden" : "" %>><%= esc(request.getAttribute("otpError")) %></div>
    <div class="message info" role="status" <%= request.getAttribute("otpInfo") == null ? "hidden" : "" %>><%= esc(request.getAttribute("otpInfo")) %></div>
</div>
<script>
    (function () {
        try { sessionStorage.setItem("webdisplay.signedInTab", "1"); } catch (e) { /* storage unavailable */ }
        var btn = document.getElementById("resendBtn");
        var left = parseInt(btn.getAttribute("data-wait"), 10) || 0;
        function tick() {
            if (left > 0) {
                btn.disabled = true;
                btn.textContent = "Send a new code (" + left + "s)";
                left--;
                setTimeout(tick, 1000);
            } else {
                btn.disabled = false;
                btn.textContent = "Send a new code";
            }
        }
        tick();
        var code = document.getElementById("otpCode");
        code.addEventListener("input", function () { code.value = code.value.replace(/\D/g, "").slice(0, 6); });
    })();
</script>
</body>
</html>
