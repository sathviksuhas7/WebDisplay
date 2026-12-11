// Page script for Account.jsp. Moved out of the JSP; the context path comes from
// the data-context-path attribute on the <script> tag that loads this file.
var WD_CONTEXT_PATH = (document.currentScript && document.currentScript.getAttribute("data-context-path")) || "";
// SWITCH BETWEEN MENU SECTIONS

function showSection(sectionName, clickedButton) {

    const sections = document.querySelectorAll(".page-section");

    sections.forEach(section => {
        section.classList.remove("active");
    });

    document.getElementById(sectionName).classList.add("active");

    const buttons = document.querySelectorAll("nav button");

    buttons.forEach(button => {
        button.classList.remove("active");
    });

    clickedButton.classList.add("active");

    if (sectionName === "all") {
        getAllAccounts();
    }
}


// CREATE ACCOUNT

function addAccount() {

    const name = document.getElementById("newAccountName").value.trim();
    const balance = document.getElementById("newAccountBalance").value;
    const branchName = document.getElementById("newBranchName").value.trim();
    const district = document.getElementById("newDistrict").value.trim();

    const message = document.getElementById("addMessage");
    const button = document.getElementById("addButton");

    message.className = "";

    if (!name || balance === "" || !branchName || !district) {
        message.innerText = "Please fill all fields.";
        message.className = "error";
        return;
    }

    if (!Number.isFinite(Number(balance)) || Number(balance) <= 0) {
        message.innerText = "Please enter a valid initial balance.";
        message.className = "error";
        return;
    }

    button.disabled = true;
    message.innerText = "Creating account...";

    fetch(WD_CONTEXT_PATH + "/api/accounts", {
        method: "POST",
        credentials: "same-origin",
        headers: {
            "Content-Type": "application/json",
            "X-CSRF-TOKEN": document.querySelector('meta[name="csrf-token"]').content
        },
        body: JSON.stringify({
            accountHolderName: name,
            balance: Number(balance),
            branchName: branchName,
            district: district
        })
    })
    .then(async response => {

        const data = await response.json().catch(() => ({}));

        if (!response.ok) {
            throw new Error(data.message || "Unable to create account.");
        }

        return data;
    })
    .then(() => {

        message.innerText = "Account created successfully!";
        message.className = "success";

        document.getElementById("newAccountName").value = "";
        document.getElementById("newAccountBalance").value = "";
        document.getElementById("newBranchName").value = "";
        document.getElementById("newDistrict").value = "";

    })
    .catch(error => {

        message.innerText = error.message;
        message.className = "error";

    })
    .finally(() => {

        button.disabled = false;

    });

}


// SEARCH ACCOUNT

function getAccount() {

    const accountNumber = document.getElementById("accountNumber").value.trim();
    const result = document.getElementById("result");
    const message = document.getElementById("message");

    result.style.display = "none";
    message.className = "";

    if (!accountNumber) {
        message.innerText = "Please enter a valid account number.";
        message.className = "error";
        return;
    }

    message.innerText = "Fetching account details...";

    fetch("/api/accounts/number/" + encodeURIComponent(accountNumber))
    .then(response => {

        if (!response.ok) {
            throw new Error("Account not found.");
        }

        return response.json();

    })
    .then(data => {

        document.getElementById("displayId").textContent =
            data.accountNumber;

        document.getElementById("accountName").textContent =
            data.accountHolderName;

        document.getElementById("accountBalance").textContent =
            "\u20B9 " + Number(data.balance).toLocaleString("en-IN");

        document.getElementById("accountBranch").textContent =
            data.branchName || "-";

        document.getElementById("accountDistrict").textContent =
            data.district || "-";

        result.style.display = "block";
        message.innerText = "";

    })
    .catch(error => {

        message.innerText = error.message;
        message.className = "error";

    });

}


// GET ALL ACCOUNTS

function getAllAccounts() {

    const table = document.getElementById("accountsTable");
    const message = document.getElementById("allAccountsMessage");

    table.innerHTML = "";
    message.className = "";
    message.innerText = "Loading accounts...";

    fetch("/api/accounts")
    .then(response => {

        if (!response.ok) {
            throw new Error("Unable to fetch accounts.");
        }

        return response.json();

    })
    .then(accounts => {

        message.innerText = "";

        if (!Array.isArray(accounts) || accounts.length === 0) {
            message.innerText = "No accounts found.";
            return;
        }

        accounts.forEach(account => {

            const row = document.createElement("tr");



            const numberCell = document.createElement("td");
            numberCell.textContent = account.accountNumber ?? "";

            const nameCell = document.createElement("td");
            nameCell.textContent = account.accountHolderName ?? "";

            const balanceCell = document.createElement("td");
            balanceCell.textContent =
                "\u20B9 " + Number(account.balance).toLocaleString("en-IN");

            const branchCell = document.createElement("td");
            branchCell.textContent = account.branchName ?? "-";

            const districtCell = document.createElement("td");
            districtCell.textContent = account.district ?? "-";

            const statusCell = document.createElement("td");
            statusCell.textContent = account.active ? "Active" : "Inactive";
            statusCell.className =
                account.active ? "active-status" : "inactive-status";

            const actionCell = document.createElement("td");
            const actionButton = document.createElement("button");

            actionButton.classList.add("action-button");

            if (account.active) {

                const editButton = document.createElement("button");

                editButton.textContent = "Edit";
                editButton.classList.add("action-button");
                editButton.style.marginRight = "8px";

                editButton.onclick = () => {
                    editAccount(account);
                };

                actionCell.appendChild(editButton);

                actionButton.textContent = "Deactivate";
                actionButton.classList.add("deactivate-button");

                actionButton.onclick = () => {
                    changeAccountStatus(account.id, "deactivate");
                };

            } else {

                actionButton.textContent = "Activate";
                actionButton.classList.add("activate-button");

                actionButton.onclick = () => {
                    changeAccountStatus(account.id, "activate");
                };

            }

            actionCell.appendChild(actionButton);

            const historyButton = document.createElement("button");

            historyButton.textContent = "History";
            historyButton.classList.add("action-button");
            historyButton.style.background = "#475569";
            historyButton.style.marginLeft = "8px";

            historyButton.onclick = () => {
                getTransactionHistory(account.id, account.accountNumber);
            };

            actionCell.appendChild(historyButton);

            row.appendChild(numberCell);
            row.appendChild(nameCell);
            row.appendChild(balanceCell);
            row.appendChild(branchCell);
            row.appendChild(districtCell);
            row.appendChild(statusCell);
            row.appendChild(actionCell);

            table.appendChild(row);

        });

    })
    .catch(error => {

        message.innerText = error.message;
        message.className = "error";

    });

}


// EDIT ACCOUNT

function editAccount(account) {

    document.getElementById("editAccountId").value = account.id;

    document.getElementById("editAccountHolderName").value =
        account.accountHolderName || "";

    document.getElementById("editBranchName").value =
        account.branchName || "";

    document.getElementById("editDistrict").value =
        account.district || "";

    const message = document.getElementById("editAccountMessage");

    message.innerText = "";
    message.className = "";

    const editCard = document.getElementById("editAccountCard");

    editCard.style.display = "block";

    editCard.scrollIntoView({
        behavior: "smooth"
    });
}


function saveAccountChanges() {

    const id = document.getElementById("editAccountId").value;

    const name = document.getElementById("editAccountHolderName")
        .value.trim();

    const branchName = document.getElementById("editBranchName")
        .value.trim();

    const district = document.getElementById("editDistrict")
        .value.trim();

    const message = document.getElementById("editAccountMessage");

    if (!name || !branchName || !district) {
        message.innerText = "Please fill all fields.";
        message.className = "error";
        return;
    }

    fetch("/api/accounts/" + encodeURIComponent(id) + "/edit", {
        method: "PUT",
        headers: {
            "Content-Type": "application/json",
            "X-CSRF-TOKEN": document.querySelector(
                'meta[name="csrf-token"]'
            ).content,
            ...(options.headers || {})
        },
        body: JSON.stringify({
            accountHolderName: name,
            branchName: branchName,
            district: district
        })
    })
    .then(async response => {

        const data = await response.json().catch(() => ({}));

        if (response.status === 401) {
            expireSession();
            throw new Error("Session expired.");
        }

        if (!response.ok) {
            throw new Error(data.message || "Unable to update account.");
        }

        return data;
    })
    .then(() => {

        message.innerText = "Account updated successfully!";
        message.className = "success";

        getAllAccounts();

        setTimeout(() => {
            document.getElementById("editAccountCard").style.display = "none";
        }, 1000);

    })
    .catch(error => {

        message.innerText = error.message;
        message.className = "error";

    });

}


function cancelAccountEdit() {

    document.getElementById("editAccountCard").style.display = "none";

    document.getElementById("editAccountHolderName").value = "";
    document.getElementById("editBranchName").value = "";
    document.getElementById("editDistrict").value = "";

    const message = document.getElementById("editAccountMessage");

    message.innerText = "";
    message.className = "";
}


// TRANSACTION HISTORY

function getTransactionHistory(accountId, accountNumber) {

    const card = document.getElementById("transactionCard");
    const table = document.getElementById("transactionsTable");
    const message = document.getElementById("transactionMessage");

    table.innerHTML = "";

    message.innerText = "Loading transactions...";
    message.className = "";

    document.getElementById("transactionAccountNumber").innerText =
        "Account Number: " + accountNumber;

    card.style.display = "block";

    card.scrollIntoView({
        behavior: "smooth"
    });

    fetch("/api/accounts/" + encodeURIComponent(accountId) + "/transactions")
    .then(async response => {

        const data = await response.json().catch(() => []);

        if (response.status === 401) {
            expireSession();
            throw new Error("Session expired. Please log in again.");
        }

        if (!response.ok) {
            throw new Error(data.message || "Unable to fetch transactions.");
        }

        return data;
    })
    .then(transactions => {

        table.innerHTML = "";
        message.className = "";

        if (!Array.isArray(transactions) || transactions.length === 0) {
            message.innerText = "No transactions found for this account.";
            return;
        }

        transactions.forEach(transaction => {

            const row = document.createElement("tr");

            const idCell = document.createElement("td");
            idCell.textContent = transaction.id ?? "";

            const dateCell = document.createElement("td");

            if (transaction.transactionDate) {
                const date = new Date(transaction.transactionDate);

                dateCell.textContent = Number.isNaN(date.getTime())
                    ? transaction.transactionDate
                    : date.toLocaleString("en-IN");
            } else {
                dateCell.textContent = "-";
            }

            const typeCell = document.createElement("td");
            const type = transaction.transactionType ?? "";

            typeCell.textContent = type;
            typeCell.className =
                type.toUpperCase() === "DEPOSIT"
                    ? "deposit-type"
                    : "withdrawal-type";

            const amountCell = document.createElement("td");

            amountCell.textContent =
                "\u20B9 " + Number(transaction.amount).toLocaleString("en-IN");

            const balanceCell = document.createElement("td");

            balanceCell.textContent =
                "\u20B9 " +
                Number(transaction.balanceAfterTransaction)
                    .toLocaleString("en-IN");

            row.appendChild(idCell);
            row.appendChild(dateCell);
            row.appendChild(typeCell);
            row.appendChild(amountCell);
            row.appendChild(balanceCell);

            table.appendChild(row);

        });

        message.innerText = transactions.length + " transaction(s) found.";

    })
    .catch(error => {

        message.innerText = error.message;
        message.className = "error";

    });

}


// ACTIVATE / DEACTIVATE ACCOUNT

function changeAccountStatus(id, action) {

    const url = "/api/accounts/" + String(id) + "/" + action;

    if (!confirm("Are you sure you want to " + action + " this account?")) {
        return;
    }

    fetch(url, {
        method: "PUT",
        credentials: "same-origin",
        headers: {
            "X-CSRF-TOKEN": document.querySelector('meta[name="csrf-token"]').content
        }
    })
    .then(async response => {

        const result = await response.text();

        if (!response.ok) {
            throw new Error(result);
        }

        alert(result);
        getAllAccounts();

    })
    .catch(error => {

        console.error("Request error:", error);
        alert(error.message);

    });

}


// AUTOMATIC SESSION TIMEOUT

const SESSION_TIMEOUT = 35 * 1000;
const HEARTBEAT_INTERVAL = 5 * 1000;

const LAST_ACTIVITY_KEY = "webdisplayLastActivity";
const SESSION_EXPIRED_KEY = "webdisplaySessionExpired";

let lastHeartbeat = 0;
let isRedirecting = false;


// REDIRECT WHEN SESSION EXPIRES

function expireSession() {

    if (isRedirecting) {
        return;
    }

    isRedirecting = true;

    localStorage.setItem(SESSION_EXPIRED_KEY, Date.now());

    alert("Your session has expired. Please log in again.");

    window.location.href = WD_CONTEXT_PATH + "/login?expired=true";
}


// CHECK SERVER SESSION

function checkServerSession() {

    // GET needs no CSRF token; the server accepts GET and POST for this check.
    return fetch(WD_CONTEXT_PATH + "/api/session/heartbeat", {
        method: "GET",
        credentials: "same-origin",
        cache: "no-store"
    })
    .then(async response => {

        if (response.status === 401) {
            expireSession();
            return false;
        }

        return response.ok;

    })
    .catch(() => false);
}


// RECORD USER ACTIVITY

function recordActivity() {

    if (isRedirecting) {
        return;
    }

    const now = Date.now();

    localStorage.setItem(LAST_ACTIVITY_KEY, now);

    if (now - lastHeartbeat >= HEARTBEAT_INTERVAL) {

        lastHeartbeat = now;
        checkServerSession();

    }
}


// DETECT ACTIVITY

[
    "click",
    "keydown",
    "mousemove",
    "scroll",
    "touchstart",
    "pointerdown"
].forEach(eventName => {

    document.addEventListener(eventName, recordActivity, {
        passive: true
    });

});


// CHECK INACTIVITY EVERY SECOND

setInterval(() => {

    const lastActivity = Number(
        localStorage.getItem(LAST_ACTIVITY_KEY)
    );

    if (!lastActivity) {
        return;
    }

    if (Date.now() - lastActivity >= SESSION_TIMEOUT) {
        expireSession();
    }

}, 1000);


// SHARE EXPIRY BETWEEN TABS

window.addEventListener("storage", event => {

    if (event.key === SESSION_EXPIRED_KEY && event.newValue) {
        window.location.href = WD_CONTEXT_PATH + "/login?expired=true";
    }

});


// INITIALIZE ACTIVITY

localStorage.removeItem(SESSION_EXPIRED_KEY);
localStorage.setItem(LAST_ACTIVITY_KEY, Date.now());


// CHECK SESSION WHEN RETURNING TO TAB

document.addEventListener("visibilitychange", () => {

    if (!document.hidden) {

        const lastActivity = Number(
            localStorage.getItem(LAST_ACTIVITY_KEY)
        );

        if (Date.now() - lastActivity >= SESSION_TIMEOUT) {

            checkServerSession().then(active => {

                if (!active) {
                    expireSession();
                }

            });

        }
    }

});

