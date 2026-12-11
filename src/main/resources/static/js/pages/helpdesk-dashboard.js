// Page script for helpdesk-dashboard.jsp. Moved out of the JSP; the context path comes from
// the data-context-path attribute on the <script> tag that loads this file.
var WD_CONTEXT_PATH = (document.currentScript && document.currentScript.getAttribute("data-context-path")) || "";
    const api = WD_CONTEXT_PATH + "/api";
    let currentDesignation = "";
    let helpdeskEmployees = [];
    let selectedHelpdeskCustomerId = null;

    async function apiRequest(url, options = {}) {
        const csrfElement = document.querySelector('meta[name="csrf-token"]');

        const headers = {
            "Content-Type": "application/json",
            ...(options.headers || {})
        };

        if (csrfElement && csrfElement.content) {
            headers["X--TOKEN"] = csrfElement.content;
        }

        const response = await fetch(api + url, {
            credentials: "same-origin",
            ...options,
            headers: headers
        });

        const responseText = await response.text();
        let data = null;

        if (responseText) {
            try {
                data = JSON.parse(responseText);
            } catch (error) {
                data = responseText;
            }
        }

        if (!response.ok) {
            let message = "Request failed: " + response.status;

            if (data && typeof data === "object") {
                message = data.message || data.error || message;
            } else if (data) {
                message = data;
            }

            throw new Error(message);
        }

        return data;
    }

    function escapeHtml(value) {
        return String(value ?? "").replace(/[&<>"']/g, function(char) {
            return {
                "&": "&amp;",
                "<": "&lt;",
                ">": "&gt;",
                '"': "&quot;",
                "'": "&#39;"
            }[char];
        });
    }

    function loadLoggedInEmployeeName(employee) {
        const displayName =
            currentDesignation === "HELPDESK_MANAGER"
                ? "Helpdesk Manager"
                : employee.employeeName;

        document.getElementById("welcomeMessage").innerText =
            "Hi " + displayName +
            ", welcome to the Helpdesk Customer Care Portal!";
    }

    // CUSTOMER SEARCH
    async function searchCustomers() {
        const name = document.getElementById("searchName").value.trim();
        const phone = document.getElementById("searchPhone").value.trim();
        document.getElementById("customerDetails").innerHTML =
            "<p class='muted'>Select a customer from the search results.</p>";

        document.getElementById("accountResults").innerHTML =
            "<p class='muted'>Select a customer to view account information.</p>";

        document.getElementById("transactionResults").innerHTML =
            "<p class='muted'>Select a customer to investigate transactions.</p>";

        if (!name && !phone) {
            alert("Enter a customer name or phone number.");
            return;
        }

        try {
            const params = new URLSearchParams();
            if (name) params.append("name", name);
            if (phone) params.append("phone", phone);

            const customers = await apiRequest(
                "/helpdesk/customers/search?" + params.toString()
            );

            let html = "";

            if (!customers || customers.length === 0) {
                html = "<p>No customers found.</p>";
            } else {
                html = "<table><tr>" +
                    "<th>Customer ID</th><th>Name</th><th>Phone</th><th>Action</th>" +
                    "</tr>";

                customers.forEach(function(customer) {
                    html += "<tr>" +
                        "<td>" + escapeHtml(customer.customerId) + "</td>" +
                        "<td>" + escapeHtml(customer.customerName) + "</td>" +
                        "<td>" + escapeHtml(customer.phone) + "</td>" +
                        "<td><button onclick=\"selectCustomer(" +
                        Number(customer.customerId) + ")\">View Details</button></td>" +
                        "</tr>";
                });

                html += "</table>";
            }

            document.getElementById("customerResults").innerHTML = html;
        } catch (error) {
            alert("Customer search failed: " + error.message);
        }
    }

    // CUSTOMER DETAILS
    async function selectCustomer(customerId) {
        try {
            const customer = await apiRequest(
                "/helpdesk/customers/" + customerId
            );
            selectedHelpdeskCustomerId = Number(customer.customerId || customerId);

            document.getElementById("customerDetails").innerHTML =
                "<p><b>Customer ID:</b> " + escapeHtml(customer.customerId) + "</p>" +
                "<p><b>Name:</b> " + escapeHtml(customer.customerName) + "</p>" +
                "<p><b>Phone:</b> " + escapeHtml(customer.phone) + "</p>" +
                "<p><b>Address:</b> " + escapeHtml(customer.address) + "</p>" +
                "<button type=\"button\" class=\"rt-raise-btn\" onclick=\"openRaiseTicketForm()\">Raise a ticket for this customer</button>";

            showRaiseTicketCustomer(customer);
            await loadCustomerAccounts(customerId);
            await loadCustomerTransactions(customerId);
        } catch (error) {
            alert("Unable to load customer: " + error.message);
        }
    }

    function showRaiseTicketCustomer(customer) {
        const box = document.getElementById("ticketForCustomerSelected");
        box.classList.remove("rt-empty");
        box.innerHTML = "Raising ticket for <b>" + escapeHtml(customer.customerName || "Customer") +
            "</b> (Customer ID " + escapeHtml(customer.customerId) + ")" +
            (customer.phone ? " · " + escapeHtml(customer.phone) : "");
        document.getElementById("raiseTicketFields").disabled = false;
        const message = document.getElementById("phoneTicketMessage");
        message.textContent = "";
        message.className = "message rt-message";
    }

    function openRaiseTicketForm() {
        const field = document.getElementById("phoneTicketSubject");
        document.getElementById("createTicketForCustomerSection")
            .scrollIntoView({ behavior: "smooth", block: "start" });
        setTimeout(function () { field.focus({ preventScroll: true }); }, 300);
    }

    async function createTicketForSelectedCustomer() {
        const message = document.getElementById("phoneTicketMessage");
        const button = document.getElementById("createPhoneTicketButton");

        function show(text, type) {
            message.textContent = text;
            message.className = "message rt-message " + type;
            message.style.display = "block";
        }

        if (!selectedHelpdeskCustomerId) {
            show("Search for the customer and click Select first.", "error");
            return;
        }

        const subject = document.getElementById("phoneTicketSubject").value.trim();
        const description = document.getElementById("phoneTicketDescription").value.trim();

        if (!subject || !description) {
            show("Please fill in the subject and the customer's issue.", "error");
            (subject ? document.getElementById("phoneTicketDescription")
                     : document.getElementById("phoneTicketSubject")).focus();
            return;
        }

        const label = button.textContent;
        button.disabled = true;
        button.textContent = "Creating ticket...";

        try {
            const channel = document.getElementById("phoneTicketChannel").value;
            const created = await apiRequest(
                "/helpdesk/customers/" + selectedHelpdeskCustomerId +
                "/tickets?channel=" + encodeURIComponent(channel), {
                method: "POST",
                body: JSON.stringify({
                    category: document.getElementById("phoneTicketCategory").value,
                    priority: document.getElementById("phoneTicketPriority").value,
                    subject: subject,
                    description: description,
                    customerRemarks: document.getElementById("phoneTicketRemarks").value.trim()
                })
            });

            show("Ticket #" + created.ticketId + " created for the customer. Share this ticket number with them.", "success");
            document.getElementById("phoneTicketSubject").value = "";
            document.getElementById("phoneTicketDescription").value = "";
            document.getElementById("phoneTicketRemarks").value = "";
            document.getElementById("phoneTicketPriority").value = "MEDIUM";

            // Refresh the lists this user can see.
            try {
                await loadTicketStatistics();
                if (currentDesignation === "HELPDESK_MANAGER") {
                    await Promise.all([loadNewTickets(), loadAgentRaisedTickets(), loadAllTickets()]);
                }
            } catch (refreshError) {
                console.warn("Ticket lists could not be refreshed:", refreshError);
            }
        } catch (error) {
            show("Unable to create the ticket: " + error.message, "error");
        } finally {
            button.disabled = false;
            button.textContent = label;
        }
    }

    // ACCOUNT INFORMATION
    async function loadCustomerAccounts(customerId) {
        try {
            const accounts = await apiRequest(
                "/helpdesk/customers/" + customerId + "/accounts"
            );

            let html = "";

            if (!accounts || accounts.length === 0) {
                html = "<p>No accounts found.</p>";
            } else {
                html = "<table><tr>" +
                    "<th>Account Number</th><th>Account Holder</th>" +
                    "<th>Branch</th><th>District</th><th>Status</th>" +
                    "</tr>";

                accounts.forEach(function(account) {
                    html += "<tr>" +
                        "<td>" + escapeHtml(account.accountNumber) + "</td>" +
                        "<td>" + escapeHtml(account.accountHolderName) + "</td>" +
                        "<td>" + escapeHtml(account.branchName) + "</td>" +
                        "<td>" + escapeHtml(account.district) + "</td>" +
                        "<td>" + (account.active ? "Active" : "Inactive") + "</td>" +
                        "</tr>";
                });

                html += "</table>";
            }

            document.getElementById("accountResults").innerHTML = html;
        } catch (error) {
            document.getElementById("accountResults").innerText =
                "Unable to load accounts: " + error.message;
        }
    }

    // TRANSACTION INVESTIGATION
    async function loadCustomerTransactions(customerId) {
        try {
            const transactions = await apiRequest(
                "/helpdesk/customers/" + customerId + "/transactions"
            );

            let html = "";

            if (!transactions || transactions.length === 0) {
                html = "<p>No transactions found.</p>";
            } else {
                html = "<table><tr>" +
                    "<th>Transaction ID</th><th>Account</th><th>Type</th>" +
                    "<th>Amount</th><th>Date</th><th>Balance After Transaction</th>" +
                    "</tr>";

                transactions.forEach(function(transaction) {
                    html += "<tr>" +
                        "<td>" + escapeHtml(transaction.transactionId) + "</td>" +
                        "<td>" + escapeHtml(transaction.accountNumber) + "</td>" +
                        "<td>" + escapeHtml(transaction.transactionType) + "</td>" +
                        "<td>" + escapeHtml(transaction.amount) + "</td>" +
                        "<td>" + escapeHtml(transaction.transactionDate) + "</td>" +
                        "<td>" + escapeHtml(transaction.balanceAfterTransaction) + "</td>" +
                        "</tr>";
                });

                html += "</table>";
            }

            document.getElementById("transactionResults").innerHTML = html;
        } catch (error) {
            document.getElementById("transactionResults").innerText =
                "Unable to load transactions: " + error.message;
        }
    }

    // SLA DISPLAY: supports ISO strings and Jackson LocalDateTime arrays.
    function parseSlaDate(value) {
        if (!value) return null;
        if (Array.isArray(value)) {
            const [year, month, day, hour = 0, minute = 0, second = 0, nano = 0] = value;
            return new Date(year, month - 1, day, hour, minute, second, Math.floor(nano / 1000000));
        }
        const date = new Date(value);
        return Number.isNaN(date.getTime()) ? null : date;
    }

    function getTicketSlaHtml(ticket) {
        const status = (ticket.status || "").toUpperCase();
        if (status === "CLOSED" || status === "RESOLVED") {
            return '<span class="sla-closed">Not applicable (' + escapeHtml(status) + ')</span>';
        }
        const deadline = parseSlaDate(ticket.slaDeadline);
        if (!deadline) return '<span class="muted">Not available</span>';
        const overdue = Date.now() > deadline.getTime();
        const escalationDate = ticket.escalatedAt ? parseSlaDate(ticket.escalatedAt) : null;
        const escalationHtml = ticket.escalated
            ? '<div class="sla-escalated-at">Escalated at: ' +
                escapeHtml(escalationDate ? escalationDate.toLocaleString() : 'Timestamp unavailable') +
              '</div>'
            : '';
        return '<div class="sla-cell"><div>' + escapeHtml(deadline.toLocaleString()) + '</div>' +
            '<small class="sla-countdown ' + (overdue ? 'sla-overdue' : 'sla-safe') + '" data-deadline="' +
            deadline.getTime() + '">' + (overdue ? 'OVERDUE' : 'Calculating...') + '</small>' +
            escalationHtml + '</div>';
    }

    function updateSlaCountdowns() {
        document.querySelectorAll('.sla-countdown[data-deadline]').forEach(function(element) {
            const remaining = Number(element.dataset.deadline) - Date.now();
            if (remaining <= 0) {
                element.textContent = 'OVERDUE';
                element.className = 'sla-countdown sla-overdue';
                return;
            }
            const totalMinutes = Math.floor(remaining / 60000);
            const days = Math.floor(totalMinutes / 1440);
            const hours = Math.floor((totalMinutes % 1440) / 60);
            const minutes = totalMinutes % 60;
            let label = '';
            if (days) label += days + 'd ';
            if (hours || days) label += hours + 'h ';
            label += minutes + 'm remaining';
            element.textContent = label;
        });
    }

    // DISPLAY TICKETS
    function displayTickets(tickets, elementId) {
        const container = document.getElementById(elementId);

        if (!tickets || tickets.length === 0) {
            container.innerHTML = "<p>No tickets found.</p>";
            return;
        }

        let html = "<table><tr>" +
            "<th>Ticket ID</th><th>Customer ID</th><th>Category</th>" +
            "<th>Subject</th><th>Description</th><th>Customer Remarks</th>" +
            "<th>Priority</th><th>Status</th><th>SLA Deadline / Remaining Time</th>" +
            "<th>Assigned Employee</th><th>Employee Resolution</th><th>History</th>" + "<th>Conversation</th>";;
        if (currentDesignation === "HELPDESK_MANAGER") {
            html += "<th>Assign Employee</th>";
        }

        html += "</tr>";

        tickets.forEach(function(ticket) {
            const ticketId = Number(ticket.ticketId);

            html += "<tr>" +
                "<td>" + escapeHtml(ticket.ticketId) + "</td>" +
                "<td>" + escapeHtml(ticket.customerId) + "</td>" +
                "<td>" + escapeHtml(ticket.category) + "</td>" +
                "<td>" + escapeHtml(ticket.subject) + "</td>" +
                "<td>" + escapeHtml(ticket.description || "-") + "</td>" +
                "<td>" + escapeHtml(ticket.customerRemarks || "-") + "</td>" +
                "<td>" + escapeHtml(ticket.priority) + "</td>" +
                "<td>" + escapeHtml(ticket.status) +
                    (ticket.escalated
                        ? '<br><span style="display:inline-block;margin-top:5px;padding:4px 8px;background:#fee2e2;color:#991b1b;border-radius:5px;font-weight:bold;">ESCALATED</span>'
                        : '') +
                    "</td>" +
                "<td>" + getTicketSlaHtml(ticket) + "</td>" +
                "<td>" + escapeHtml(ticket.assignedEmployeeName || "Unassigned") + "</td>" +
                "<td>" + escapeHtml(ticket.resolutionRemarks || "-") + "</td>" +
                "<td><button onclick=\"viewTicketHistory(" +
                ticketId + ")\">View History</button></td>" +
                "<td><button onclick=\"viewTicketConversation(" +
                ticketId + ")\">View Conversation</button></td>";

            if (currentDesignation === "HELPDESK_MANAGER") {
                let options = '<option value="">Choose employee</option>';

                helpdeskEmployees.forEach(function(employee) {
                    options += '<option value="' + employee.employeeId + '">' +
                        escapeHtml(employee.employeeName) +
                        ' (ID: ' + employee.employeeId + ')' +
                        '</option>';
                });

                html += '<td><select id="assignEmployee_' + ticketId + '">' +
                    options +
                    '</select><button onclick="assignTicketFromRow(' +
                    ticketId + ')">Assign</button></td>';
            }

            html += "</tr>";
        });

        html += "</table>";
        container.innerHTML = html;
        updateSlaCountdowns();
    }

    // Open the selected ticket's investigation and manager review history.
    function viewTicketHistory(ticketId) {
        document.getElementById("remarkTicketId").value = ticketId;
        document.getElementById("investigationSection").scrollIntoView({
            behavior: "smooth"
        });
        loadRemarks();
    }



    // MANAGER: LOAD ALL TICKETS
    async function loadNewTickets() {
        if (currentDesignation !== "HELPDESK_MANAGER") return;

        const container = document.getElementById("newTickets");

        try {
            const tickets = await apiRequest("/helpdesk/tickets");

            const newTickets = (tickets || []).filter(ticket =>
                (ticket.createdVia || "CUSTOMER").toUpperCase() === "CUSTOMER"
                && !ticket.assignedEmployeeId
                && (ticket.status || "").toUpperCase() === "OPEN"
            );

            displayTickets(newTickets, "newTickets");
        } catch (error) {
            container.innerText = "Unable to load new tickets: " + error.message;
        }
    }

    async function loadAgentRaisedTickets() {
        if (currentDesignation !== "HELPDESK_MANAGER") return;

        const container = document.getElementById("agentRaisedTickets");

        try {
            const tickets = await apiRequest("/helpdesk/tickets");
            const agentRaised = (tickets || []).filter(ticket =>
                (ticket.createdVia || "").toUpperCase() === "HELPDESK_AGENT"
            );

            displayTickets(agentRaised, "agentRaisedTickets");
        } catch (error) {
            container.innerText = "Unable to load agent-raised tickets: " + error.message;
        }
    }


    async function loadAllTickets() {
        if (currentDesignation !== "HELPDESK_MANAGER") return;

        const container = document.getElementById("allTickets");

        try {
            const tickets = await apiRequest("/helpdesk/tickets");

            const otherTickets = (tickets || []).filter(ticket =>
                (ticket.createdVia || "CUSTOMER").toUpperCase() === "CUSTOMER"
                && !(
                    !ticket.assignedEmployeeId
                    && (ticket.status || "").toUpperCase() === "OPEN"
                )
            );

            displayTickets(otherTickets, "allTickets");
        } catch (error) {
            container.innerText = "Unable to load tickets: " + error.message;
        }
    }


    async function assignTicketFromRow(ticketId) {
        if (currentDesignation !== "HELPDESK_MANAGER") {
            alert("Only the Helpdesk Manager can assign tickets.");
            return;
        }

        const dropdown = document.getElementById(
            "assignEmployee_" + ticketId
        );

        const employeeId = dropdown.value;

        if (!employeeId) {
            alert("Please select an employee.");
            return;
        }

        const employeeName =
            dropdown.options[dropdown.selectedIndex].text;

        if (!confirm(
            "Assign ticket #" + ticketId + " to " + employeeName + "?"
        )) {
            return;
        }

        try {
            await apiRequest(
                "/helpdesk/tickets/" + ticketId + "/assign/" + employeeId,
                { method: "PUT" }
            );

            alert("Ticket assigned successfully.");

            await refreshTicketData();

        } catch (error) {
            alert("Assignment failed: " + error.message);
        }
    }

    // EMPLOYEE: LOAD ASSIGNED TICKETS
    async function loadMyTickets() {
        if (currentDesignation === "HELPDESK_MANAGER") return;

        try {
            const tickets = await apiRequest("/helpdesk/my-tickets");
            displayTickets(tickets, "myTickets");
        } catch (error) {
            document.getElementById("myTickets").innerText =
                "Unable to load assigned tickets: " + error.message;
        }
    }

    // EMPLOYEE: UPDATE TICKET

    // EMPLOYEE: SEND CUSTOMER-VISIBLE UPDATE
    async function sendCustomerUpdate() {

        if (currentDesignation === "HELPDESK_MANAGER") {
            alert("Managers cannot send employee customer updates.");
            return;
        }

        const ticketId =
            document.getElementById("ticketId").value.trim();

        const message =
            document.getElementById("customerUpdateMessage").value.trim();

        if (!validateTicketId(ticketId)) return;

        if (!message) {
            alert("Please enter an update for the customer.");
            return;
        }

        try {
            await apiRequest(
                "/helpdesk/tickets/" + ticketId + "/customer-update",
                {
                    method: "PUT",
                    body: JSON.stringify({
                        message: message
                    })
                }
            );

            document.getElementById("customerUpdateMessage").value = "";

            document.getElementById("ticketMessage").innerText =
                "Customer update sent successfully.";

            await refreshTicketData();

        } catch (error) {
            alert("Unable to send customer update: " + error.message);
        }
    }



    // EMPLOYEE: SUBMIT COMPLETED WORK FOR MANAGER REVIEW
    async function submitForReview() {

        if (currentDesignation === "HELPDESK_MANAGER") {
            alert("Only Helpdesk employees can submit tickets for review.");
            return;
        }

        const ticketId =
            document.getElementById("ticketId").value.trim();

        const remarks =
            document.getElementById("resolutionRemarks").value.trim();

        if (!validateTicketId(ticketId)) return;

        if (remarks.length < 20) {
            alert(
                "Please provide a detailed final resolution summary " +
                "of at least 20 characters."
            );
            return;
        }

        if (!confirm(
            "Submit ticket #" + ticketId + " for Manager review?"
        )) {
            return;
        }

        try {
            await apiRequest(
                "/helpdesk/tickets/" + ticketId + "/submit-review",
                {
                    method: "PUT",
                    body: JSON.stringify({
                        remarks: remarks
                    })
                }
            );

            document.getElementById("ticketMessage").innerText =
                "Ticket submitted for Manager review successfully.";

            document.getElementById("ticketId").value = "";
            document.getElementById("resolutionRemarks").value = "";

            await refreshTicketData();

        } catch (error) {
            alert("Ticket submission failed: " + error.message);
        }
    }


    // MANAGER: LOAD HELPDESK EMPLOYEES
   async function loadHelpdeskEmployees() {
       if (currentDesignation !== "HELPDESK_MANAGER") return;

       try {
           helpdeskEmployees = await apiRequest("/helpdesk/employees");
       } catch (error) {
           console.error("Unable to load employees:", error);
           helpdeskEmployees = [];
       }
   }



    // MANAGER: LOAD TICKETS PENDING REVIEW
    async function loadPendingReviewTickets() {
        if (currentDesignation !== "HELPDESK_MANAGER") return;

        const container = document.getElementById("pendingReviewTickets");

        try {
            const tickets = await apiRequest(
                "/helpdesk/tickets/filter?status=PENDING_REVIEW"
            );

            if (!tickets || tickets.length === 0) {
                container.innerHTML =
                    "<p>No tickets are currently awaiting review.</p>";
                return;
            }

            let html = "<table><tr>" +
                "<th>Ticket ID</th><th>Customer ID</th><th>Subject</th>" +
                "<th>Customer Description</th><th>Customer Remarks</th>" +
                "<th>Priority</th><th>SLA Deadline / Remaining Time</th><th>Assigned Employee</th>" +
                "<th>Resolution Remarks</th><th>History</th>" +
                "<th>Conversation</th><th>Return To</th><th>Action</th></tr>";

            tickets.forEach(function(ticket) {
                const ticketId = Number(ticket.ticketId);

                let options = '<option value="">Select employee</option>';

                helpdeskEmployees.forEach(function(employee) {
                    options += '<option value="' + employee.employeeId + '">' +
                        escapeHtml(employee.employeeName) +
                        ' (ID: ' + employee.employeeId + ')' +
                        '</option>';
                });

                html += "<tr>" +
                    "<td>" + escapeHtml(ticket.ticketId) + "</td>" +
                    "<td>" + escapeHtml(ticket.customerId) + "</td>" +
                    "<td>" + escapeHtml(ticket.subject) + "</td>" +
                    "<td>" + escapeHtml(ticket.description || "-") + "</td>" +
                    "<td>" + escapeHtml(ticket.customerRemarks || "-") + "</td>" +
                    "<td>" + escapeHtml(ticket.priority) + "</td>" +
                    "<td>" + getTicketSlaHtml(ticket) + "</td>" +
                    "<td>" + escapeHtml(ticket.assignedEmployeeName || "Unassigned") + "</td>" +
                    "<td>" + escapeHtml(ticket.resolutionRemarks || "-") + "</td>" +


                    "<td><button onclick=\"viewTicketHistory(" +
                    ticketId + ")\">View History</button></td>" +
                    "<td><button onclick=\"viewTicketConversation(" +
                    ticketId + ")\">View Conversation</button></td>" +
                    '<td><select id="returnEmployee_' + ticketId + '">' +
                    options + '</select></td>' +


                    "<td>" +
                    "<button class=\"close-button\" onclick=\"reviewTicket(" +
                    ticketId + ", 'CLOSE')\">Close</button> " +
                    "<button class=\"return-button\" onclick=\"reviewTicket(" +
                    ticketId + ", 'RETURN')\">Return</button>" +
                    "</td></tr>";
            });

            html += "</table>";
            container.innerHTML = html;
            updateSlaCountdowns();

        } catch (error) {
            container.innerText =
                "Unable to load pending reviews: " + error.message;
        }
    }

    // MANAGER: REVIEW, CLOSE OR RETURN TICKET
    async function reviewTicket(ticketId, decision) {
        if (currentDesignation !== "HELPDESK_MANAGER") {
            alert("Only the Helpdesk Manager can review tickets.");
            return;
        }

        let employeeId = null;

        if (decision === "RETURN") {
            const dropdown = document.getElementById(
                "returnEmployee_" + ticketId
            );

            employeeId = dropdown ? dropdown.value : "";

            if (!employeeId) {
                alert("Please select an employee from the Return To dropdown.");
                return;
            }
        }

        const remarks = prompt(
            decision === "CLOSE"
                ? "Enter manager review remarks (optional):"
                : "Enter the reason for returning this ticket:"
        );

        if (remarks === null) return;

        if (decision === "RETURN" && !remarks.trim()) {
            alert("Please provide a reason before returning the ticket.");
            return;
        }

        if (!confirm(
            "Are you sure you want to " +
            (decision === "CLOSE" ? "close" : "return") +
            " ticket #" + ticketId + "?"
        )) {
            return;
        }

        try {
            await apiRequest(
                "/helpdesk/tickets/" + ticketId + "/review",
                {
                    method: "PUT",
                    body: JSON.stringify({
                        decision: decision,
                        remarks: remarks.trim(),
                        employeeId: employeeId
                    })
                }
            );

            alert(
                decision === "CLOSE"
                    ? "Ticket #" + ticketId + " closed successfully."
                    : "Ticket #" + ticketId + " returned successfully."
            );

            await refreshTicketData();

        } catch (error) {
            alert("Ticket review failed: " + error.message);
        }
    }


    // EMPLOYEE: ADD INVESTIGATION REMARK
    async function addRemark() {

        if (currentDesignation === "HELPDESK_MANAGER") {
            alert("Managers cannot add employee investigation remarks.");
            return;
        }

        const ticketId =
            document.getElementById("remarkTicketId").value.trim();

        const remarks =
            document.getElementById("investigationRemark").value;

        if (!validateTicketId(ticketId)) return;

        if (!remarks.trim()) {
            alert("Please enter an investigation remark.");
            return;
        }

        try {
            await apiRequest(
                "/helpdesk/tickets/" + ticketId + "/remarks",
                {
                    method: "POST",
                    body: JSON.stringify({
                        remarks: remarks
                    })
                }
            );

            document.getElementById("investigationRemark").value = "";

            alert("Investigation remark added successfully.");

            await loadRemarks();

        } catch (error) {
            alert("Unable to add remark: " + error.message);
        }
    }

    // VIEW INVESTIGATION HISTORY

async function loadRemarks() {

    const ticketId =
        document.getElementById("remarkTicketId").value.trim();

    if (!validateTicketId(ticketId)) {
        return;
    }

    try {
        const remarks = await apiRequest(
            "/helpdesk/tickets/" + ticketId + "/remarks"
        );

        const container =
            document.getElementById("remarkResults");

        container.innerHTML = "";

        if (!remarks || remarks.length === 0) {
            const message = document.createElement("p");
            message.textContent = "No investigation remarks found.";
            container.appendChild(message);
            return;
        }

        remarks.forEach(remark => {

            const item = document.createElement("div");
            item.style.borderBottom = "1px solid #ddd";
            item.style.padding = "12px";

            const employee = document.createElement("b");
            employee.textContent = remark.employeeName || "Unknown";

            const remarkText = document.createElement("p");
            remarkText.textContent = remark.remarks || "";

            const date = document.createElement("small");
            date.textContent = remark.createdAt || "";

            item.appendChild(employee);
            item.appendChild(remarkText);
            item.appendChild(date);

            container.appendChild(item);
        });

    } catch (error) {
        alert("Unable to load remarks: " + error.message);
    }
}

    // MANAGER: RENDER TICKET STATUS PIE CHART
    function renderTicketStatusChart(stats) {
        const chart = document.getElementById("ticketStatusPieChart");
        const legend = document.getElementById("ticketStatusLegend");

        if (!chart || !legend) {
            console.error("Ticket chart HTML elements not found.");
            return;
        }

        const statusData = [
            { label: "Open", value: Number(stats.open) || 0, color: "#2563eb" },
            { label: "In Progress", value: Number(stats.inProgress) || 0, color: "#f59e0b" },
            { label: "Pending Review", value: Number(stats.pendingReview) || 0, color: "#8b5cf6" },
            { label: "Resolved", value: Number(stats.resolved) || 0, color: "#16a34a" },
            { label: "Closed", value: Number(stats.closed) || 0, color: "#64748b" }
        ];

        const total = statusData.reduce((sum, item) => sum + item.value, 0);

        if (total === 0) {
            chart.style.background = "conic-gradient(#e5e7eb 0% 100%)";
            legend.innerHTML = "<p class='muted'>No ticket data available.</p>";
            return;
        }

        let currentPercentage = 0;
        const segments = [];

        statusData.forEach(function(item) {
            const percentage = (item.value / total) * 100;
            const nextPercentage = currentPercentage + percentage;

            segments.push(
                item.color + " " + currentPercentage + "% " + nextPercentage + "%"
            );

            currentPercentage = nextPercentage;
        });

        chart.style.background = "conic-gradient(" + segments.join(", ") + ")";

        legend.innerHTML = statusData.map(function(item) {
            const percentage = ((item.value / total) * 100).toFixed(1);

            return `
                <div class="ticket-legend-item">
                    <span class="ticket-legend-color" style="background:${item.color}"></span>
                    <span>${item.label}</span>
                    <span class="ticket-legend-count">${item.value} (${percentage}%)</span>
                </div>
            `;
        }).join("");
    }

    async function loadDailyTicketChart() {
        const chart = document.getElementById("dailyTicketChart");

        if (!chart) return;

        try {
            const tickets = await apiRequest("/helpdesk/tickets");

            const dailyCounts = {};
            const today = new Date();

            // Prepare the last 7 days
            for (let i = 6; i >= 0; i--) {
                const date = new Date(today);
                date.setDate(today.getDate() - i);

                const key =
                    date.getFullYear() + "-" +
                    String(date.getMonth() + 1).padStart(2, "0") + "-" +
                    String(date.getDate()).padStart(2, "0");

                dailyCounts[key] = {
                    count: 0,
                    label: date.toLocaleDateString("en-IN", {
                        day: "2-digit",
                        month: "short"
                    })
                };
            }

            // Count tickets using createdAt
            (tickets || []).forEach(ticket => {
                if (!ticket.createdAt) return;

                const createdDate = ticket.createdAt.substring(0, 10);

                if (dailyCounts[createdDate]) {
                    dailyCounts[createdDate].count++;
                }
            });

            const values = Object.values(dailyCounts);
            const maxCount = Math.max(1, ...values.map(day => day.count));

            let html = "";

            values.forEach(day => {
                const barHeight = (day.count / maxCount) * 150;

                html += `
                    <div class="daily-ticket-bar-item">
                        <span class="daily-ticket-count">
                            ${day.count}
                        </span>

                        <div class="daily-ticket-bar"
                             style="height: ${barHeight}px;">
                        </div>

                        <span class="daily-ticket-day">
                            ${day.label}
                        </span>
                    </div>
                `;
            });

            chart.innerHTML = html;

        } catch (error) {
            console.error("Daily ticket chart loading failed:", error);
            chart.innerHTML =
                "<p class='muted'>Unable to load daily ticket statistics.</p>";
        }
    }


    // LOAD DASHBOARD STATISTICS
    async function loadTicketStatistics() {
        try {
            const stats = await apiRequest("/helpdesk/tickets/statistics");

            document.getElementById("totalTickets").innerText = stats.total ?? 0;
            document.getElementById("openTickets").innerText = stats.open ?? 0;
            document.getElementById("progressTickets").innerText = stats.inProgress ?? 0;
            document.getElementById("pendingReviewTicketsCount").innerText =
                stats.pendingReview ?? 0;
            document.getElementById("resolvedTickets").innerText = stats.resolved ?? 0;
            document.getElementById("closedTickets").innerText = stats.closed ?? 0;
            if (currentDesignation === "HELPDESK_MANAGER") {
                renderTicketStatusChart(stats);

                const dailyChartSection =
                    document.getElementById("dailyTicketChartSection");

                if (dailyChartSection) {
                    dailyChartSection.classList.remove("hidden");
                }

                loadDailyTicketChart();
            }

            document.getElementById("overdueTickets").innerText = stats.overdue ?? 0;
            const escalatedElement =
                document.getElementById("escalatedTickets");

            if (escalatedElement) {
                escalatedElement.innerText = stats.escalated ?? 0;
            }
        } catch (error) {
            console.error("Statistics loading failed:", error);
        }
    }

    // FILTER TICKETS
    // FILTER TICKETS
    async function filterTickets() {

        const status =
            document.getElementById("filterStatus").value;

        const priority =
            document.getElementById("filterPriority").value;

        const results = document.getElementById("filteredTickets");

        if (!status && !priority) {
            results.innerText =
                "Please select a status or priority first.";
            results.style.display = "block";
            return;
        }

        const params = new URLSearchParams();

        if (status) {
            params.append("status", status);
        }

        if (priority) {
            params.append("priority", priority);
        }

        results.style.display = "block";
        results.innerText = "Loading filtered tickets...";

        try {
            const tickets = await apiRequest(
                "/helpdesk/tickets/filter?" + params.toString()
            );

            displayTickets(tickets, "filteredTickets");

        } catch (error) {
            results.innerText =
                "Filtering failed: " + error.message;
        }
    }

    // CLEAR OLD FILTER RESULTS
    function clearFilteredTickets() {

        const results = document.getElementById("filteredTickets");

        results.innerHTML = "";
        results.style.display = "none";
    }

    // RESET FILTERS
    function resetTicketFilters() {

        document.getElementById("filterStatus").value = "";
        document.getElementById("filterPriority").value = "";

        clearFilteredTickets();
    }


    // REFRESH DATA AFTER TICKET CHANGES

    async function refreshTicketData() {
        await loadTicketStatistics();

        if (currentDesignation === "HELPDESK_MANAGER") {
            // Employees must load BEFORE ticket rows are rendered.
            await loadHelpdeskEmployees();

            await Promise.all([
                loadNewTickets(),
                loadAgentRaisedTickets(),
                loadAllTickets(),
                loadPendingReviewTickets()
            ]);
        } else {
            await loadMyTickets();
        }
    }


    // INITIALIZE DASHBOARD
    async function initializeDashboard() {
        try {
            const employee = await apiRequest("/helpdesk/me");

            currentDesignation =
                employee.designation || "HELPDESK_EMPLOYEE";

            loadLoggedInEmployeeName(employee);

            const isManager =
                currentDesignation === "HELPDESK_MANAGER";
            document.getElementById("managerTicketChartSection")
                .classList.toggle("hidden", !isManager);

            document.getElementById("escalatedStatCard")
                .classList.toggle("hidden", !isManager);


            document.getElementById("managerReviewSection")
                .classList.toggle("hidden", !isManager);

            document.getElementById("allTicketsSection")
                .classList.toggle("hidden", !isManager);

            document.getElementById("newTicketsSection")
                .classList.toggle("hidden", !isManager);

            document.getElementById("agentRaisedTicketsSection")
                .classList.toggle("hidden", !isManager);

            document.getElementById("employeeTicketSection")
                .classList.toggle("hidden", isManager);

            document.getElementById("myTicketsSection")
                .classList.toggle("hidden", isManager);

            document.getElementById("addRemarkButton")
                .classList.toggle("hidden", isManager);

            document.getElementById("investigationRemark")
                .classList.toggle("hidden", isManager);

            await loadTicketStatistics();

            if (isManager) {
                await loadHelpdeskEmployees();

                await Promise.all([
                    loadNewTickets(),
                    loadAgentRaisedTickets(),
                    loadAllTickets(),
                    loadPendingReviewTickets(),
                ]);
            } else {
                await loadMyTickets();
            }

            if (isManager) {
                window.setInterval(async function() {
                    if (document.visibilityState === "hidden") return;
                    try {
                        await refreshTicketData();
                    } catch (error) {
                        console.error(
                            "Automatic SLA dashboard refresh failed:",
                            error
                        );
                    }
                }, 60000);
            }
        } catch (error) {
            console.error("Dashboard initialization failed:", error);
            alert(
                "Unable to initialize Helpdesk dashboard: " +
                error.message
            );
        }
    }

    function validateTicketId(value) {
        const ticketId = value.trim();

        if (!/^[0-9]+$/.test(ticketId) || Number(ticketId) <= 0) {
            alert("Please enter a valid Ticket ID using numbers only.");
            return false;
        }

        return true;
    }

    let activeConversationTicketId = null;

    async function viewTicketConversation(ticketId) {

        activeConversationTicketId = Number(ticketId);

        const section =
            document.getElementById("ticketConversationSection");

        const messagesContainer =
            document.getElementById("ticketConversationMessages");

        const replySection =
            document.getElementById("helpdeskConversationReply");

        document.getElementById("ticketConversationTitle").innerText =
            "Conversation - Ticket #" + activeConversationTicketId;

        messagesContainer.innerHTML =
            "<p class='conversation-empty'>Loading conversation...</p>";

        document.getElementById("helpdeskConversationMessage").value = "";

        replySection.style.display =
            currentDesignation === "HELPDESK_MANAGER" ? "none" : "block";

        section.style.display = "block";

        section.scrollIntoView({
            behavior: "smooth",
            block: "start"
        });

        try {

            const messages = await apiRequest(
                "/helpdesk/tickets/" +
                activeConversationTicketId +
                "/conversation"
            );

            renderHelpdeskConversation(messages || []);

        } catch (error) {

            messagesContainer.innerHTML = "";

            const errorMessage = document.createElement("p");

            errorMessage.className = "conversation-empty";

            errorMessage.textContent =
                "Unable to load conversation: " + error.message;

            messagesContainer.appendChild(errorMessage);
        }
    }


    function renderHelpdeskConversation(messages) {

        const container =
            document.getElementById("ticketConversationMessages");

        container.innerHTML = "";

        if (!messages.length) {

            const empty = document.createElement("p");

            empty.className = "conversation-empty";

            empty.textContent =
                "No conversation messages found for this ticket.";

            container.appendChild(empty);

            return;
        }

        messages.forEach(function(message) {

            const senderType =
                (message.senderType || "").toUpperCase();

            const item = document.createElement("div");

            item.className =
                "conversation-message " +
                (senderType === "CUSTOMER" ? "customer" : "helpdesk");

            const meta = document.createElement("span");

            meta.className = "meta";

            meta.textContent =
                (message.senderName || senderType || "Unknown") +
                " • " +
                formatConversationDate(message.createdAt);

            const body = document.createElement("div");

            body.textContent = message.message || "";

            item.appendChild(meta);

            item.appendChild(body);

            container.appendChild(item);
        });

        container.scrollTop = container.scrollHeight;
    }


    function formatConversationDate(value) {

        if (!value) return "";

        if (Array.isArray(value)) {

            const [
                year,
                month,
                day,
                hour = 0,
                minute = 0,
                second = 0
            ] = value;

            return new Date(
                year,
                month - 1,
                day,
                hour,
                minute,
                second
            ).toLocaleString();
        }

        const date = new Date(value);

        return Number.isNaN(date.getTime())
            ? String(value)
            : date.toLocaleString();
    }


    async function sendHelpdeskConversationReply() {

        if (currentDesignation === "HELPDESK_MANAGER") {
            return;
        }

        if (!activeConversationTicketId) {
            return;
        }

        const input =
            document.getElementById("helpdeskConversationMessage");

        const message = input.value.trim();

        if (!message) {
            alert("Please enter a reply.");
            return;
        }

        const button =
            document.getElementById("sendHelpdeskConversationButton");

        button.disabled = true;

        try {

            await apiRequest(
                "/helpdesk/tickets/" +
                activeConversationTicketId +
                "/customer-update",
                {
                    method: "PUT",
                    body: JSON.stringify({
                        message: message
                    })
                }
            );

            input.value = "";

            await viewTicketConversation(activeConversationTicketId);

        } catch (error) {

            alert("Unable to send reply: " + error.message);

        } finally {

            button.disabled = false;
        }
    }


    function closeTicketConversation() {

        document.getElementById(
            "ticketConversationSection"
        ).style.display = "none";

        activeConversationTicketId = null;
    }

    //End Customer Conversation
    async function endCustomerConversation() {

        if (!activeConversationTicketId) return;

        const confirmed = confirm(
            "Are you sure you want to end this conversation? " +
            "The customer will no longer be able to reply."
        );

        if (!confirmed) return;

        const button = document.getElementById("endConversationButton");

        button.disabled = true;

        try {
            await apiRequest(
                "/helpdesk/tickets/" +
                activeConversationTicketId +
                "/conversation/end",
                { method: "PUT" }
            );

            document.getElementById("helpdeskConversationReply")
                .style.display = "none";

            button.style.display = "none";

            document.getElementById("conversationEndedMessage")
                .style.display = "block";

            await viewTicketConversation(activeConversationTicketId);

        } catch (error) {
            alert("Unable to end conversation: " + error.message);
            button.disabled = false;
        }
    }

    // Refresh SLA countdowns every 30 seconds.
    setInterval(updateSlaCountdowns, 30000);

    // START DASHBOARD
    initializeDashboard();
