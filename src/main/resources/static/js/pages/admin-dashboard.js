// Page script for admin-dashboard.jsp. Moved out of the JSP; the context path comes from
// the data-context-path attribute on the <script> tag that loads this file.
var WD_CONTEXT_PATH = (document.currentScript && document.currentScript.getAttribute("data-context-path")) || "";
    const API = WD_CONTEXT_PATH + "/api/admin";

    let allStaff = [];


    // HTML ESCAPING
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


    // DISPLAY MESSAGE
    function showMessage(elementId, message, type) {

        const element = document.getElementById(elementId);

        element.textContent = message;
        element.className = "message " + type;
        element.style.display = "block";

    }


    // API REQUEST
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

        const text = await response.text();

        if (!response.ok) {
            throw new Error(text || "Request failed");
        }

        return text ? JSON.parse(text) : null;

    }


    // CREATE STAFF
    document.getElementById("staffForm")
        .addEventListener("submit", async function(event) {

            event.preventDefault();

            const staff = {

                employeeName: document.getElementById("employeeName").value.trim(),

                username: document.getElementById("username").value.trim(),

                email: document.getElementById("email").value.trim(),

                password: document.getElementById("password").value,

                role: document.getElementById("role").value,

                employeeType: document.getElementById("employeeType").value,

                department: document.getElementById("department").value.trim(),

                designation: document.getElementById("designation").value.trim(),

                phone: document.getElementById("phone").value.trim()

            };


            try {

                await apiRequest(API + "/staff", {

                    method: "POST",

                    body: JSON.stringify(staff)

                });

                showMessage(
                    "formMessage",
                    "Staff account created successfully!",
                    "success"
                );

                this.reset();

                await loadStaff();

            } catch (error) {

                showMessage(
                    "formMessage",
                    error.message,
                    "error"
                );

            }

        });


    // LOAD ALL STAFF
    async function loadStaff(options = {}) {

        const container = document.getElementById("staffTableContainer");

        try {

            allStaff = await apiRequest(API + "/staff");

            filterStaff();
            if (options.preserveMessage) {
                document.getElementById("staffMessage").style.display = "block";
            }

        } catch (error) {

            container.style.display = "none";

            showMessage(
                "staffMessage",
                error.message,
                "error"
            );

        }

    }


    // FILTER STAFF
    function filterStaff() {

        const search = document.getElementById("staffSearch")
            .value.trim().toLowerCase();

        const role = document.getElementById("staffRoleFilter").value;


        const filteredStaff = allStaff.filter(function(staff) {

            const matchesSearch =

                (staff.employeeName || "").toLowerCase().includes(search) ||

                (staff.username || "").toLowerCase().includes(search);

            const matchesRole = !role || staff.role === role;

            return matchesSearch && matchesRole;

        });


        displayStaff(filteredStaff);

    }


    // CLEAR FILTERS
    function clearStaffFilters() {

        document.getElementById("staffSearch").value = "";

        document.getElementById("staffRoleFilter").value = "";

        filterStaff();

    }


    // DISPLAY STAFF TABLE
    function displayStaff(staffList) {

        const container = document.getElementById("staffTableContainer");

        const tbody = document.getElementById("staffTableBody");

        tbody.innerHTML = "";


        if (!staffList || staffList.length === 0) {

            container.style.display = "none";

            showMessage(
                "staffMessage",
                "No matching staff found.",
                "error"
            );

            return;

        }


        staffList.forEach(function(staff) {

            const row = document.createElement("tr");


            row.innerHTML =

                "<td>" + escapeHtml(staff.employeeId) + "</td>" +

                "<td>" + escapeHtml(staff.employeeName) + "</td>" +

                "<td>" + escapeHtml(staff.username) + "</td>" +

                "<td>" + escapeHtml(staff.email) + "</td>" +

                "<td>" + escapeHtml(staff.role) + "</td>" +

                "<td>" + escapeHtml(staff.employeeType || "PRIVATE") + "</td>" +

                "<td>" + escapeHtml(staff.department) + "</td>" +

                "<td>" + escapeHtml(staff.designation) + "</td>" +

                "<td>" + escapeHtml(staff.phone) + "</td>" +

                "<td><button type='button' class='edit-btn'>Edit</button></td>";


            row.querySelector("button").addEventListener("click", function() {

                openEditForm(staff);

            });


            tbody.appendChild(row);

        });


        document.getElementById("staffMessage").style.display = "none";

        container.style.display = "block";

    }


    // OPEN EDIT FORM
    function openEditForm(staff) {

        document.getElementById("editEmployeeId").value = staff.employeeId;

        document.getElementById("editEmployeeName").value = staff.employeeName || "";

        document.getElementById("editDepartment").value = staff.department || "";

        document.getElementById("editDesignation").value = staff.designation || "";

        document.getElementById("editPhone").value = staff.phone || "";

        document.getElementById("editRole").value = staff.role;

        // Load existing employee type; default old records to PRIVATE.
        document.getElementById("editEmployeeType").value =
            staff.employeeType || "PRIVATE";


        document.getElementById("editMessage").style.display = "none";

        document.getElementById("editCard").style.display = "block";


        document.getElementById("editCard").scrollIntoView({
            behavior: "smooth"
        });

    }


    // CLOSE EDIT FORM
    function closeEditForm() {

        document.getElementById("editCard").style.display = "none";

        document.getElementById("editStaffForm").reset();

    }


    // UPDATE STAFF
    document.getElementById("editStaffForm")
        .addEventListener("submit", async function(event) {
            event.preventDefault();

            const employeeId = document.getElementById("editEmployeeId").value;
            const form = this;
            const saveButton = form.querySelector('button[type="submit"]');
            const originalLabel = saveButton.textContent;
            const updatedStaff = {
                employeeName: document.getElementById("editEmployeeName").value.trim(),
                department: document.getElementById("editDepartment").value.trim(),
                designation: document.getElementById("editDesignation").value.trim(),
                phone: document.getElementById("editPhone").value.trim(),
                role: document.getElementById("editRole").value,
                employeeType: document.getElementById("editEmployeeType").value
            };

            saveButton.disabled = true;
            saveButton.textContent = "Saving...";

            try {
                await apiRequest(API + "/staff/" + employeeId, {
                    method: "PUT",
                    body: JSON.stringify(updatedStaff)
                });

                closeEditForm();
                await loadStaff({ preserveMessage: true });
                showMessage("staffMessage", "Staff details updated successfully.", "success");
            } catch (error) {
                showMessage("editMessage", "Unable to update staff details: " + error.message, "error");
            } finally {
                saveButton.disabled = false;
                saveButton.textContent = originalLabel;
            }
        });


    // AUDIT HISTORY

    let currentAuditPage = 0;

    async function loadAuditLogs(page) {

        const message = document.getElementById("auditMessage");
        const tableContainer = document.getElementById("auditTableContainer");
        const pagination = document.getElementById("auditPagination");

        const username = document.getElementById("auditUsername").value.trim();
        const role = document.getElementById("auditRole").value;
        const action = document.getElementById("auditAction").value;
        const fromDate = document.getElementById("auditFromDate").value;
        const toDate = document.getElementById("auditToDate").value;

        if (fromDate && toDate && fromDate > toDate) {
            showMessage(
                "auditMessage",
                "From date cannot be later than To date.",
                "error"
            );
            return;
        }

        const params = new URLSearchParams();

        if (username) params.append("username", username);
        if (role) params.append("role", role);
        if (action) params.append("action", action);
        if (fromDate) params.append("fromDate", fromDate);
        if (toDate) params.append("toDate", toDate);

        params.append("page", page);
        params.append("size", 20);

        try {

            message.style.display = "none";

            const result = await apiRequest(
                API + "/audit-logs?" + params.toString()
            );

            currentAuditPage = result.number || 0;

            const tbody = document.getElementById("auditTableBody");
            tbody.innerHTML = "";

            if (!result.content || result.content.length === 0) {

                tableContainer.style.display = "none";
                pagination.style.display = "none";

                showMessage(
                    "auditMessage",
                    "No audit records found.",
                    "error"
                );

                return;
            }

            result.content.forEach(function(log) {

                const row = document.createElement("tr");

                const dateTime = log.createdAt
                    ? log.createdAt.replace("T", " ")
                    : "-";

                row.innerHTML =
                    "<td>" + escapeHtml(dateTime) + "</td>" +
                    "<td>" + escapeHtml(log.username) + "</td>" +
                    "<td>" + escapeHtml(log.role || "-") + "</td>" +
                    "<td>" + escapeHtml(log.action) + "</td>" +
                    "<td>" + escapeHtml(log.details || "-") + "</td>" +
                    "<td>" + escapeHtml(log.ipAddress || "-") + "</td>";

                tbody.appendChild(row);
            });

            tableContainer.style.display = "block";
            pagination.style.display = "block";

            const totalPages = result.totalPages || 0;
            const currentPage = result.number || 0;

            document.getElementById("auditPageInfo").textContent =
                "Page " + (totalPages === 0 ? 0 : currentPage + 1) +
                " of " + totalPages +
                " | Total records: " + result.totalElements;

            document.getElementById("auditPrevious").disabled =
                currentPage <= 0;

            document.getElementById("auditNext").disabled =
                currentPage >= totalPages - 1;

        } catch (error) {

            tableContainer.style.display = "none";
            pagination.style.display = "none";

            showMessage(
                "auditMessage",
                "Unable to load audit history: " + error.message,
                "error"
            );
        }
    }


    function clearAuditFilters() {

        document.getElementById("auditUsername").value = "";
        document.getElementById("auditRole").value = "";
        document.getElementById("auditAction").value = "";
        document.getElementById("auditFromDate").value = "";
        document.getElementById("auditToDate").value = "";

        loadAuditLogs(0);
    }

    // LOAD DASHBOARD DATA
    window.addEventListener("DOMContentLoaded", function() {
        loadStaff();
        loadAuditLogs(0);
    });


    // ================= UPLOAD SECURITY =================
    let uploadIncidents = [];

    async function loadUploadIncidents() {
        const body = document.getElementById("uploadIncidentBody");
        const message = document.getElementById("uploadIncidentMessage");
        message.textContent = "";
        message.className = "message";
        try {
            uploadIncidents = await apiRequest(API + "/upload-incidents?limit=200") || [];
            renderUploadIncidents();
        } catch (error) {
            body.innerHTML = "";
            message.textContent = "Could not load upload incidents.";
            message.className = "message error";
            message.style.display = "block";
        }
    }

    function renderUploadIncidents() {
        const body = document.getElementById("uploadIncidentBody");
        const verdict = document.getElementById("uploadVerdictFilter").value;
        const term = document.getElementById("uploadSearch").value.trim().toLowerCase();
        const rows = uploadIncidents.filter(function (i) {
            if (verdict && i.verdict !== verdict) return false;
            if (!term) return true;
            return [i.reference, i.username, i.ipAddress, i.fileName, i.actualType]
                .some(function (v) { return String(v || "").toLowerCase().includes(term); });
        });
        if (!rows.length) {
            body.innerHTML = "<tr><td colspan=\"6\">No refused uploads" + (uploadIncidents.length ? " match the filter." : " yet.") + "</td></tr>";
            return;
        }
        body.innerHTML = rows.map(function (i) {
            const found = (i.findings || []).filter(function (f) { return f.blocking; })
                .map(function (f) { return escapeHtml(f.title); }).join("<br>");
            return "<tr>" +
                "<td>" + escapeHtml(formatIncidentTime(i.time)) + "<br><small>" + escapeHtml(i.reference) + "</small></td>" +
                "<td><span class=\"verdict-badge verdict-" + escapeHtml(i.verdict) + "\">" + escapeHtml(i.verdict) + "</span></td>" +
                "<td>" + escapeHtml(i.username) + (i.role ? " (" + escapeHtml(i.role) + ")" : "") +
                    "<br><small>" + escapeHtml(i.ipAddress) + "</small></td>" +
                "<td>" + escapeHtml(i.fileName) + "<br><small>" + escapeHtml(i.claimedType) + " &rarr; " +
                    escapeHtml(i.actualType) + "</small></td>" +
                "<td>" + found + "</td>" +
                "<td><button type=\"button\" class=\"secondary\" data-ref=\"" + escapeHtml(i.reference) +
                    "\" onclick=\"showUploadIncident(this.dataset.ref)\">Details</button></td>" +
                "</tr>";
        }).join("");
    }

    function formatIncidentTime(value) {
        if (!value) return "";
        const d = new Date(value);
        return isNaN(d) ? value : d.toLocaleString();
    }

    function showUploadIncident(reference) {
        const i = uploadIncidents.find(function (x) { return x.reference === reference; });
        const panel = document.getElementById("uploadIncidentDetail");
        if (!i) return;
        const field = function (label, value) {
            return "<dt>" + escapeHtml(label) + "</dt><dd>" + escapeHtml(value == null ? "-" : value) + "</dd>";
        };
        const findings = (i.findings || []).map(function (f) {
            return "<div class=\"finding " + escapeHtml(f.level) + "\">" +
                "<strong>" + escapeHtml(f.title) + "</strong> " +
                "<span class=\"verdict-badge verdict-" + escapeHtml(f.level) + "\">" +
                    escapeHtml(f.blocking ? f.level : "NOTE") + "</span> <code>" + escapeHtml(f.code) + "</code>" +
                "<div>" + escapeHtml(f.detail) + "</div>" +
                (f.evidence ? "<span class=\"evidence\">" + escapeHtml(f.evidence) + "</span>" : "") +
                "</div>";
        }).join("");
        const attachments = (i.embeddedFiles || []).map(function (e) {
            return escapeHtml(e.name) + " (" + escapeHtml(e.actualType) + ", " + escapeHtml(e.sizeBytes) + " bytes)";
        }).join("<br>");
        panel.innerHTML =
            "<h4>" + escapeHtml(i.reference) + " &mdash; " + escapeHtml(i.verdict) + "</h4>" +
            "<dl>" +
            field("Time", formatIncidentTime(i.time)) +
            field("Where", i.purpose) +
            field("User", (i.username || "") + (i.role ? " (" + i.role + ", id " + i.userId + ")" : "")) +
            field("IP address", i.ipAddress + (i.forwardedFor ? " (forwarded for " + i.forwardedFor + ")" : "")) +
            field("Browser / tool", i.userAgent) +
            field("Request", i.requestPath) +
            field("File name", i.fileName) +
            field("Sent as", i.declaredContentType) +
            field("Size", i.sizeBytes + " bytes") +
            field("SHA-256", i.sha256) +
            field("Claimed type", i.claimedType) +
            field("Actual type", i.actualType) +
            field("Antivirus", i.antivirus) +
            field("Quarantine", i.quarantine) +
            "</dl>" +
            (attachments ? "<p><strong>Files inside the upload:</strong><br>" + attachments + "</p>" : "") +
            "<h4>Findings</h4>" + findings;
        panel.hidden = false;
        panel.scrollIntoView({ behavior: "smooth", block: "start" });
    }

    document.addEventListener("wd:tabchange", function (event) {
        if (event.detail && event.detail.tab === "upload-security") loadUploadIncidents();
    });
    document.addEventListener("DOMContentLoaded", function () {
        if (window.WDNav && window.WDNav.current && window.WDNav.current() === "upload-security") loadUploadIncidents();
    });
