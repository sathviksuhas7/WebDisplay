# TrustCircle

A customer chooses someone they trust. Transfers **above the customer's own amount**
then need that person's approval before any money moves. If a scammer pressures the
customer into a big payment, the payment waits, and nothing is sent if the trusted
person declines or doesn't answer.

This is **a prototype inspired by RBI's proposed Trusted Person Mechanism** (draft
directions of 23 Nov 2026, consultation until 14 Dec 2026, proposed start 1 July 2027).
It is not an RBI-compliant implementation (see the limits below).

## How it works

**Setup** (Security tab → TrustCircle)
1. The customer enters the trusted person's WebDisplay account number and an amount
   (minimum ₹1,000).
2. The trusted person must:
   - be another WebDisplay customer
   - be **18 or older** (from their date of birth)
   - have an **ID document approved by the bank**
   - have a **different phone number** from the customer's
3. The trusted person accepts. TrustCircle starts **24 hours later** (the draft's
   cooling period).
4. **Every change waits 24 hours**: raising or lowering the amount, removing the
   trusted person, or opting out. Pending changes can be cancelled. This is paragraph
   76FZC of the Commercial Banks draft; the Payments Banks draft numbers the same rule
   33FZC.
5. The trusted person can **step down immediately**. Protection is not silently
   dropped: the customer's payments above the amount are **blocked** until they choose
   someone new or the 24-hour opt-out finishes. Both sides see it in Security Center.

**A payment above the amount** (equal to the amount needs no approval: the draft says
"beyond")
1. Scam Shield questions, if triggered.
2. **The trusted person's approval:** the request appears in their dashboard, with a
   banner on every tab. The **one hour starts when it is first shown to them**, and
   polling never resets it. They see the amount, the recipient's name and masked
   account, and the sender's name. They **never see the balance**.
3. **Approve** needs the trusted person's own one-time code, sent to their phone on
   file. **Decline** needs nothing.
4. The sender's page continues by itself, then asks for the normal one-time code.
5. The approval is used up with the transfer, once.
   - **Bound to:** sender, recipient, amount and the request ID, so it can't be used
     for any other or later payment.
   - **Valid until:** the earlier of 15 minutes after approval or the one-hour deadline.

**Declined, expired or cancelled:** nothing is sent.

## Safety design

- **Server-side only:** every rule is checked on the server, inside the transfer. The
  browser can't skip it.
- **Lock order** (same as transfers and Scam Shield): customer row, then account rows,
  then relationship row, then approval row. The trusted person's decisions lock only
  the approval row.
- **Race-safe state changes:** every change is a conditional update or happens under
  a row lock, so two actions racing on the same request (approve vs decline, use vs
  cancel, use vs step-down) always end with one consistent result.
- **No `status` in secondary indexes:** a status change touches only the row itself.
  This removed a real MySQL deadlock that the concurrency tests found.
- **Separate approval codes:** approval codes and transfer codes never cancel each
  other.

## Settings (`application.properties`)

```
app.trust-circle.enabled=true
app.trust-circle.cooling-hours=24
app.trust-circle.approval-minutes=60
app.trust-circle.unseen-expiry-hours=24
app.trust-circle.approved-valid-minutes=15
app.trust-circle.min-threshold=1000
#app.ratelimit.trust-invite=5/1h
#app.ratelimit.trust-decision=20/1m
```

## Prototype limits

- **Scope:** WebDisplay's internal account-to-account transfers only, not UPI,
  merchant or recurring payments. The trusted person must be a WebDisplay customer.
- **Notification is in-app only:** the dashboard and banner. There is no SMS or email.
- **Contact checks:** phone and email are not separately verified (the app has no
  verification flags). The ID document is approved by bank staff, but the app does not
  record its type, so it cannot confirm it is an RBI Officially Valid Document.

## Tests

- `TrustCircleRulesTest` (unit): states over time, the "beyond" boundary, 18+, phones,
  bindings, the deadline cap, rate limits.
- `TrustCircleMySqlTest` (real MySQL): 22 tests.
  - **Setup and eligibility:** invitations, acceptance, the 24-hour start, who can be a
    trusted person.
  - **Changes and step-down:** 24-hour changes, step-down blocking, replacing the
    trusted person.
  - **Payments:** approve and decline flows, bindings, rollback, privacy, order with
    Scam Shield, the one-hour clock, code separation.
  - **Concurrency (real threads):** approve vs decline/cancel, duplicate requests, two
    transfers on one approval, use vs cancel, use vs step-down, use vs changes, 50
    mixed rounds.
