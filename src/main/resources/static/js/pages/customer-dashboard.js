// Page script for customer-dashboard.jsp. Moved out of the JSP; the context path comes from
// the data-context-path attribute on the <script> tag that loads this file.
var WD_CONTEXT_PATH = (document.currentScript && document.currentScript.getAttribute("data-context-path")) || "";
    const API = WD_CONTEXT_PATH + "/api";

    let selectedAccountId = null;
    let loadedCustomerTransactions = [];
    let verifiedRecipient = null;

    // CSRF TOKEN
    function getCsrfToken() {
        return document.querySelector('meta[name="csrf-token"]').content;
    }

    // COMMON API REQUEST
    async function apiRequest(url, options = {}) {
        const response = await fetch(url, {
            ...options,
            credentials: "same-origin",
            headers: {
                ...(options.body ? {"Content-Type": "application/json"} : {}),
                ...(options.method && options.method !== "GET"
                    ? {"X-CSRF-TOKEN": getCsrfToken()} : {}),
                ...(options.headers || {})
            }
        });

        const text = await response.text();
        let data = null;

        try {
            data = text ? JSON.parse(text) : null;
        } catch (e) {
            data = text;
        }

        if (!response.ok) {
            const message = data && typeof data === "object"
                ? (data.message || data.error || JSON.stringify(data))
                : (data || "Request failed: " + response.status);

            throw new Error(message);
        }

        return data;
    }

    function escapeHtml(value) {
        return String(value ?? "").replace(/[&<>"']/g, char => ({
            "&": "&amp;",
            "<": "&lt;",
            ">": "&gt;",
            '"': "&quot;",
            "'": "&#39;"
        })[char]);
    }

    function formatDate(value) {
        if (!value) return "-";

        const date = new Date(value);

        return isNaN(date.getTime())
            ? escapeHtml(value)
            : date.toLocaleString();
    }

    function showError(elementId, error) {
        document.getElementById(elementId).innerHTML =
            '<p class="empty">Unable to load data: ' +
            escapeHtml(error.message) + '</p>';
    }

    // PROFILE OTP STATE
    let phoneOtpChallenges = null;
    let emailOtpChallenges = null;
    let addressOtpChallengeId = null;
    let addressRequestCache = [];
    const otpResendTimers = {};
    const OTP_RESEND_COOLDOWN_SECONDS = 62; // Backend enforces 60 seconds; small buffer avoids boundary errors.

    function startOtpResendCooldown(buttonId, countdownId) {
        if (otpResendTimers[buttonId]) {
            clearInterval(otpResendTimers[buttonId]);
        }

        const button = document.getElementById(buttonId);
        const countdown = document.getElementById(countdownId);
        if (!button || !countdown) return;

        let remaining = OTP_RESEND_COOLDOWN_SECONDS;
        button.disabled = true;
        button.textContent = "Resend available soon";
        countdown.textContent = "You can resend in " + remaining + " seconds.";

        otpResendTimers[buttonId] = setInterval(() => {
            remaining--;
            if (remaining <= 0) {
                clearInterval(otpResendTimers[buttonId]);
                delete otpResendTimers[buttonId];
                button.disabled = false;
                button.textContent = buttonId === "addressResendButton" ? "Resend OTP" : "Resend OTPs";
                countdown.textContent = "You can request a new OTP now.";
                return;
            }
            countdown.textContent = "You can resend in " + remaining + " seconds.";
        }, 1000);
    }

    function resetOtpResendCooldown(buttonId, countdownId) {
        if (otpResendTimers[buttonId]) {
            clearInterval(otpResendTimers[buttonId]);
            delete otpResendTimers[buttonId];
        }
        const button = document.getElementById(buttonId);
        const countdown = document.getElementById(countdownId);
        if (button) {
            button.disabled = false;
            button.textContent = buttonId === "addressResendButton" ? "Resend OTP" : "Resend OTPs";
        }
        if (countdown) countdown.textContent = "";
    }

    async function loadProfile() {
        try {
            const customer = await apiRequest(API + "/customer/profile");

            document.getElementById("customerName").textContent =
                customer.customerName || "Customer";

            document.getElementById("profileDetails").innerHTML = `
                <div class="info-card">
                    <strong>Customer ID</strong>
                    <p>${escapeHtml(customer.customerId)}</p>
                </div>
                <div class="info-card">
                    <strong>Name</strong>
                    <p>${escapeHtml(customer.customerName)}</p>
                </div>
                <div class="info-card">
                    <strong>Phone</strong>
                    <p>${escapeHtml(customer.phone)}</p>
                </div>
                <div class="info-card">
                    <strong>Address</strong>
                    <p>${escapeHtml(customer.address)}</p>
                </div>
                <div class="info-card">
                    <strong>Date of Birth</strong>
                    <p>${escapeHtml(customer.dateOfBirth)}</p>
                </div>
            `;
        } catch (error) {
            showError("profileDetails", error);
        }
    }

    // PROFILE EDIT CONTROLS

    function showProfileEdit() {
        document.getElementById("profileEditForm").style.display = "block";
        loadAddressRequests();
        document.getElementById("profileEditForm").scrollIntoView({ behavior: "smooth", block: "start" });
    }

    function cancelProfileEdit() {
        document.getElementById("profileEditForm").style.display = "none";
        ["phoneUpdateMessage", "emailUpdateMessage", "addressRequestStatus"].forEach(id => {
            const message = document.getElementById(id);
            message.textContent = "";
            message.className = "message";
        });

        phoneOtpChallenges = null;
        emailOtpChallenges = null;
        addressOtpChallengeId = null;

        document.getElementById("phoneOtpSection").style.display = "none";
        document.getElementById("emailOtpSection").style.display = "none";

        document.getElementById("newPhone").value = "";
        document.getElementById("newEmail").value = "";
        document.getElementById("oldPhoneOtp").value = "";
        document.getElementById("newPhoneOtp").value = "";
        document.getElementById("oldEmailOtp").value = "";
        document.getElementById("newEmailOtp").value = "";
        document.getElementById("emailPhoneOtp").value = "";
        document.getElementById("addressOtp").value = "";
        document.getElementById("addressOtpSection").style.display = "none";
        resetOtpResendCooldown("phoneResendButton", "phoneResendCountdown");
        resetOtpResendCooldown("emailResendButton", "emailResendCountdown");
        resetOtpResendCooldown("addressResendButton", "addressResendCountdown");
    }

    function showInlineProfileMessage(elementId, message, success) {
        const element = document.getElementById(elementId);
        element.className = success
            ? "message success-message"
            : "message error-message";
        element.textContent = message;
    }

    // REQUEST PHONE OTPs
    async function requestPhoneOtp() {
        const newPhone = document.getElementById("newPhone").value.trim();

        const normalizedPhone = newPhone;

        if (!/^[6-9][0-9]{9}$/.test(normalizedPhone)) {
            showInlineProfileMessage("phoneUpdateMessage", "Enter a valid 10-digit mobile number.", false);
            return;
        }

        try {
            const result = await apiRequest(
                API + "/customer/profile/phone/request-otp",
                {
                    method: "POST",
                    body: JSON.stringify({ newPhone: normalizedPhone })
                }
            );

            phoneOtpChallenges = result;
            document.getElementById("phoneOtpSection").style.display = "block";
            document.getElementById("oldPhoneOtp").value = "";
            document.getElementById("newPhoneOtp").value = "";
            startOtpResendCooldown("phoneResendButton", "phoneResendCountdown");

            showInlineProfileMessage("phoneUpdateMessage", "OTP sent. Enter both codes to verify your phone number.", true);
        } catch (error) {
            showInlineProfileMessage("phoneUpdateMessage", "Unable to send phone OTPs: " + error.message, false);
        }
    }

    // CONFIRM PHONE CHANGE
    async function confirmPhoneChange() {
        if (!phoneOtpChallenges) {
            showInlineProfileMessage("phoneUpdateMessage", "Request the verification OTPs first.", false);
            return;
        }

        const payload = {
            newPhone: document.getElementById("newPhone").value.trim(),
            oldChallengeId: phoneOtpChallenges.oldChallengeId,
            newChallengeId: phoneOtpChallenges.newChallengeId,
            oldOtp: document.getElementById("oldPhoneOtp").value.trim(),
            newOtp: document.getElementById("newPhoneOtp").value.trim()
        };

        if (!/^[0-9]{6}$/.test(payload.oldOtp) ||
            !/^[0-9]{6}$/.test(payload.newOtp)) {
            showInlineProfileMessage("phoneUpdateMessage", "Enter both valid 6-digit OTPs.", false);
            return;
        }

        try {
            await apiRequest(
                API + "/customer/profile/phone/confirm",
                {
                    method: "POST",
                    body: JSON.stringify(payload)
                }
            );

            phoneOtpChallenges = null;
            resetOtpResendCooldown("phoneResendButton", "phoneResendCountdown");
            document.getElementById("phoneOtpSection").style.display = "none";
            document.getElementById("newPhone").value = "";
            document.getElementById("oldPhoneOtp").value = "";
            document.getElementById("newPhoneOtp").value = "";

            showInlineProfileMessage("phoneUpdateMessage", "Phone number updated successfully.", true);
            await loadProfile();
        } catch (error) {
            showInlineProfileMessage("phoneUpdateMessage", "Phone update failed: " + error.message + " Correct the OTP and try again, or resend it if needed.", false);
        }
    }

    // REQUEST EMAIL OTPs
    async function requestEmailOtp() {
        const newEmail = document.getElementById("newEmail").value.trim();

        if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(newEmail)) {
            showInlineProfileMessage("emailUpdateMessage", "Enter a valid email address.", false);
            return;
        }

        try {
            const result = await apiRequest(
                API + "/customer/profile/email/request-otp",
                {
                    method: "POST",
                    body: JSON.stringify({ newEmail: newEmail })
                }
            );

            emailOtpChallenges = result;
            document.getElementById("emailOtpSection").style.display = "block";
            document.getElementById("oldEmailOtp").value = "";
            document.getElementById("newEmailOtp").value = "";
            document.getElementById("emailPhoneOtp").value = "";
            startOtpResendCooldown("emailResendButton", "emailResendCountdown");

            showInlineProfileMessage("emailUpdateMessage", "OTP sent. Enter the codes to verify your email address.", true);
        } catch (error) {
            showInlineProfileMessage("emailUpdateMessage", "Unable to send email OTPs: " + error.message, false);
        }
    }

    // CONFIRM EMAIL CHANGE
    async function confirmEmailChange() {
        if (!emailOtpChallenges) {
            showInlineProfileMessage("emailUpdateMessage", "Request the email verification OTPs first.", false);
            return;
        }

        const payload = {
            newEmail: document.getElementById("newEmail").value.trim(),
            oldEmailChallengeId: emailOtpChallenges.oldEmailChallengeId,
            newEmailChallengeId: emailOtpChallenges.newEmailChallengeId,
            phoneChallengeId: emailOtpChallenges.phoneChallengeId,
            oldEmailOtp: document.getElementById("oldEmailOtp").value.trim(),
            newEmailOtp: document.getElementById("newEmailOtp").value.trim(),
            phoneOtp: document.getElementById("emailPhoneOtp").value.trim()
        };

        if (!/^[0-9]{6}$/.test(payload.oldEmailOtp) ||
            !/^[0-9]{6}$/.test(payload.newEmailOtp) ||
            !/^[0-9]{6}$/.test(payload.phoneOtp)) {
            showInlineProfileMessage("emailUpdateMessage", "Enter all three valid 6-digit OTPs.", false);
            return;
        }

        try {
            await apiRequest(
                API + "/customer/profile/email/confirm",
                {
                    method: "POST",
                    body: JSON.stringify(payload)
                }
            );

            emailOtpChallenges = null;
            resetOtpResendCooldown("emailResendButton", "emailResendCountdown");
            document.getElementById("emailOtpSection").style.display = "none";
            document.getElementById("newEmail").value = "";
            document.getElementById("oldEmailOtp").value = "";
            document.getElementById("newEmailOtp").value = "";
            document.getElementById("emailPhoneOtp").value = "";

            showInlineProfileMessage("emailUpdateMessage", "Email address updated successfully.", true);
        } catch (error) {
            showInlineProfileMessage("emailUpdateMessage", "Email update failed: " + error.message + " Correct the OTP and try again, or resend it if needed.", false);
        }
    }

    let addressOtpRequestInProgress = false;

    // REQUEST OTP ONLY AFTER ADDRESS PROOF VALIDATION
    async function requestAddressOtp() {
        const status = document.getElementById("addressRequestStatus");
        const proof = document.getElementById("addressProof").files[0];

        if (addressOtpRequestInProgress) {
            return;
        }

        if (!proof) {
            addressOtpChallengeId = null;
            document.getElementById("addressOtpSection").style.display = "none";

            status.className = "message error-message";
            status.textContent = "Please select an address proof document first.";
            return;
        }

        addressOtpRequestInProgress = true;
        addressOtpChallengeId = null;

        document.getElementById("addressOtpSection").style.display = "none";
        document.getElementById("addressOtp").value = "";
        resetOtpResendCooldown(
            "addressResendButton",
            "addressResendCountdown"
        );

        status.className = "message";
        status.textContent = "Validating address proof. Please wait...";

        const formData = new FormData();
        formData.append("proof", proof);

        try {
            const response = await fetch(
                API + "/customer/profile/address/request-otp",
                {
                    method: "POST",
                    credentials: "same-origin",
                    headers: {
                        "X-CSRF-TOKEN": getCsrfToken()
                    },
                    body: formData
                }
            );

            const responseText = await response.text();
            let data = null;

            try {
                data = responseText ? JSON.parse(responseText) : null;
            } catch (e) {
                data = responseText;
            }

            if (!response.ok) {
                throw new Error(
                    data && typeof data === "object"
                        ? (data.message || data.error || JSON.stringify(data))
                        : (data || "Document validation failed.")
                );
            }

            if (!data || !data.challengeId) {
                throw new Error("OTP challenge was not returned by the server.");
            }

            // Only show OTP controls after successful server-side validation.
            addressOtpChallengeId = data.challengeId;

            document.getElementById("addressOtpSection").style.display = "block";
            document.getElementById("addressOtp").value = "";

            startOtpResendCooldown(
                "addressResendButton",
                "addressResendCountdown"
            );

            status.className = "message success-message";
            status.textContent =
                "Address proof passed security checks. OTP sent to your registered phone.";

        } catch (error) {
            addressOtpChallengeId = null;

            document.getElementById("addressOtpSection").style.display = "none";

            status.className = "message error-message";
            status.textContent =
                "Address proof validation failed: " + error.message;

        } finally {
            addressOtpRequestInProgress = false;
        }
    }

    // Invalidate the previous OTP flow whenever the selected file changes.
    function resetAddressOtpForFileChange() {
        addressOtpChallengeId = null;

        document.getElementById("addressOtpSection").style.display = "none";
        document.getElementById("addressOtp").value = "";

        resetOtpResendCooldown(
            "addressResendButton",
            "addressResendCountdown"
        );

        const status = document.getElementById("addressRequestStatus");
        status.className = "message";
        status.textContent =
            "Address proof changed. Validate the new file to request an OTP.";
    }

    // SUBMIT ADDRESS CHANGE REQUEST
    async function submitAddressChange() {
        const address = document.getElementById("requestedAddress").value.trim();
        const proof = document.getElementById("addressProof").files[0];
        const status = document.getElementById("addressRequestStatus");

        if (!address) {
            status.className = "message error-message";
            status.textContent = "Enter the new address.";
            return;
        }

        const otp = document.getElementById("addressOtp").value.trim();

        if (!addressOtpChallengeId) {
            status.className = "message error-message";
            status.textContent = "Send and verify the address OTP first.";
            return;
        }

        if (!/^[0-9]{6}$/.test(otp)) {
            status.className = "message error-message";
            status.textContent = "Enter the valid 6-digit address OTP.";
            return;
        }

        if (!proof) {
            status.className = "message error-message";
            status.textContent = "Upload an address proof document.";
            return;
        }

        const allowedTypes = [
            "application/pdf",
            "image/jpeg",
            "image/png"
        ];

        if (!allowedTypes.includes(proof.type)) {
            status.className = "message error-message";
            status.textContent = "Only PDF, JPG and PNG documents are allowed.";
            return;
        }

        if (proof.size > 5 * 1024 * 1024) {
            status.className = "message error-message";
            status.textContent = "The proof document must be 5 MB or smaller.";
            return;
        }

        const formData = new FormData();
        formData.append("requestedAddress", address);
        formData.append("proof", proof);
        formData.append("challengeId", addressOtpChallengeId);
        formData.append("otp", otp);

        try {
            const response = await fetch(
                API + "/customer/profile/address/request",
                {
                    method: "POST",
                    credentials: "same-origin",
                    headers: {
                        "X-CSRF-TOKEN": getCsrfToken()
                    },
                    body: formData
                }
            );

            const responseText = await response.text();
            let data = null;

            try {
                data = responseText ? JSON.parse(responseText) : null;
            } catch (e) {
                data = responseText;
            }

            if (!response.ok) {
                throw new Error(
                    data && typeof data === "object"
                        ? (data.message || data.error || JSON.stringify(data))
                        : (data || "Request failed: " + response.status)
                );
            }

            status.className = "message success-message";
            status.textContent =
                "Address change request submitted. It will take effect only after bank approval.";

            document.getElementById("requestedAddress").value = "";
            document.getElementById("addressProof").value = "";
            document.getElementById("addressOtp").value = "";
            document.getElementById("addressOtpSection").style.display = "none";
            resetOtpResendCooldown("addressResendButton", "addressResendCountdown");
            addressOtpChallengeId = null;

            await loadAddressRequests();
        } catch (error) {
            status.className = "message error-message";
            status.textContent = "Unable to submit request: " + error.message + " Correct the OTP and try again, or resend it if needed.";
        }
    }

    function prepareAddressResubmission(requestId) {
        const previousRequest = addressRequestCache.find(item => Number(item.id) === Number(requestId));
        if (!previousRequest || String(previousRequest.status).toUpperCase() !== "REJECTED") {
            return;
        }

        document.getElementById("requestedAddress").value = previousRequest.requestedAddress || "";
        document.getElementById("addressProof").value = "";
        document.getElementById("addressOtp").value = "";
        document.getElementById("addressOtpSection").style.display = "none";
        resetOtpResendCooldown("addressResendButton", "addressResendCountdown");
        addressOtpChallengeId = null;

        const status = document.getElementById("addressRequestStatus");
        status.className = "message success-message";
        status.textContent = "Previous request was rejected. Review or edit the address, upload valid proof, request a new OTP, and submit it again. A new request will be created; the rejected request remains in history.";

        document.getElementById("requestedAddress").scrollIntoView({ behavior: "smooth", block: "center" });
        document.getElementById("requestedAddress").focus();
    }

    async function loadAddressRequests() {
        const container = document.getElementById("addressRequestHistory");

        try {
            const requests = await apiRequest(
                API + "/customer/profile/address/requests"
            );

            addressRequestCache = Array.isArray(requests) ? requests : [];

            if (!requests || requests.length === 0) {
                container.innerHTML =
                    '<p class="empty">No address change requests found.</p>';
                return;
            }

            container.innerHTML = requests.map(request => `
                <div class="info-card" style="margin-bottom:12px;">
                    <p><strong>Requested Address:</strong></p>
                    <p>${escapeHtml(request.requestedAddress)}</p>

                    <p><strong>Status:</strong>
                        <span class="badge ${escapeHtml(request.status)}">
                            ${escapeHtml(request.status)}
                        </span>
                    </p>

                    <p><strong>Submitted:</strong>
                        ${formatDate(request.createdAt)}
                    </p>

                    <p><strong>Review Remarks:</strong>
                        ${escapeHtml(request.reviewReason || "No remarks yet")}
                    </p>

                    ${request.reviewedAt
                        ? "<p><strong>Reviewed:</strong> " + formatDate(request.reviewedAt) + "</p>"
                        : ""}

                    ${String(request.status).toUpperCase() === "REJECTED"
                        ? "<button type=\"button\" onclick=\"prepareAddressResubmission(" + Number(request.id) + ")\">Resubmit Request</button>"
                        : ""}
                </div>
            `).join("");

        } catch (error) {
            container.innerHTML =
                '<p class="error-message">Unable to load address requests: ' +
                escapeHtml(error.message) + '</p>';
        }
    }

    // LOAD CUSTOMER ACCOUNTS AND POPULATE TRANSFER DROPDOWN
    async function loadAccounts() {
        try {
            const accounts = await apiRequest(API + "/customer/accounts");
            const container = document.getElementById("accountList");
            const senderSelect = document.getElementById("senderAccount");

            senderSelect.innerHTML =
                '<option value="">Select Account</option>';

            if (!accounts || accounts.length === 0) {
                container.innerHTML =
                    '<p class="empty">No accounts found.</p>';
                return;
            }

            accounts.forEach(account => {
                if (account.active) {
                    const option = document.createElement("option");
                    option.value = account.id;
                    option.textContent =
                        account.accountNumber + " - " +
                        account.accountHolderName;
                    senderSelect.appendChild(option);
                }
            });

            container.innerHTML = accounts.map(account => `
                <div class="account-card">
                    <h3>${escapeHtml(account.accountNumber)}</h3>
                    <p><strong>Holder:</strong>
                        ${escapeHtml(account.accountHolderName)}</p>
                    <p><strong>Account Type:</strong>
                        ${escapeHtml(account.accountType || "SAVINGS")}</p>
                    <p><strong>Branch:</strong>
                        ${escapeHtml(account.branchName)}</p>
                    <p><strong>District:</strong>
                        ${escapeHtml(account.district)}</p>
                    <p><strong>Status:</strong>
                        ${account.active ? "Active" : "Inactive"}</p>
                    <button onclick="selectAccount('${escapeHtml(account.id)}')">
                        View Account
                    </button>
                </div>
            `).join("");

        } catch (error) {
            showError("accountList", error);
        }
    }

    // SELECT ACCOUNT
    async function selectAccount(accountId) {
        selectedAccountId = accountId;
        document.getElementById("transactionTypeFilter").value = "ALL";
        loadedCustomerTransactions = [];
        document.getElementById("transactionTable").innerHTML =
            '<tr><td colspan="8">Loading transactions...</td></tr>';

        document.getElementById("balanceDetails").innerHTML =
            "Loading account balance...";

        try {
            const statement = await apiRequest(
                API + "/customer/accounts/" +
                encodeURIComponent(accountId) + "/statement"
            );

            document.getElementById("balanceDetails").innerHTML = `
                <div class="stats-grid">
                    <div class="stat-card">
                        <h3>Account Number</h3>
                        <p>${escapeHtml(statement.accountNumber)}</p>
                    </div>
                    <div class="stat-card">
                        <h3>Account Type</h3>
                        <p>${escapeHtml(statement.accountType || "SAVINGS")}</p>
                    </div>
                    <div class="stat-card">
                        <h3>Current Balance</h3>
                        <p>₹${Number(statement.currentBalance).toLocaleString("en-IN", {
                            minimumFractionDigits: 2
                        })}</p>
                    </div>
                    <div class="stat-card">
                        <h3>Account Status</h3>
                        <p>${statement.active ? "Active" : "Inactive"}</p>
                    </div>
                </div>
            `;

            await loadTransactions();

        } catch (error) {
            showError("balanceDetails", error);
        }
    }

    // ACCOUNT CELL
    function accountCell(name, number) {
        if (!name && !number) return "-";

        return '<span class="acc-name">' +
               escapeHtml(name || "-") +
               '</span>' +
               '<span class="acc-no">' +
               escapeHtml(number || "") +
               '</span>';
    }

    // LOAD TRANSACTIONS
    async function loadTransactions() {
        if (!selectedAccountId) return;
        const tbody = document.getElementById("transactionTable");
        tbody.innerHTML = '<tr><td colspan="8">Loading transactions...</td></tr>';
        try {
            loadedCustomerTransactions = await apiRequest(
                API + "/customer/accounts/" +
                encodeURIComponent(selectedAccountId) + "/transactions"
            );
            renderFilteredTransactions();
        } catch (error) {
            loadedCustomerTransactions = [];
            showError("transactionTable", error);
        }
    }

    function renderFilteredTransactions() {
        const tbody = document.getElementById("transactionTable");
        const filter = document.getElementById("transactionTypeFilter").value;
        const rows = (loadedCustomerTransactions || []).filter(transaction => {
            const type = String(transaction.transactionType || "").toUpperCase();
            if (filter === "ALL") return true;
            if (filter === "DEPOSIT") return type === "DEPOSIT";
            if (filter === "WITHDRAWAL") return type === "WITHDRAWAL";
            return type.startsWith("TRANSFER");
        });
        if (!rows.length) {
            tbody.innerHTML = '<tr><td colspan="8">No transactions match this filter.</td></tr>';
            return;
        }
        tbody.innerHTML = rows.map(transaction => `
            <tr>
                <td><span class="txn-ref">${escapeHtml(transaction.referenceNumber || "-")}</span></td>
                <td>${escapeHtml((transaction.transactionType || "-").replace(/_/g, " "))}</td>
                <td>${accountCell(transaction.toAccountName, transaction.toAccountNumber)}</td>
                <td class="amount">₹${Number(transaction.amount).toLocaleString("en-IN", { minimumFractionDigits: 2 })}</td>
                <td><span class="badge ${escapeHtml(transaction.status || "")}">${escapeHtml(transaction.status || "-")}</span></td>
                <td>${formatDate(transaction.transactionDate)}</td>
                <td class="amount">₹${Number(transaction.balanceAfterTransaction).toLocaleString("en-IN", { minimumFractionDigits: 2 })}</td>
                <td class="desc">${escapeHtml(transaction.description || "-")}</td>
            </tr>
        `).join("");
    }

    function getStatementDates() {
        const from = document.getElementById("statementFromDate").value;
        const to = document.getElementById("statementToDate").value;
        if (!from || !to) throw new Error("Select both start and end dates.");
        if (from > to) throw new Error("Start date must not be after end date.");
        return { fromDate: from, toDate: to };
    }

    function statementPdfUrl() {
        if (!selectedAccountId) throw new Error("Select an account first.");
        const dates = getStatementDates();
        return API + "/customer/accounts/" + encodeURIComponent(selectedAccountId)
            + "/statement/pdf?fromDate=" + encodeURIComponent(dates.fromDate)
            + "&toDate=" + encodeURIComponent(dates.toDate);
    }

    function openStatementPdf() {
        const message = document.getElementById("statementMessage");
        message.textContent = "";
        try { window.open(statementPdfUrl(), "_blank", "noopener"); }
        catch (error) { message.textContent = error.message; }
    }

    async function downloadStatementPdf() {
        const message = document.getElementById("statementMessage");
        message.textContent = "";
        try {
            const response = await fetch(statementPdfUrl(), {
                credentials: "same-origin",
                cache: "no-store"
            });
            if (!response.ok) throw new Error("Unable to generate statement. Please check the selected dates.");
            const blob = await response.blob();
            const url = URL.createObjectURL(blob);
            const link = document.createElement("a");
            link.href = url;
            link.download = "WebDisplay-Account-Statement.pdf";
            document.body.appendChild(link);
            link.click();
            link.remove();
            URL.revokeObjectURL(url);
            message.textContent = "Statement downloaded.";
        } catch (error) { message.textContent = error.message; }
    }

    // LOAD ACCOUNT STATEMENT
    async function loadStatement() {
        const container = document.getElementById("statementDetails");
        document.getElementById("statementMessage").textContent = "";

        if (!selectedAccountId) {
            container.innerHTML =
                '<p class="message">Please select an account first.</p>';
            return;
        }

        try {
            const statement = await apiRequest(
                API + "/customer/accounts/" +
                encodeURIComponent(selectedAccountId) + "/statement"
            );

            container.innerHTML = `
                <div class="info-card">
                    <p><strong>Account Number:</strong>
                        ${escapeHtml(statement.accountNumber)}</p>
                    <p><strong>Account Holder:</strong>
                        ${escapeHtml(statement.accountHolderName)}</p>
                    <p><strong>Account Type:</strong>
                        ${escapeHtml(statement.accountType || "SAVINGS")}</p>
                    <p><strong>Branch:</strong>
                        ${escapeHtml(statement.branchName)}</p>
                    <p><strong>District:</strong>
                        ${escapeHtml(statement.district)}</p>
                    <p><strong>Current Balance:</strong>
                        ₹${Number(statement.currentBalance)
                            .toLocaleString("en-IN")}</p>
                </div>
            `;

        } catch (error) {
            showError("statementDetails", error);
        }
    }

    document.getElementById("transferAmount").addEventListener("input", function () {
        const message = document.getElementById("transferMessage");
        message.textContent = "";
        message.className = "message";
    });

    // VERIFY RECIPIENT
    async function verifyRecipient() {
        const accountNumber =
            document.getElementById("recipientAccountNumber").value.trim();

        const details = document.getElementById("recipientDetails");
        const button = document.getElementById("transferButton");

        verifiedRecipient = null;
        button.disabled = true;
        details.innerHTML = "";

        if (!accountNumber) {
            details.textContent = "Enter recipient account number.";
            return;
        }

        try {
            const data = await apiRequest(
                API + "/accounts/recipient/" +
                encodeURIComponent(accountNumber)
            );

            verifiedRecipient = {
                accountNumber: accountNumber,
                name: data.recipientName
            };

            details.innerHTML = `
                <div class="recipient-box">
                    <strong>Recipient verified</strong>
                    <p>Name: ${escapeHtml(data.recipientName)}</p>
                    <p>Account: ${escapeHtml(accountNumber)}</p>
                </div>
            `;

            button.disabled = false;

        } catch (error) {
            details.innerHTML =
                '<p class="error-message">' +
                escapeHtml(error.message) + '</p>';
        }
    }

    // INVALIDATE VERIFICATION WHEN RECIPIENT NUMBER CHANGES
    document.getElementById("recipientAccountNumber")
        .addEventListener("input", function() {
            verifiedRecipient = null;
            document.getElementById("recipientDetails").innerHTML = "";
            document.getElementById("transferButton").disabled = true;
        });

    // TRANSFER MONEY
    // The server may ask for a one-time code (first transfer to someone, or a
    // large amount). wd-security.js shows the code step and retries with the
    // same request ID, so a double click or a network retry never sends twice.
    async function transferMoney() {
        if (!verifiedRecipient) {
            alert("Please verify the recipient first.");
            return;
        }

        const senderId =
            document.getElementById("senderAccount").value;

        const amountText =
            document.getElementById("transferAmount").value.trim();
        const amount = Number(amountText);

        if (!senderId) {
            alert("Please select your sender account.");
            return;
        }

        if (!Number.isFinite(amount) || amount <= 0) {
            alert("Enter a valid transfer amount.");
            return;
        }

        if (!/^\d+(\.\d{1,2})?$/.test(amountText)) {
            alert("Enter the amount with at most 2 decimal places.");
            return;
        }

        const confirmed = confirm(
            "Transfer ₹" + amount.toFixed(2) +
            " to " + verifiedRecipient.name + "?"
        );

        if (!confirmed) return;

        const button = document.getElementById("transferButton");
        const message = document.getElementById("transferMessage");

        button.disabled = true;
        message.className = "message";
        message.textContent = "Processing transfer...";

        const outcome = await WDSecurity.startTransfer({
            senderId: senderId,
            recipient: verifiedRecipient.accountNumber,
            amount: amountText,
            onSuccess: async function (result) {
                message.className = "message success-message";
                message.textContent = result.message || "Money transferred successfully!";

                verifiedRecipient = null;
                document.getElementById("recipientDetails").innerHTML = "";
                document.getElementById("recipientAccountNumber").value = "";
                document.getElementById("transferAmount").value = "";
                button.disabled = true;

                // Refresh account cards and dropdown
                await loadAccounts();

                // Refresh selected sender account balance and transactions
                await selectAccount(senderId);

                // Refresh statement if one is displayed
                document.getElementById("statementDetails").innerHTML = "";
            },
            onError: function (text) {
                message.className = "message error-message";
                message.textContent = "Transfer failed: " + text;
                button.disabled = !verifiedRecipient;
            }
        });

        if (outcome === "otp") {
            message.className = "message";
            message.textContent = "Almost done: enter the one-time code below.";
        } else if (outcome === "trust") {
            message.className = "message";
            message.textContent = "Waiting for your trusted person's approval (see below).";
        } else if (outcome === "scam") {
            message.className = "message";
            message.textContent = "Please answer the safety questions below before this payment.";
        }
    }

    // CREATE SUPPORT TICKET
    document.getElementById("ticketForm").addEventListener(
        "submit",
        async function(event) {
            event.preventDefault();

           const ticket = {
               category: document.getElementById("category").value,
               subject: document.getElementById("subject").value.trim(),
               description: document.getElementById("description").value.trim(),
               customerRemarks: document.getElementById("customerRemarks").value.trim(),
               priority: document.getElementById("priority").value
           };
            const message = document.getElementById("ticketMessage");

            try {
                const result = await apiRequest(
                    API + "/customer/tickets",
                    {
                        method: "POST",
                        body: JSON.stringify(ticket)
                    }
                );

                message.textContent =
                    "Ticket submitted successfully. Ticket ID: " +
                    result.ticketId;

                this.reset();
                await loadTickets();

            } catch (error) {
                message.textContent =
                    "Unable to submit ticket: " + error.message;
            }
        }
    );

    // LOAD CUSTOMER TICKETS
    async function loadTickets() {
        try {
            const tickets = await apiRequest(API + "/customer/tickets");
            const tbody = document.getElementById("ticketTable");

            if (!tickets || tickets.length === 0) {
                tbody.innerHTML =
                    '<tr><td colspan="8">No support tickets found.</td></tr>';

                closeConversation();
                return;
            }

            tbody.innerHTML = tickets.map(ticket => `
                <tr>
                    <td>${escapeHtml(ticket.ticketId)}</td>
                    <td>${escapeHtml(ticket.category)}</td>
                    <td>${escapeHtml(ticket.subject)}</td>
                    <td>${escapeHtml(ticket.priority)}</td>
                    <td>${escapeHtml(ticket.status)}</td>
                    <td class="customer-update-cell">${escapeHtml(ticket.customerRemarks || "No update from Helpdesk yet")}</td>
                    <td>${formatDate(ticket.createdAt)}</td>
                    <td>
                        <button type="button"
                                onclick="openConversation(${Number(ticket.ticketId)})">
                            View / Reply
                        </button>
                    </td>
                </tr>
            `).join("");

        } catch (error) {
            showError("ticketTable", error);
        }
    }

    // CURRENTLY OPEN CONVERSATION
    let activeConversationTicketId = null;

    // OPEN A TICKET CONVERSATION
    async function openConversation(ticketId) {
        activeConversationTicketId = ticketId;

        document.getElementById("conversationHeading").textContent =
            "Conversation - Ticket #" + ticketId;

        document.getElementById("conversationPanel").style.display = "block";
        document.getElementById("conversationMessage").textContent = "";
        document.getElementById("customerReply").value = "";

        await loadConversation();

        document.getElementById("conversationPanel").scrollIntoView({
            behavior: "smooth",
            block: "nearest"
        });
    }

    // LOAD CONVERSATION MESSAGES
    async function loadConversation() {
        if (!activeConversationTicketId) return;

        const container =
            document.getElementById("conversationMessages");

        container.innerHTML =
            '<p class="empty">Loading conversation...</p>';

        try {
            const messages = await apiRequest(
                API + "/customer/tickets/" +
                encodeURIComponent(activeConversationTicketId) +
                "/conversation"
            );

            if (!messages || messages.length === 0) {
                container.innerHTML =
                    '<p class="empty">No conversation messages yet.</p>';
                return;
            }

            container.innerHTML = messages.map(item => {
                const isCustomer = item.senderType === "CUSTOMER";

                const messageClass = isCustomer
                    ? "customer"
                    : "helpdesk";

                const senderLabel = isCustomer
                    ? "You"
                    : "Helpdesk - " + (item.senderName || "Support Team");

                return `
                    <div class="conversation-message ${messageClass}">
                        <small>
                            ${escapeHtml(senderLabel)}
                            · ${formatDate(item.createdAt)}
                        </small>
                        ${escapeHtml(item.message)}
                    </div>
                `;
            }).join("");

            container.scrollTop = container.scrollHeight;

        } catch (error) {
            container.innerHTML =
                '<p class="error-message">Unable to load conversation: ' +
                escapeHtml(error.message) + '</p>';
        }
    }




    // SEND CUSTOMER REPLY
    async function sendCustomerReply() {
        if (!activeConversationTicketId) return;

        const replyField =
            document.getElementById("customerReply");

        const message = replyField.value.trim();

        const status =
            document.getElementById("conversationMessage");

        const button =
            document.getElementById("sendReplyButton");

        if (!message) {
            status.className = "message error-message";
            status.textContent = "Please enter a reply.";
            return;
        }

        button.disabled = true;
        status.className = "message";
        status.textContent = "Sending reply...";

        try {
            await apiRequest(
                API + "/customer/tickets/" +
                encodeURIComponent(activeConversationTicketId) +
                "/conversation",
                {
                    method: "POST",
                    body: JSON.stringify({
                        message: message
                    })
                }
            );

            replyField.value = "";

            status.className = "message success-message";
            status.textContent = "Reply sent successfully.";

            await loadConversation();

        } catch (error) {
            status.className = "message error-message";
            status.textContent =
                "Unable to send reply: " + error.message;

        } finally {
            button.disabled = false;
        }
    }

    // CLOSE CONVERSATION PANEL
    function closeConversation() {
        const panel =
            document.getElementById("conversationPanel");

        if (panel) {
            panel.style.display = "none";
        }

        activeConversationTicketId = null;

        const replyField =
            document.getElementById("customerReply");

        if (replyField) {
            replyField.value = "";
        }
    }


    // LOAD SAVED BENEFICIARIES
    async function loadBeneficiaries() {
        const container =
            document.getElementById("beneficiaryList");

        try {
            const beneficiaries = await apiRequest(
                API + "/customer/beneficiaries"
            );

            if (!beneficiaries || beneficiaries.length === 0) {
                container.innerHTML =
                    '<p class="empty">No saved beneficiaries yet.</p>';
                return;
            }

            container.innerHTML = beneficiaries.map(item => `
                <div class="account-card">
                    <h3>${escapeHtml(item.nickname)}</h3>

                    <p><strong>Account Holder:</strong>
                        ${escapeHtml(item.accountHolderName)}</p>

                    <p><strong>Account Number:</strong>
                        ${escapeHtml(item.accountNumber)}</p>

                    <button type="button"
                        onclick="useBeneficiary('${escapeHtml(item.accountNumber)}')">
                        Use for Transfer
                    </button>

                    <button type="button"
                        onclick="removeBeneficiary(${Number(item.id)})">
                        Remove
                    </button>
                </div>
            `).join("");

        } catch (error) {
            container.innerHTML =
                '<p class="error-message">' +
                escapeHtml(error.message) + '</p>';
        }
    }

    // SAVE BENEFICIARY
    async function saveBeneficiary() {
        const accountNumber =
            document.getElementById("beneficiaryAccountNumber")
                .value.trim();

        const nickname =
            document.getElementById("beneficiaryNickname")
                .value.trim();

        const message =
            document.getElementById("beneficiaryMessage");

        if (!accountNumber || !nickname) {
            message.className = "message error-message";
            message.textContent =
                "Enter both recipient account number and nickname.";
            return;
        }

        message.className = "message";
        message.textContent = "Verifying and saving beneficiary...";

        try {
            // Verify that the recipient account exists first.
            await apiRequest(
                API + "/accounts/recipient/" +
                encodeURIComponent(accountNumber)
            );

            await apiRequest(
                API + "/customer/beneficiaries",
                {
                    method: "POST",
                    body: JSON.stringify({
                        accountNumber: accountNumber,
                        nickname: nickname
                    })
                }
            );

            message.className = "message success-message";
            message.textContent = "Beneficiary saved successfully.";

            document.getElementById("beneficiaryAccountNumber").value = "";
            document.getElementById("beneficiaryNickname").value = "";

            await loadBeneficiaries();

        } catch (error) {
            message.className = "message error-message";
            message.textContent = error.message;
        }
    }

    // USE SAVED BENEFICIARY FOR TRANSFER
    async function useBeneficiary(accountNumber) {
        document.getElementById("recipientAccountNumber").value =
            accountNumber;

        await verifyRecipient();

        document.getElementById("recipientAccountNumber")
            .scrollIntoView({ behavior: "smooth", block: "center" });
    }

    // REMOVE BENEFICIARY
    async function removeBeneficiary(id) {
        if (!confirm("Are you sure you want to remove this beneficiary?")) {
            return;
        }

        const message =
            document.getElementById("beneficiaryMessage");

        try {
            await apiRequest(
                API + "/customer/beneficiaries/" +
                encodeURIComponent(id),
                {
                    method: "DELETE"
                }
            );

            message.className = "message success-message";
            message.textContent = "Beneficiary removed successfully.";

            await loadBeneficiaries();

        } catch (error) {
            message.className = "message error-message";
            message.textContent = error.message;
        }
    }


    // INITIAL LOAD
    loadBeneficiaries();
    loadProfile();
    loadAccounts();
    loadTickets();

