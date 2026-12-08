/*
 * Admin "Job Scheduler" tab: create / edit / pause / resume / delete / run jobs
 * and see their run history. Everything from the server is escaped before it
 * is put into the page. Loaded with data-context-path like the other scripts.
 */
(function () {
    "use strict";

    var script = document.currentScript;
    var CTX = (script && script.getAttribute("data-context-path")) || "";
    var API = CTX + "/api/admin/scheduler";

    var types = [];
    var jobs = [];
    var historyJobId = null;

    function $(id) { return document.getElementById(id); }

    function esc(value) {
        return String(value == null ? "" : value).replace(/[&<>"']/g, function (c) {
            return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
        });
    }

    function csrf() {
        var m = document.querySelector('meta[name="csrf-token"]');
        return m ? m.content : "";
    }

    async function call(url, options) {
        options = options || {};
        var headers = {};
        if (options.body) headers["Content-Type"] = "application/json";
        if (options.method && options.method !== "GET") headers["X-CSRF-TOKEN"] = csrf();
        var response = await fetch(url, Object.assign({}, options, { credentials: "same-origin", headers: headers }));
        var text = await response.text();
        var data = null;
        try { data = text ? JSON.parse(text) : null; } catch (e) { data = text; }
        return { status: response.status, ok: response.ok, data: data };
    }

    function errorText(res) {
        if (res.status === 401) return "Your session has expired. Please sign in again.";
        if (res.data && typeof res.data === "object") return res.data.message || res.data.error || ("Request failed (" + res.status + ")");
        return "Request failed (" + res.status + ")";
    }

    function setMsg(text, ok) {
        var el = $("js_message");
        if (!el) return;
        el.textContent = text || "";
        el.className = "wd-msg " + (ok ? "ok" : "err");
    }

    // ---------------------------------------------------------------- form

    function typeByKey(key) {
        for (var i = 0; i < types.length; i++) if (types[i].key === key) return types[i];
        return null;
    }

    function renderParams(values) {
        var t = typeByKey($("js_type").value);
        $("js_typeHelp").textContent = t ? t.description : "";
        var html = "";
        (t ? t.params : []).forEach(function (p) {
            var id = "js_p_" + p.name;
            var v = values && values[p.name] != null ? values[p.name] : "";
            html += '<div class="wd-sched-row"><label for="' + esc(id) + '" class="wd-label">' + esc(p.label)
                + (p.required ? " *" : "") + '</label>';
            if (p.type === "textarea") {
                html += '<textarea id="' + esc(id) + '" maxlength="' + esc(p.maxLength) + '">' + esc(v) + '</textarea>';
            } else {
                html += '<input id="' + esc(id) + '" maxlength="' + esc(p.maxLength) + '" value="' + esc(v) + '"'
                    + (p.type === "number" ? ' inputmode="numeric"' : '') + '>';
            }
            if (p.hint) html += '<span class="wd-small">' + esc(p.hint) + '</span>';
            html += '</div>';
        });
        $("js_params").innerHTML = html;
    }

    function showScheduleInputs() {
        var st = $("js_scheduleType").value;
        $("js_timeOfDay").hidden = st !== "DAILY";
        $("js_runAt").hidden = st !== "ONCE";
        $("js_interval").hidden = st !== "EVERY_MINUTES";
    }

    function resetForm() {
        $("js_id").value = "";
        $("js_name").value = "";
        if (types.length) $("js_type").value = types[0].key;
        $("js_scheduleType").value = "DAILY";
        $("js_timeOfDay").value = "01:00";
        $("js_runAt").value = "";
        $("js_interval").value = "";
        $("js_save").textContent = "Save job";
        $("js_cancelEdit").hidden = true;
        renderParams();
        showScheduleInputs();
    }

    function formBody() {
        var t = typeByKey($("js_type").value);
        var params = {};
        (t ? t.params : []).forEach(function (p) {
            var el = $("js_p_" + p.name);
            params[p.name] = el ? el.value : "";
        });
        return {
            name: $("js_name").value,
            jobType: $("js_type").value,
            params: params,
            scheduleType: $("js_scheduleType").value,
            timeOfDay: $("js_timeOfDay").value,
            runAt: $("js_runAt").value,
            intervalMinutes: $("js_interval").value
        };
    }

    async function save() {
        var id = $("js_id").value;
        var res = await call(API + "/jobs" + (id ? "/" + encodeURIComponent(id) : ""),
            { method: id ? "PUT" : "POST", body: JSON.stringify(formBody()) });
        if (!res.ok) { setMsg(errorText(res), false); return; }
        setMsg(res.data.message, true);
        resetForm();
        loadJobs();
    }

    function edit(id) {
        var j = null;
        jobs.forEach(function (x) { if (String(x.id) === String(id)) j = x; });
        if (!j) return;
        $("js_id").value = j.id;
        $("js_name").value = j.name;
        $("js_type").value = j.jobType;
        renderParams(j.params);
        $("js_scheduleType").value = j.scheduleType;
        $("js_timeOfDay").value = j.timeOfDay || "01:00";
        $("js_runAt").value = j.runAt ? j.runAt.substring(0, 16) : "";
        $("js_interval").value = j.intervalMinutes || "";
        showScheduleInputs();
        $("js_save").textContent = "Save changes";
        $("js_cancelEdit").hidden = false;
        setMsg("Editing job #" + j.id + ". Saving also turns it back on if it was paused.", true);
        $("js_name").focus();
    }

    // ---------------------------------------------------------------- lists

    async function loadTypes() {
        var res = await call(API + "/job-types");
        if (!res.ok) { setMsg(errorText(res), false); return; }
        types = res.data;
        $("js_type").innerHTML = types.map(function (t) {
            return '<option value="' + esc(t.key) + '">' + esc(t.label) + '</option>';
        }).join("");
        resetForm();
    }

    async function loadJobs() {
        var box = $("js_jobs");
        var res = await call(API + "/jobs");
        if (!res.ok) { box.textContent = errorText(res); return; }
        jobs = res.data.jobs;
        $("js_server").textContent = "(this server: " + res.data.server + ")";
        if (!jobs.length) { box.innerHTML = '<p class="wd-small">No jobs yet. Create one above.</p>'; loadRuns(); return; }
        var html = '<table class="wd-table"><thead><tr><th>#</th><th>Name / job</th><th>When</th><th>State</th>'
            + '<th>Next run</th><th>Last run</th><th></th></tr></thead><tbody>';
        jobs.forEach(function (j) {
            html += '<tr><td>' + esc(j.id) + '</td><td><strong>' + esc(j.name) + '</strong><br><span class="wd-small">'
                + esc(j.jobTypeLabel) + '</span></td><td>' + esc(j.schedule) + '</td><td>' + esc(j.state) + '</td><td>'
                + esc(j.nextRunAt || "-") + '</td><td>'
                + (j.lastRunAt || j.lastStatus ? '<span class="wd-status-' + esc(j.lastStatus) + '">' + esc(j.lastStatus) + '</span> '
                    + esc(j.lastRunAt) + '<br><span class="wd-small">' + esc(j.lastMessage) + '</span>' : '-')
                + '</td><td><div class="wd-sched-actions">'
                + '<button type="button" data-act="run" data-id="' + esc(j.id) + '">Run now</button>'
                + (j.enabled ? '<button type="button" class="wd-secondary" data-act="pause" data-id="' + esc(j.id) + '">Pause</button>'
                    : '<button type="button" class="wd-secondary" data-act="resume" data-id="' + esc(j.id) + '">Resume</button>')
                + '<button type="button" class="wd-secondary" data-act="edit" data-id="' + esc(j.id) + '">Edit</button>'
                + '<button type="button" class="wd-secondary" data-act="history" data-id="' + esc(j.id) + '">History</button>'
                + '<button type="button" class="wd-danger" data-act="delete" data-id="' + esc(j.id) + '">Delete</button>'
                + '</div></td></tr>';
        });
        box.innerHTML = html + '</tbody></table>';
        loadRuns();
    }

    async function loadRuns() {
        var box = $("js_runs");
        var res = await call(API + "/runs" + (historyJobId ? "?jobId=" + encodeURIComponent(historyJobId) : ""));
        if (!res.ok) { box.textContent = errorText(res); return; }
        if (!res.data.length) { box.innerHTML = '<p class="wd-small">No runs yet.</p>'; return; }
        var html = '<table class="wd-table"><thead><tr><th>Job</th><th>Planned for</th><th>Started / finished</th>'
            + '<th>Result</th><th>Server</th><th>Started by</th></tr></thead><tbody>';
        res.data.forEach(function (r) {
            html += '<tr><td>' + esc(r.jobName) + ' <span class="wd-small">#' + esc(r.jobId) + '</span></td><td>'
                + esc(r.scheduledFor) + '</td><td>' + esc(r.startedAt) + '<br><span class="wd-small">' + esc(r.finishedAt)
                + '</span></td><td><span class="wd-status-' + esc(r.status) + '">' + esc(r.status) + '</span><br><span class="wd-small">'
                + esc(r.message) + '</span></td><td>' + esc(r.server) + '</td><td>' + esc(r.triggeredBy) + '</td></tr>';
        });
        box.innerHTML = html + '</tbody></table>';
    }

    async function action(act, id) {
        if (act === "edit") { edit(id); return; }
        if (act === "history") {
            historyJobId = id;
            $("js_historyFor").textContent = "(job #" + id + ", latest 50)";
            $("js_historyAll").hidden = false;
            loadRuns();
            return;
        }
        if (act === "delete" && !window.confirm("Delete job #" + id + "? Its run history is kept.")) return;
        var res = act === "delete"
            ? await call(API + "/jobs/" + encodeURIComponent(id), { method: "DELETE" })
            : await call(API + "/jobs/" + encodeURIComponent(id) + "/" + (act === "run" ? "run-now" : act), { method: "POST" });
        setMsg(res.ok ? res.data.message : errorText(res), res.ok);
        loadJobs();
        if (act === "run" && res.ok) setTimeout(loadJobs, 3000);
    }

    // ---------------------------------------------------------------- wiring

    document.addEventListener("DOMContentLoaded", function () {
        if (!$("jobSchedulerSection")) return;
        $("js_type").addEventListener("change", function () { renderParams(); });
        $("js_scheduleType").addEventListener("change", showScheduleInputs);
        $("js_save").addEventListener("click", save);
        $("js_cancelEdit").addEventListener("click", function () { resetForm(); setMsg("", true); });
        $("js_historyAll").addEventListener("click", function () {
            historyJobId = null;
            $("js_historyFor").textContent = "(all jobs, latest 50)";
            $("js_historyAll").hidden = true;
            loadRuns();
        });
        $("js_jobs").addEventListener("click", function (e) {
            var b = e.target.closest("button[data-act]");
            if (b) action(b.getAttribute("data-act"), b.getAttribute("data-id"));
        });
        loadTypes().then(loadJobs);
        setInterval(function () {
            if (document.visibilityState === "visible" && window.WDNav && window.WDNav.current
                && window.WDNav.current() === "scheduler") loadJobs();
        }, 15000);
    });
})();
