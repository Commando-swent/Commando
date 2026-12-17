# Stripe Connect sandbox

The app uses CHF sandbox payments and Swiss connected test accounts. Card and TWINT
availability comes from the configured Stripe payment methods. Only test credentials
are accepted; no real money or bank disbursement is supported.

`sendPayoutOnDelivery` calls the existing idempotent transfer service after receipt
confirmation changes an order to `DELIVERED`. `resumePayoutOnProblemResolution` retries
eligible delivered orders after a problem is resolved. The service checks the Stripe
capture, confirmed settlement and beneficiary before transferring the final amount.
`SENT` means a transfer to the connected **test balance**, not a payment to a bank.
See the settlement smoke test below for provider validation; merging code does not deploy it.

## Callable contract

Use Firebase Functions in `europe-west6` with a Firebase account whose EPFL email
is verified. The app must keep each response bound to the account that started the request.

| Function | Input | Result |
| --- | --- | --- |
| `startStripeOnboarding` | Empty | `started`, `detailsSubmitted`, `informationRequired`, `transfersEnabled`, `payoutsEnabled`, and a single-use `onboardingUrl` when Stripe needs information |
| `getStripeOnboardingStatus` | Empty | The same five flags, fetched from Stripe when a connected account exists |
| `proposeOrderTerms` / `respondToOrderTerms` | Order ID, operation ID, displayed revision and proposal or decision | Commits a versioned offer or freezes the accepted agreement |
| `getStripeCheckoutOptions` | Empty | Sandbox publishable key and currently available methods |
| `startStripePayment` | `{ orderId, method }` | `{ status, clientSecret }`. Only the requester receives a secret, and only while the existing intent needs customer action |
| `getStripePaymentStatus` | `{ orderId }` | `{ status }` for the requester or trip owner. A null status means there is no provider payment |

`prepareStripeHandoff({ orderId })` freezes the final amount and reconciles
any partial refund. `cancelStripePayment({ orderId })` cancels the active
customer-action Stripe intent when Stripe allows it. The order remains accepted
and can start another attempt only after the old one is definitively cancelled.

Acceptable methods are `CARD` and `TWINT`. The method is fixed once the
operation reserves the order. Reopen the same intent after an interrupted
checkout or call the status endpoint to refresh on return. A card decline keeps
the intent available for retry. The client must treat `unavailable` as
retryable with the same order and method. `failed-precondition` covers an
unpayable order, an unverified beneficiary, an incompatible checkout attempt,
or a creation that needs manual reconciliation.

The onboarding callable uses the contact email from Firebase Auth to create the
Accounts v2 recipient. For onboarding, open the one-use link in the browser, then refresh status when
the app returns to the foreground. Stripe's return page is informational.
If the link has expired, the app requests a new one on the same connected account.

## Tests without Stripe access

From the repository root with Node 22 and the Firebase CLI installed, set
`STRIPE_TEST_SECRET_KEY=sk_test_emulator_fixture` and
`STRIPE_WEBHOOK_SECRET=whsec_emulator_fixture` in the ignored
`functions/.secret.local` for fixture-only runs. If using an existing sandbox
configuration, export its matching webhook secret instead. Then run:

```bash
npm --prefix functions ci
export FUNCTIONS_EMULATOR_HOST=127.0.0.1:5001
export STRIPE_WEBHOOK_SECRET=whsec_emulator_fixture # match functions/.secret.local
firebase emulators:exec --project demo-commando --only auth,firestore,functions 'npm --prefix functions test'
./gradlew check assembleDebug
```

The demo card does not redirect. To supply a payment-specific return URL, set
`STRIPE_PAYMENT_RETURN_URL` in the demo environment.

The Firebase tests use real Auth and Firestore emulators, including the
production Firestore rules, and a deterministic fake Stripe provider. The
signature test uses Stripe's SDK with a generated fixture event.

## Coverage in SonarCloud

CI runs `npm --prefix functions run test:coverage` inside the existing Firebase
emulator command. To reproduce it locally, use that command in place of
`npm --prefix functions test` in the block above, then run:

```bash
python3 scripts/ci/validate-lcov-report.py functions-lcov.info
```

Node 22 writes `functions-lcov.info` at the checkout root, with `SF:` paths
relative to that root. The coverage job downloads the `functions-lcov` artifact
there, validates its production source paths and line hits, and imports it
alongside the Android JaCoCo report. SonarCloud uses the checkout as its base
directory, so Android file paths in the dashboard start with `app/`.

LCOV records JavaScript executed by Node's test runner. HTTP tests still cover
the Firebase Functions emulator, whose separate worker process runs outside
the test runner's coverage collection.

## End-to-end test with Stripe

1. Create or open a Stripe account for the team. Enable Connect in a
   [Stripe sandbox](https://docs.stripe.com/connect/testing) and use the test
   secret key belonging to that sandbox. Keep the Dashboard and Stripe CLI on
   the same sandbox account.
2. Start [Stripe CLI forwarding](https://docs.stripe.com/webhooks#test-webhook)
   in one terminal. Forward platform snapshot events to
   `http://127.0.0.1:5001/demo-commando/europe-west6/stripePaymentWebhook`.
   Use the signing secret shown by the listener.
3. Set the two local secrets in the ignored `functions/.secret.local` file.
   Set the two HTTPS browser return URLs in the ignored `functions/.env.local`
   file. Stripe requires reachable HTTPS URLs for this flow. A team-controlled
   informational page can serve as both URLs for the local demo. Use
   `stripeOnboardingReturn` for an independently hosted Firebase sandbox backend.
   The page directs the user to reopen Command’o and refresh or request a new link.

   ```dotenv
   STRIPE_TEST_SECRET_KEY=<key from the sandbox>
   STRIPE_WEBHOOK_SECRET=<secret from stripe listen>
   ```

   ```dotenv
   STRIPE_ONBOARDING_RETURN_URL=<HTTPS page>
   STRIPE_ONBOARDING_REFRESH_URL=<HTTPS page>
   STRIPE_CARD_PAYMENT_CONFIGURATION=<ID of a card-only Stripe payment method configuration>
   ```
   Create a separate configuration in the Stripe payment method settings for
   each supported method. For TWINT, set `STRIPE_TWINT_PAYMENT_CONFIGURATION`
   to a TWINT-only configuration once the capability is enabled. The backend
   preserves the selected configuration across retries.
4. Start Firebase in another terminal and leave it running while onboarding.

   ```bash
   firebase emulators:start --project demo-commando --only auth,firestore,functions
   ```
5. In a separate terminal, load the sandbox secret into
   `STRIPE_TEST_SECRET_KEY` from the local file without echoing it. Set
   `COMMANDO_DEMO_PASSWORD` to a local-only test password. The script creates or
   reuses two verified campus fixtures in the local Auth emulator. Run the demo.
   Open the printed Stripe link on the first run and enter Stripe's test
   onboarding data. Re-run the command in the same emulator session after the
   beneficiary is ready. The second run verifies CHF 12.50, the correct
   beneficiary, one intent on retry and webhook-driven confirmation.

   ```bash
   FIREBASE_AUTH_EMULATOR_HOST=127.0.0.1:9099 \
   FIRESTORE_EMULATOR_HOST=127.0.0.1:8080 \
   FUNCTIONS_EMULATOR_HOST=127.0.0.1:5001 \
   npm --prefix functions run demo
   ```

The Android Profile entry is available in Commando mode. For a CI APK demo,
use a test Firebase project with these functions installed and configured.
Use the same Firebase test project for Android Auth and the backend.

## Android onboarding on a local APK

The `local` Android build installs alongside the regular app as
**Command’o Local** and connects Firebase Auth, Firestore and Functions to the
host machine through the Android emulator. The Firebase project is `demo-commando`.
Team Firebase and release builds keep their existing settings.

From the repository root, start the local Firebase profile and build and
install the APK on a running Android virtual device:

```bash
firebase --config firebase.android-local.json emulators:start --project demo-commando --only auth,firestore,functions
```

```bash
./gradlew installLocal
```

Use the same sandbox secrets and HTTPS onboarding URLs described above. If
running the payment demo alongside the APK, point the Stripe listener and demo
script at Functions on port `49101`, Auth on `49199` and Firestore on `49180`.

1. Open **Command’o Local**. Use the email and password sign-up in the app
   with a fresh local-only campus identity, such as `commando-demo-apk@epfl.ch`.
   Use the verification link printed by the Auth emulator and return to the
   app to check verification.
2. Switch to **Commando** mode. Open **Profile → Payouts → Continue to Stripe**.
3. Use Stripe test data in the hosted browser form. To test recovery, exit
   before completing it, return to the app and choose **Resume setup**.
4. After submitting, return to the app from Android's recent apps.
   Payouts rechecks Stripe when the screen resumes. Check that the state
   indicates verification or completion. A redirect by itself does not
   confirm the beneficiary's status.

## Requirements before any future live activation

- Verify the team or organization operating the Swiss platform with Stripe.
  Configure the business and support information and complete the
  [account activation](https://docs.stripe.com/get-started/account/set-up).
- Complete [Connect onboarding](https://docs.stripe.com/connect/hosted-onboarding)
  with each beneficiary and a supported CHF payout destination. Verify the
  transfer and payout capabilities and the effects of failed or restricted
  onboarding.
- Decide when the platform transfers funds to the beneficiary. Implement and
  reconcile a separate idempotent CHF transfer and its reversal policy.
  Confirm the platform's fee, dispute and refund responsibilities with the team.
- Configure live HTTPS endpoints, signing and API secrets in the environment,
  and verify the full provider-only rules rollout before enabling live charges.
  The S8 adapter accepts test keys only.
- For TWINT in production, verify the platform's [eligibility and activation
  requirements](https://docs.stripe.com/payments/twint#account-eligibility).
  Verify the Android return from the TWINT app alongside the card path.

AI assistance: OpenAI Codex helped implement the Stripe integration, tests and
documentation. Review the code and run the team sandbox before release.

## Sandbox settlement smoke test (#571)

With the Stripe sandbox onboarding and webhook setup above, make a negotiated payment
and confirm the requester receives the order. Verify the connected test account shows a
single transfer for the final CHF amount. To test a partial refund, accept a lower-priced
substitution before marking the order ready and verify Stripe confirms the difference before
receipt. Open Profile → Earnings in Commando mode, check the amount and the Stripe transfer
status, then open Order Details from the payout notification. Replay the webhook and verify
that the transfer and notification IDs remain unchanged. Stripe's payout schedule handles
movement from the connected account balance to the bank.

For an ambiguous attempt beyond the safe retry window, compare the reserved operation ID
in Firestore with Stripe object metadata before taking any manual action. The backend
does not create a new payment or transfer from an expired key.
