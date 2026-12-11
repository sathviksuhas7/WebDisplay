<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<!DOCTYPE html>
<html>
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <meta name="csrf-token" content="${sessionScope.csrfToken}">
    <title>MyBank - Account Management</title>

    <style>
        * {
            margin: 0;
            padding: 0;
            box-sizing: border-box;
            font-family: Arial, sans-serif;
        }

        body {
            min-height: 100vh;
            background: #f3f6fb;
            color: #17243b;
        }

        header {
            background: #102747;
            color: white;
            padding: 22px 8%;
            display: flex;
            justify-content: space-between;
            align-items: center;
        }

        header span {
            font-size: 13px;
            color: #cbd5e1;
        }

        nav {
            background: white;
            padding: 15px 8%;
            display: flex;
            gap: 15px;
            align-items: center;
            border-bottom: 1px solid #e2e8f0;
            flex-wrap: wrap;
        }

        nav button {
            background: transparent;
            color: #334155;
            padding: 12px 16px;
            border-radius: 7px;
        }

        nav button:hover,
        nav button.active {
            background: #eaf1ff;
            color: #1d4ed8;
        }

        .container {
            max-width: 1100px;
            margin: 50px auto;
            padding: 0 20px;
        }

        .page-section { display: none; }
        .page-section.active { display: block; }

        .intro { margin-bottom: 28px; }
        .intro h1 { font-size: 30px; margin-bottom: 10px; }
        .intro p { color: #64748b; font-size: 15px; }

        .card {
            background: white;
            padding: 30px;
            border-radius: 14px;
            box-shadow: 0 5px 25px rgba(0,0,0,0.06);
            margin-bottom: 25px;
        }

        .card h3 {
            margin-bottom: 20px;
            font-size: 19px;
        }

        .form-group { margin-bottom: 18px; }

        .form-group label {
            display: block;
            margin-bottom: 8px;
            font-size: 14px;
            font-weight: bold;
        }

        input {
            width: 100%;
            padding: 14px;
            border: 1px solid #dbe2ea;
            border-radius: 8px;
            font-size: 15px;
            outline: none;
        }

        input:focus { border-color: #2563eb; }

        .search-box {
            display: flex;
            gap: 12px;
        }

        button {
            padding: 14px 23px;
            background: #1d4ed8;
            color: white;
            border: none;
            border-radius: 8px;
            font-size: 14px;
            font-weight: bold;
            cursor: pointer;
        }

        button:hover { background: #1e40af; }

        button:disabled {
            opacity: 0.6;
            cursor: not-allowed;
        }

        .detail-grid {
            display: grid;
            grid-template-columns: 1fr 1fr;
            gap: 18px;
        }

        .detail-item {
            background: #f5f8fc;
            padding: 20px;
            border-radius: 10px;
        }

        .detail-item p {
            color: #64748b;
            font-size: 13px;
            margin-bottom: 9px;
        }

        .detail-item h2 {
            font-size: 21px;
            overflow-wrap: anywhere;
        }

        .balance { color: #15803d; }

        .status {
            margin-top: 20px;
            color: #15803d;
            font-size: 13px;
        }

        .error {
            color: #dc2626;
            margin-top: 15px;
            font-size: 14px;
        }

        .success {
            color: #15803d;
            margin-top: 15px;
            font-size: 14px;
        }

        .table-container { overflow-x: auto; }

        table {
            width: 100%;
            border-collapse: collapse;
        }

        th, td {
            padding: 14px;
            text-align: left;
            border-bottom: 1px solid #e2e8f0;
            font-size: 14px;
            white-space: nowrap;
        }

        th {
            background: #f1f5f9;
            color: #334155;
        }

        .action-button {
            padding: 9px 13px;
            font-size: 12px;
            margin-bottom: 4px;
        }

        .deactivate-button { background: #dc2626; }
        .deactivate-button:hover { background: #b91c1c; }

        .activate-button { background: #15803d; }
        .activate-button:hover { background: #166534; }

        .active-status {
            color: #15803d;
            font-weight: bold;
        }

        .inactive-status {
            color: #dc2626;
            font-weight: bold;
        }

        .deposit-type {
            color: #15803d;
            font-weight: bold;
        }

        .withdrawal-type {
            color: #dc2626;
            font-weight: bold;
        }

        footer {
            text-align: center;
            color: #94a3b8;
            font-size: 13px;
            padding: 25px;
        }

        .header-right {
            display: flex;
            align-items: center;
            gap: 20px;
        }

        .logout-button {
            background: #dc2626;
            color: white;
            padding: 10px 18px;
            border-radius: 7px;
            text-decoration: none;
            font-size: 14px;
            font-weight: bold;
        }

        .logout-button:hover { background: #b91c1c; }

        .bank-logo {
            height: 45px;
            width: auto;
            object-fit: contain;
            display: block;
        }

        @media (max-width: 600px) {
            .search-box { flex-direction: column; }
            .detail-grid { grid-template-columns: 1fr; }
            nav { gap: 8px; padding: 15px 5%; }
            nav button { padding: 10px; font-size: 12px; }
        }
    </style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/numeric-inputs.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
    <script src="${pageContext.request.contextPath}/js/numeric-inputs.js" defer></script>
</head>

<body>

<header>
    <img src="/images/banklogo.png"
         alt="MyBank Logo"
         class="bank-logo">

    <div class="header-right">
        <span>ACCOUNT MANAGEMENT</span>
        <form action="<%= request.getContextPath() %>/logout"
              method="post"
              style="display:inline;">
            <input type="hidden" name="csrfToken" value="${sessionScope.csrfToken}">
            <button type="submit"
                    style="background:#dc2626; color:white; padding:10px 18px;
                           border:0; border-radius:7px; cursor:pointer;">
                Logout
            </button>
        </form>
    </div>
</header>

<nav>
    <button type="button" class="active" onclick="showSection('home', this)">
        Home
    </button>

    <button type="button" onclick="showSection('create', this)">
        Create Account
    </button>

    <button type="button" onclick="showSection('search', this)">
        Search Account
    </button>

    <button type="button" onclick="showSection('all', this)">
        All Accounts
    </button>
</nav>

<div class="container">

    <!-- HOME -->
    <div id="home" class="page-section active">

        <div class="intro">
            <h1>Welcome to MyBank</h1>
            <p>Manage your bank accounts easily and securely.</p>
        </div>

        <div class="card">
            <h3>Account Management Dashboard</h3>
            <p>
                Use the navigation menu to create new accounts,
                search existing accounts and view all account details.
            </p>
        </div>

    </div>

    <!-- CREATE ACCOUNT -->
    <div id="create" class="page-section">

        <div class="card">
            <h3>Create New Account</h3>

            <div class="form-group">
                <label>Account Holder Name</label>
                <input type="text"
                       id="newAccountName"
                       placeholder="Enter account holder name">
            </div>

            <div class="form-group">
                <label>Initial Balance</label>
                <input type="number"
                       id="newAccountBalance"
                       min="0"
                       step="any"
                       placeholder="Enter initial balance">
            </div>

            <div class="form-group">
                <label>Branch Name</label>
                <input type="text"
                       id="newBranchName"
                       placeholder="Enter branch name">
            </div>

            <div class="form-group">
                <label>District</label>
                <input type="text"
                       id="newDistrict"
                       placeholder="Enter district">
            </div>

            <button id="addButton" onclick="addAccount()">
                Create Account
            </button>

            <p id="addMessage"></p>
        </div>

    </div>

    <!-- SEARCH ACCOUNT -->
    <div id="search" class="page-section">

        <div class="card">
            <h3>Find an Account</h3>

            <div class="search-box">
                <input type="text"
                       id="accountNumber"
                       placeholder="Enter account number">

                <button onclick="getAccount()">
                    Search Account
                </button>
            </div>

            <div id="message"></div>
        </div>

        <div class="card" id="result" style="display:none;">

            <h3>Account Details</h3>

            <div class="detail-grid">

                <div class="detail-item">
                    <p>Account Number</p>
                    <h2 id="displayId">-</h2>
                </div>

                <div class="detail-item">
                    <p>Account Holder</p>
                    <h2 id="accountName">-</h2>
                </div>

                <div class="detail-item">
                    <p>Available Balance</p>
                    <h2 class="balance" id="accountBalance">-</h2>
                </div>

                <div class="detail-item">
                    <p>Branch Name</p>
                    <h2 id="accountBranch">-</h2>
                </div>

                <div class="detail-item">
                    <p>District</p>
                    <h2 id="accountDistrict">-</h2>
                </div>

            </div>

            <div class="status">
                ● Account details retrieved successfully
            </div>

        </div>

    </div>

    <!-- ALL ACCOUNTS -->
    <div id="all" class="page-section">

        <div class="card">
            <h3>All Account Details</h3>

            <div class="table-container">
                <table>
                    <thead>
                        <tr>

                            <th>Account Number</th>
                            <th>Account Holder</th>
                            <th>Balance</th>
                            <th>Branch</th>
                            <th>District</th>
                            <th>Status</th>
                            <th>Action</th>
                        </tr>
                    </thead>

                    <tbody id="accountsTable"></tbody>
                </table>
            </div>

            <p id="allAccountsMessage"></p>
        </div>

        <!-- EDIT ACCOUNT -->
        <div class="card" id="editAccountCard" style="display:none;">

            <h3>Edit Account</h3>

            <input type="hidden" id="editAccountId">

            <div class="form-group">
                <label>Account Holder Name</label>
                <input type="text"
                       id="editAccountHolderName"
                       placeholder="Enter account holder name">
            </div>

            <div class="form-group">
                <label>Branch Name</label>
                <input type="text"
                       id="editBranchName"
                       placeholder="Enter branch name">
            </div>

            <div class="form-group">
                <label>District</label>
                <input type="text"
                       id="editDistrict"
                       placeholder="Enter district">
            </div>

            <button type="button" onclick="saveAccountChanges()">
                Save Changes
            </button>

            <button type="button"
                    onclick="cancelAccountEdit()"
                    style="background:#64748b;">
                Cancel
            </button>

            <p id="editAccountMessage"></p>
        </div>

        <!-- TRANSACTION HISTORY -->
        <div class="card" id="transactionCard" style="display:none;">

            <h3>Transaction History</h3>

            <p id="transactionAccountNumber"
               style="margin-bottom:15px;color:#64748b;">
            </p>

            <div class="table-container">
                <table>
                    <thead>
                        <tr>
                            <th>Transaction ID</th>
                            <th>Transaction Date</th>
                            <th>Transaction Type</th>
                            <th>Amount</th>
                            <th>Balance After Transaction</th>
                        </tr>
                    </thead>

                    <tbody id="transactionsTable"></tbody>
                </table>
            </div>

            <p id="transactionMessage"></p>

        </div>

    </div>

</div>

<footer>
    MyBank Account Management System
</footer>

<script src="<%= request.getContextPath() %>/js/pages/account.js" data-context-path="<%= request.getContextPath() %>"></script>

<script src="<%= request.getContextPath() %>/js/session-guard.js" data-context-path="<%= request.getContextPath() %>"></script>

</body>
</html>
