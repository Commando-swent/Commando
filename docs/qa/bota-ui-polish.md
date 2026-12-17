# Battle of the App: checkout reliability and UI polish

Reviewed against `main` at `9402a5ce` on 16 December 2026. This is a focused audit,
not certification that every application journey is bug-free.

## Implemented in this PR

**Checkout confirmation race.** A payment update or PaymentSheet completion received
while a checkout read was running was discarded by the loading guard. A captured
`PENDING` result could therefore hide the only confirmation event. Refreshes now
coalesce into a sequential follow-up read, preserving the sheet-completion notice.
Superseded reads do not expose actionable content. Account changes still end the
session; refreshes never initiate a payment.

**Earnings hierarchy and honest sandbox labels.** The settled order total is a large
standalone amount, with pending transfers underneath. An always-visible notice and
English/French transfer labels explain that Stripe uses test funds and does not make
a bank payment. The total includes settled order amounts, including reimbursement;
it is not presented as the Commando's net profit. Calculations are unchanged.

Fixture renders, produced by Robolectric rather than a physical device:

![English settled-order history](../screenshots/bota-polish/earnings-test-mode-en.png)
![French empty history](../screenshots/bota-polish/earnings-test-mode-fr-empty.png)

The README and payment documentation now describe the existing test-transfer
triggers. They no longer describe implemented functionality as future Sprint 9 work.
This PR does not activate live payments or change Firebase configuration.

## Suggested next UI changes

| Screen | Current weakness | Concrete alternative |
| --- | --- | --- |
| Home / order status | The current Home fixture still shows the technical `READY_FOR_HANDOFF` badge. | Use localized sentence-case labels, e.g. “Ready for handoff” / “Prête à remettre”. Keep the progress steps and one prominent “Open order” action. |
| Checkout during reconciliation | A full loading screen hides the amount and order context during refreshes. | Keep the last verified receipt visible with an inline “Checking payment…” status. Disable payment actions until reconciliation completes; never infer confirmation from connectivity or sheet completion. |
| Earnings empty state | Plain text and a refresh button leave a large blank area. | Add a compact empty-state illustration/icon, “No settled orders yet”, and a short explanation of when entries appear. Keep the test-funds notice visible. |

These three suggestions are proposals, not implemented behavior in this PR. Review
both languages, small screens and large fonts before adopting them. Do not invent
arrival estimates, show a shopper as moving without a fresh position, or make
`ACCEPTED` imply that shopping has begun.

## Evidence and remaining validation

- The two original race reproductions fail against the original checkout code.
- Four regressions cover coalescing, sheet completion, account changes and a failed
  superseded read. The full checkout ViewModel suite passes after the fix.
- 105 targeted tests pass across checkout, earnings, Home and French notifications;
  no failures or skipped cases in those suites. The three earnings screen tests also
  pass after correcting the screenshot fixture to include the app's surface background.
- `ktfmtCheck`, `:app:lintDebug` and `:app:assembleDebug` pass.
- An independent code review found no blocking issue in the checkout concurrency or
  account-isolation changes. It did not independently rerun tests.
- No device journey, production Stripe transaction, Firebase deployment, full-app
  test suite or GPS test was performed for this PR. The user's running app and
  Android Studio checkout were left untouched.

AI assistance: OpenAI Codex implemented the changes and drafted this audit; human
review is required before merging.
