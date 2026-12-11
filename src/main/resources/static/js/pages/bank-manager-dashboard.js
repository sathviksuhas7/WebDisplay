// Page script for bank-manager-dashboard.jsp. Moved out of the JSP; the context path comes from
// the data-context-path attribute on the <script> tag that loads this file.
var WD_CONTEXT_PATH = (document.currentScript && document.currentScript.getAttribute("data-context-path")) || "";
    const ID_DOCUMENT_API =
        WD_CONTEXT_PATH + "/api/id-documents";

    const CSRF_TOKEN =
        document.querySelector('meta[name="csrf-token"]').content;


    // HTML ESCAPING
    function escapeHtml(value) {

        return String(value ?? "").replace(/[&<>"']/g, char => ({
            "&": "&amp;",
            "<": "&lt;",
            ">": "&gt;",
            '"': "&quot;",
            "'": "&#39;"
        })[char]);

    }


    // DISPLAY MESSAGE
    function showDocumentMessage(message, type = "success") {

        const element =
            document.getElementById("documentMessage");

        element.textContent = message;
        element.className = "message " + type;
        element.style.display = "block";

    }


    // CLEAR MESSAGE
    function clearDocumentMessage() {

        const element =
            document.getElementById("documentMessage");

        element.textContent = "";
        element.style.display = "none";

    }


    // READ API RESPONSE SAFELY
    async function readApiResponse(response) {

        const text = await response.text();

        let result = {};

        if (text) {
            try {
                result = JSON.parse(text);
            } catch (error) {
                result = {
                    message: text
                };
            }
        }

        if (!response.ok) {

            if (response.status === 401) {
                throw new Error(
                    "Your session has expired. Please log in again."
                );
            }

            if (response.status === 403) {
                throw new Error(
                    result.message || "You are not authorized to perform this action."
                );
            }

            throw new Error(
                result.message || "Request failed. Please try again."
            );
        }

        return result;

    }


    // LOAD PENDING DOCUMENTS
    async function loadPendingDocuments() {

        const container =
            document.getElementById("pendingDocumentsContainer");

        const refreshButton =
            document.getElementById("refreshButton");

        clearDocumentMessage();

        container.innerHTML =
            "<p>Loading pending documents...</p>";

        refreshButton.disabled = true;

        try {

            const response = await fetch(
                ID_DOCUMENT_API + "/manager/pending",
                {
                    method: "GET",
                    credentials: "same-origin"
                }
            );

            const documents =
                await readApiResponse(response);

            if (!Array.isArray(documents)
                    || documents.length === 0) {

                container.innerHTML = `
                    <div class="empty-message">
                        No pending ID documents for verification.
                    </div>
                `;

                return;
            }

            container.innerHTML = documents.map(doc => `

                <div class="document-card">

                    <h3>
                        ${escapeHtml(doc.customerName)}
                    </h3>

                    <p>
                        <strong>Customer ID:</strong>
                        ${escapeHtml(doc.customerId)}
                    </p>

                    <p>
                        <strong>Account Number:</strong>
                        ${escapeHtml(doc.accountNumber)}
                    </p>

                    <p>
                        <strong>Document:</strong>
                        ${escapeHtml(doc.fileName)}
                    </p>

                    <p>
                        <strong>Uploaded At:</strong>
                        ${escapeHtml(
                            doc.uploadedAt
                                ? String(doc.uploadedAt).replace("T", " ")
                                : "-"
                        )}
                    </p>

                    <p>
                        <strong>Status:</strong>
                        ${escapeHtml(doc.status)}
                    </p>

                    <p class="status">
                        PENDING VERIFICATION
                    </p>

                    <button type="button"
                            onclick="viewDocument(${Number(doc.id)})">

                        View Document

                    </button>

                    <button type="button"
                            class="approve"
                            onclick="approveDocument(${Number(doc.id)}, this)">

                        Approve

                    </button>

                    <button type="button"
                            class="reject"
                            onclick="rejectDocument(${Number(doc.id)}, this)">

                        Reject

                    </button>

                </div>

            `).join("");

        } catch (error) {

            container.innerHTML = "";

            showDocumentMessage(
                error.message,
                "error"
            );

        } finally {

            refreshButton.disabled = false;

        }

    }


    // VIEW DOCUMENT
    function viewDocument(id) {

        if (!Number.isSafeInteger(id) || id <= 0) {
            showDocumentMessage(
                "Invalid document ID.",
                "error"
            );
            return;
        }

        const url =
            ID_DOCUMENT_API + "/manager/" + id + "/file";

        const newWindow = window.open(
            url,
            "_blank"
        );

        if (!newWindow) {
            showDocumentMessage(
                "Please allow pop-ups to view the document.",
                "error"
            );
        }

    }


    // APPROVE DOCUMENT
    async function approveDocument(id, button) {

        if (!confirm(
            "Approve this document and activate the account?"
        )) {
            return;
        }

        await updateDocument(
            id,
            "approve",
            {},
            button
        );

    }


    // REJECT DOCUMENT
    async function rejectDocument(id, button) {

        const reason = prompt(
            "Enter the reason for rejecting this document:"
        );

        if (reason === null) {
            return;
        }

        if (!reason.trim()) {

            showDocumentMessage(
                "A rejection reason is required.",
                "error"
            );

            return;
        }

        await updateDocument(
            id,
            "reject",
            {
                reason: reason.trim()
            },
            button
        );

    }


    // APPROVE / REJECT API REQUEST
    async function updateDocument(
        id,
        action,
        body,
        button
    ) {

        if (!Number.isSafeInteger(id) || id <= 0) {
            showDocumentMessage(
                "Invalid document ID.",
                "error"
            );
            return;
        }

        const card = button.closest(".document-card");

        const buttons = card
            ? card.querySelectorAll("button")
            : [];

        buttons.forEach(item => item.disabled = true);

        clearDocumentMessage();

        try {

            const response = await fetch(
                ID_DOCUMENT_API + "/manager/" + id + "/" + action,
                {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "X-CSRF-TOKEN": CSRF_TOKEN
                    },
                    credentials: "same-origin",
                    body: JSON.stringify(body)
                }
            );

            const result = await readApiResponse(response);

            // Refresh the pending list first.
            await loadPendingDocuments();

            // Display the exact message returned by the backend.
            showDocumentMessage(
                result.message || "Action completed successfully.",
                "success"
            );

        } catch (error) {

            showDocumentMessage(
                error.message || "Unable to process the document.",
                "error"
            );

            buttons.forEach(item => item.disabled = false);

        }

    }




    // ---------------------------------------------------------
    // CUSTOMER ADDRESS CHANGE REVIEW
    // ---------------------------------------------------------

    async function loadPendingAddressRequests() {
        const container =
            document.getElementById("pendingAddressRequestsContainer");
        const refreshButton =
            document.getElementById("refreshAddressRequestsButton");

        refreshButton.disabled = true;
        container.innerHTML = "<p>Loading address change requests...</p>";

        try {
            const response = await fetch(
                ID_DOCUMENT_API + "/manager/address-change/pending",
                { method: "GET", credentials: "same-origin" }
            );

            const requests = await readApiResponse(response);

            if (!Array.isArray(requests) || requests.length === 0) {
                container.innerHTML =
                    '<div class="empty-message">No pending address change requests.</div>';
                return;
            }

            container.innerHTML = requests.map(item => `
                <div class="document-card" id="address-request-${Number(item.id)}">
                    <h3>${escapeHtml(item.customerName)} — Customer #${escapeHtml(item.customerId)}</h3>
                    <p><strong>Current Address:</strong> ${escapeHtml(item.currentAddress || "-")}</p>
                    <p><strong>Requested Address:</strong> ${escapeHtml(item.requestedAddress)}</p>
                    <p><strong>Proof:</strong> ${escapeHtml(item.proofFileName)}</p>
                    <p><strong>Submitted:</strong> ${escapeHtml(item.createdAt || "-")}</p>
                    <p><strong>Status:</strong> PENDING</p>

                    <button type="button"
                            onclick="viewAddressProof(${Number(item.id)})">
                        View Address Proof
                    </button>
                    <button type="button" class="approve"
                            onclick="reviewAddressRequest(${Number(item.id)}, 'approve', this)">
                        Approve Address
                    </button>
                    <button type="button" class="reject"
                            onclick="reviewAddressRequest(${Number(item.id)}, 'reject', this)">
                        Reject Request
                    </button>
                </div>
            `).join("");
        } catch (error) {
            container.innerHTML = "";
            showAddressRequestMessage(error.message, "error");
        } finally {
            refreshButton.disabled = false;
        }
    }

    function showAddressRequestMessage(message, type) {
        const element = document.getElementById("addressRequestMessage");
        element.textContent = message;
        element.className = "message " + type;
        element.style.display = "block";
    }

    function viewAddressProof(id) {
        if (!Number.isSafeInteger(id) || id <= 0) {
            showAddressRequestMessage("Invalid address request ID.", "error");
            return;
        }

        const opened = window.open(
            ID_DOCUMENT_API + "/manager/address-change/" + id + "/proof",
            "_blank"
        );

        if (!opened) {
            showAddressRequestMessage(
                "Allow pop-ups to view the address proof document.",
                "error"
            );
        }
    }

    async function reviewAddressRequest(id, action, button) {
        let body = {};

        if (action === "approve") {
            if (!confirm("Approve this address change? The customer's address will be updated.")) {
                return;
            }
        } else {
            const reason = prompt("Enter the reason for rejecting this address request:");
            if (reason === null) return;

            if (!reason.trim()) {
                showAddressRequestMessage("A rejection reason is required.", "error");
                return;
            }
            body.reason = reason.trim();
        }

        const card = button.closest(".document-card");
        const buttons = card ? card.querySelectorAll("button") : [];
        buttons.forEach(item => item.disabled = true);

        try {
            const response = await fetch(
                ID_DOCUMENT_API + "/manager/address-change/" + id + "/" + action,
                {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "X-CSRF-TOKEN": CSRF_TOKEN
                    },
                    credentials: "same-origin",
                    body: JSON.stringify(body)
                }
            );

            const result = await readApiResponse(response);
            await loadPendingAddressRequests();
            showAddressRequestMessage(
                result.message || "Address request reviewed.",
                "success"
            );
        } catch (error) {
            showAddressRequestMessage(error.message, "error");
            buttons.forEach(item => item.disabled = false);
        }
    }

    // LOAD DOCUMENTS AND ADDRESS REQUESTS WHEN DASHBOARD OPENS
    document.addEventListener("DOMContentLoaded", () => {
        loadPendingDocuments();
        loadPendingAddressRequests();
    });

