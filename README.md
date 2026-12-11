# WebDisplay

**A security-first internet banking platform built with Java 17 and Spring Boot.**

[![Tests](https://github.com/sathviksuhas7/WebDisplay/actions/workflows/ci.yml/badge.svg)](https://github.com/sathviksuhas7/WebDisplay/actions/workflows/ci.yml)
![Java 17](https://img.shields.io/badge/Java-17-007396?logo=openjdk&logoColor=white)
![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F?logo=springboot&logoColor=white)
![MySQL 8](https://img.shields.io/badge/MySQL-8-4479A1?logo=mysql&logoColor=white)
![Flyway](https://img.shields.io/badge/Flyway-migrations-CC0200?logo=flyway&logoColor=white)

WebDisplay lets customers manage accounts and transfers, and lets bank staff run accounts, identity verification, support and security from role-based dashboards. Beyond the banking basics, it focuses on what real banks fight every day: scams that pressure customers into sending money, stolen passwords, malicious uploads and money moving twice.

<p align="center">
  <img src="screenshots/scam-shield-demo.gif" alt="Scam Shield stopping a payment when the customer says someone is guiding them on a call" width="480">
  <br>
  <em>Scam Shield in action: the customer says someone is guiding them on a call, so the payment is stopped and no money leaves the account.</em>
</p>

## Why I built this

I wanted to build a banking application the way a real bank has to be built, not a demo with a balance column. Real banks are attacked from every side, so I designed WebDisplay around those attacks:

- **People get tricked into sending money.** Most digital payment fraud doesn't break into a system. A fake bank officer, a "digital arrest" call or an urgent investment tip pushes the customer to send the money themselves, and a password and OTP can't stop that because the customer is the one entering them. So WebDisplay asks Scam Shield safety questions before a risky payment, and lets the customer name a TrustCircle trusted person who must approve large transfers.
- **Passwords get stolen.** Two-step sign-in, remembered devices, lockout, rate limits, one session per user, and a "This wasn't me" button that freezes transfers at once.
- **Uploaded files are a way in.** Identity documents are a classic route for malware and web shells. Every upload goes through more than 40 checks, a ClamAV scan, a rebuild and a second scan before it is encrypted, and I tested this against 34 crafted attack files.
- **Money must move exactly once.** Retries, double clicks and simultaneous requests must never send money twice or lose it.
- **A bank is run by its staff too.** Employees, Bank Managers, Helpdesk agents and Admins each get their own dashboard to verify customers, investigate, respond to attacks and keep an audit trail.

Building it taught me where the hard parts of backend work are: transactions and concurrency, ordering security checks so the API can't skip them, failing safe when a dependency such as ClamAV is down, and proving all of it with tests against a real database.

---

## Highlights

| | |
| --- | --- |
| **Scam Shield** | Before a transfer to a new payee above a threshold, the customer answers questions on common scam patterns. A "yes" blocks the transfer, alerts bank staff and starts a cooling-off period. |
| **TrustCircle** | A customer can name a trusted person who must approve transfers above a chosen amount, with 24-hour cooling periods on every change. Inspired by RBI's draft Trusted Person Mechanism (Nov 2026). |
| **Hardened sign-in** | One-time sign-in codes (staff every time, customers on new devices), remembered devices, lockout, rate limits, one active session per user, sign-out when the site is closed and reopened. |
| **Safe transfers** | Codes bound to one exact transfer, limits, risk-scored review, idempotency keys and optimistic locking, so a retry or double click never moves money twice. Money is `DECIMAL`, never `double`. |
| **Secure documents** | Every upload goes through more than 40 checks: real file type from its bytes, disguised programs and scripts, files hidden inside images and PDFs, PDF JavaScript and auto-actions, Base64 payloads in metadata, spoofed file names and decompression bombs. It is then scanned by ClamAV, rebuilt, scanned again and encrypted at rest. If ClamAV is unavailable, the upload is refused. Refused files are kept as encrypted quarantine samples with a full report for the admin, and repeat offenders are locked out. |
| **Incident response** | Alerts on attack spikes, Emergency Security Mode switches, time-limited account and IP blocks with forced sign-out, and a full audit log. |
| **Customer assistant** | A "Need help?" chat that answers from the signed-in customer's own data (balances, transactions, tickets) and links to the right screen. It explains; it never moves money. Questions it cannot answer can go to an optional n8n AI workflow, which receives the question, the customer's name, masked account numbers with balances, and recent ticket subjects. |
| **Job scheduler** | Admins create background jobs (transaction summaries, customer messages, helpdesk reminders) from the dashboard. Database leases stop a job running twice at the same time, even across servers; a run interrupted by a crash is recorded as failed, not silently lost. |
| **Encrypted backups** | `ops/backup.sh` backs up the database and customer documents with AES-256-GCM, proves every backup can be restored, and the admin dashboard warns when no recent complete backup exists. |

## Screenshots

Demo data only: all customers and accounts shown are fictional.

| Scam Shield stops a risky payment | Bank Manager sees the scam alert |
| --- | --- |
| ![Scam Shield questions](screenshots/1-scam-shield-questions.png) | ![Scam alert for the Bank Manager](screenshots/2-scam-alert-bank-manager.png) |
| **TrustCircle: a trusted person approves large payments** | **Customer assistant** |
| ![TrustCircle approval](screenshots/3-trustcircle-approval.png) | ![Customer assistant](screenshots/4-customer-assistant.png) |
| **Security Center** | **Admin incident response** |
| ![Security Center](screenshots/5-security-center.png) | ![Incident response](screenshots/6-incident-response.png) |

<details>
<summary><b>Full feature list</b></summary>

**Customers**
- Accounts overview, balances, transaction history with filters, PDF statements for any date range
- Transfers with recipient verification, saved beneficiaries, daily and per-transfer limits
- One-time codes for new payees and larger amounts, bound to that exact transfer
- Scam Shield safety questions and TrustCircle trusted-person approval
- Profile changes (phone, e-mail, address) confirmed by one-time code; address changes approved by the bank
- Support tickets with conversation history, and the "Need help?" assistant
- Security Center: recent sign-ins and activity, limits used today, remembered devices, and a "This wasn't me" button that freezes transfers, forces a new password and opens an urgent ticket

**Employees**
- Create customers, open Savings or Current accounts, upload ID documents, deposits and withdrawals

**Bank Manager**
- ID document verification, address-change approval
- Scam Shield alert queue and risk review of flagged transfers, with freeze and restore

**Helpdesk**
- Customer lookup, transaction investigation, tickets with SLA deadlines
- Helpdesk Managers assign tickets, review agent-raised tickets and see statistics

**Admin**
- Staff management, transfer limits and sign-in security settings, locked sign-ins
- Incident response: attack alerts, Emergency Security Mode, sign-out and time-limited account or IP blocks
- Upload security incidents, job scheduler, audit history, backup status, themes

**Platform**
- Security headers, CSRF tokens, IP blocking, per-route rate limits, progressive login lockout, one active session per user
- Account numbers masked for staff; Emergency Security Mode can pause all transfers or new payees, require a code on every transfer and tighten sign-in
- Two-step sign-in with remembered devices; idle timeout; sign-out when the site is closed and reopened
- Uploads checked, scanned by ClamAV, sanitised and encrypted at rest; encrypted, restore-tested backups
- Flyway migrations, OpenAPI docs, optional ELK logging and n8n AI workflow, CI on pushes to main and pull requests

</details>

## Architecture

A layered Spring MVC application: server-rendered JSP dashboards call REST endpoints; every request passes the application's own security filters before reaching a controller.

```mermaid
flowchart LR
    B[Browser<br/>JSP dashboards] --> F0[SecurityHeadersFilter] --> F1[IpBlockFilter] --> F2[RateLimitFilter] --> F3[SessionAuthenticationFilter<br/>session · CSRF · role]
    F3 --> C[Controllers]
    C --> S[Services<br/>banking · helpdesk · security]
    S --> R[JPA repositories]
    R --> DB[(MySQL<br/>Flyway V1–V9)]
    S -.-> AV[ClamAV]
    S -.-> N8N[n8n assistant<br/>optional]
    S -.-> ELK[ELK logging<br/>optional]
```

Every transfer passes these checks, in this order, inside one database transaction:

```mermaid
flowchart LR
    A[Lock customer<br/>and accounts] --> B[Ownership<br/>checks] --> C[Duplicate<br/>check] --> D[State, emergency<br/>mode, limits]
    D --> E[Scam Shield] --> F[TrustCircle<br/>approval] --> G[One-time<br/>code] --> H((Money<br/>moves)) --> I[Risk review<br/>if flagged]
```

## Engineering notes

Some of the harder problems this project solves:

- **Money moves exactly once.** Transfers lock the customer and accounts, use idempotency keys and optimistic locking, and are tested with simultaneous requests and double clicks: no duplicate transfers, no deadlocks.
- **Security checks that cannot be skipped.** Scam Shield, TrustCircle and one-time codes run on the server in a fixed order inside the transfer transaction, so calling the API directly gets the same checks as the dashboard.
- **Sessions that behave like a real bank.** One active session per user, idle timeout, and sign-out when the site is closed and reopened, while extra tabs stay signed in. Built around Safari's different tab restore behaviour, and checked with scripted browser runs during development.
- **Safe uploads that don't block real users.** 34 crafted attack files in `security-tests/` (a script named `.pdf`, an EXE named `.jpg`, a ZIP hidden in a JPEG, PDF JavaScript in an old revision, Log4Shell in a PDF title, EICAR inside a PDF attachment, right-to-left file-name spoofing and more) must all be refused. Nine clean real-world files, such as phone photos with EXIF data, Samsung motion photos and PDFs with web links, must still be accepted. Attackers get only a reference number, never which check fired. Details: [docs/UPLOAD-SECURITY.md](docs/UPLOAD-SECURITY.md).
- **Tests that protect real data.** The suite refuses to run against any database whose name does not end in `_test`.

## Roles

| Role | Can do |
| --- | --- |
| Customer | Accounts, transfers, beneficiaries, statements, support tickets, Security Center, TrustCircle |
| Employee | Customer records, account applications and creation |
| Bank Manager | ID verification, address-change approval, review of flagged transfers |
| Helpdesk | Customer lookup, tickets, investigation; Helpdesk Managers assign and review |
| Admin | Staff, settings, security administration, job scheduler, audit history, themes |

## Tech stack

| Area | Technology |
| --- | --- |
| Backend | Java 17, Spring Boot 4.1, Spring MVC, Spring Data JPA, Hibernate 7 |
| Database | MySQL 8, Flyway migrations |
| Frontend | JSP, HTML, CSS, JavaScript |
| Security | BCrypt, custom session filters, Apache PDFBox, ImageIO, ClamAV |
| Testing | JUnit 5, Spring Boot Test, MockMvc, MySQL integration tests, GitHub Actions |
| Tooling | Maven, Springdoc OpenAPI, GitHub Actions, ELK (optional) |

## Quick start

**Needs:** Java 17, MySQL 8, ClamAV (for document uploads).

```bash
git clone https://github.com/sathviksuhas7/WebDisplay.git
cd WebDisplay
mysql -u root -p -e "CREATE DATABASE webdisplay_db;"

export DB_URL=jdbc:mysql://localhost:3306/webdisplay_db
export DB_USERNAME=your_mysql_user
export DB_PASSWORD=your_mysql_password

./mvnw spring-boot:run
```

Open <http://localhost:1111>. Flyway creates every table on first start. [`.env.example`](.env.example) shows the environment variables; export them or add them to your IDE run configuration (the file is not loaded automatically). Create the first admin account as described in [docs/SETUP.md](docs/SETUP.md#create-the-first-admin).

For Swagger UI at `/swagger-ui.html`, run with the development profile: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`.

During development, one-time codes are printed in the application console instead of being sent by SMS.

## First run: from empty database to a transfer

1. **Admin** signs in (first admin: [docs/SETUP.md](docs/SETUP.md#create-the-first-admin)), enters the sign-in code from the console and sets a new password.
2. **Admin** creates staff accounts: an Employee, a Bank Manager and a Helpdesk agent.
3. **Employee** creates a customer, opens their Savings or Current account and uploads the ID document. The customer gets a temporary password.
4. **Bank Manager** reviews the ID document and approves it; the account becomes active.
5. **Customer** signs in, sets a password, adds a beneficiary and sends money. New payees and larger amounts ask for a one-time code; Scam Shield and TrustCircle step in when their rules apply.

## Tests

```bash
mysql -u root -p -e "CREATE DATABASE webdisplay_test;"
DB_URL=jdbc:mysql://localhost:3306/webdisplay_test ./mvnw clean test
```

290 unit and MySQL integration tests cover money rules, transfer protection, Scam Shield, TrustCircle, sign-in, rate limits, the scheduler and upload attacks, including concurrent requests and double clicks. Tests refuse to run against any database whose name does not end in `_test`, and GitHub Actions runs the full suite on every push to `main` and every pull request.

## Project structure

```text
src/main/java/com/epdcl/webdisplay/
├── controller/        page and REST endpoints per role
├── service/           business rules and workflows
│   ├── security/      transfer · scam · trust · login · incident · upload · ratelimit
│   └── scheduler/     database-driven background jobs
├── filter/            request security pipeline
├── audit/             AOP audit log, active sessions
├── entity/ repo/      persistence model
└── dto/ mapper/       API contracts
src/main/resources/db/migration/   Flyway migrations V1–V9
src/main/webapp/WEB-INF/jsp/       role dashboards (JSP)
src/main/resources/static/         dashboard JavaScript and CSS
src/test/java/                     unit and MySQL integration tests
docs/                  setup, development record, security design, runbooks
security-tests/        upload attack samples and runner
elk/  ops/  n8n/       optional logging, backups, assistant workflow
```

## Documentation

- [Setup and configuration](docs/SETUP.md)
- [Development record](docs/DEVELOPMENT.md): architecture, modules, security controls, migrations, history
- [Scam Shield](docs/SCAM-SHIELD.md) · [TrustCircle](docs/TRUSTCIRCLE.md) · [Incident runbook](docs/INCIDENT-RUNBOOK.md)
- [Upload security](docs/UPLOAD-SECURITY.md) · [API inventory](docs/API-SERVICE-INVENTORY.md)

## Status and limitations

WebDisplay is a portfolio project built to learn how real banks protect money and accounts. It is not a certified banking service.

- One-time codes are printed to the console. Production needs an SMS or e-mail provider behind `OtpDeliveryService`; the `prod` profile will not start without one.
- Transfers move money between WebDisplay accounts only; there is no connection to a real payment network.
- TrustCircle is a prototype inspired by RBI's proposed Trusted Person Mechanism; approval requests appear inside the app only.
- If the browser has frozen a background tab, it may miss the reopen check and the user is asked to sign in once more.
- Browser behaviour was checked with scripted runs during development; those runs are not part of the automated test suite.

## Author

**Sathvik Suhas** · Java · Spring Boot · MySQL · Application security

## License

[MIT](LICENSE)
