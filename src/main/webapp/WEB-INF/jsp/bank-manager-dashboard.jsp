
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<!DOCTYPE html>
<html>
<head>
    <title>Bank Manager Dashboard | WebDisplay</title>

    <meta name="viewport" content="width=device-width, initial-scale=1">

    <meta name="csrf-token"
          content="${sessionScope.csrfToken}">

    <style>
        * {
            box-sizing: border-box;
            font-family: Arial, sans-serif;
        }

        body {
            margin: 0;
            background: #f3f5f9;
            color: #263238;
        }

        header {
            background: #172b4d;
            color: white;
            padding: 20px 5%;
            display: flex;
            justify-content: space-between;
            align-items: center;
            flex-wrap: wrap;
            gap: 12px;
        }

        header h2 {
            margin: 0;
            color: white;
        }

        .container {
            width: 90%;
            max-width: 1200px;
            margin: 30px auto;
        }

        .section {
            background: white;
            padding: 24px;
            margin-bottom: 24px;
            border-radius: 9px;
            box-shadow: 0 2px 8px rgba(0,0,0,.06);
        }

        h1, h2 {
            color: #172b4d;
        }

        .document-card {
            background: #f7f9fc;
            border: 1px solid #dce3ec;
            border-radius: 8px;
            padding: 20px;
            margin-top: 16px;
        }

        .document-card h3 {
            margin-top: 0;
            color: #172b4d;
        }

        .document-card p {
            margin: 9px 0;
            overflow-wrap: anywhere;
        }

        button {
            background: #1769aa;
            color: white;
            border: 0;
            padding: 10px 16px;
            border-radius: 5px;
            cursor: pointer;
            margin: 5px 5px 5px 0;
        }

        button:hover {
            opacity: .9;
        }

        button:disabled {
            opacity: .6;
            cursor: not-allowed;
        }

        .approve {
            background: #26834a;
        }

        .reject {
            background: #c74646;
        }

        .logout {
            background: #dc2626;
        }

        .message {
            margin-top: 14px;
            padding: 12px;
            border-radius: 5px;
        }

        .success {
            color: #176b36;
            background: #eaf7ee;
        }

        .error {
            color: #c62828;
            background: #fff1f0;
        }

        .muted {
            color: #68778a;
        }

        .status {
            font-weight: bold;
            color: #b7791f;
        }

        .empty-message {
            padding: 18px;
            background: #f7f9fc;
            border-radius: 6px;
            color: #68778a;
        }

        @media(max-width: 600px) {
            .container {
                width: 94%;
            }

            header {
                padding: 16px 4%;
            }

            .section {
                padding: 18px;
            }
        }
    </style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/wd-security.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/numeric-inputs.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
    <script src="${pageContext.request.contextPath}/js/numeric-inputs.js" defer></script>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/dashboard-nav.css">
    <script src="${pageContext.request.contextPath}/js/dashboard-nav.js" defer></script>
    <script src="${pageContext.request.contextPath}/js/session-guard.js" data-context-path="${pageContext.request.contextPath}"></script>
</head>

<body data-dashboard="bank-manager">

<header>

    <h2>WebDisplay | Bank Manager</h2>

    <form action="<%= request.getContextPath() %>/logout"
          method="post">

        <input type="hidden"
               name="csrfToken"
               value="${sessionScope.csrfToken}">

        <button type="submit" class="logout">
            Logout
        </button>

    </form>

</header>

<div class="container">

    <div class="section">

        <h1>Bank Manager Dashboard</h1>

        <p class="muted">
            Review customer ID documents and manage account verification.
        </p>

    </div>

    <div class="section">

        <h2>Pending ID Document Verification</h2>

        <p class="muted">
            Review the uploaded document before approving or rejecting
            the account application.
        </p>

        <button type="button"
                id="refreshButton"
                onclick="loadPendingDocuments()">

            Refresh Pending Documents

        </button>

        <div id="pendingDocumentsContainer">
            Loading pending documents...
        </div>

        <div id="documentMessage"
             class="message"
             style="display:none;">
        </div>

    </div>

    <div class="section">

        <h2>Pending Customer Address Changes</h2>

        <p class="muted">
            Review the requested address and proof document. The customer's
            existing address changes only after approval.
        </p>

        <button type="button"
                id="refreshAddressRequestsButton"
                onclick="loadPendingAddressRequests()">
            Refresh Address Requests
        </button>

        <div id="pendingAddressRequestsContainer">
            Loading address change requests...
        </div>

        <div id="addressRequestMessage"
             class="message"
             style="display:none;">
        </div>

    </div>

    <!-- SCAM SHIELD ALERTS -->
    <div class="section" id="scamAlertsSection">
        <h2>Scam Shield Alerts</h2>
        <p class="muted">Customers who answered Yes to a scam safety question before a payment (someone on a call
            guiding them, someone posing as police / CBI / RBI / a bank, or promised returns). The payment was stopped
            and no money moved; payments to new recipients are paused for a short cooling-off. Call the customer.
            Lift the restriction once they are safe, or freeze the sender's outgoing transfers.</p>
        <div class="wd-inline-form">
            <button type="button" id="scamShowOpen">Waiting for a call</button>
            <button type="button" id="scamShowClosed" class="wd-secondary">Recently closed</button>
            <span id="scamOpenCount" class="wd-small"></span>
        </div>
        <p id="scamMessage" class="wd-msg" role="status"></p>
        <div id="scamAlertsList"><p class="empty">Loading...</p></div>
    </div>

    <!-- TRANSFER RISK REVIEW -->
    <div class="section" id="riskReviewSection">
        <h2>Transfer Risk Review</h2>
        <p class="muted">Completed transfers that the risk rules flagged (large amounts, first payments to someone,
            many transfers in a few minutes, money moved right after a phone / e-mail / password change...).
            Each one shows exactly why. Mark it fine, or freeze the sender's outgoing transfers if it looks like fraud.</p>
        <div class="wd-inline-form">
            <button type="button" id="riskShowOpen">Waiting for review</button>
            <button type="button" id="riskShowClosed" class="wd-secondary">Recently closed</button>
            <span id="riskOpenCount" class="wd-small"></span>
        </div>
        <p id="riskMessage" class="wd-msg" role="status"></p>
        <div id="riskReviewList"><p class="empty">Loading...</p></div>

        <h3 style="margin-top:22px">Refused transfer attempts (last 24 hours)</h3>
        <p class="muted">No money moved for these: over a limit, not enough balance, account frozen, or a wrong
            one-time code. Many refusals in a row can mean someone is trying their luck with a customer's account.</p>
        <div id="refusedAttemptsList"><p class="empty">Loading...</p></div>
    </div>

    <!-- FROZEN ACCOUNTS -->
    <div class="section" id="frozenAccountsSection">
        <h2>Frozen Accounts</h2>
        <p class="muted">Accounts whose outgoing transfers are frozen, by the customer ("This wasn't me") or by a
            review. Restore transfers only after verifying the customer.</p>
        <p id="frozenMessage" class="wd-msg" role="status"></p>
        <div id="frozenAccountsList"><p class="empty">Loading...</p></div>
    </div>

    <div class="section">

        <h2>Verification Instructions</h2>

        <ul>
            <li>Check that the uploaded ID document is readable.</li>
            <li>Verify that the document belongs to the customer.</li>
            <li>Approve only after completing verification.</li>
            <li>When rejecting, provide a clear reason for correction.</li>
            <li>Rejected applications can be corrected by the employee
                through the Employee Portal.</li>
        </ul>

    </div>

</div>

<script src="<%= request.getContextPath() %>/js/pages/bank-manager-dashboard.js" data-context-path="<%= request.getContextPath() %>"></script>

<script src="${pageContext.request.contextPath}/js/wd-security.js"
        data-context-path="${pageContext.request.contextPath}"></script>

</body>
</html>
