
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


<script src="<%= request.getContextPath() %>/js/pages/admin-dashboard.js" data-context-path="<%= request.getContextPath() %>"></script>

<script src="${pageContext.request.contextPath}/js/wd-security.js"
        data-context-path="${pageContext.request.contextPath}"></script>
<script src="${pageContext.request.contextPath}/js/wd-scheduler.js"
        data-context-path="${pageContext.request.contextPath}"></script>

</body>
</html>
