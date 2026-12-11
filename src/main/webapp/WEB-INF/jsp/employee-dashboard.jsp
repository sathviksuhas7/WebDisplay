
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<!DOCTYPE html>
<html>
<head>
    <title>Employee Dashboard | WebDisplay</title>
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
        }

        header a {
            color: white;
            text-decoration: none;
            background: #d9534f;
            padding: 10px 16px;
            border-radius: 5px;
        }

        .container {
            width: 90%;
            max-width: 1250px;
            margin: 30px auto;
        }

        .welcome {
            margin-bottom: 25px;
        }

        .welcome h1 {
            margin-bottom: 8px;
        }

        .section {
            background: white;
            padding: 22px;
            margin-bottom: 25px;
            border-radius: 9px;
            box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
        }

        .section h2 {
            color: #172b4d;
            margin-bottom: 18px;
            font-size: 20px;
        }

        .card {
            background: #f7f9fc;
            border: 1px solid #e1e6ed;
            border-radius: 7px;
            padding: 18px;
            margin-top: 15px;
        }

        .card p {
            margin-top: 9px;
            overflow-wrap: anywhere;
        }

        input,
        select,
        textarea {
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

        button {
            background: #1769aa;
            color: white;
            border: none;
            padding: 10px 15px;
            border-radius: 5px;
            cursor: pointer;
            margin: 4px 4px 4px 0;
        }

        button:hover {
            background: #105487;
        }

        button:disabled {
            opacity: 0.5;
            cursor: not-allowed;
        }

        .secondary {
            background: #526477;
        }

        .danger {
            background: #c74646;
        }

        .success {
            background: #26834a;
        }

        .message {
            margin: 12px 0;
            color: #1769aa;
        }

        .error {
            color: #c62828;
        }

        .message.error {
            background: #fff1f0;
            border: 1px solid #ffc9c5;
            color: #c62828;
            padding: 12px 15px;
            border-radius: 6px;
            margin-top: 12px;
        }

        .muted {
            color: #68778a;
        }

        .table-container {
            overflow-x: auto;
        }

        table {
            width: 100%;
            border-collapse: collapse;
            min-width: 700px;
        }

        th,
        td {
            padding: 12px;
            text-align: left;
            border-bottom: 1px solid #e5eaf0;
        }

        th {
            background: #f1f4f8;
        }

        .form-grid {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
            gap: 10px;
        }

        .hidden {
            display: none !important;
        }

        .result-message {
            margin-top: 15px;
            padding: 12px;
            border-radius: 5px;
            color: #526477;
            background: #f1f4f8;
        }

        .result-message.error {
            color: #c62828;
            background: #fff1f0;
        }

        @media (max-width: 600px) {
            .container {
                width: 94%;
            }

            .section {
                padding: 16px;
            }

            header {
                padding: 18px 4%;
            }
        }
    </style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/numeric-inputs.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
    <script src="${pageContext.request.contextPath}/js/numeric-inputs.js" defer></script>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/dashboard-nav.css">
    <script src="${pageContext.request.contextPath}/js/dashboard-nav.js" defer></script>
    <script src="${pageContext.request.contextPath}/js/session-guard.js" data-context-path="${pageContext.request.contextPath}"></script>
</head>

<body data-dashboard="employee">

<header>
    <h2>WebDisplay | Employee Portal</h2>

    <form action="<%= request.getContextPath() %>/logout"
          method="post"
          style="display:inline;">
        <input type="hidden" name="csrfToken"
               value="${sessionScope.csrfToken}">

        <button type="submit"
                style="background:#dc2626; color:white; padding:10px 18px;
                       border:0; border-radius:7px; cursor:pointer;">
            Logout
        </button>
    </form>
</header>

<div class="container">

    <div class="welcome">
        <p id="welcomeMessage">Loading welcome message...</p>
        <p>Manage customers, accounts, transactions and banking operations.</p>
    </div>

    <!-- CREATE CUSTOMER -->
    <div class="section">
        <h2>Create Customer</h2>

        <form id="customerForm">
            <div class="form-grid">
                <div>
                    <label>Username</label>
                    <input id="username" required>
                </div>

                <div>
                    <label>Email</label>
                    <input id="email" type="email" required>
                </div>

                <div>
                    <label>Password</label>
                    <input id="password" type="password" required>
                </div>

                <div>
                    <label>Customer Name</label>
                    <input id="customerName" required>
                </div>

                <div>
                    <label>Phone</label>
                    <input id="phone" type="tel" inputmode="numeric" maxlength="10" pattern="[6-9][0-9]{9}" oninput="this.value=this.value.replace(/[^0-9]/g,'').slice(0,10)" required>
                </div>

                <div>
                    <label>Date of Birth</label>
                    <input id="dateOfBirth" type="date" required>
                </div>
            </div>

            <label>Address</label>
            <textarea id="address" rows="2" required></textarea>

            <button type="submit">Create Customer</button>
        </form>

        <p id="customerMessage" class="message"></p>
        <div id="customerCreatedActions" class="hidden" style="margin-top:12px;">
            <button type="button" onclick="openAccountForCreatedCustomer()">
                Open Account for This Customer
            </button>
        </div>
    </div>

    <!-- SEARCH CUSTOMERS -->
    <div class="section">
        <h2>Search Customers</h2>

        <div class="form-grid">
            <div>
                <label>Customer Name</label>
                <input id="searchName" placeholder="Enter customer name">
            </div>

            <div>
                <label>Phone Number</label>
                <input id="searchPhone" type="tel" inputmode="numeric" maxlength="10" oninput="this.value=this.value.replace(/[^0-9]/g,'').slice(0,10)" placeholder="Enter phone number">
            </div>
        </div>

        <button type="button" onclick="searchCustomers()">Search</button>
        <button type="button" class="secondary"
                onclick="clearCustomerSearch()">Clear</button>

        <p id="customerSearchMessage" class="result-message hidden"></p>

        <div id="customerResultsContainer" class="table-container hidden">
            <table>
                <thead>
                    <tr>
                        <th>Customer ID</th>
                        <th>Name</th>
                        <th>Phone</th>
                        <th>Address</th>
                        <th>Action</th>
                    </tr>
                </thead>
                <tbody id="customerResults"></tbody>
            </table>
        </div>
    </div>

    <!-- CREATE ACCOUNT -->
    <div class="section">
        <h2>Create Account</h2>

        <form id="accountForm">
            <label>Customer ID</label>
            <input id="accountCustomerId" type="number" required>

            <div class="form-grid">
                <div>
                    <label>Account Type</label>
                    <select id="accountType" required>
                        <option value="SAVINGS">Savings Account</option>
                        <option value="CURRENT">Current Account</option>
                    </select>
                </div>
                <div>
                    <label>Branch Name</label>
                    <input id="branchName" required>
                </div>

                <div>
                    <label>District</label>
                    <input id="district" required>
                </div>
            </div>

            <label>Customer ID Proof (PDF, JPG or PNG — Maximum 5 MB)</label>
            <input
                id="customerIdDocument"
                type="file"
                accept=".pdf,.jpg,.jpeg,.png"
                required>

            <button type="submit">Create Account</button>
        </form>

        <p id="accountMessage" class="message"></p>
    </div>

    <!-- ACCOUNT LOOKUP -->
    <div class="section">
        <h2>Account Management</h2>

        <label>Account Number</label>
        <input id="lookupAccountNumber" placeholder="Enter account number">

        <button type="button" onclick="searchAccount()">Search Account</button>
        <button type="button" class="secondary"
                onclick="clearAccountSearch()">Clear</button>
        <button type="button" class="secondary"
                onclick="loadAllAccounts()">View All Accounts</button>

        <p id="accountSearchMessage" class="result-message hidden"></p>
        <div id="accountDetails" class="hidden"></div>
    </div>

    <!-- EDIT ACCOUNT -->
    <div class="section">
        <h2>Edit Account Details</h2>

        <label>Account ID</label>
        <input type="text" id="editAccountId" placeholder="Enter account ID">

        <label>Account Holder Name</label>
        <input type="text" id="editHolderName"
               placeholder="Enter account holder name">

        <label>Branch Name</label>
        <input type="text" id="editBranchName" placeholder="Enter branch name">

        <label>District</label>
        <input type="text" id="editDistrict" placeholder="Enter district">

        <button type="button" onclick="editAccount()">Update Account</button>

        <p id="editMessage" class="message"></p>
    </div>

    <!-- DEPOSIT AND WITHDRAWAL -->
    <div class="section">
        <h2>Deposit / Withdrawal</h2>

        <label>Account ID</label>
        <input id="operationAccountId" type="text"
               placeholder="Enter account ID">

        <label>Amount (₹)</label>
        <input id="operationAmount" type="number" min="0.01" step="0.01"
               placeholder="Enter amount">

        <button type="button" class="success"
                onclick="performTransaction('deposit')">Deposit</button>

        <button type="button" class="danger"
                onclick="performTransaction('withdraw')">Withdraw</button>

        <p id="operationMessage" class="message"></p>
    </div>

    <!-- ALL ACCOUNTS -->
    <div class="section">
        <h2>All Accounts</h2>

        <button type="button" onclick="loadAllAccounts()">Refresh Accounts</button>

        <p id="allAccountsMessage" class="result-message hidden"></p>

        <div id="accountTableContainer" class="table-container hidden">
            <table>
                <thead>
                    <tr>
                        <th>ID</th>
                        <th>Account Number</th>
                        <th>Holder</th>
                        <th>Account Type</th>
                        <th>Balance</th>
                        <th>Branch</th>
                        <th>District</th>
                        <th>Status</th>
                        <th>Action</th>
                    </tr>
                </thead>
                <tbody id="accountTable"></tbody>
            </table>
        </div>
    </div>

    <!-- ID DOCUMENT APPLICATIONS -->
    <div class="section">
        <h2>ID Document Applications</h2>

        <p class="muted">
            Search and track all customer ID document applications created by you.
        </p>

        <div class="form-grid">
            <div>
                <label for="documentApplicationSearch">Search Customer</label>
                <input type="text"
                       id="documentApplicationSearch"
                       placeholder="Customer name, customer ID or account number">
            </div>

            <div>
                <label for="documentApplicationStatus">Verification Status</label>
                <select id="documentApplicationStatus">
                    <option value="ALL">All Applications</option>
                    <option value="PENDING">Pending</option>
                    <option value="APPROVED">Approved</option>
                    <option value="REJECTED">Rejected</option>
                </select>
            </div>
        </div>

        <button type="button" onclick="searchDocumentApplications()">
            Search
        </button>

        <button type="button" class="secondary"
                onclick="clearDocumentApplicationSearch()">
            Clear
        </button>

        <button type="button" class="secondary"
                onclick="loadDocumentApplications()">
            Refresh
        </button>

        <p id="documentApplicationsMessage"
           class="result-message hidden"></p>

        <div id="documentApplicationsContainer"></div>

        <div id="documentApplicationsPagination"
             style="display:none; margin-top:20px;">

            <button type="button"
                    class="secondary"
                    id="previousDocumentApplicationsPage"
                    onclick="changeDocumentApplicationsPage(-1)">
                Previous
            </button>

            <span id="documentApplicationsPageInfo"
                  style="margin:0 12px;"></span>

            <button type="button"
                    class="secondary"
                    id="nextDocumentApplicationsPage"
                    onclick="changeDocumentApplicationsPage(1)">
                Next
            </button>
        </div>
    </div>

    <!-- TRANSACTION HISTORY -->
    <div class="section">
        <h2>Transaction History</h2>

        <label>Account ID</label>
        <input id="historyAccountId" type="text"
               placeholder="Enter account ID">

        <button type="button" onclick="loadTransactions()">View Transactions</button>
        <button type="button" class="secondary"
                onclick="clearTransactionHistory()">Clear</button>

        <p id="transactionMessage" class="result-message hidden"></p>

        <div id="transactionTableContainer" class="table-container hidden">
            <table>
                <thead>
                    <tr>
                        <th>Transaction ID</th>
                        <th>Type</th>
                        <th>Amount</th>
                        <th>Date</th>
                        <th>Balance After</th>
                    </tr>
                </thead>
                <tbody id="transactionTable"></tbody>
            </table>
        </div>
    </div>

</div>

<script src="<%= request.getContextPath() %>/js/pages/employee-dashboard.js" data-context-path="<%= request.getContextPath() %>"></script>

</body>
</html>
