# S10 checkout recovery — #716

Parent task: [#672](https://github.com/Commando-swent/Commando/issues/672).
This change adds three focused regressions for interrupted checkout. Production code is unchanged.

## Regression coverage

- Restart after a lost reply preserves the mutually accepted revision, amount and original intent.
- A provider reply held until after abandonment and replacement cannot expose an obsolete secret.
- Both participants observe processing as pending, then the same trusted confirmation; duplicate
  reconciliation neither rewrites the confirmed payment nor reopens checkout.

Existing Firebase fixtures and the fake provider are reused. The delayed-response test has a
15-second timeout. These tests are independent of the refund sub-issue.

## Real Stripe and Android evidence (11 December 2026)

Real Stripe test mode was used with local Firebase Auth/Firestore and the production Functions.
The negotiated revision-1 case captured CHF 14.00. Repeated checkout reused one intent until the
requester definitively cancelled it; only its replacement succeeded.

On Android, the requester opened the real Stripe PaymentSheet, dismissed it, force-stopped the app,
reopened checkout and resumed the exact same intent and operation. The Visa test card then produced
one CHF 12.75 capture, confirmed by a genuine signed webhook. Test captures were refunded afterwards.

[Provider IDs and exact APK/device fingerprints](s10-checkout-evidence/stripe-sandbox.json).
APK: variant `local`, `com.commando.app.local`, version 1.0 (1); Android 14 / API 34.

- [Checkout amount](s10-checkout-evidence/sandbox-android-checkout-before.png)
- [Real PaymentSheet](s10-checkout-evidence/sandbox-android-stripe-sheet.png)
- [Resumed checkout](s10-checkout-evidence/sandbox-android-resumed.png)
- [Confirmed payment](s10-checkout-evidence/sandbox-android-confirmed.png)

## Automated verification

The original combined six-test change passed 194 Functions tests. After separating this sub-issue,
the complete Functions suite passed on this branch: **191 tests, 0 failures, 0 skipped**, on
12 December 2026.
The unchanged Android application previously passed 2,866 unit tests, 111 targeted tests, three
instrumented device tests, formatting, lint and debug APK build. Those Android checks were run on
11 December, before this mechanical test split, and are not claimed as newly rerun checks.

## Review limits

The original Android session showed one transient trip-read permission error on the first account
switch; cold restart recovered and the reverse switch succeeded. Its cause is not established.
No payment-state divergence was observed. This validation does not establish deployed Firebase,
TWINT, bank payout or live-mode behavior. Remote CI/Sonar and teammate review are required before
merge. The parent task remains open for team sign-off.
