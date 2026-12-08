# Scam Shield

Three safety questions before a risky payment. It targets "authorised" fraud,
where the real customer is talked into paying. OTPs and risk scores can't stop
that, because the customer is the one approving the payment.

It is a warning and intervention step, not scam detection. It cannot force a
customer who is being coached to answer honestly. The question box tells the
customer directly that anyone telling them how to answer is a scammer.

## What the customer sees

1. They start a risky payment (rules below).
2. Before any one-time code is sent, they are asked:
   - Is someone on a phone or video call with you right now, telling you to make this payment?
   - Did someone claiming to be police, CBI, customs, RBI or a bank ask you to move money?
   - Were you promised high or guaranteed returns, or asked to pay to release your earnings?
3. **All "No":** the normal one-time code step follows and the money moves once.
4. **Any "Yes":** the payment is stopped and no money moves. The customer sees:
   - an explanation of the scam
   - "Hang up now"
   - helpline **1930** and **cybercrime.gov.in**

   Payments to **new** recipients, and to that recipient, are then paused for
   30 minutes. People they have paid before can still be paid.

## When the questions are asked

Any one of these is enough:

| Rule | Example |
|---|---|
| New recipient, amount at or above the one-time-code threshold | first payment of ₹10,000+ |
| Amount at or above the review threshold | ₹50,000+ |
| Moves 90%+ of the balance (and at least half the code threshold) | ₹7,500 of ₹8,000 |
| Phone, e-mail or password change, or a sign-in lock, in the last 24 hours (amount at least half the code threshold) | ₹5,000+ |

Small payments to people the customer has paid before never trigger the questions.
The thresholds are the existing admin settings (Transfer & Sign-in Security).

## Bank manager

The **Risk Review** tab has a **Scam Shield Alerts** section:

- **Customer is safe: lift** closes that alert, so its pause no longer applies. A note is required.
- **Freeze sender** freezes outgoing transfers on the account. Restore them with the
  existing **Frozen Accounts** flow.

Each alert is handled on its own: closing one never lifts another.

## Settings (`application.properties`)

```
app.scam-shield.enabled=true
app.scam-shield.cooling-off-minutes=30
app.scam-shield.check-valid-minutes=10
#app.ratelimit.scam-check=10/1m
```

## How it is built

**Database:** migration `V7__scam_shield.sql`, which adds the `scam_checks` and
`scam_alerts` tables.

**Flow:**

1. The transfer service throws `ScamCheckRequiredException` before the OTP step,
   and the transaction rolls back.
2. The controller issues a **PENDING** check in its own transaction, bound to
   user + sender account + recipient + amount, and answers
   `428 {code: "SCAM_CHECK_REQUIRED"}`.
3. `POST /api/customer/scam-check` turns it into **PASSED** or **BLOCKED**.
   BLOCKED saves the check, the alert and the pause in one transaction.
4. The transfer is sent again with `scamCheckId` and the same Idempotency-Key.
   The check is used up inside the money transaction, so it rolls back if the
   transfer fails.

**Lock order everywhere:** customer row, then account row(s), then the check
or alert row. This prevents deadlocks.
- The pause is per customer, so the lock is on the customer row. A "Yes" answer
  and a transfer from any of that customer's accounts are handled one after the
  other.
- Today the app allows one account per customer (`createAccount` refuses a
  second), but the database does not enforce that, so the lock does not rely on it.
- Issuing a check takes the same locks, so two identical requests can't create
  two checks.

**OTP response:** the code step's 428 now also carries `code: "OTP_REQUIRED"`.
The `otpRequired: true` field is kept.

## Tests

- `ScamShieldRulesTest` (unit): the trigger rules and the rate limit.
- `ScamShieldMySqlTest` (real MySQL): 20 tests, including races run on real
  threads for duplicate checks, deadlocks and "Yes" against transfers, plus a
  customer with two accounts.
