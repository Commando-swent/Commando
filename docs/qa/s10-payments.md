# S10 payment recovery and settlement validation

Scope: [#672](https://github.com/Commando-swent/Commando/issues/672) and
[#673](https://github.com/Commando-swent/Commando/issues/673), against main revision
`980880e9` on 11 December 2026. No production regression was confirmed by the automated
checks or the independent static review; the change adds regression coverage to the existing
implementation. Real Stripe sandbox and Android PaymentSheet verification is recorded below. The deployed Firebase project was not modified or revalidated.

## Checkout (#672 / #716)

The additional tests in `functions/test/payment-service.test.js` verify:

- A lost response followed by a fresh service instance and concurrent resumes preserves the
  negotiated total, original operation and single provider intent, and returns an actionable secret.
- A deliberately held provider creation response arrives only after cancellation and replacement.
  The obsolete response is rejected; the replacement remains current and no third intent is created.
- Both participants observe processing as pending. Duplicate trusted success reconciliations confirm
  the same payment, and later reads or checkout attempts do not rewrite it or reopen checkout.

The trusted-confirmation test invokes reconciliation with `verifiedEvent=true`; it does not itself
verify a signature. The existing HTTP webhook test covers signed and unsigned requests.

## Refunds and settlement (#673 / #717)

The additional tests verify:

- Multiple products retain their quantities and agreed fee. A cheaper replacement plus a skipped
  product yields a CHF 9.75 final amount from CHF 18.75 captured, with one CHF 9.00 refund.
- While a partial refund is pending, concurrent cancellation is rejected and both settlement
  refresh paths preserve the original operation without creating a cancellation refund.
- After a confirmed CHF 3.00 partial refund, cancellation reserves only the remaining CHF 9.75.
  A lost response, fresh service instance and concurrent reconciliation after the replay window
  recover the same cancellation. Total provider refunds equal the CHF 12.75 capture exactly.

The fake provider records operation keys and distinct financial objects. Firestore and Auth use
real local emulators with the repository's production rules. These automated regression tests validate server-side transactions
and deterministic provider effects. The separate real-provider validation below calls Stripe servers.

## Reproduce

Use Node 22, the Firebase CLI and the fixture-only environment described in
[`functions/README.md`](../../functions/README.md#tests-without-stripe-access).

```bash
npm --prefix functions ci
firebase emulators:exec --project demo-commando --only auth,firestore,functions \
  'npm --prefix functions test'
```

When connecting to already running emulators, also export `GCLOUD_PROJECT=demo-commando`,
`FIRESTORE_EMULATOR_HOST`, `FIREBASE_AUTH_EMULATOR_HOST`, `FUNCTIONS_EMULATOR_HOST` and the
matching fixture webhook secret. No deployment is required.

## Verification results (11 December 2026)

| Check | Actual result |
| --- | --- |
| Full Functions suite on Auth/Firestore/Functions emulators | 194 passed, 0 skipped |
| Six new regressions after final fixture/assertion review | 6 passed, 0 skipped |
| Targeted Android payment, checkout, refund and settlement suites | 111 passed, 0 skipped |
| `./gradlew ktfmtCheck` | Passed |
| `./gradlew check assembleDebug` | Passed; 2,866 unit tests, 0 failures or skips; lint and debug APK build passed |
| Selected `connectedDebugAndroidTest` suites on Android 14 / API 34 | 3 passed, 0 skipped |
| Independent static review | No blocking findings; suggested assertion, timeout and fixture improvements applied |

The three device tests were `StripePaymentJourneyTest` and `OrderRefundAndroidTest`: the provider
checkout journey through delivery, refund feedback across recreation/rotation in English and French,
and recovery after an unreadable payment. The payment journey uses the demo-only provider stand-in;
the refund device tests use isolated repository data. It does not establish real Stripe behavior or
successful beneficiary payout; the stand-in does not implement charges/transfers, as documented in
the README. APK and instrumentation were built locally from the base revision above; the only source
changes in this work are the new Functions tests and this record.

The initial full Functions attempt used an incorrect emulator Functions source path. A second attempt
with the correct path lacked `GCLOUD_PROJECT` and failed the existing expiry callable test (187/188).
After correcting the local harness, the complete suite passed (194/194 including the new tests).
These were environment errors; no application code was changed to mask them.

## Real Stripe sandbox validation (#672 / #673)

Completed on 11 December 2026 against the real Stripe **test** API, using the unchanged production
Functions locally and two verified local Firebase identities. A pre-existing onboarded Stripe test
beneficiary was bound to the local Commando fixture. No live-mode payments or Firebase deployments
were used. Stripe CLI forwarded 14 genuine provider events to the production signature-verifying
webhook handler; each recorded delivery returned HTTP 204, including all three successful captures.

The accepted cheaper-replacement outcome was seeded locally before calling the production settlement
handler. This verifies settlement/refund behavior; it does not claim a new end-to-end test of the
photo/proposal creation and acceptance UI.

| Scenario | Observed result |
| --- | --- |
| Negotiated revision 1, repeated checkout, interruption and abandonment | CHF 14.00; resumes reused one intent until definitive cancellation; the replacement was the only successful intent |
| Concurrent paid cancellation and repeated reconciliation | Exactly one CHF 14.00 cancellation refund |
| Accepted cheaper replacement after CHF 12.75 capture | CHF 9.75 final amount, exactly one CHF 3.00 difference refund |
| Cancellation after the partial refund | Exactly one additional CHF 9.75 refund; total refunded equals CHF 12.75 |
| Actual Android PaymentSheet, dismissal and process restart | Same intent and operation after restart; one successful CHF 12.75 capture |
| Android participant states | Requester and Commando both displayed CHF 9.75 final and CHF 3.00 partial refund; both later displayed CANCELLED and the confirmed CHF 9.75 remaining refund |

Provider order, intent, operation, refund and webhook IDs are recorded in
[`stripe-sandbox.json`](s10-payments-evidence/stripe-sandbox.json). The JSON also records the exact APK
SHA-256 and Android build fingerprint. The tested APK was variant `local`, application ID
`com.commando.app.local`, version 1.0 (1), on `UX_P4_API34_A`, Android 14 / API 34.

Screenshots:

- [Real Stripe PaymentSheet](s10-payments-evidence/sandbox-android-stripe-sheet.png)
- [Resumable checkout after force-stop](s10-payments-evidence/sandbox-android-resumed.png)
- [Confirmed payment](s10-payments-evidence/sandbox-android-confirmed.png)
- [Requester settlement](s10-payments-evidence/sandbox-android-requester-settlement.png)
- [Commando settlement](s10-payments-evidence/sandbox-android-owner-settlement.png)
- [Commando cancellation and refunds](s10-payments-evidence/sandbox-android-owner-cancelled-refund.png)
- [Requester cancellation and refunds](s10-payments-evidence/sandbox-android-requester-cancelled-refund.png)

## Observations and remaining verification

The first requester-to-Commando account switch showed a transient trip-read permission error.
A cold restart recovered; the reverse account switch then succeeded. The root cause was not
established, and no payment-state divergence was observed. Do not interpret this run as proof that
all account-switch races are absent.

Remote CI/Sonar and teammate review are still required before merge. This validation does not prove
the deployed Firebase configuration, TWINT, real bank payout or live-mode behavior. Parent issues
remain open for review and team sign-off. Record actual personal time separately from estimates.
