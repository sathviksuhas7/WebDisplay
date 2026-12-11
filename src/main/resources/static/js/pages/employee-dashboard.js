// Page script for employee-dashboard.jsp. Moved out of the JSP; the context path comes from
// the data-context-path attribute on the <script> tag that loads this file.
var WD_CONTEXT_PATH = (document.currentScript && document.currentScript.getAttribute("data-context-path")) || "";
    const API = WD_CONTEXT_PATH + "/api";

    // COMMON API REQUEST FUNCTION
    async function apiRequest(url, options = {}) {

        const response = await fetch(url, {
            ...options,
            credentials: "same-origin",
            headers: {
                "Content-Type": "application/json",
                "X-CSRF-TOKEN": document.querySelector(
                    'meta[name="csrf-token"]'
                ).content,
                ...(options.headers || {})
            }
        });

        const responseText = await response.text();

        let data = null;

        if (responseText) {
            try {
                data = JSON.parse(responseText);
            } catch {
                data = responseText;
            }
        }

        if (!response.ok) {

            let errorMessage = "Something went wrong. Please try again.";

            if (typeof data === "string") {
                errorMessage = data;
            } else if (data && typeof data === "object") {
                errorMessage = data.message
                    || data.error
                    || data.detail
                    || errorMessage;
            }

            throw new Error(errorMessage);
        }

        return data;
    }


    // ESCAPE HTML
    function escapeHtml(value) {

        return String(value ?? "").replace(/[&<>"']/g, char => ({
            "&": "&amp;",
            "<": "&lt;",
            ">": "&gt;",
            '"': "&quot;",
            "'": "&#39;"
        })[char]);
    }


    // DISPLAY MESSAGES
    function showMessage(id, message, error = false) {

        const element = document.getElementById(id);

        element.textContent = message;
        element.className = error ? "message error" : "message";
    }


    function showResults(containerId) {
        document.getElementById(containerId).classList.remove("hidden");
    }


    function hideResults(containerId) {
        document.getElementById(containerId).classList.add("hidden");
    }


    function showResultMessage(id, message, error = false) {

        const element = document.getElementById(id);

        element.textContent = message;
        element.className = error
            ? "result-message error"
            : "result-message";

        element.classList.remove("hidden");
    }


    function hideResultMessage(id) {

        const element = document.getElementById(id);

        element.textContent = "";
        element.classList.add("hidden");
    }


    // CREATE CUSTOMER
    document.getElementById("customerForm").addEventListener(
        "submit",
        async function(event) {

            event.preventDefault();

            window.lastCreatedCustomerId = null;
            document.getElementById("customerCreatedActions").classList.add("hidden");

            const customer = {
                username: document.getElementById("username").value.trim(),
                email: document.getElementById("email").value.trim(),
                password: document.getElementById("password").value,
                customerName: document.getElementById("customerName").value.trim(),
                phone: document.getElementById("phone").value.trim(),
                address: document.getElementById("address").value.trim(),
                dateOfBirth: document.getElementById("dateOfBirth").value
            };

            try {

                const result = await apiRequest(API + "/customers", {
                    method: "POST",
                    body: JSON.stringify(customer)
                });

                const resultText = typeof result === "string"
                    ? result
                    : (result && result.message ? result.message : "Customer created successfully.");

                const customerIdMatch = resultText.match(/Customer ID\s*:\s*(\d+)/i);
                if (!customerIdMatch) {
                    throw new Error("Customer was created, but the generated Customer ID was not returned. Please search for the customer before opening an account.");
                }

                window.lastCreatedCustomerId = customerIdMatch[1];
                showMessage("customerMessage", resultText);
                document.getElementById("customerCreatedActions").classList.remove("hidden");
                this.reset();

            } catch (error) {
                showMessage("customerMessage", error.message, true);
            }
        }
    );


    function openAccountForCreatedCustomer() {
        const customerId = window.lastCreatedCustomerId;
        if (!customerId) {
            showMessage("customerMessage", "Create a customer first.", true);
            return;
        }

        document.getElementById("accountCustomerId").value = customerId;
        document.getElementById("customerCreatedActions").classList.add("hidden");

        if (window.WDNav && typeof window.WDNav.show === "function") {
            window.WDNav.show("open");
        }

        document.getElementById("accountForm").scrollIntoView({
            behavior: "smooth",
            block: "start"
        });
        document.getElementById("accountCustomerId").focus();
    }


    // SEARCH CUSTOMERS
    async function searchCustomers() {

        const name = document.getElementById("searchName").value.trim();
        const phone = document.getElementById("searchPhone").value.trim();

        hideResults("customerResultsContainer");
        hideResultMessage("customerSearchMessage");

        if (!name && !phone) {
            showResultMessage(
                "customerSearchMessage",
                "Enter a customer name or phone number.",
                true
            );
            return;
        }

        const params = new URLSearchParams();

        if (name) params.append("name", name);
        if (phone) params.append("phone", phone);

        try {

            const customers = await apiRequest(
                API + "/customers/search?" + params.toString()
            );

            if (!customers || customers.length === 0) {
                showResultMessage(
                    "customerSearchMessage",
                    "No customers found matching your search."
                );
                return;
            }

            const tbody = document.getElementById("customerResults");

            tbody.innerHTML = customers.map(customer => `
                <tr>
                    <td>${escapeHtml(customer.customerId)}</td>
                    <td>${escapeHtml(customer.customerName)}</td>
                    <td>${escapeHtml(customer.phone)}</td>
                    <td>${escapeHtml(customer.address)}</td>
                    <td>
                        <button type="button"
                            onclick="useCustomerId('${escapeHtml(customer.customerId)}')">
                            Select
                        </button>
                    </td>
                </tr>
            `).join("");

            showResults("customerResultsContainer");

        } catch (error) {

            showResultMessage(
                "customerSearchMessage",
                error.message,
                true
            );
        }
    }


    function useCustomerId(id) {

        document.getElementById("accountCustomerId").value = id;

        document.getElementById("accountForm")
            .scrollIntoView({ behavior: "smooth" });
    }


    function clearCustomerSearch() {

        document.getElementById("searchName").value = "";
        document.getElementById("searchPhone").value = "";
        document.getElementById("customerResults").innerHTML = "";

        hideResults("customerResultsContainer");
        hideResultMessage("customerSearchMessage");
    }


    // CREATE ACCOUNT WITH ID DOCUMENT
    document.getElementById("accountForm").addEventListener(
        "submit",
        async function(e) {

            e.preventDefault();

            const file =
                document.getElementById("customerIdDocument").files[0];

            if (!file) {
                showMessage(
                    "accountMessage",
                    "Please upload the customer's ID proof.",
                    true
                );
                return;
            }

            if (file.size > 5 * 1024 * 1024) {
                showMessage(
                    "accountMessage",
                    "File size must not exceed 5 MB.",
                    true
                );
                return;
            }

            const allowedTypes = [
                "application/pdf",
                "image/jpeg",
                "image/png"
            ];

            if (!allowedTypes.includes(file.type)) {
                showMessage(
                    "accountMessage",
                    "Only PDF, JPG and PNG files are allowed.",
                    true
                );
                return;
            }

            const formData = new FormData();

            formData.append(
                "customerId",
                document.getElementById("accountCustomerId").value
            );

            formData.append(
                "branchName",
                document.getElementById("branchName").value.trim()
            );

            formData.append(
                "district",
                document.getElementById("district").value.trim()
            );
            formData.append("accountType", document.getElementById("accountType").value);

            formData.append("document", file);

            const csrfToken =
                document.querySelector('meta[name="csrf-token"]').content;

            try {

                const response = await fetch(
                    WD_CONTEXT_PATH + "/api/id-documents/accounts",
                    {
                        method: "POST",
                        headers: {
                            "X-CSRF-TOKEN": csrfToken
                        },
                        credentials: "same-origin",
                        body: formData
                    }
                );

                const result = await response.json();

                if (!response.ok) {
                    throw new Error(
                        result.message || result.error ||
                        "Unable to create account."
                    );
                }

                showMessage(
                    "accountMessage",
                    "Account created successfully. Account Number: " +
                    result.accountNumber +
                    ". Status: INACTIVE — awaiting ID verification."
                );

                this.reset();

                await loadAllAccounts();
                await loadDocumentApplications();

            } catch (error) {
                showMessage("accountMessage", error.message, true);
            }
        }
    );


    // SEARCH ACCOUNT BY ACCOUNT NUMBER
    async function searchAccount() {

        const number =
            document.getElementById("lookupAccountNumber").value.trim();

        hideResults("accountDetails");
        hideResultMessage("accountSearchMessage");

        if (!number) {
            showResultMessage(
                "accountSearchMessage",
                "Enter an account number.",
                true
            );
            return;
        }

        try {

            const account = await apiRequest(
                API + "/accounts/number/" + encodeURIComponent(number)
            );

            displayAccountDetails(account);

            document.getElementById("editAccountId").value = account.id;
            document.getElementById("editHolderName").value =
                account.accountHolderName || "";
            document.getElementById("editBranchName").value =
                account.branchName || "";
            document.getElementById("editDistrict").value =
                account.district || "";

            selectAccountForOperation(account.id);

        } catch (error) {

            showResultMessage(
                "accountSearchMessage",
                error.message,
                true
            );
        }
    }


    function clearAccountSearch() {

        document.getElementById("lookupAccountNumber").value = "";
        document.getElementById("accountDetails").innerHTML = "";

        hideResults("accountDetails");
        hideResultMessage("accountSearchMessage");
    }


    // DISPLAY ACCOUNT DETAILS
    function displayAccountDetails(account) {

        document.getElementById("accountDetails").innerHTML = `
            <div class="card">
                <h3>${escapeHtml(account.accountNumber)}</h3>
                <p><strong>Account ID:</strong> ${escapeHtml(account.id)}</p>
                <p><strong>Holder:</strong> ${escapeHtml(account.accountHolderName)}</p>
                <p><strong>Account Type:</strong> ${escapeHtml(account.accountType || "SAVINGS")}</p>
                <p><strong>Balance:</strong> ₹${Number(account.balance).toLocaleString("en-IN")}</p>
                <p><strong>Branch:</strong> ${escapeHtml(account.branchName)}</p>
                <p><strong>District:</strong> ${escapeHtml(account.district)}</p>
                <p><strong>Status:</strong> ${account.active ? "Active" : "Inactive"}</p>
            </div>
        `;

        showResults("accountDetails");
    }


    // LOAD ALL ACCOUNTS
    async function loadAllAccounts() {

        hideResults("accountTableContainer");
        hideResultMessage("allAccountsMessage");

        try {

            const accounts = await apiRequest(API + "/accounts");

            if (!accounts || accounts.length === 0) {
                showResultMessage(
                    "allAccountsMessage",
                    "No accounts found."
                );
                return;
            }

            const tbody = document.getElementById("accountTable");

            tbody.innerHTML = accounts.map(account => `
                <tr>
                    <td>${escapeHtml(account.id)}</td>
                    <td>${escapeHtml(account.accountNumber)}</td>
                    <td>${escapeHtml(account.accountHolderName)}</td>
                    <td>${escapeHtml(account.accountType || "SAVINGS")}</td>
                    <td>₹${Number(account.balance).toLocaleString("en-IN")}</td>
                    <td>${escapeHtml(account.branchName)}</td>
                    <td>${escapeHtml(account.district)}</td>
                    <td>${account.active ? "Active" : "Inactive"}</td>
                    <td>
                        <button type="button"
                            onclick="toggleAccount('${escapeHtml(account.id)}', ${!account.active})">
                            ${account.active ? "Deactivate" : "Activate"}
                        </button>

                        <button type="button" class="secondary"
                            onclick="selectAccount('${escapeHtml(account.id)}')">
                            Select
                        </button>
                    </td>
                </tr>
            `).join("");

            showResults("accountTableContainer");

        } catch (error) {

            showResultMessage(
                "allAccountsMessage",
                error.message,
                true
            );
        }
    }


    // SELECT ACCOUNT
    function selectAccount(id) {

        selectAccountForOperation(id);

        document.getElementById("editAccountId").value = id;

        document.getElementById("operationAccountId")
            .scrollIntoView({ behavior: "smooth" });
    }


    function selectAccountForOperation(id) {

        const accountId = String(id);

        document.getElementById("operationAccountId").value = accountId;
        document.getElementById("historyAccountId").value = accountId;
    }


    // EDIT ACCOUNT
    async function editAccount() {

        const id = document.getElementById("editAccountId").value.trim();

        const accountHolderName =
            document.getElementById("editHolderName").value.trim();

        const branchName =
            document.getElementById("editBranchName").value.trim();

        const district =
            document.getElementById("editDistrict").value.trim();

        if (!id || !accountHolderName || !branchName || !district) {
            showMessage("editMessage", "Please fill all fields.", true);
            return;
        }

        try {

            await apiRequest(
                API + "/accounts/" + encodeURIComponent(id) + "/edit",
                {
                    method: "PUT",
                    body: JSON.stringify({
                        accountHolderName: accountHolderName,
                        branchName: branchName,
                        district: district
                    })
                }
            );

            showMessage(
                "editMessage",
                "Account details updated successfully."
            );

            await loadAllAccounts();
            await searchAccountAfterEdit(id);

        } catch (error) {
            showMessage("editMessage", error.message, true);
        }
    }


    async function searchAccountAfterEdit(id) {

        try {

            const account = await apiRequest(
                API + "/accounts/" + encodeURIComponent(id)
            );

            displayAccountDetails(account);

        } catch (error) {

            showResultMessage(
                "accountSearchMessage",
                error.message,
                true
            );
        }
    }


    // DEPOSIT OR WITHDRAW
    async function performTransaction(type) {

        const id =
            document.getElementById("operationAccountId").value.trim();

        const amount = Number(
            document.getElementById("operationAmount").value
        );

        if (!id || !Number.isFinite(amount) || amount <= 0) {
            showMessage(
                "operationMessage",
                "Enter a valid account ID and positive amount.",
                true
            );
            return;
        }

        if (!confirm("Confirm " + type + " of ₹" + amount + "?")) {
            return;
        }

        try {

            const result = await apiRequest(
                API + "/accounts/" + encodeURIComponent(id) + "/" + type,
                {
                    method: "PUT",
                    body: JSON.stringify({ amount: amount })
                }
            );

            showMessage(
                "operationMessage",
                type.toUpperCase() + " successful. New balance: ₹" +
                Number(result.balance).toLocaleString("en-IN")
            );

            document.getElementById("operationAmount").value = "";

            await loadAllAccounts();
            await searchAccountAfterEdit(id);
            await loadTransactions();

        } catch (error) {
            showMessage("operationMessage", error.message, true);
        }
    }


    // ACTIVATE OR DEACTIVATE ACCOUNT
    async function toggleAccount(id, activate) {

        const action = activate ? "activate" : "deactivate";

        if (!confirm("Are you sure you want to " + action + " this account?")) {
            return;
        }

        try {

            const result = await apiRequest(
                API + "/accounts/" + encodeURIComponent(id) + "/" + action,
                {
                    method: "PUT"
                }
            );

            await loadAllAccounts();

            showResultMessage(
                "allAccountsMessage",
                result || "Account " + action + "d successfully."
            );

        } catch (error) {

            showResultMessage(
                "allAccountsMessage",
                error.message,
                true
            );
        }
    }


    // LOAD TRANSACTION HISTORY
    async function loadTransactions() {

        const id =
            document.getElementById("historyAccountId").value.trim();

        hideResults("transactionTableContainer");
        hideResultMessage("transactionMessage");

        if (!id) {
            showResultMessage(
                "transactionMessage",
                "Enter an account ID.",
                true
            );
            return;
        }

        try {

            const transactions = await apiRequest(
                API + "/accounts/" + encodeURIComponent(id) + "/transactions"
            );

            if (!transactions || transactions.length === 0) {
                showResultMessage(
                    "transactionMessage",
                    "No transactions found for this account."
                );
                return;
            }

            const tbody = document.getElementById("transactionTable");

            tbody.innerHTML = transactions.map(transaction => `
                <tr>
                    <td>${escapeHtml(transaction.id)}</td>
                    <td>${escapeHtml(transaction.transactionType)}</td>
                    <td>₹${Number(transaction.amount).toLocaleString("en-IN")}</td>
                    <td>${escapeHtml(transaction.transactionDate)}</td>
                    <td>₹${Number(transaction.balanceAfterTransaction).toLocaleString("en-IN")}</td>
                </tr>
            `).join("");

            showResults("transactionTableContainer");

        } catch (error) {

            showResultMessage(
                "transactionMessage",
                error.message,
                true
            );
        }
    }


    function clearTransactionHistory() {

        document.getElementById("historyAccountId").value = "";
        document.getElementById("transactionTable").innerHTML = "";

        hideResults("transactionTableContainer");
        hideResultMessage("transactionMessage");
    }


    // LOAD LOGGED-IN EMPLOYEE NAME
    async function loadLoggedInEmployeeName() {

        try {

            const employee = await apiRequest(API + "/accounts/me");

            if (!employee || !employee.employeeName) {
                throw new Error("Employee name not found in response.");
            }

            document.getElementById("welcomeMessage").innerText =
                "Hi " + employee.employeeName +
                ", welcome to the Employee Dashboard!";

        } catch (error) {

            document.getElementById("welcomeMessage").innerText =
                "Unable to load employee name.";

            console.error("Employee name loading failed:", error);
        }
    }


    // =====================================================
    // ID DOCUMENT APPLICATIONS - SERVER-SIDE SEARCH & PAGINATION
    // =====================================================

    let documentApplicationsCurrentPage = 0;
    const DOCUMENT_APPLICATIONS_PAGE_SIZE = 10;

    let documentApplicationsTotalPages = 0;
    let documentApplicationsTotalElements = 0;


    // LOAD APPLICATIONS
    async function loadDocumentApplications() {

        const container =
            document.getElementById("documentApplicationsContainer");

        const message =
            document.getElementById("documentApplicationsMessage");

        const searchValue = document.getElementById(
            "documentApplicationSearch"
        ).value.trim();

        const selectedStatus = document.getElementById(
            "documentApplicationStatus"
        ).value.toUpperCase();

        message.textContent = "";
        message.classList.add("hidden");
        message.classList.remove("error");

        container.innerHTML = "<p>Loading applications...</p>";

        document.getElementById(
            "documentApplicationsPagination"
        ).style.display = "none";

        try {

            const params = new URLSearchParams({
                search: searchValue,
                status: selectedStatus,
                page: documentApplicationsCurrentPage,
                size: DOCUMENT_APPLICATIONS_PAGE_SIZE
            });

            const response = await fetch(
                API + "/id-documents/employee/applications/search?" + params.toString(),
                {
                    method: "GET",
                    credentials: "same-origin"
                }
            );

            const result = await response.json();

            if (!response.ok) {
                throw new Error(
                    result.message || "Unable to load applications."
                );
            }

            if (!Array.isArray(result.content)) {
                throw new Error("Invalid applications response.");
            }

            documentApplicationsTotalPages = result.totalPages;
            documentApplicationsTotalElements = result.totalElements;

            renderDocumentApplications(result.content);

        } catch (error) {

            container.innerHTML = "";

            message.textContent = error.message;
            message.classList.remove("hidden");
            message.classList.add("error");

            console.error("Document applications loading failed:", error);
        }
    }


    // SEARCH APPLICATIONS
    function searchDocumentApplications() {

        documentApplicationsCurrentPage = 0;

        loadDocumentApplications();
    }


    // CLEAR SEARCH
    function clearDocumentApplicationSearch() {

        document.getElementById(
            "documentApplicationSearch"
        ).value = "";

        document.getElementById(
            "documentApplicationStatus"
        ).value = "ALL";

        documentApplicationsCurrentPage = 0;

        loadDocumentApplications();
    }


    // CHANGE PAGE
    function changeDocumentApplicationsPage(direction) {

        const nextPage =
            documentApplicationsCurrentPage + direction;

        if (nextPage < 0 ||
            nextPage >= documentApplicationsTotalPages) {
            return;
        }

        documentApplicationsCurrentPage = nextPage;

        loadDocumentApplications();
    }


    // RENDER APPLICATIONS
    function renderDocumentApplications(currentDocuments) {

        const container =
            document.getElementById("documentApplicationsContainer");

        const pagination =
            document.getElementById("documentApplicationsPagination");

        const pageInfo =
            document.getElementById("documentApplicationsPageInfo");

        if (currentDocuments.length === 0) {

            container.innerHTML = `
                <div class="card">
                    <p>No ID document applications match your search.</p>
                </div>
            `;

            pagination.style.display = "none";
            return;
        }

        container.innerHTML = currentDocuments.map(doc => {

            const status = String(doc.status || "").toUpperCase();

            let statusColor = "#68778a";
            let statusContent = "";

            if (status === "PENDING") {

                statusColor = "#b7791f";

                statusContent = `
                    <p>
                        Your ID document has been submitted and is
                        waiting for Bank Manager verification.
                        No action is required right now.
                    </p>
                `;

            } else if (status === "APPROVED") {

                statusColor = "#26834a";

                statusContent = `
                    <p>
                        Your ID document has been approved by the
                        Bank Manager. The account has been activated.
                    </p>
                `;

            } else if (status === "REJECTED") {

                statusColor = "#c62828";

                statusContent = `
                    <p>
                        <strong>Rejection Reason:</strong>
                        <span class="error">
                            ${escapeHtml(doc.rejectionReason || "No reason provided.")}
                        </span>
                    </p>

                    <label for="replacement-${doc.id}">
                        Upload corrected document (PDF, JPG or PNG — max 5 MB)
                    </label>

                    <input
                        type="file"
                        id="replacement-${doc.id}"
                        accept=".pdf,.jpg,.jpeg,.png">

                    <button type="button"
                        onclick="reuploadRejectedDocument(${doc.id})">
                        Re-upload Document
                    </button>
                `;

            } else {

                statusContent = `
                    <p>Application status is currently unavailable.</p>
                `;
            }

            return `
                <div class="card">

                    <h3>Customer: ${escapeHtml(doc.customerName)}</h3>

                    <p>
                        <strong>Customer ID:</strong>
                        ${escapeHtml(doc.customerId)}
                    </p>

                    <p>
                        <strong>Account Number:</strong>
                        ${escapeHtml(doc.accountNumber)}
                    </p>

                    <p>
                        <strong>Uploaded Document:</strong>
                        ${escapeHtml(doc.fileName)}
                    </p>

                    <p>
                        <strong>Status:</strong>
                        <span style="color:${statusColor};font-weight:bold;">
                            ${escapeHtml(status || "UNKNOWN")}
                        </span>
                    </p>

                    <p>
                        <strong>Uploaded At:</strong>
                        ${doc.uploadedAt
                            ? escapeHtml(doc.uploadedAt.replace("T", " "))
                            : "N/A"}
                    </p>

                    ${statusContent}

                    ${doc.reviewedAt ? `
                        <p>
                            <strong>Reviewed At:</strong>
                            ${escapeHtml(doc.reviewedAt.replace("T", " "))}
                        </p>
                    ` : ""}

                </div>
            `;

        }).join("");


        // SERVER-SIDE PAGINATION

        if (documentApplicationsTotalPages > 1) {

            pagination.style.display = "block";

            pageInfo.textContent =
                "Page " + (documentApplicationsCurrentPage + 1)
                + " of " + documentApplicationsTotalPages
                + " | Total applications: "
                + documentApplicationsTotalElements;

            document.getElementById(
                "previousDocumentApplicationsPage"
            ).disabled = documentApplicationsCurrentPage === 0;

            document.getElementById(
                "nextDocumentApplicationsPage"
            ).disabled =
                documentApplicationsCurrentPage >=
                documentApplicationsTotalPages - 1;

        } else {

            pagination.style.display = "none";
        }
    }


    // SEARCH WHEN ENTER IS PRESSED
    document.getElementById("documentApplicationSearch")
        .addEventListener("keydown", function(event) {

            if (event.key === "Enter") {
                event.preventDefault();
                searchDocumentApplications();
            }
        });


    // FILTER WHEN STATUS CHANGES
    document.getElementById("documentApplicationStatus")
        .addEventListener("change", function() {

            documentApplicationsCurrentPage = 0;

            loadDocumentApplications();
        });


    // RE-UPLOAD AGAINST THE SAME DOCUMENT RECORD
    async function reuploadRejectedDocument(id) {

        const input = document.getElementById("replacement-" + id);

        if (!input) {
            alert("Unable to find the document upload field.");
            return;
        }

        const file = input.files[0];

        if (!file) {
            alert("Please select the corrected document.");
            return;
        }

        const allowedTypes = [
            "application/pdf",
            "image/jpeg",
            "image/png"
        ];

        if (!allowedTypes.includes(file.type)) {
            alert("Only PDF, JPG and PNG files are allowed.");
            return;
        }

        if (file.size > 5 * 1024 * 1024) {
            alert("File size must not exceed 5 MB.");
            return;
        }

        const formData = new FormData();

        formData.append("document", file);

        const csrfToken =
            document.querySelector('meta[name="csrf-token"]').content;

        try {

            const response = await fetch(
                API + "/id-documents/" + id + "/reupload",
                {
                    method: "POST",
                    headers: {
                        "X-CSRF-TOKEN": csrfToken
                    },
                    credentials: "same-origin",
                    body: formData
                }
            );

            const result = await response.json();

            if (!response.ok) {
                throw new Error(
                    result.message || "Document re-upload failed."
                );
            }

            alert(
                result.message ||
                "Document re-uploaded successfully. Waiting for Bank Manager verification."
            );

            await loadDocumentApplications();

        } catch (error) {
            alert(error.message);
        }
    }


    // INITIALIZE DASHBOARD
    loadLoggedInEmployeeName();
    loadDocumentApplications();

