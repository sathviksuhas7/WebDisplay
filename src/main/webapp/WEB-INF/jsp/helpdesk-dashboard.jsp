<!DOCTYPE html>
<html>
<head>
    <title>Helpdesk Dashboard</title>
    <meta name="csrf-token" content="${sessionScope.csrfToken}">

    <style>
        * { box-sizing: border-box; }
        body {
            margin: 0;
            font-family: Arial, sans-serif;
            background: #f4f6f9;
            color: #263238;
        }
        header {
            background: #183153;
            color: white;
            padding: 20px 30px;
            display: flex;
            justify-content: space-between;
            align-items: center;
        }
        header h1 { margin: 0; font-size: 23px; }
        .container {
            padding: 25px;
            max-width: 1250px;
            margin: auto;
        }
        .section {
            background: white;
            padding: 22px;
            margin-bottom: 22px;
            border-radius: 8px;
            box-shadow: 0 2px 8px rgba(0,0,0,0.06);
        }
        h2 { margin-top: 0; color: #183153; font-size: 19px; }
        input, select, textarea {
            padding: 10px;
            border: 1px solid #ccc;
            border-radius: 5px;
            margin: 5px;
            min-width: 180px;
        }
        textarea {
            width: 90%;
            min-height: 75px;
            display: block;
        }
        button {
            padding: 10px 16px;
            border: none;
            background: #183153;
            color: white;
            border-radius: 5px;
            cursor: pointer;
            margin: 5px;
        }
        button:hover { background: #294d78; }
        button:disabled { opacity: 0.6; cursor: not-allowed; }
        .logout-button { background: #dc2626; }
        .close-button { background: #198754; }
        .return-button { background: #d97706; }
        .result { margin-top: 15px; overflow-x: auto; }
        table {
            width: 100%;
            border-collapse: collapse;
            margin-top: 12px;
            min-width: 750px;
        }
        th, td {
            padding: 11px;
            border: 1px solid #ddd;
            text-align: left;
            vertical-align: middle;
        }
        th { background: #eaf0f7; }
        .message { margin-top: 10px; color: #183153; }
        .muted { color: #666; }
        .stats-container {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
            gap: 15px;
            margin: 20px 0;
        }
        .stat-card {
            background: white;
            padding: 20px;
            border-radius: 8px;
            border-left: 5px solid #183153;
            box-shadow: 0 2px 8px rgba(0,0,0,0.06);
        }
        .stat-card h3 {
            margin: 0 0 10px;
            font-size: 15px;
            color: #666;
        }
        .stat-card p {
            font-size: 27px;
            font-weight: bold;
            margin: 0;
        }
        .hidden { display: none !important; }
        .ticket-chart-section {
            margin-top: 25px;
            padding: 20px;
            border: 1px solid #e2e8f0;
            border-radius: 8px;
        }

        .ticket-chart-layout {
            display: flex;
            align-items: center;
            justify-content: center;
            flex-wrap: wrap;
            gap: 35px;
            margin-top: 20px;
        }

        .ticket-pie-chart {
            width: 230px;
            height: 230px;
            border-radius: 50%;
            background: conic-gradient(#e5e7eb 0% 100%);
        }

        .ticket-chart-legend {
            display: grid;
            gap: 13px;
            min-width: 190px;
        }

        .ticket-legend-item {
            display: flex;
            align-items: center;
            gap: 10px;
        }

        .ticket-legend-color {
            width: 13px;
            height: 13px;
            border-radius: 3px;
            flex-shrink: 0;
        }

        .ticket-legend-count {
            margin-left: auto;
            font-weight: bold;
        }
        .sla-overdue { color: #b91c1c; font-weight: bold; }
        .sla-safe { color: #15803d; font-weight: 600; }
        .sla-closed { color: #666; }
        .sla-cell { min-width: 150px; }

        @media (max-width: 650px) {
            header { padding: 15px; gap: 12px; }
            header h1 { font-size: 18px; }
            .container { padding: 12px; }
            .section { padding: 15px; }
            input, select { width: 100%; margin: 5px 0; }
            textarea { width: 100%; }
        }

        .conversation-panel {
            background: #fff;
            border: 1px solid #d8e0ea;
            border-radius: 8px;
            padding: 18px;
            margin: 18px 0;
        }

        .conversation-message {
            padding: 12px 14px;
            margin: 10px 0;
            border-radius: 8px;
            max-width: 85%;
            white-space: pre-wrap;
            overflow-wrap: anywhere;
        }

        .conversation-message.customer {
            background: #eaf2ff;
            margin-right: auto;
        }

        .conversation-message.helpdesk {
            background: #eaf7ee;
            margin-left: auto;
        }

        .conversation-message .meta {
            display: block;
            font-size: 12px;
            color: #596579;
            margin-bottom: 6px;
        }

        .conversation-compose {
            margin-top: 16px;
        }

        .conversation-compose textarea {
            width: 100%;
            min-height: 85px;
        }

        .conversation-empty {
            color: #666;
            padding: 12px 0;
        }

        .daily-ticket-chart {
            margin-top: 25px;
            padding: 20px;
            border: 1px solid #e2e8f0;
            border-radius: 8px;
            background: #fff;
        }

        .daily-ticket-bars {
            display: flex;
            align-items: flex-end;
            justify-content: space-around;
            gap: 12px;
            height: 220px;
            padding: 20px 5px 0;
            border-bottom: 1px solid #cbd5e1;
        }

        .daily-ticket-bar-item {
            flex: 1;
            height: 100%;
            display: flex;
            flex-direction: column;
            justify-content: flex-end;
            align-items: center;
            min-width: 0;
        }

        .daily-ticket-count {
            font-size: 13px;
            font-weight: bold;
            margin-bottom: 6px;
            color: #183153;
        }

        .daily-ticket-bar {
            width: 65%;
            max-width: 55px;
            min-height: 3px;
            background: #3b82f6;
            border-radius: 5px 5px 0 0;
            transition: height 0.3s ease;
        }

        .daily-ticket-day {
            font-size: 12px;
            margin-top: 9px;
            color: #555;
            text-align: center;
        }

        @media (max-width: 600px) {
            .daily-ticket-bars { gap: 5px; }
            .daily-ticket-bar { width: 75%; }
            .daily-ticket-day { font-size: 10px; }
        }


        /* Raise a ticket for a customer */
        .rt-customer { margin: 12px 0 16px; padding: 12px 14px; border-radius: 10px; background: #eef4ff; border: 1px solid #c7d7f5; color: #17345d; }
        .rt-customer.rt-empty { background: #f8fafc; border-style: dashed; border-color: #cbd5e1; color: #475569; }
        .rt-customer .rt-change { margin-left: 10px; padding: 4px 10px; font-size: 13px; }
        .rt-fields { border: 0; margin: 0; padding: 0; min-width: 0; }
        .rt-fields[disabled] { opacity: 0.55; }
        .rt-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 12px; }
        .rt-grid select { width: 100%; }
        .rt-fields label { display: block; margin-top: 10px; font-weight: 600; }
        .rt-fields input, .rt-fields textarea { width: 100%; box-sizing: border-box; }
        .rt-req { color: #dc2626; }
        .rt-message:empty { display: none; }
        .rt-message.success { background: #f0fdf4; color: #166534; padding: 10px 12px; border-radius: 8px; }
        .rt-message.error { background: #fef2f2; color: #b91c1c; padding: 10px 12px; border-radius: 8px; }
        .rt-raise-btn { margin-top: 10px; }
        html.dark-theme .rt-customer { background: #172a46 !important; border-color: #2f4c78 !important; color: #dbeafe !important; }
        html.dark-theme .rt-customer.rt-empty { background: #131c2e !important; border-color: #33445f !important; color: #9fb0c8 !important; }
    </style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/numeric-inputs.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
    <script src="${pageContext.request.contextPath}/js/numeric-inputs.js" defer></script>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/dashboard-nav.css">
    <script src="${pageContext.request.contextPath}/js/dashboard-nav.js" defer></script>
    <script src="${pageContext.request.contextPath}/js/session-guard.js" data-context-path="${pageContext.request.contextPath}"></script>
</head>

<body data-dashboard="helpdesk">

<header>
    <h1>Helpdesk Customer Care Portal</h1>

    <form action="<%= request.getContextPath() %>/logout"
          method="post" style="display:inline;">
        <input type="hidden" name="csrfToken"
               value="${sessionScope.csrfToken}">
        <button type="submit" class="logout-button">Logout</button>
    </form>
</header>

<div class="container">

    <h2 id="welcomeMessage">Hi, welcome to Helpdesk!</h2>
    <p class="muted">
        Search customers, investigate transactions and manage customer support tickets.
    </p>

    <div class="section" id="statisticsSection">
        <h2>Dashboard Statistics</h2>
        <div class="stats-container">
            <div class="stat-card"><h3>Total Tickets</h3><p id="totalTickets">0</p></div>
            <div class="stat-card"><h3>Open</h3><p id="openTickets">0</p></div>
            <div class="stat-card"><h3>In Progress</h3><p id="progressTickets">0</p></div>
            <div class="stat-card"><h3>Pending Review</h3><p id="pendingReviewTicketsCount">0</p></div>
            <div class="stat-card"><h3>Resolved</h3><p id="resolvedTickets">0</p></div>
            <div class="stat-card"><h3>Closed</h3><p id="closedTickets">0</p></div>
            <div class="stat-card" style="border-left-color:#dc2626;"><h3>Overdue Tickets</h3><p id="overdueTickets">0</p></div>
            <div class="stat-card"
                 id="escalatedStatCard"
                 style="border-left-color:#b91c1c;">
                <h3>Escalated Tickets</h3>
                <p id="escalatedTickets">0</p>
            </div>
        </div>

        <!-- MANAGER: TICKET STATUS PIE CHART -->
        <div id="managerTicketChartSection" class="ticket-chart-section hidden">
            <h2>Ticket Status Distribution</h2>

            <div class="ticket-chart-layout">
                <div id="ticketStatusPieChart" class="ticket-pie-chart"></div>

                <div id="ticketStatusLegend" class="ticket-chart-legend">
                    <p class="muted">Loading chart...</p>
                </div>
            </div>
        </div>
    </div>
    <div id="dailyTicketChartSection"
         class="daily-ticket-chart hidden">

        <h2>Daily Ticket Creation</h2>

        <p class="muted">
            Number of tickets created over the last 7 days.
        </p>

        <div id="dailyTicketChart"
             class="daily-ticket-bars">
            <p class="muted">Loading chart...</p>
        </div>

    </div>

    <div class="section">
        <h2>Customer Search</h2>
        <input type="text" id="searchName" placeholder="Customer name">
        <input type="text" id="searchPhone" placeholder="Phone number">
        <button onclick="searchCustomers()">Search Customer</button>
        <div id="customerResults" class="result"></div>
    </div>

    <div class="section">
        <h2>Customer Details</h2>
        <div id="customerDetails" class="result">
            <p class="muted">Select a customer from the search results.</p>
        </div>
    </div>

    <div class="section" id="createTicketForCustomerSection"
         style="${isHelpdeskManager ? 'display:none;' : ''}">
        <h2>Raise a Ticket for a Customer</h2>
        <p class="muted">Use this when a customer calls or visits the branch. The ticket is created in the customer's name and they can follow it from their own dashboard.</p>

        <div id="ticketForCustomerSelected" class="rt-customer rt-empty">
            No customer selected yet — search for the customer above and click <b>Select</b>.
        </div>

        <fieldset id="raiseTicketFields" class="rt-fields" disabled>
            <div class="rt-grid">
                <div>
                    <label for="phoneTicketChannel">Customer contacted us by</label>
                    <select id="phoneTicketChannel">
                        <option value="PHONE_CALL">Phone call</option>
                        <option value="BRANCH_VISIT">Branch visit</option>
                        <option value="EMAIL">Email</option>
                    </select>
                </div>
                <div>
                    <label for="phoneTicketCategory">Category</label>
                    <select id="phoneTicketCategory">
                        <option value="ACCOUNT">Account Issue</option>
                        <option value="TRANSACTION">Transaction Issue</option>
                        <option value="LOGIN">Login Issue</option>
                        <option value="OTHER">Other</option>
                    </select>
                </div>
                <div>
                    <label for="phoneTicketPriority">Priority</label>
                    <select id="phoneTicketPriority">
                        <option value="LOW">Low</option>
                        <option value="MEDIUM" selected>Medium</option>
                        <option value="HIGH">High</option>
                        <option value="URGENT">Urgent</option>
                    </select>
                </div>
            </div>

            <label for="phoneTicketSubject">Subject <span class="rt-req">*</span></label>
            <input id="phoneTicketSubject" type="text" maxlength="200" placeholder="e.g. Money debited but transfer failed">

            <label for="phoneTicketDescription">Customer's issue <span class="rt-req">*</span></label>
            <textarea id="phoneTicketDescription" maxlength="4000" rows="4" placeholder="Write the problem as the customer explained it"></textarea>

            <label for="phoneTicketRemarks">Additional remarks (optional)</label>
            <textarea id="phoneTicketRemarks" maxlength="2000" rows="2" placeholder="Reference numbers, best time to call back, etc."></textarea>

            <button type="button" id="createPhoneTicketButton" onclick="createTicketForSelectedCustomer()">Create Ticket for Customer</button>
        </fieldset>
        <p id="phoneTicketMessage" class="message rt-message" role="status"></p>
    </div>

    <div class="section">
        <h2>Account Information</h2>
        <div id="accountResults" class="result">
            <p class="muted">Select a customer to view account information.</p>
        </div>
    </div>

    <div class="section">
        <h2>Transaction Investigation</h2>
        <div id="transactionResults" class="result">
            <p class="muted">Select a customer to investigate transactions.</p>
        </div>
    </div>

    <!-- TICKET FILTERS -->
    <div class="section" id="ticketFilterSection">
        <h2>Filter Support Tickets</h2>

        <select id="filterStatus" onchange="clearFilteredTickets()">
            <option value="">Select Status</option>
            <option value="OPEN">Open</option>
            <option value="IN_PROGRESS">In Progress</option>
            <option value="PENDING_REVIEW">Pending Review</option>
            <option value="RESOLVED">Resolved</option>
            <option value="CLOSED">Closed</option>
        </select>

        <select id="filterPriority" onchange="clearFilteredTickets()">
            <option value="">Select Priority</option>
            <option value="LOW">Low</option>
            <option value="MEDIUM">Medium</option>
            <option value="HIGH">High</option>
            <option value="URGENT">Urgent</option>
        </select>

        <button onclick="filterTickets()">
            Apply Filters
        </button>

        <button onclick="resetTicketFilters()">
            Reset
        </button>

        <div id="filteredTickets"
             class="result"
             style="display: none;">
        </div>
    </div>


    <div class="section" id="newTicketsSection">
        <h2>New Tickets</h2>
        <p>Customer tickets waiting for their first assignment.</p>
        <button onclick="loadNewTickets()">Refresh New Tickets</button>
        <div id="newTickets" class="result">Loading new tickets...</div>
    </div>

    <div class="section" id="agentRaisedTicketsSection">
        <h2>Agent-Raised Tickets</h2>
        <p>Tickets created by Helpdesk employees on behalf of customers. Each ticket is initially assigned to the employee who raised it.</p>
        <button onclick="loadAgentRaisedTickets()">Refresh Agent-Raised Tickets</button>
        <div id="agentRaisedTickets" class="result">Loading agent-raised tickets...</div>
    </div>

    <div class="section" id="allTicketsSection">
        <h2>Other Customer Tickets</h2>
        <button onclick="loadAllTickets()">Refresh Other Tickets</button>
        <div id="allTickets" class="result">Loading tickets...</div>
    </div>


    <div class="section" id="myTicketsSection">
        <h2>My Assigned Tickets</h2>
        <button onclick="loadMyTickets()">Refresh My Tickets</button>
        <div id="myTickets" class="result">Loading assigned tickets...</div>
    </div>


    <div class="section" id="employeeTicketSection">
        <h2>Work on Assigned Ticket</h2>

        <p class="muted">
            Send progress updates to customers and submit completed work
            to the Manager for approval.
        </p>

        <label for="ticketId">Ticket ID</label>
        <input type="text"
               id="ticketId"
               inputmode="numeric"
               pattern="[0-9]*"
               autocomplete="off"
               placeholder="Enter assigned Ticket ID">

        <h3>Customer Update</h3>
        <p class="muted">
            This message will be visible to the customer in My Tickets.
        </p>

        <textarea id="customerUpdateMessage"
                  placeholder="Write an update for the customer..."></textarea>

        <button type="button" onclick="sendCustomerUpdate()">
            Send Customer Update
        </button>

        <hr>

        <h3>Final Resolution Summary</h3>
        <p class="muted">
            Describe the work completed. This summary will be reviewed
            by the Helpdesk Manager. Enter at least 20 characters.
        </p>

        <textarea id="resolutionRemarks"
                  placeholder="Explain the issue, investigation, actions taken and resolution..."></textarea>

        <button type="button" onclick="submitForReview()">
            Submit for Manager Review
        </button>

        <div id="ticketMessage" class="message"></div>
    </div>


    <div class="section" id="managerReviewSection">
        <h2>Manager Ticket Review</h2>
        <p class="muted">
            Review tickets submitted by employees. Close approved tickets
            or return tickets for further investigation.
        </p>
        <button onclick="loadPendingReviewTickets()">Refresh Pending Reviews</button>
        <div id="pendingReviewTickets" class="result">Loading pending reviews...</div>
    </div>

    <div class="section" id="investigationSection">
        <h2>Investigation History</h2>
        <input type="text"
               id="remarkTicketId"
               inputmode="numeric"
               pattern="[0-9]*"
               autocomplete="off"
               placeholder="Ticket ID">
        <textarea id="investigationRemark"
                  placeholder="Enter investigation remark"></textarea>
        <button id="addRemarkButton" onclick="addRemark()">Add Remark</button>
        <button onclick="loadRemarks()">View History</button>
        <div id="remarkResults" class="result"></div>
    </div>

    <div class="section" id="ticketConversationSection" style="display:none;">

        <h2 id="ticketConversationTitle">Ticket Conversation</h2>

        <p class="muted">
            Customer-facing messages only. Internal investigation remarks
            and manager review history are not shown here.
        </p>

        <div id="ticketConversationMessages" class="conversation-panel">
            <p class="conversation-empty">
                Select a ticket to view its conversation.
            </p>
        </div>

        <div id="helpdeskConversationReply"
             class="conversation-compose"
             style="display:none;">

            <label for="helpdeskConversationMessage">
                Reply to customer
            </label>

            <textarea id="helpdeskConversationMessage"
                      maxlength="4000"
                      placeholder="Write a customer-visible reply..."></textarea>

            <button type="button"
                    id="endConversationButton"
                    onclick="endCustomerConversation()"
                    style="background:#dc2626;">
                End Chat
            </button>

            <p id="conversationEndedMessage"
               style="display:none; color:#b91c1c; font-weight:bold;">
                This conversation has ended. No further replies are allowed.
            </p>

            <button type="button"
                    id="sendHelpdeskConversationButton"
                    onclick="sendHelpdeskConversationReply()">
                Send Reply
            </button>
        </div>

        <button type="button" onclick="closeTicketConversation()">
            Close Conversation
        </button>

    </div>

</div>

<script src="<%= request.getContextPath() %>/js/pages/helpdesk-dashboard.js" data-context-path="<%= request.getContextPath() %>"></script>

</body>
</html>