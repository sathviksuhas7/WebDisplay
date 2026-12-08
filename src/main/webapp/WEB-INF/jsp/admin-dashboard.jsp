
<%@ page contentType="text/html;charset=UTF-8" language="java" %>
<!DOCTYPE html>
<html>
<head>
    <title>Admin Dashboard</title>
    <meta name="csrf-token" content="${sessionScope.csrfToken}">

    <style>
        * {
            box-sizing: border-box;
            font-family: Arial, sans-serif;
        }

        body {
            margin: 0;
            background: #f4f6f9;
            color: #222;
        }

        header {
            background: #172b4d;
            color: white;
            padding: 20px 35px;
            display: flex;
            justify-content: space-between;
            align-items: center;
        }

        header h2 {
            margin: 0;
        }

        header a {
            color: white;
            text-decoration: none;
            background: #d9534f;
            padding: 9px 16px;
            border-radius: 5px;
        }

        .container {
            max-width: 1250px;
            margin: 30px auto;
            padding: 0 20px;
        }

        .card {
            background: white;
            padding: 25px;
            margin-bottom: 25px;
            border-radius: 8px;
            box-shadow: 0 2px 8px rgba(0,0,0,0.07);
        }

        h3 {
            margin-top: 0;
            color: #172b4d;
        }

        .form-grid {
            display: grid;
            grid-template-columns: repeat(2, 1fr);
            gap: 15px;
        }

        input, select {
            width: 100%;
            padding: 11px;
            border: 1px solid #ccc;
            border-radius: 5px;
            background: white;
        }

        button {
            padding: 10px 16px;
            border: none;
            border-radius: 5px;
            cursor: pointer;
            background: #172b4d;
            color: white;
            margin-top: 15px;
        }

        button:hover {
            opacity: 0.9;
        }

        .edit-btn {
            background: #2874a6;
            margin: 0;
        }

        .secondary {
            background: #6c757d;
        }

        .message {
            display: none;
            margin-top: 15px;
            padding: 10px;
            border-radius: 5px;
        }

        .success {
            display: block;
            background: #d4edda;
            color: #155724;
        }

        .error {
            display: block;
            background: #f8d7da;
            color: #721c24;
        }

        table {
            width: 100%;
            border-collapse: collapse;
            margin-top: 15px;
        }

        th, td {
            padding: 12px;
            border-bottom: 1px solid #ddd;
            text-align: left;
            white-space: nowrap;
        }

        th {
            background: #edf1f7;
        }

        .table-wrapper {
            overflow-x: auto;
        }

        .filter-grid {
            display: grid;
            grid-template-columns: 2fr 1fr;
            gap: 15px;
            margin-top: 15px;
        }

        .audit-filters {
            display: grid;
            grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
            gap: 12px;
            margin-top: 18px;
        }

        .audit-filters input,
        .audit-filters select {
            min-width: 0;
        }

        #auditTableBody td {
            white-space: normal;
            vertical-align: top;
        }

        #auditTableBody td:nth-child(5) {
            min-width: 220px;
            max-width: 350px;
            overflow-wrap: anywhere;
        }

        #auditPageInfo {
            display: inline-block;
            font-size: 14px;
        }

        @media(max-width: 650px) {
            .form-grid,
            .filter-grid {
                grid-template-columns: 1fr;
            }

            header {
                padding: 15px;
            }
        }
            /* Upload security */
        #uploadSecuritySection table { table-layout: fixed; width: 100%; }
        #uploadSecuritySection td { white-space: normal; overflow-wrap: anywhere; vertical-align: top; }
        #uploadSecuritySection th:nth-child(1) { width: 17%; } #uploadSecuritySection th:nth-child(2) { width: 11%; }
        #uploadSecuritySection th:nth-child(3) { width: 15%; } #uploadSecuritySection th:nth-child(4) { width: 22%; }
        #uploadSecuritySection th:nth-child(6) { width: 9%; }
        .verdict-badge { display:inline-block; padding:3px 9px; border-radius:999px; font-size:12px; font-weight:700; }
        .verdict-MALICIOUS { background:#fee2e2; color:#991b1b; }
        .verdict-SUSPICIOUS { background:#fef3c7; color:#92400e; }
        .verdict-INVALID { background:#e2e8f0; color:#334155; }
        .upload-incident-detail { margin-top:16px; padding:16px; border:1px solid #cbd5e1; border-radius:10px; background:#f8fafc; }
        .upload-incident-detail h4 { margin:0 0 8px; }
        .upload-incident-detail dl { display:grid; grid-template-columns:max-content 1fr; gap:4px 14px; margin:0 0 12px; }
        .upload-incident-detail dt { font-weight:700; color:#475569; }
        .upload-incident-detail dd { margin:0; word-break:break-all; }
        .finding { border-left:4px solid #94a3b8; padding:8px 12px; margin:8px 0; background:#fff; border-radius:6px; }
        .finding.MALICIOUS { border-color:#dc2626; }
        .finding.SUSPICIOUS { border-color:#d97706; }
        .finding code, .evidence { font-family:Menlo, Consolas, monospace; font-size:12px; }
        .evidence { display:block; margin-top:6px; padding:6px 8px; background:#0f172a; color:#e2e8f0; border-radius:6px;
                    white-space:pre-wrap; word-break:break-all; }
        html.dark-theme .upload-incident-detail { background:#131c2e !important; border-color:#2c3b55 !important; }
        html.dark-theme .finding { background:#1a2539 !important; }
        html.dark-theme .verdict-MALICIOUS { background:#3a1418; color:#fca5a5; }
        html.dark-theme .verdict-SUSPICIOUS { background:#3a2a0c; color:#fcd34d; }
        html.dark-theme .verdict-INVALID { background:#22304a; color:#c5d3e8; }
</style>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/site-theme.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/wd-security.css">
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/numeric-inputs.css">
    <script src="${pageContext.request.contextPath}/js/site-theme.js" data-context-path="${pageContext.request.contextPath}"></script>
    <script src="${pageContext.request.contextPath}/js/numeric-inputs.js" defer></script>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/dashboard-nav.css">
    <script src="${pageContext.request.contextPath}/js/dashboard-nav.js" defer></script>
    <script src="${pageContext.request.contextPath}/js/session-guard.js" data-context-path="${pageContext.request.contextPath}"></script>
    <link rel="stylesheet" href="${pageContext.request.contextPath}/css/password-toggle.css">
    <script src="${pageContext.request.contextPath}/js/password-toggle.js" defer></script>
</head>

<body data-dashboard="admin">

<header>
    <h2>Admin Dashboard</h2>

    <form action="<%= request.getContextPath() %>/logout"
          method="post"
          style="display:inline;">

        <input type="hidden"
               name="csrfToken"
               value="${sessionScope.csrfToken}">

        <button type="submit"
                style="background:#dc2626; color:white; padding:10px 18px;
                       border:0; border-radius:7px; cursor:pointer;">
            Logout
        </button>
    </form>
</header>

<div class="container">

    <!-- INCIDENT BANNER: open attack alerts / Emergency Mode, refreshed every 30 seconds -->
    <div id="incidentBanner" class="wd-alert" role="alert" hidden></div>

    <!-- SITE-WIDE THEME SETTINGS -->
    <div class="card" id="siteThemeSettings">
        <h3>Site-Wide Appearance</h3>
        <p>Choose the appearance used across all WebDisplay dashboards.</p>
        <div class="form-grid">
            <select id="siteThemeSelect" aria-label="Site theme">
                <option value="LIGHT">Light Theme</option>
                <option value="DARK">Dark Theme</option>
            </select>
            <button type="button" id="saveSiteThemeButton">Save Theme</button>
        </div>
        <p id="siteThemeMessage" class="message" role="status" aria-live="polite"></p>
    </div>

    <!-- TRANSFER LIMITS AND SIGN-IN SECURITY -->
    <div class="card" id="securitySettingsSection">
        <h3>Transfer Limits &amp; Sign-in Security</h3>
        <p>Applies to every customer immediately. Changes are recorded in the audit history.</p>
        <div class="wd-settings-grid">
            <div><label for="sec_perTransferLimit">Maximum per transfer (₹)</label>
                <input id="sec_perTransferLimit" inputmode="decimal">
                <p class="wd-small">A single transfer above this is refused.</p></div>
            <div><label for="sec_dailyLimit">Maximum per day (₹)</label>
                <input id="sec_dailyLimit" inputmode="decimal">
                <p class="wd-small">Total sent from one account per calendar day.</p></div>
            <div><label for="sec_otpThreshold">One-time code from (₹)</label>
                <input id="sec_otpThreshold" inputmode="decimal">
                <p class="wd-small">A code is also always needed for a first transfer to someone.</p></div>
            <div><label for="sec_reviewThreshold">Staff review from (₹)</label>
                <input id="sec_reviewThreshold" inputmode="decimal">
                <p class="wd-small">Transfers at or above this go to the Bank Manager's review queue.</p></div>
            <div><label for="sec_loginMaxAttempts">Failed sign-ins before lock</label>
                <input id="sec_loginMaxAttempts" inputmode="numeric">
                <p class="wd-small">3 to 20, counted within 15 minutes.</p></div>
            <div><label for="sec_loginLockMinutes">First lock duration (minutes)</label>
                <input id="sec_loginLockMinutes" inputmode="numeric">
                <p class="wd-small">Doubles for each further lock in a row, up to 24 hours.</p></div>
        </div>
        <button type="button" id="saveSecuritySettings">Save security settings</button>
        <p id="securitySettingsMessage" class="wd-msg" role="status"></p>
    </div>

    <!-- ATTACK ALERTS -->
    <div class="card" id="securityAlertsSection">
        <h3>Attack Alerts</h3>
        <p>Checked every minute: spikes in failed sign-ins, locked usernames, wrong transfer codes, refused transfers,
            blocked uploads, "This wasn't me" reports, rate-limit refusals, and missing backups.</p>
        <div class="wd-inline-form">
            <button type="button" id="alertsShowOpen">Open alerts</button>
            <button type="button" id="alertsShowAll" class="wd-secondary">Last 50</button>
            <button type="button" id="alertsCheckNow" class="wd-secondary">Check now</button>
        </div>
        <p id="alertsMessage" class="wd-msg" role="status"></p>
        <div id="alertsList"></div>
    </div>

    <!-- EMERGENCY SECURITY MODE -->
    <div class="card" id="emergencyModeSection">
        <h3>Emergency Security Mode</h3>
        <p>Turn on only what the attack needs. Signing in, viewing accounts and statements, the Security Center,
            "This wasn't me", Helpdesk and all staff work always keep working. Every change is recorded.</p>
        <div class="wd-switches">
            <label><input type="checkbox" id="em_pauseNewRecipients"> <strong>Pause transfers to new recipients</strong>
                <span class="wd-small">Also pauses adding beneficiaries. Payments to people paid before still work.</span></label>
            <label><input type="checkbox" id="em_otpAllTransfers"> <strong>One-time code for every transfer</strong>
                <span class="wd-small">Even small transfers to known recipients.</span></label>
            <label><input type="checkbox" id="em_strictLogin"> <strong>Strict sign-in</strong>
                <span class="wd-small">Lock after 3 wrong passwords (first lock at least 15 minutes) and half the sign-in rate limit.</span></label>
            <label><input type="checkbox" id="em_pauseAllTransfers"> <strong>Pause ALL transfers</strong>
                <span class="wd-small">Strongest option: no money can be sent until this is turned off.</span></label>
        </div>
        <label for="em_customerNotice" class="wd-label">Notice shown to customers while any switch is on</label>
        <input id="em_customerNotice" maxlength="250" class="wd-wide-input"
               placeholder="For your security, some services are temporarily restricted. Your money is safe.">
        <div class="wd-inline-form">
            <button type="button" id="saveEmergencyMode">Apply</button>
            <button type="button" id="emergencyAllOff" class="wd-secondary">Back to normal (all off)</button>
        </div>
        <p id="emergencyMessage" class="wd-msg" role="status"></p>
    </div>

    <!-- KICK OUT AND BLOCK -->
    <div class="card" id="accessControlSection">
        <h3>Sign Out &amp; Block</h3>
        <p>Takes effect on the attacker's next request. Unblock only after confirming the person's identity.</p>
        <h4>Sign out</h4>
        <div class="wd-inline-form">
            <input id="ac_signOutUsername" placeholder="Username" maxlength="100">
            <button type="button" id="ac_signOutUser">Sign out this user</button>
            <button type="button" id="ac_signOutEveryone" class="wd-danger">Sign out everyone</button>
        </div>
        <h4>Block an account</h4>
        <div class="wd-inline-form">
            <input id="ac_blockUsername" placeholder="Username" maxlength="100">
            <input id="ac_blockUserMinutes" placeholder="Minutes (e.g. 60)" inputmode="numeric" maxlength="5">
            <input id="ac_blockUserReason" placeholder="Reason" maxlength="250">
            <button type="button" id="ac_blockUser">Block account</button>
        </div>
        <h4>Block an IP address</h4>
        <div class="wd-inline-form">
            <input id="ac_blockIp" placeholder="IP address, e.g. 203.0.113.7" maxlength="45">
            <input id="ac_blockIpMinutes" placeholder="Minutes (e.g. 60)" inputmode="numeric" maxlength="5">
            <input id="ac_blockIpReason" placeholder="Reason" maxlength="250">
            <button type="button" id="ac_blockIpButton">Block IP</button>
        </div>
        <p id="accessControlMessage" class="wd-msg" role="status"></p>
        <div id="blocksList"></div>
    </div>

    <!-- BACKUP STATUS -->
    <div class="card" id="backupStatusSection">
        <h3>Backups</h3>
        <p>Encrypted backups are made by <code>ops/backup.sh</code> (scheduled with cron) and restored with
            <code>ops/restore.sh</code>. See <code>docs/INCIDENT-RUNBOOK.md</code>.</p>
        <div id="backupStatus" class="wd-small">Loading...</div>
    </div>

    <!-- JOB SCHEDULER: admins schedule jobs without code changes -->
    <div class="card" id="jobSchedulerSection">
        <h3>Job Scheduler</h3>
        <p>Choose a job, set when it runs, and save. What each job does is fixed in code; here you only decide
            when it runs and with which details. Changes take effect within 10 seconds, with no restart.</p>

        <div class="wd-sched-form">
            <input type="hidden" id="js_id">
            <div class="wd-sched-row">
                <label for="js_name" class="wd-label">Name</label>
                <input id="js_name" maxlength="100" placeholder="e.g. Nightly transaction report">
            </div>
            <div class="wd-sched-row">
                <label for="js_type" class="wd-label">Job</label>
                <select id="js_type"></select>
                <span id="js_typeHelp" class="wd-small"></span>
            </div>
            <div id="js_params"></div>
            <div class="wd-sched-row">
                <label for="js_scheduleType" class="wd-label">When</label>
                <select id="js_scheduleType">
                    <option value="DAILY">Every day at</option>
                    <option value="ONCE">Once, on</option>
                    <option value="EVERY_MINUTES">Every N minutes</option>
                </select>
                <input id="js_timeOfDay" type="time" value="01:00" aria-label="Time of day">
                <input id="js_runAt" type="datetime-local" aria-label="Date and time" hidden>
                <input id="js_interval" inputmode="numeric" maxlength="4" placeholder="Minutes (1-1440)" aria-label="Every how many minutes" hidden>
            </div>
            <div class="wd-inline-form">
                <button type="button" id="js_save">Save job</button>
                <button type="button" id="js_cancelEdit" class="wd-secondary" hidden>Cancel editing</button>
            </div>
            <p id="js_message" class="wd-msg" role="status"></p>
        </div>

        <h4>Jobs <span id="js_server" class="wd-small"></span></h4>
        <div id="js_jobs" class="wd-small">Loading...</div>

        <h4>Run history <span id="js_historyFor" class="wd-small">(all jobs, latest 50)</span>
            <button type="button" id="js_historyAll" class="wd-secondary" hidden>Show all jobs</button></h4>
        <div id="js_runs" class="wd-small">Loading...</div>
    </div>

    <!-- LOCKED SIGN-INS -->
    <div class="card" id="lockedLoginsSection">
        <h3>Locked Sign-ins</h3>
        <p>Usernames paused after repeated failed sign-ins. Unknown usernames appear too (so attackers cannot tell
            which usernames exist). Unlock only after confirming the person's identity.</p>
        <button type="button" id="refreshLockedLogins" class="wd-secondary">Refresh</button>
        <p id="lockedLoginsMessage" class="wd-msg" role="status"></p>
        <div id="lockedLoginsList"></div>
    </div>

    <!-- CREATE STAFF -->
    <div class="card">

        <h3>Create Staff Account</h3>

        <form id="staffForm">

            <div class="form-grid">

                <input type="text"
                       id="employeeName"
                       placeholder="Employee Name"
                       required>

                <input type="text"
                       id="username"
                       placeholder="Username"
                       required>

                <input type="email"
                       id="email"
                       placeholder="Email">

                <input type="password"
                       id="password"
                       placeholder="Password"
                       required>

                <select id="role" required>
                    <option value="">Select Staff Role</option>
                    <option value="EMPLOYEE">Employee</option>
                    <option value="HELPDESK">Helpdesk</option>
                    <option value="BANK_MANAGER">Bank Manager</option>
                </select>

                <!-- NEW: EMPLOYEE TYPE -->
                <select id="employeeType" required>
                    <option value="">Select Employee Type</option>
                    <option value="PRIVATE">Private Employee</option>
                    <option value="DEPARTMENT">Department Employee</option>
                </select>

                <input type="text"
                       id="department"
                       placeholder="Department">

                <input type="text"
                       id="designation"
                       placeholder="Designation">

                <input type="tel" inputmode="numeric" maxlength="10"
                       pattern="[6-9][0-9]{9}"
                       oninput="this.value=this.value.replace(/[^0-9]/g,'').slice(0,10)"
                       id="phone" placeholder="Phone Number">

            </div>

            <button type="submit">Create Staff Account</button>

            <div id="formMessage" class="message"></div>

        </form>

    </div>


    <!-- STAFF MANAGEMENT -->
    <div class="card">

        <h3>Staff Management</h3>

        <div class="filter-grid">

            <input type="text"
                   id="staffSearch"
                   placeholder="Search by employee name or username"
                   oninput="filterStaff()">

            <select id="staffRoleFilter"
                    onchange="filterStaff()">

                <option value="">All Roles</option>
                <option value="EMPLOYEE">Employee</option>
                <option value="HELPDESK">Helpdesk</option>
                <option value="BANK_MANAGER">Bank Manager</option>

            </select>

        </div>

        <button type="button" onclick="loadStaff()">
            Refresh Staff List
        </button>

        <button type="button"
                class="secondary"
                onclick="clearStaffFilters()">
            Clear Filters
        </button>

        <div id="staffMessage" class="message"></div>

        <div id="staffTableContainer" style="display:none;">

            <div class="table-wrapper">

                <table>

                    <thead>
                    <tr>
                        <th>Employee ID</th>
                        <th>Name</th>
                        <th>Username</th>
                        <th>Email</th>
                        <th>Role</th>
                        <th>Employee Type</th>
                        <th>Department</th>
                        <th>Designation</th>
                        <th>Phone</th>
                        <th>Action</th>
                    </tr>
                    </thead>

                    <tbody id="staffTableBody"></tbody>

                </table>

            </div>

        </div>

    </div>



    <!-- EDIT STAFF -->
    <div class="card" id="editCard" style="display:none;">

        <h3>Edit Staff Details</h3>

        <form id="editStaffForm">

            <input type="hidden" id="editEmployeeId">

            <div class="form-grid">

                <input type="text"
                       id="editEmployeeName"
                       placeholder="Employee Name"
                       required>

                <input type="text"
                       id="editDepartment"
                       placeholder="Department">

                <input type="text"
                       id="editDesignation"
                       placeholder="Designation">

                <input type="tel" inputmode="numeric" maxlength="10"
                       pattern="[6-9][0-9]{9}"
                       oninput="this.value=this.value.replace(/[^0-9]/g,'').slice(0,10)"
                       id="editPhone" placeholder="Phone Number">

                <select id="editRole" required>
                    <option value="EMPLOYEE">Employee</option>
                    <option value="HELPDESK">Helpdesk</option>
                    <option value="BANK_MANAGER">Bank Manager</option>
                </select>

                <!-- NEW: EDIT EMPLOYEE TYPE -->
                <select id="editEmployeeType" required>
                    <option value="PRIVATE">Private Employee</option>
                    <option value="DEPARTMENT">Department Employee</option>
                </select>

            </div>

            <button type="submit">Save Changes</button>

            <button type="button"
                    class="secondary"
                    onclick="closeEditForm()">
                Cancel
            </button>

            <div id="editMessage" class="message"></div>

        </form>

    </div>

    <!-- AUDIT HISTORY -->
    <div class="card">

        <h3>Audit History</h3>
        <p>View and filter user login, logout and session activities.</p>

        <div class="audit-filters">

            <input type="text"
                   id="auditUsername"
                   placeholder="Search username">

            <select id="auditRole">
                <option value="">All Roles</option>
                <option value="ADMIN">Admin</option>
                <option value="EMPLOYEE">Employee</option>
                <option value="CUSTOMER">Customer</option>
                <option value="HELPDESK">Helpdesk</option>
                <option value="BANK_MANAGER">Bank Manager</option>
            </select>

            <select id="auditAction">
                <option value="">All Activities</option>
                <option value="LOGIN">Login</option>
                <option value="LOGOUT">Logout</option>
                <option value="FAILED_LOGIN">Failed Login</option>
                <option value="SESSION_REPLACED">Session Replaced</option>
                <option value="UPLOAD_BLOCKED_MALICIOUS">Upload blocked - malicious</option>
                <option value="UPLOAD_BLOCKED_SUSPICIOUS">Upload blocked - suspicious</option>
                <option value="UPLOAD_REJECTED_INVALID">Upload rejected - invalid</option>
                <option value="UPLOAD_REJECTED_TOO_LARGE">Upload rejected - too large</option>
                <option value="UPLOAD_ABUSE_LOCKOUT">Upload lockout</option>
            </select>

            <input type="datetime-local" id="auditFromDate"
                   title="From date">

            <input type="datetime-local" id="auditToDate"
                   title="To date">

        </div>

        <button type="button" onclick="loadAuditLogs(0)">
            Apply Filters
        </button>

        <button type="button" class="secondary"
                onclick="clearAuditFilters()">
            Clear Filters
        </button>

        <button type="button" class="secondary"
                onclick="loadAuditLogs(currentAuditPage)">
            Refresh
        </button>

        <div id="auditMessage" class="message"></div>

        <div class="table-wrapper" id="auditTableContainer"
             style="display:none;">

            <table>
                <thead>
                <tr>
                    <th>Date & Time</th>
                    <th>Username</th>
                    <th>Role</th>
                    <th>Activity</th>
                    <th>Details</th>
                    <th>IP Address</th>
                </tr>
                </thead>

                <tbody id="auditTableBody"></tbody>
            </table>

        </div>

        <div id="auditPagination"
             style="display:none; margin-top:15px;">

            <button type="button" class="secondary"
                    id="auditPrevious"
                    onclick="loadAuditLogs(currentAuditPage - 1)">
                Previous
            </button>

            <span id="auditPageInfo"
                  style="margin:0 12px;"></span>

            <button type="button" class="secondary"
                    id="auditNext"
                    onclick="loadAuditLogs(currentAuditPage + 1)">
                Next
            </button>

        </div>

    </div>

    <div class="card" id="uploadSecuritySection">

        <h3>Upload Security</h3>
        <p>Every refused upload, with exactly what was found. Malicious and suspicious
           files are kept encrypted in quarantine on the server (never downloadable here).</p>

        <div class="audit-filters">
            <select id="uploadVerdictFilter" onchange="renderUploadIncidents()">
                <option value="">All results</option>
                <option value="MALICIOUS">Malicious</option>
                <option value="SUSPICIOUS">Suspicious</option>
                <option value="INVALID">Invalid (not an attack)</option>
            </select>
            <input type="text" id="uploadSearch" placeholder="Search user, IP, file, reference"
                   oninput="renderUploadIncidents()">
        </div>
        <button type="button" onclick="loadUploadIncidents()">Refresh</button>

        <div id="uploadIncidentMessage" class="message"></div>

        <div style="overflow-x:auto;">
            <table>
                <thead>
                <tr>
                    <th>Time</th>
                    <th>Result</th>
                    <th>User / IP</th>
                    <th>File (claimed &rarr; actual)</th>
                    <th>What was found</th>
                    <th></th>
                </tr>
                </thead>
                <tbody id="uploadIncidentBody">
                <tr><td colspan="6">Loading...</td></tr>
                </tbody>
            </table>
        </div>

        <div id="uploadIncidentDetail" class="upload-incident-detail" hidden></div>
    </div>

</div>


<script>

    const API = "<%= request.getContextPath() %>/api/admin";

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
</script>

<script src="${pageContext.request.contextPath}/js/wd-security.js"
        data-context-path="${pageContext.request.contextPath}"></script>
<script src="${pageContext.request.contextPath}/js/wd-scheduler.js"
        data-context-path="${pageContext.request.contextPath}"></script>

</body>
</html>
