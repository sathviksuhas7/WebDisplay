
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<!DOCTYPE html>
<html>
<head>
    <title>Customer Dashboard | WebDisplay</title>
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="csrf-token" content="${sessionScope.csrfToken}">

    <style>
        * {
            box-sizing: border-box;
            margin: 0;
            padding: 0;
            font-family: Arial, sans-serif;
        }

        body {
            background: #f4f6f9;
            color: #263238;
        }

        header {
            background: #172b4d;
            color: white;
            padding: 20px 5%;
            display: flex;
            justify-content: space-between;
            align-items: center;
        }

        header h2 { font-size: 22px; }

        header button {
            background: #dc2626;
            color: white;
            padding: 10px 18px;
            border: 0;
            border-radius: 7px;
            cursor: pointer;
        }

        .container {
            width: 90%;
            max-width: 1200px;
            margin: 30px auto;
        }

        .welcome { margin-bottom: 25px; }
        .welcome h1 { margin-bottom: 8px; }

        .section {
            background: white;
            padding: 22px;
            margin-bottom: 25px;
            border-radius: 9px;
            box-shadow: 0 2px 8px rgba(0,0,0,0.06);
        }

        .section h2 {
            margin-bottom: 18px;
            color: #172b4d;
            font-size: 20px;
        }

        .profile-grid, .account-grid, .stats-grid {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
            gap: 16px;
        }

        .info-card, .account-card, .stat-card {
            background: #f7f9fc;
            padding: 18px;
            border-radius: 7px;
            border: 1px solid #e5eaf0;
        }

        .info-card p, .account-card p {
            margin-top: 9px;
            overflow-wrap: anywhere;
        }

        .stat-card h3 {
            font-size: 14px;
            color: #68778a;
            margin-bottom: 10px;
        }

        .stat-card p {
            font-size: 23px;
            font-weight: bold;
            color: #172b4d;
            overflow-wrap: anywhere;
        }

        button {
            background: #1769aa;
            color: white;
            border: none;
            padding: 10px 15px;
            border-radius: 5px;
            cursor: pointer;
            margin: 5px 5px 5px 0;
        }

        button:hover { background: #105487; }

        button:disabled {
            background: #9ca3af;
            cursor: not-allowed;
        }

        input, select, textarea {
            width: 100%;
            padding: 11px;
            margin: 8px 0 15px;
            border: 1px solid #ccd3dc;
            border-radius: 5px;
        }

        label {
            font-weight: bold;
            font-size: 14px;
        }

        table {
            width: 100%;
            border-collapse: collapse;
            min-width: 650px;
        }

        th, td {
            padding: 12px;
            text-align: left;
            border-bottom: 1px solid #e5eaf0;
        }

        th { background: #f1f4f8; }
        .table-container { overflow-x: auto; }

        /* Transaction table */
        .txn-table th, .txn-table td {
            padding: 8px 10px;
            font-size: 13px;
            vertical-align: middle;
            white-space: nowrap;
        }

        .txn-table th {
            font-size: 12px;
            text-transform: uppercase;
            color: #4b5563;
        }

        .txn-table td.desc {
            white-space: normal;
            min-width: 140px;
        }

        .txn-ref {
            font-family: monospace;
            font-size: 12px;
            color: #374151;
        }

        .acc-name { display: block; }
        .acc-no {
            display: block;
            font-size: 11px;
            color: #68778a;
        }

        .amount { text-align: right; }

        .badge {
            display: inline-block;
            padding: 2px 8px;
            border-radius: 10px;
            font-size: 11px;
            font-weight: bold;
            background: #e5eaf0;
            color: #374151;
        }

        .badge.SUCCESS { background: #dcfce7; color: #15803d; }
        .badge.FAILED { background: #fee2e2; color: #dc2626; }
        .badge.PENDING { background: #fef9c3; color: #a16207; }

        .message {
            margin: 12px 0;
            color: #1769aa;
        }

        .empty {
            color: #68778a;
            padding: 12px 0;
        }

        .form-grid {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
            gap: 10px;
        }

        .recipient-box {
            background: #f0fdf4;
            border: 1px solid #bbf7d0;
            padding: 14px;
            border-radius: 7px;
            margin: 12px 0;
        }

        .success-message { color: #15803d; }
        .error-message { color: #dc2626; }

        .customer-update-cell {
            white-space: pre-line;
            min-width: 240px;
            max-width: 400px;
            overflow-wrap: anywhere;
            line-height: 1.6;
        }

        /* Keep the complete customer dashboard aligned to the same page width. */
        .container {
            width: min(92%, 1200px);
            max-width: 1200px;
            margin: 30px auto;
        }

        /* Ticket conversation is a compact panel, shown only after View / Reply. */
        .conversation-panel {
            display: none;
            width: 100%;
            max-width: 900px;
            margin: 24px auto 0;
            padding: 22px;
            background: #fbfcfe;
            border: 1px solid #e2e8f0;
            border-radius: 10px;
        }

        .conversation-panel h3 {
            margin-bottom: 10px;
            color: #172b4d;
        }

        .conversation-list {
            display: flex;
            flex-direction: column;
            gap: 10px;
            max-height: 300px;
            overflow-y: auto;
            padding: 14px;
            margin: 14px 0 18px;
            background: #f7f9fc;
            border: 1px solid #e5eaf0;
            border-radius: 8px;
        }

        #customerReply {
            display: block;
            width: 100%;
            min-height: 90px;
            max-height: 150px;
            resize: vertical;
            margin: 8px 0 12px;
        }

        .conversation-actions {
            display: flex;
            gap: 8px;
            align-items: center;
        }

        @media (max-width: 700px) {
            .container { width: 94%; margin: 18px auto; }
            .section { padding: 16px; }
            .conversation-panel { padding: 15px; }
        }




    /* Chat messages - compact natural-height bubbles */
    .conversation-list .conversation-message {
        display: flex !important;
        flex-direction: column !important;

        justify-content: flex-start !important;
        align-items: flex-start !important;
        align-self: flex-start;

        width: fit-content !important;
        max-width: 55% !important;
        min-width: 0 !important;

        height: auto !important;
        min-height: 0 !important;
        max-height: none !important;

        flex: 0 0 auto !important;

        padding: 10px 14px !important;
        margin: 0 !important;

        text-align: left !important;
        border-radius: 10px;
        font-size: 14px;
        line-height: 1.45;

        white-space: pre-wrap;
        overflow-wrap: anywhere;
        box-sizing: border-box;
    }

    /* Customer - right */
    .conversation-list .conversation-message.customer {
        align-self: flex-end !important;
        margin-left: auto !important;

        background: #e8f1ff;
        border: 1px solid #cbdfff;
        border-bottom-right-radius: 3px;
    }

    /* Helpdesk - left */
    .conversation-list .conversation-message.helpdesk {
        align-self: flex-start !important;
        margin-right: auto !important;

        background: #e8f6ed;
        border: 1px solid #ccebd6;
        border-bottom-left-radius: 3px;
    }

    /* Sender and timestamp */
    .conversation-list .conversation-message small {
        display: block !important;
        width: 100%;
        margin: 0 0 5px !important;

        text-align: left !important;
        color: #64748b;
        font-size: 11px;
        font-weight: 600;
        line-height: 1.4;
    }

    @media (max-width: 600px) {
        .conversation-list .conversation-message {
            max-width: 85% !important;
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
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/assistant-widget.css">
    <script src="${pageContext.request.contextPath}/js/assistant-widget.js" data-context-path="${pageContext.request.contextPath}" defer></script>
</head>

<body data-dashboard="customer">

<header>
    <h2>WebDisplay | Customer Portal</h2>

    <form action="<%= request.getContextPath() %>/logout"
          method="post"
          style="display:inline;">
        <input type="hidden" name="csrfToken"
               value="${sessionScope.csrfToken}">
        <button type="submit">Logout</button>
    </form>
</header>

<div class="container">

    <div class="welcome">
        <h1>Welcome, <span id="customerName">Customer</span></h1>
        <p>Manage your accounts, transactions and support requests.</p>
        <!-- Filled by wd-security.js: failed sign-ins since last visit, frozen transfers -->
        <div id="securityAlert" role="alert" hidden></div>
    </div>

   <!-- PROFILE -->
   <!-- TRUSTCIRCLE: request banner for trusted persons (visible on every tab) -->
   <div id="trustRequestBanner" class="wd-tc-banner" role="alert" hidden></div>

   <div class="section">
       <h2>My Profile</h2>

       <div class="profile-grid" id="profileDetails">
           <p>Loading profile...</p>
       </div>

       <button type="button" onclick="showProfileEdit()">
           Manage Profile Changes
       </button>
   </div>



   <!-- SEPARATE PROFILE CHANGE SECTION -->
   <div class="section" id="profileEditForm" style="display:none; margin-top:20px;">
       <h2>Profile & Contact Updates</h2>

       <h3>Change Phone Number</h3>
       <label for="newPhone">New Phone Number</label>
       <input type="tel" id="newPhone" maxlength="10" inputmode="numeric"
              pattern="[6-9][0-9]{9}" autocomplete="tel"
              placeholder="Enter 10-digit mobile number"
              oninput="this.value=this.value.replace(/[^0-9]/g,'').slice(0,10)">
       <button type="button" onclick="requestPhoneOtp()">Send Phone OTPs</button>
       <div id="phoneOtpSection" style="display:none; margin-top:10px;">
           <label for="oldPhoneOtp">OTP sent to existing phone</label>
           <input type="text" id="oldPhoneOtp" maxlength="6"
                  inputmode="numeric" autocomplete="one-time-code">
           <label for="newPhoneOtp">OTP sent to new phone</label>
           <input type="text" id="newPhoneOtp" maxlength="6"
                  inputmode="numeric" autocomplete="one-time-code">
           <button type="button" onclick="confirmPhoneChange()">Verify and Update Phone</button>
           <button type="button" id="phoneResendButton" onclick="requestPhoneOtp()">Resend OTPs</button>
           <span id="phoneResendCountdown" class="message" aria-live="polite"></span>
           <p class="empty">Enter the OTP again if it is incorrect. Resend only if you did not receive it.</p>
       </div>
       <p id="phoneUpdateMessage" class="message" aria-live="polite"></p>

       <hr>

       <h3>Change Email Address</h3>
       <label for="newEmail">New Email Address</label>
       <input type="email" id="newEmail" placeholder="Enter new email">
       <button type="button" onclick="requestEmailOtp()">Send Email OTPs</button>
       <div id="emailOtpSection" style="display:none; margin-top:10px;">
           <label for="oldEmailOtp">OTP sent to existing email</label>
           <input type="text" id="oldEmailOtp" maxlength="6"
                  inputmode="numeric" autocomplete="one-time-code">
           <label for="newEmailOtp">OTP sent to new email</label>
           <input type="text" id="newEmailOtp" maxlength="6"
                  inputmode="numeric" autocomplete="one-time-code">
           <label for="emailPhoneOtp">OTP sent to registered phone</label>
           <input type="text" id="emailPhoneOtp" maxlength="6"
                  inputmode="numeric" autocomplete="one-time-code">
           <button type="button" onclick="confirmEmailChange()">Verify and Update Email</button>
           <button type="button" id="emailResendButton" onclick="requestEmailOtp()">Resend OTPs</button>
           <span id="emailResendCountdown" class="message" aria-live="polite"></span>
           <p class="empty">Enter the OTP again if it is incorrect. Resend only if you did not receive it.</p>
       </div>
       <p id="emailUpdateMessage" class="message" aria-live="polite"></p>

       <hr>

       <h3>Request Address Change</h3>
       <p>Submit your new address and supporting proof. The address will change only after bank approval.</p>
       <label for="requestedAddress">New Address</label>
       <textarea id="requestedAddress" rows="3" maxlength="1000"
                 placeholder="Enter your complete new address"></textarea>
      <label for="addressProof">Address Proof (PDF, JPG or PNG)</label>
      <input type="file"
             id="addressProof"
             accept=".pdf,.jpg,.jpeg,.png"
             onchange="resetAddressOtpForFileChange()">

      <button type="button"
              id="addressOtpRequestButton"
              onclick="requestAddressOtp()">
          Send Address Verification OTP
      </button>
       <div id="addressOtpSection" style="display:none; margin-top:10px;">
           <label for="addressOtp">OTP sent to your registered phone</label>
           <input type="text" id="addressOtp" maxlength="6"
                  inputmode="numeric" autocomplete="one-time-code">
           <button type="button" onclick="submitAddressChange()">Verify OTP & Submit Request</button>
           <button type="button" id="addressResendButton" onclick="requestAddressOtp()">Resend OTP</button>
           <span id="addressResendCountdown" class="message" aria-live="polite"></span>
           <p class="empty">Enter the OTP again if it is incorrect. Resend only if you did not receive it.</p>
       </div>
       <div id="addressRequestStatus" class="message" aria-live="polite"></div>

       <h3>Address Request History</h3>
       <div id="addressRequestHistory">
           <p class="empty">No address requests loaded.</p>
       </div>

       <hr>
       <button type="button" onclick="cancelProfileEdit()">Close Profile Changes</button>
   </div>

    <!-- ACCOUNTS -->
    <div class="section">
        <h2>My Accounts</h2>
        <div class="account-grid" id="accountList">
            <p>Loading accounts...</p>
        </div>
    </div>

    <!-- ACCOUNT BALANCE -->
    <div class="section">
        <h2>Account Balance</h2>
        <div id="balanceDetails" class="empty">
            Select an account to view its balance.
        </div>
    </div>

    <!-- MONEY TRANSFER -->
    <div class="section">
        <h2>Money Transfer</h2>
        <p>Transfer money to another customer account.</p>
        <p id="transferLimitsHint" class="wd-hint"></p>

        <label for="senderAccount">Select Your Account</label>
        <select id="senderAccount">
            <option value="">Select Account</option>
        </select>

        <label for="recipientAccountNumber">
            Recipient Account Number
        </label>
        <input type="text"
               id="recipientAccountNumber"
               placeholder="Enter recipient account number"
               autocomplete="off">

        <button type="button" id="verifyButton"
                onclick="verifyRecipient()">
            Verify Recipient
        </button>

        <div id="recipientDetails"></div>

        <label for="transferAmount">Transfer Amount (₹)</label>
        <input type="number"
               id="transferAmount"
               min="0.01"
               step="0.01"
               placeholder="Enter amount">

        <button type="button"
                id="transferButton"
                onclick="transferMoney()"
                disabled>
            Confirm Transfer
        </button>

        <!-- One-time code step (shown only when the server asks for it) -->
        <!-- Scam Shield: safety questions before a risky payment (filled by wd-security.js) -->
        <div id="scamCheckBox" class="wd-scam-box" hidden>
            <h3>Quick safety check before this payment</h3>
            <ul id="scamCheckReasons"></ul>
            <p id="scamCheckWarning" class="wd-scam-warning"></p>
            <div id="scamCheckQuestions"></div>
            <div class="wd-otp-row">
                <button type="button" id="scamCheckSubmit">Continue</button>
                <button type="button" id="scamCheckCancel" class="wd-secondary">Cancel payment</button>
            </div>
            <p id="scamCheckMessage" class="wd-msg"></p>
        </div>
        <div id="scamStopBox" class="wd-scam-stop" role="alert" hidden></div>

        <!-- TrustCircle: waiting for the trusted person's approval (filled by wd-security.js) -->
        <div id="trustWaitBox" class="wd-trust-wait" role="status" hidden>
            <h3>Waiting for your trusted person</h3>
            <p id="trustWaitText"></p>
            <p class="wd-small">The money stays in your account until they approve. If they decline, or don't answer
                within an hour of seeing the request, nothing is sent.</p>
            <button type="button" id="trustWaitCancel" class="wd-secondary">Cancel payment</button>
        </div>

        <div id="transferOtpBox" class="wd-otp-box" hidden>
            <h3>Confirm with a one-time code</h3>
            <ul id="transferOtpReasons"></ul>
            <p>We sent a 6-digit code to <strong id="transferOtpSentTo"></strong>.</p>
            <div class="wd-otp-row">
                <label for="transferOtpInput" class="sr-only">One-time code</label>
                <input id="transferOtpInput" class="wd-otp-input" inputmode="numeric" maxlength="6"
                       autocomplete="one-time-code" placeholder="------">
                <button type="button" id="transferOtpConfirm">Confirm transfer</button>
                <button type="button" id="transferOtpResend" class="wd-secondary">Send a new code</button>
                <button type="button" id="transferOtpCancel" class="wd-secondary">Cancel</button>
            </div>
            <p id="transferOtpTimer" class="wd-small"></p>
            <p id="transferOtpMessage" class="wd-msg"></p>
        </div>

        <p id="transferMessage" class="message"></p>
    </div>


    <!-- SAVED BENEFICIARIES -->
    <div class="section">
        <h2>Saved Beneficiaries</h2>

        <p>Save frequently used recipient accounts for easier transfers.</p>

        <label for="beneficiaryAccountNumber">
            Recipient Account Number
        </label>
        <input type="text"
               id="beneficiaryAccountNumber"
               placeholder="Enter recipient account number">

        <label for="beneficiaryNickname">Nickname</label>
        <input type="text"
               id="beneficiaryNickname"
               maxlength="60"
               placeholder="Example: Friend, Family, Rent">

        <button type="button" onclick="saveBeneficiary()">
            Save Beneficiary
        </button>

        <p id="beneficiaryMessage" class="message"></p>

        <div id="beneficiaryList" class="account-grid">
            <p class="empty">Loading beneficiaries...</p>
        </div>
    </div>


    <!-- TRANSACTIONS -->
    <div class="section">
        <h2>Transaction History</h2>

        <label for="transactionTypeFilter">Filter transactions</label>
        <select id="transactionTypeFilter" onchange="renderFilteredTransactions()">
            <option value="ALL">All transactions</option>
            <option value="DEPOSIT">Deposits</option>
            <option value="WITHDRAWAL">Withdrawals</option>
            <option value="TRANSFER">Transfers</option>
        </select>
        <div class="table-container">
            <table class="txn-table">
                <thead>
                    <tr>
                        <th>Reference No.</th>
                        <th>Type</th>
                        <th>To Account</th>
                        <th>Amount</th>
                        <th>Status</th>
                        <th>Date</th>
                        <th>Balance After</th>
                        <th>Description</th>
                    </tr>
                </thead>

                <tbody id="transactionTable">
                    <tr>
                        <td colspan="8">
                            Select an account to view transactions.
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </div>

    <!-- STATEMENT -->
    <div class="section">
        <h2>Account Statement</h2>
        <p>Select the date range for your statement.</p>
        <div class="form-grid">
            <div><label for="statementFromDate">From</label><input type="date" id="statementFromDate"></div>
            <div><label for="statementToDate">To</label><input type="date" id="statementToDate"></div>
        </div>
        <button type="button" onclick="loadStatement()">View Statement Details</button>
        <button type="button" onclick="openStatementPdf()">Open PDF Statement</button>
        <button type="button" onclick="downloadStatementPdf()">Download PDF</button>
        <p id="statementMessage" class="message" aria-live="polite"></p>
        <div id="statementDetails"></div>
    </div>

    <!-- RAISE SUPPORT TICKET -->
    <div class="section">
        <h2>Raise a Support Ticket</h2>

        <form id="ticketForm">
            <label>Category</label>
            <select id="category" required>
                <option value="">Select Category</option>
                <option value="ACCOUNT">Account Issue</option>
                <option value="TRANSACTION">Transaction Issue</option>
                <option value="LOGIN">Login Issue</option>
                <option value="OTHER">Other</option>
            </select>

            <label>Subject</label>
            <input type="text" id="subject" required maxlength="200"
                   placeholder="Enter ticket subject">

            <label>Description</label>
            <textarea id="description" rows="4" required
                      placeholder="Explain your issue"></textarea>

            <label>Additional Remarks (Optional)</label>
            <textarea id="customerRemarks" rows="3" maxlength="2000"
                      placeholder="Add any additional information (optional)"></textarea>

            <label>Priority</label>
            <select id="priority" required>
                <option value="LOW">Low</option>
                <option value="MEDIUM" selected>Medium</option>
                <option value="HIGH">High</option>
                <option value="URGENT">Urgent</option>
            </select>

            <button type="submit">Submit Ticket</button>
        </form>

        <p class="message" id="ticketMessage"></p>
    </div>

    <!-- SUPPORT TICKETS -->
    <div class="section">
        <h2>My Support Tickets</h2>
        <button onclick="loadTickets()">Refresh Tickets</button>

        <div class="table-container">
            <table>
                <thead>
                    <tr>
                        <th>Ticket ID</th>
                        <th>Category</th>
                        <th>Subject</th>
                        <th>Priority</th>
                        <th>Status</th>
                        <th>Helpdesk Update</th>
                        <th>Created At</th>
                        <th>Conversation</th>
                    </tr>
                </thead>

                <tbody id="ticketTable">
                    <tr>
                        <td colspan="8">Loading tickets...</td>
                    </tr>
                </tbody>
            </table>
        </div>

        <!-- CONVERSATION PANEL -->
        <div id="conversationPanel" class="conversation-panel">
            <h3 id="conversationHeading">Ticket Conversation</h3>

            <div id="conversationMessages" class="conversation-list">
                <p class="empty">
                    Select a ticket to view its conversation.
                </p>
            </div>

            <label for="customerReply">Your Reply</label>
            <textarea id="customerReply"
                      maxlength="4000"
                      placeholder="Write your reply to Helpdesk..."></textarea>

            <div class="conversation-actions">
                <button type="button"
                        id="sendReplyButton"
                        onclick="sendCustomerReply()">
                    Send Reply
                </button>

                <button type="button"
                        class="conversation-close"
                        onclick="closeConversation()">
                    Close
                </button>
            </div>

            <p id="conversationMessage" class="message"></p>
        </div>
    </div>

    <!-- SECURITY CENTER -->
    <div class="section" id="securityCenterSection">
        <h2>Security Center</h2>
        <p class="wd-hint">Where and when your account was used, your transfer limits, and one button to stop
            everything if something looks wrong.</p>
        <div id="securityCenterBody" class="empty">Loading your security information...</div>

        <div class="wd-report">
            <h3>See something you don't recognise?</h3>
            <p>Press <strong>This wasn't me</strong> and we will immediately freeze outgoing transfers, ask you to
                set a new password, and open an urgent Helpdesk ticket with this activity already attached.</p>
            <label for="notMeNote">What looked wrong? (optional)</label>
            <textarea id="notMeNote" maxlength="500"
                      placeholder="For example: a sign-in at 3 AM from a device I don't own"></textarea>
            <button type="button" id="notMeButton" class="wd-danger">This wasn't me</button>
            <p id="notMeMessage" class="wd-msg" role="status"></p>
        </div>

        <div id="rememberedDevicesBox" style="margin-top:18px" hidden>
            <h3>Remembered devices</h3>
            <p id="rememberedDevicesText" class="wd-hint"></p>
            <button type="button" id="forgetDevicesButton">Forget all remembered devices</button>
            <p id="forgetDevicesMessage" class="wd-msg" role="status"></p>
        </div>
        <script>
            (function () {
                var base = "${pageContext.request.contextPath}/api/customer/devices";
                var box = document.getElementById("rememberedDevicesBox");
                var text = document.getElementById("rememberedDevicesText");
                var btn = document.getElementById("forgetDevicesButton");
                var msg = document.getElementById("forgetDevicesMessage");
                function token() {
                    var m = document.querySelector('meta[name="csrf-token"]');
                    return m ? m.getAttribute("content") : "";
                }
                function show(n) {
                    text.textContent = n === 0
                        ? "No devices are remembered. Every sign-in asks for a one-time code."
                        : n + (n === 1 ? " device skips" : " devices skip")
                          + " the sign-in code. Forget them if you used a shared or lost device.";
                    btn.hidden = n === 0;
                }
                fetch(base, { credentials: "same-origin", headers: { "Accept": "application/json" } })
                    .then(function (r) { return r.ok ? r.json() : null; })
                    .then(function (d) { if (d && d.enabled) { box.hidden = false; show(Number(d.remembered) || 0); } })
                    .catch(function () { /* leave the box hidden */ });
                btn.addEventListener("click", function () {
                    btn.disabled = true;
                    fetch(base + "/forget-all", { method: "POST", credentials: "same-origin",
                        headers: { "Accept": "application/json", "X-CSRF-TOKEN": token() } })
                        .then(function (r) { if (!r.ok) throw new Error(); return r.json(); })
                        .then(function () { show(0); msg.textContent = "Done. Your next sign-in on any device will ask for a code."; })
                        .catch(function () { msg.textContent = "Could not update right now. Please try again."; })
                        .finally(function () { btn.disabled = false; });
                });
            })();
        </script>
    </div>

    <!-- TRUSTCIRCLE -->
    <div class="section" id="trustCircleSection">
        <h2>TrustCircle</h2>
        <p class="wd-hint">Choose someone you trust to approve your large payments. If a scammer pressures you into a big
            transfer, it waits for their approval, and nothing is sent if they decline. They never see your balance.
            (A prototype inspired by RBI's proposed Trusted Person Mechanism, for WebDisplay account-to-account
            transfers; requests appear in the app.)</p>
        <p id="trustCircleMessage" class="wd-msg" role="status"></p>
        <div id="trustCircleBody" class="empty">Loading TrustCircle...</div>
    </div>

</div>

<script src="<%= request.getContextPath() %>/js/pages/customer-dashboard.js" data-context-path="<%= request.getContextPath() %>"></script>

<script src="${pageContext.request.contextPath}/js/wd-security.js"
        data-context-path="${pageContext.request.contextPath}"></script>

</body>
</html>
