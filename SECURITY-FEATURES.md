# Security features (transfer protection, sign-in lockout, Security Center)

This document is for developers. It explains what was added, where it lives,
how to configure it and how to test it.

## 1. First start after applying the patch

1. **Back up the database** (Flyway is about to change it):
   `mysqldump -u <user> -p <database> > backup-before-flyway.sql`
2. Start the app as usual (`./mvnw spring-boot:run`). Flyway runs first:
   - an **existing** database is *baselined* at version 1 (nothing in it is
     changed by V1), then **V2, V3, V4** are applied;
   - a **new, empty** database gets **V1** (the full schema) and then V2-V4.
3. Check: `SELECT version, description, success FROM flyway_schema_history;`
   should show `1 << Flyway Baseline >>` (or V1), then 2, 3 and 4 with success = 1.

If a migration fails half-way (MySQL cannot roll back DDL), restore the backup,
fix the cause, and start again. Never edit a migration file that has already been
applied anywhere; add a new `V5__...sql` instead.

The old hand-run scripts in `database/` are no longer needed: everything they did
is part of the schema Flyway now manages.

| File | What it does |
|---|---|
| `V1__baseline_schema.sql` | Full schema as it was before Flyway (new databases only) |
| `V2__money_as_decimal.sql` | `accounts.balance`, `transactions.amount/balance_after_transaction` from DOUBLE to DECIMAL(19,2) |
| `V3__transfer_protection.sql` | frozen flag + version on accounts, idempotency key, OTP challenges, transfer reviews, indexes |
| `V4__login_lockout.sql` | `login_throttles` table |

## 2. What was added

### Money as exact decimals
`Account.balance`, `Transaction.amount` and `balanceAfterTransaction` are
`BigDecimal` with 2 decimals (`util/Money.java`). Amounts from requests are parsed
strictly (no more than 2 decimals, no zero/negative, no `NaN`). `Account` has a
`@Version` column, so two operations saving the same account can no longer
overwrite each other's balance (the second gets HTTP 409 "please try again").

### Transfer protection (`AccountServiceImpl.transfer`)
Checked in this order, all inside one transaction that **first locks both
accounts** (see the comment in the code for why the order matters):

1. ownership of the sender account;
2. **duplicate request**: the page sends an `Idempotency-Key` header; the same key
   from the same customer returns the first result instead of moving money again;
3. account active and **not frozen**;
4. **per-transfer and daily limits** (admin settings);
5. balance;
6. **one-time code** when the recipient is new (never paid before) or the amount
   is at or above the OTP threshold. The code is bound to the exact
   sender + recipient + amount, expires in 5 minutes, allows 5 tries and can be
   used once;
7. the money moves, then the **risk rules** (`TransferRules.assess`) score the
   transfer; flagged transfers go to the Bank Manager's review queue with
   plain-language reasons.

Flow for the browser (`PUT /api/accounts/{id}/transfer`):
- answer **428** `{otpRequired, challengeId, sentTo, reasons, expiresInSeconds}`:
  a code was sent, no money moved;
- send the same request again with `otpChallengeId` and `otp`: answer **200**
  `{referenceNumber, account, otpVerified, replayed, message}`.

Codes are delivered through the existing `OtpDeliveryService` (in development the
`ConsoleOtpDeliveryService` prints them in the console).

### Risk rules (`service/security/transfer/TransferRules.java`)
| Rule | Points |
|---|---|
| Amount at or above the review threshold | 60 (always flags) |
| First transfer to this recipient, amount at or above the OTP threshold | 25 |
| Third or later transfer from the account within 10 minutes | 25 |
| Moves 90% or more of the balance | 20 |
| Account opened less than 7 days ago | 15 |
| Phone / e-mail / password changed or sign-in locked in the last 24 h | 30 |

A transfer is flagged at **50 points** or for a large amount. Transfers are not
blocked by the score; the bank manager reviews them afterwards and can freeze
the sender.

### Sign-in lockout (`service/security/login`)
5 failed sign-ins within 15 minutes lock the username for 15 minutes; each
further lock in a row doubles (30 min, 1 h, ...) up to 24 h. While locked, **the
password is not checked at all**. Unknown usernames are tracked the same way,
so the message never reveals whether a username exists. Sign-in with an unknown
username takes as long as with a real one (dummy BCrypt check). Admins see
locked usernames and can unlock them.

### Rate limiting (`filter/RateLimitFilter.java`)
Token buckets, per signed-in user (otherwise per IP):

| Endpoint | Burst | Sustained |
|---|---|---|
| `POST /login`, `POST /change-password` (per IP) | 10 | 10 / min |
| `POST .../request-otp` | 5 | 3 / min |
| `PUT /api/accounts/*/transfer` | 8 | 6 / min |
| `GET /api/accounts/recipient/*` (reveals names) | 15 | 10 / min |
| `POST /api/customer/security/not-me` | 3 | 1 / min |
| any other `/api/**` | 120 | 240 / min |

Over the limit: HTTP 429 + `Retry-After` (login form: message on the page).
State is in memory per app instance; for several instances use Redis.
Behind your own reverse proxy set `RATE_LIMIT_TRUST_FORWARDED_FOR=true`.

### Security Center + "This wasn't me" (customer dashboard, Security tab)
- Previous visit (time, device, IP) and **failed sign-ins on your username since
  then**, also shown as a banner at the top of the dashboard.
- Limits and what is left today, per account.
- Recent activity timeline (sign-ins, failed/blocked attempts, password/phone/e-mail
  changes, transfers, codes sent, beneficiaries).
- **This wasn't me**: in one step it freezes outgoing transfers on all the
  customer's accounts, forces a new password, and opens an **URGENT** Helpdesk
  ticket (created via `SECURITY_CENTER`) with the recent activity attached.

### Bank Manager: Risk Review tab
Open flagged transfers with score and reasons; "Looks fine" or "Suspicious:
freeze sender" (a note is required); recently closed reviews; frozen accounts
with "Restore transfers" (note required).

### Admin: Transfer & Sign-in Security tab
Per-transfer limit, daily limit, OTP threshold, review threshold, failed
sign-ins before lock, first lock duration. Stored in `app_settings`; every change
is in the audit history (`SECURITY_SETTINGS_UPDATED`).

### Removed leftover test code
- `AccountPage` (`GET /account122` deposited Rs 10,000 into account 4 for any
  signed-in user with no ledger entry; `GET /account?id=` showed any customer's
  name and balance).
- `StudentController` (`POST /student`) and `welcome.jsp` (the student form).

### New audit actions
`LOGIN_LOCKED`, `LOGIN_BLOCKED_LOCKED`, `LOGIN_UNLOCKED_BY_ADMIN`,
`PASSWORD_CHANGED`, `TRANSFER_OTP_SENT`, `TRANSFER_SENT`,
`SECURITY_REPORTED_NOT_ME`, `TRANSFER_REVIEW_CLEARED`,
`TRANSFER_REVIEW_ESCALATED`, `TRANSFERS_UNFROZEN`, `SECURITY_SETTINGS_UPDATED`.
ELK loggers: `RATE_LIMIT`, `LOGIN_SECURITY`, `TRANSFER_SECURITY`, `SECURITY_CENTER`.

## 3. API summary

| Method and path | Role |
|---|---|
| `PUT /api/accounts/{id}/transfer` (+ `Idempotency-Key`) | CUSTOMER |
| `GET /api/customer/security/overview` | CUSTOMER |
| `POST /api/customer/security/not-me` `{note}` | CUSTOMER |
| `GET /api/risk/reviews?status=OPEN|CLOSED` | BANK_MANAGER |
| `POST /api/risk/reviews/{id}/clear` / `escalate` `{note}` | BANK_MANAGER |
| `GET /api/risk/frozen-accounts` | BANK_MANAGER |
| `POST /api/risk/frozen-accounts/{accountId}/unfreeze` `{note}` | BANK_MANAGER |
| `GET` / `PUT /api/admin/security/settings` | ADMIN |
| `GET /api/admin/security/locked-logins` | ADMIN |
| `POST /api/admin/security/locked-logins/unlock` `{username}` | ADMIN |

## 4. Tests
`./mvnw clean test` runs, besides the existing tests:

- `security/TransferProtectionTest`: OTP flow, code binding/reuse/expiry/attempts,
  limits, idempotency, frozen/inactive/foreign accounts, exact money, risk flags;
- `security/TransferEndpointTest`: the 428 then 200 HTTP flow, bad input;
- `security/LoginLockoutTest`: policy, service, and that the password is not
  checked while locked;
- `security/RateLimitingTest`: token bucket, rules, 429/redirect, per-user keys,
  X-Forwarded-For handling;
- `security/SecurityCenterAndReviewTest`: overview, "This wasn't me", manager
  review and unfreeze;
- `security/MoneyRulesAndSettingsTest`: money parsing, every risk rule,
  settings validation.

They use small in-memory fakes (`testsupport/Fakes.java`), no database and no
Spring context, so they run in about a second.

## 5. Manual check (5 minutes)
1. Customer: send Rs 100 to someone new: the code step appears; the code is in the
   console; confirm. Send Rs 100 again to the same person: no code.
2. Send more than the daily limit: clear refusal with what is left today.
3. Sign out; enter a wrong password 5 times: "sign-in is paused ...". Admin >
   Transfer & Sign-in Security shows the username; Unlock.
4. Admin: set "Staff review from" to 500; customer sends Rs 600 (with code);
   Bank Manager > Risk Review shows it with reasons; "Suspicious: freeze sender".
   The customer now sees the red "frozen" banner and cannot send money.
5. Customer > Security > "This wasn't me": redirected to set a new password; the
   Helpdesk sees an URGENT ticket with the activity attached.
