# S10 payment recovery and settlement validation

Scope: [#672](https://github.com/Commando-swent/Commando/issues/672) and
[#673](https://github.com/Commando-swent/Commando/issues/673), against main revision
`980880e9` on 11 December 2026. No production regression was confirmed by the automated
checks or the independent static review; the change adds regression coverage to the existing
implementation. This record does not establish deployed-project or real Stripe sandbox behavior.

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
real local emulators with the repository's production rules. This validates server-side transactions
and deterministic provider effects; it does not call Stripe servers.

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

## Remaining acceptance evidence

Before closing either issue, replay the applicable cases on the team's configured Stripe sandbox
with two accounts and record the exact app build/device, provider IDs, visible participant states
and results. For #672 cover back, process restart and interrupted checkout. For #673 cover paid
cancellation and an accepted cheaper replacement. Retain screenshots or an equivalent evidence
record, and record actual personal time separately from the proposed estimates.
