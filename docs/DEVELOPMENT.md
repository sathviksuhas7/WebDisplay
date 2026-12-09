# WebDisplay – Development record

WebDisplay is a role-based internet banking application. Development began on 5 Nov 2026; this record describes the system as built, how it is secured and tested, and how it evolved. It is updated whenever a change is applied and its tests have run.

## 1. Overview

| Role | Main responsibilities |
| --- | --- |
| Customer | Account overview, transfers, beneficiaries, statements, profile, support tickets, Security Center, TrustCircle |
| Employee | Customer records, account applications and creation |
| Bank Manager | ID document verification, address-change approval, review of flagged transfers |
| Helpdesk | Customer lookup, tickets, conversations, investigation; the Helpdesk Manager designation adds assignment, reassignment and review |
| Admin | Staff, application settings, security administration, job scheduler, audit history, themes |

Stack: Java 17, Spring Boot 4.1, Spring MVC, Spring Data JPA, Hibernate 7, MySQL 8, Flyway, JSP, ClamAV, Apache PDFBox, JUnit 5, Playwright.

## 2. Architecture

A layered Spring MVC monolith: controllers → services → JPA repositories → MySQL. Dashboards are server-rendered JSP pages that call REST endpoints for live data.

| Package | Responsibility |
| --- | --- |
| `controller` | Page and REST endpoints for each role |
| `service` | Business rules and workflows |
| `service/security` | Transfer protection, Scam Shield, TrustCircle, sign-in, incident response, uploads, rate limits |
| `service/scheduler` | Database-driven background jobs |
| `filter` | Request security pipeline |
| `audit` | AOP audit logging and active-session tracking |
| `entity`, `repo`, `dto`, `mapper` | Persistence model and API contracts |
| `config`, `exception`, `util` | Configuration, centralised error handling, money arithmetic |

### Request pipeline

Authentication is session-based and implemented in the application's own filters (no Spring Security filter chain). In order:

1. `SecurityHeadersFilter`: frame, content-type and referrer headers on every response.
2. `IpBlockFilter`: refuses IP addresses blocked by an admin.
3. `RateLimitFilter`: limits sign-in, one-time codes, transfers and other sensitive endpoints.
4. `SessionAuthenticationFilter`: signed-in user, single active session, admin blocks, CSRF token on state-changing requests, forced password change, role allowed for the path.

### Transfer processing

```mermaid
flowchart LR
    A[Lock customer<br/>and accounts] --> B[Ownership<br/>checks] --> C[Duplicate<br/>check] --> D[State, emergency<br/>mode, limits]
    D --> E[Scam Shield] --> F[TrustCircle<br/>approval] --> G[One-time<br/>code] --> H((Money<br/>moves)) --> I[Risk review<br/>if flagged]
    E -. yes to a scam question .-> X[Blocked · alert · cooling-off]
    F -. declined or expired .-> Y[Nothing sent]
```

All steps run in one transaction in `AccountServiceImpl.transfer()`, the single path for customer transfers. The one-time code is issued only after Scam Shield and TrustCircle pass. With either feature enabled (the default), the customer row is locked first, so Scam Shield answers, TrustCircle changes and transfers from any of that customer's accounts are processed one at a time.

## 3. Functional modules

**Customers and accounts.** Customers are created by staff; temporary passwords force a change at first sign-in. One Savings or Current account per customer, activated after verification. Phone and e-mail changes are confirmed by OTP; address changes and identity documents are approved by the Bank Manager.

**Banking transactions.** Deposits, withdrawals, transfers, beneficiaries with recipient verification, filtered history and PDF statements. Money is `DECIMAL(19,2)` and calculated through a shared `Money` utility.

**Helpdesk.** Tickets from customers or raised by agents for phone, e-mail and branch contacts. Lifecycle OPEN → IN_PROGRESS → PENDING_REVIEW → CLOSED; the Helpdesk Manager closes a reviewed ticket or returns it, optionally to another agent. Priority, remarks, conversations, investigation history, statistics, SLA escalation and masked customer lookup.

**Secure document upload.** PDF, JPG, JPEG and PNG up to 5 MB: format and structure checks → ClamAV scan → sanitisation (PDFBox rebuild, ImageIO re-encode, embedded PDF attachments scanned) → second scan → UUID name in private storage, encrypted at rest. Refused if the scanner is unavailable.

**Transfer protection.** A code bound to one exact transfer for new payees and amounts above a threshold; per-transfer and daily limits changeable at run time; idempotency keys and optimistic locking; risk-scored review by the Bank Manager; outgoing-transfer freeze after "This wasn't me" or escalation.

**Scam Shield.** For a transfer to a new payee above a threshold, the customer answers questions on common scam patterns. A "yes" blocks the transfer, raises an alert and starts a cooling-off period.

**TrustCircle.** A prototype inspired by RBI's draft Trusted Person Mechanism (Nov 2026), not a certified implementation. One trusted person (another customer, 18+, approved ID, different mobile) approves transfers above the customer's chosen amount (minimum ₹1,000) with their own OTP; the normal transfer code follows. One hour to respond from first seeing a request; changes take effect after 24 hours; approvals are bound to sender, recipient, amount and request, single-use and valid for at most 15 minutes.

**Sign-in.** BCrypt passwords; lockout, also for unknown usernames; one-time sign-in code for staff on every sign-in and for customers on new devices, with devices remembered for 90 days (hashed token, removable from the Security Center, cleared by a password change); one active session per user with a "signed in somewhere else" message; sign-out when the site is reopened after all its tabs were closed.

**Incident response.** Alerts on attack spikes; Emergency Security Mode switches (pause all transfers, pause new recipients, code on every transfer, stricter sign-in); time-limited account and IP blocks with forced sign-out; backup monitoring.

**Operations.** Admin-managed job scheduler with run history and single-runner leases; AOP audit log; settings editable without restart; light and dark themes; read-only customer assistant (optional n8n); role-restricted OpenAPI documentation; optional ELK logging.

## 4. Security controls

| Risk | Control |
| --- | --- |
| Password guessing | BCrypt, lockout, sign-in rate limit, one-time sign-in codes |
| Session theft or fixation | New session ID at sign-in, single active session, no caching of signed-in pages, sign-out on reopen |
| Forged requests and framing | Per-session CSRF token; `X-Frame-Options: DENY`, `frame-ancestors 'none'` |
| Unauthorised access | Role check on every path; masked account numbers for staff |
| Fraudulent or coerced transfers | Transfer codes, limits, review, Scam Shield, TrustCircle, idempotency |
| Malicious uploads | Validation, sanitisation, fail-closed ClamAV, private encrypted storage |
| Attacks in progress | Alerts, Emergency Security Mode, account and IP blocks |
| Disputed actions | Audit log, customer activity timeline |

## 5. Database migrations

| Version | Name | Adds |
| --- | --- | --- |
| V9 | Trusted devices | `trusted_devices` |
| V8 | TrustCircle | `trusted_persons`, `trusted_approvals` |
| V7 | Scam Shield | `scam_checks`, `scam_alerts` |
| V6 | Dynamic scheduler | `scheduled_jobs`, `scheduled_job_runs` |
| V5 | Incident response | `security_alerts`, `blocked_ips`, admin block columns on `users` |
| V4 | Login lockout | `login_throttles` |
| V3 | Transfer protection | `transfer_otp_challenges`, `transfer_reviews`, idempotency key, account version, freeze columns |
| V2 | Money as decimal | Money columns converted from `DOUBLE` to `DECIMAL(19,2)` |
| V1 | Baseline | Existing schema adopted by Flyway |

## 6. Testing

290 automated tests: unit tests for money, risk, rate-limit, Scam Shield and TrustCircle rules, upload attacks and document encryption; MySQL integration tests for transfers, Scam Shield, TrustCircle, scheduler claims and sign-in, including concurrent requests, double clicks and deadlock checks. Browser behaviour (sign-in codes, remembered devices, tab handling, security headers, TrustCircle approvals) is checked with Playwright in Chrome.

Tests run only against a database whose name ends in `_test`; a guard checks both the configured URL and the final connection pool. GitHub Actions runs the full suite on every push.

## 7. History

| Date | Area | Work |
| --- | --- | --- |
| 9 Dec 2026 | Sessions | Sign-out on reopen made browser-independent: a newly opened tab asks the other open tabs before deciding (fixes Safari). Repository documentation and CI added. |
| 8 Dec 2026 | Sign-in security | Sign-in codes, remembered devices (V9), "signed in elsewhere" message, security headers, test-database guard. Review issues (tab race, password-page reload loop) each reproduced by a failing test before the fix. |
| 4–7 Dec 2026 | TrustCircle, sessions | TrustCircle (V8). Integration tests moved to a separate test database. Background refreshes paused in hidden tabs so sessions expire as configured. |
| 30 Nov – 3 Dec 2026 | Security modules | Incident response (V5), dynamic scheduler (V6), Scam Shield (V7). |
| 27–30 Nov 2026 | Core hardening | Flyway (V1), `DECIMAL` money (V2), transfer protection (V3), login lockout (V4); consolidation fixes. |
| 20–26 Nov 2026 | Documents, logging | Secure document upload with ClamAV; Savings and Current accounts; agent-raised tickets; ELK logging; upload attack samples. |
| 5–18 Nov 2026 | Foundation | Spring Boot application with sign-in, accounts and transactions; Helpdesk module; Bank Manager dashboard; forced password change. |

## 8. Known limitations

- One-time codes print to the console until an SMS and e-mail provider is connected.
- An open, visible page stays signed in while its heartbeat runs; idle sign-out of an open page is not implemented.
- A browser tab frozen in the background cannot answer the reopen check, so opening the site from outside may ask for a fresh sign-in.
- Remembered devices can be forgotten all at once, not individually.
- Browser checks run in Chrome; Safari is verified manually.
