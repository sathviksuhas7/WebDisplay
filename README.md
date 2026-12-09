# WebDisplay

**A security-first internet banking platform built with Java 17 and Spring Boot.**

[![Tests](https://github.com/sathviksuhas7/WebDisplay/actions/workflows/ci.yml/badge.svg)](https://github.com/sathviksuhas7/WebDisplay/actions/workflows/ci.yml)
![Java 17](https://img.shields.io/badge/Java-17-007396?logo=openjdk&logoColor=white)
![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F?logo=springboot&logoColor=white)
![MySQL 8](https://img.shields.io/badge/MySQL-8-4479A1?logo=mysql&logoColor=white)
![Flyway](https://img.shields.io/badge/Flyway-migrations-CC0200?logo=flyway&logoColor=white)

WebDisplay lets customers manage accounts and transfers, and lets bank staff run accounts, identity verification, support and security from role-based dashboards. Beyond the banking basics, it focuses on what real banks fight every day: scams that pressure customers into sending money, stolen passwords, malicious uploads and money moving twice.

---

## Highlights

| | |
| --- | --- |
| **Scam Shield** | Before a transfer to a new payee above a threshold, the customer answers questions on common scam patterns. A "yes" blocks the transfer, alerts bank staff and starts a cooling-off period. |
| **TrustCircle** | A customer can name a trusted person who must approve transfers above a chosen amount, with 24-hour cooling periods on every change. Inspired by RBI's draft Trusted Person Mechanism (Nov 2026). |
| **Hardened sign-in** | One-time sign-in codes (staff every time, customers on new devices), remembered devices, lockout, rate limits, one active session per user, sign-out when the site is closed and reopened. |
| **Safe transfers** | Codes bound to one exact transfer, limits, risk-scored review, idempotency keys and optimistic locking, so a retry or double click never moves money twice. Money is `DECIMAL`, never `double`. |
| **Secure documents** | Every upload is validated, scanned by ClamAV, sanitised, scanned again and encrypted at rest. If the scanner is unavailable, the upload is refused. |
| **Incident response** | Alerts on attack spikes, Emergency Security Mode switches, time-limited account and IP blocks with forced sign-out, and a full audit log. |

## Screenshots

Demo data only: all customers and accounts shown are fictional.

| Customer: transactions | Customer: Security Center |
| --- | --- |
| ![Customer transactions](screenshots/1-customer-transactions.png) | ![Security Center](screenshots/2-security-center.png) |
| **Helpdesk: tickets with SLA timers** | **Admin: transfer limits and sign-in security** |
| ![Helpdesk tickets](screenshots/3-helpdesk-tickets.png) | ![Admin security settings](screenshots/4-admin-security.png) |

## Architecture

A layered Spring MVC application: server-rendered JSP dashboards call REST endpoints; every request passes the application's own security filters before reaching a controller.

```mermaid
flowchart LR
    B[Browser<br/>JSP dashboards] --> F1[IpBlockFilter] --> F2[RateLimitFilter] --> F3[SessionAuthenticationFilter<br/>session · CSRF · role]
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
| Testing | JUnit 5, Spring Boot Test, MockMvc, MySQL integration tests, Playwright |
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

Open <http://localhost:1111>. Flyway creates every table on first start. All settings are listed in [`.env.example`](.env.example); create the first admin account as described in [docs/SETUP.md](docs/SETUP.md#create-the-first-admin).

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

290 unit and MySQL integration tests cover money rules, transfer protection, Scam Shield, TrustCircle, sign-in, rate limits, the scheduler and upload attacks, including concurrent requests and double clicks. Tests refuse to run against any database whose name does not end in `_test`, and GitHub Actions runs the full suite on every push.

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
docs/                  setup, development record, security design, runbooks
security-tests/        upload attack samples and runner
elk/  ops/  n8n/       optional logging, backups, assistant workflow
```

## Documentation

- [Setup and configuration](docs/SETUP.md)
- [Development record](docs/DEVELOPMENT.md): architecture, modules, security controls, migrations, history
- [Scam Shield](docs/SCAM-SHIELD.md) · [TrustCircle](docs/TRUSTCIRCLE.md) · [Incident runbook](docs/INCIDENT-RUNBOOK.md)
- [Security features](docs/SECURITY-FEATURES.md) · [Upload security](docs/UPLOAD-SECURITY.md) · [API inventory](docs/API-SERVICE-INVENTORY.md)

## Author

**O Sathvik Suhas** · Java · Spring Boot · MySQL · Application security
