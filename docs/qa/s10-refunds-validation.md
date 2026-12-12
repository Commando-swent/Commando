# S10 partial refunds and cancellation recovery — #717

Parent task: [#673](https://github.com/Commando-swent/Commando/issues/673).
This change adds three focused settlement/refund regressions. Production code is unchanged.

## Regression coverage

- Quantities, a cheaper replacement, a skipped product and the unchanged fee produce the exact
  final amount and one refund of the captured difference.
- An unresolved handoff refund excludes concurrent cancellation without another financial operation.
- After a confirmed partial refund, cancellation reserves only the remaining capture. A restarted
  service and concurrent recovery after the replay window preserve the original refund operation.

Existing captured-payment fixtures and the deterministic provider are reused. These tests are
independent of the checkout-recovery sub-issue.

## Real Stripe and Android evidence (11 December 2026)

Real Stripe test mode was used with local Firebase Auth/Firestore and the production Functions.
From CHF 12.75 captured, the accepted cheaper replacement produced a CHF 9.75 final amount and one
CHF 3.00 difference refund. Cancellation reserved only the remaining CHF 9.75. Stripe contained
exactly two successful refunds totalling the original CHF 12.75 capture.

The same amounts were checked in the requester and Commando Android screens. The Commando cancelled
through the app dialog; both accounts subsequently displayed CANCELLED and the confirmed remaining
refund. The accepted replacement outcome was seeded locally before settlement: this run does not
test photo/proposal creation and acceptance UI end to end.

[Provider IDs and exact APK/device fingerprints](s10-refunds-evidence/stripe-sandbox.json).
APK: variant `local`, `com.commando.app.local`, version 1.0 (1); Android 14 / API 34.

- [Requester settlement](s10-refunds-evidence/sandbox-android-requester-settlement.png)
- [Commando settlement](s10-refunds-evidence/sandbox-android-owner-settlement.png)
- [Commando cancellation](s10-refunds-evidence/sandbox-android-owner-cancelled-refund.png)
- [Requester cancellation](s10-refunds-evidence/sandbox-android-requester-cancelled-refund.png)

## Automated verification

The original combined six-test change passed 194 Functions tests. After separating this sub-issue,
the complete Functions suite passed on this branch: **191 tests, 0 failures, 0 skipped**, on
12 December 2026.
The unchanged Android application previously passed 2,866 unit tests, 111 targeted tests, three
instrumented device tests, formatting, lint and debug APK build. Those Android checks were run on
11 December, before this mechanical test split, and are not claimed as newly rerun checks.

## Review limits

One transient trip-read permission error occurred at the first account switch; cold restart
recovered and the reverse switch succeeded. Its cause is not established; no financial-state
divergence was observed. This validation does not establish deployed Firebase, TWINT, bank payout
or live-mode behavior. Remote CI/Sonar and teammate review are required before merge. The parent
task remains open for team sign-off.
