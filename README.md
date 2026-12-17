<!-- AI assistance: Claude Code drafted the M3 restructuring of this README. -->

# Command'o

Command'o is an Android app that lets EPFL students do each other's grocery shopping. A student who
is already going to the store publishes a **trip**; other students attach a small **order** to it.
The shopper (the *Commando*) accepts orders, buys the items and hands them over at an agreed place
on campus, for a commission set by the requester.

**Links:** [Figma (M3)](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/Command-o?node-id=0-1) · [Wiki](https://github.com/Commando-swent/Commando/wiki) ·
[Releases and APKs](https://github.com/Commando-swent/Commando/wiki/Releases) · [Architecture](https://github.com/Commando-swent/Commando/wiki/Architecture-Diagram) ·
[GitHub releases](https://github.com/Commando-swent/Commando/releases)

## Implemented features

| Area | What a user can do |
| --- | --- |
| Account | Sign in with email/password or Google; only verified `@epfl.ch` accounts enter the app; reset a forgotten password. |
| Profile | Edit name and photo, set a usual delivery location, switch the app between English and French, read Help & FAQ, set up payouts (Stripe Connect sandbox). |
| Trips | Publish a trip (store, time, handoff point), browse available trips as a list or on the campus map, see one's own trips and their earnings. |
| Orders | Pick products from the store's catalogue, review quantities and commission, choose what happens if an item is unavailable, edit a pending order, follow it in My Orders and Order Details. |
| Shopping | As the Commando, accept or reject incoming orders, shop with a checklist, mark the order ready and hand it over; the requester confirms receipt. |
| Coordination | Chat per order (also offline-aware), announce a delay, propose a meetup, share the live position and track the Commando on the map. |
| Payment | Pay a negotiated order through Stripe sandbox checkout, reconcile refunds and view test transfers after delivery. Card/TWINT availability comes from Stripe configuration; no real bank payout is made. |
| Notifications and ratings | In-app notification inbox with preferences; rate the other person after delivery. |
| Offline | Previously loaded trips, orders and chats stay readable offline; writes that cannot be confirmed are never shown as done. |

## Screenshots

<table>
  <tr>
    <td><img src="docs/screenshots/order-edit/edit-review.png" width="200"></td>
    <td><img src="docs/screenshots/order-chat/conversation.png" width="200"></td>
    <td><img src="docs/screenshots/live-map/selected-order-tracking.png" width="200"></td>
    <td><img src="docs/screenshots/meetup/pending-en.png" width="200"></td>
  </tr>
  <tr>
    <td>Review an order</td>
    <td>Order chat</td>
    <td>Live tracking of the Commando</td>
    <td>Meetup proposal</td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/offline-order-details/saved.png" width="200"></td>
    <td><img src="docs/screenshots/payout-onboarding/ready.png" width="200"></td>
    <td><img src="docs/screenshots/chat-delay/en.png" width="200"></td>
    <td><img src="docs/screenshots/offline-trip-details/requester.png" width="200"></td>
  </tr>
  <tr>
    <td>Order details offline</td>
    <td>Payout setup</td>
    <td>Delay notice in the chat</td>
    <td>Trip details offline</td>
  </tr>
</table>

More screens and their states are in the [Figma](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/Command-o?node-id=0-1) and under [`docs/screenshots`](docs/screenshots).

## Architecture

The app follows MVVM: Compose screens receive state and callbacks, ViewModels expose read-only
`StateFlow`, and repository interfaces isolate Firebase. `MainActivity` hosts `CommandoApp`, which
owns navigation (`CommandoScreens.kt`) and injects session-bound dependencies.

[![Command'o architecture](https://raw.githubusercontent.com/wiki/Commando-swent/Commando/images/commando-architecture-overview.png)](https://github.com/Commando-swent/Commando/wiki/Architecture-Diagram)

- **Android:** Kotlin, Jetpack Compose, Material 3, Coil, Credential Manager (Google Sign-In).
- **Backend:** Firebase Authentication, Cloud Firestore protected by [`firestore.rules`](firestore.rules),
  and Cloud Functions for Stripe in `europe-west6` ([`functions/`](functions)).
- **Location:** device location for distances and live position sharing; a bundled OpenStreetMap
  campus map, so no map API key is needed ([`CAMPUS_MAP.md`](CAMPUS_MAP.md)).

The [architecture page](https://github.com/Commando-swent/Commando/wiki/Architecture-Diagram) explains the MVVM layers and what
each connection uses; the order lifecycle is on [Orders & User Interactions](https://github.com/Commando-swent/Commando/wiki/Orders-and-User-Interactions).
Data contracts are in [`ORDERS_FIRESTORE.md`](ORDERS_FIRESTORE.md),
[`PAYMENTS_FIRESTORE.md`](PAYMENTS_FIRESTORE.md), [`NOTIFICATIONS.md`](NOTIFICATIONS.md) and
[`LIVE_POSITIONS.md`](LIVE_POSITIONS.md).

## Getting started

Requirements: Android Studio, JDK 21 (the code targets Java 17, but the Firebase emulators need
Java 21), Android SDK 37, Node 22 with npm for the emulator checks, and an emulator or device on
Android 9 (API 28) or later. `app/google-services.json` is in the repository, so the debug build
connects to the team's Firebase project `command-o`; you need a verified `@epfl.ch` account to sign in.

```bash
git clone https://github.com/Commando-swent/Commando.git
cd Commando
./gradlew installDebug
```

A local `installDebug` is signed with your own debug key, which is not registered in Firebase, so
Google Sign-In fails on it: sign in with email and password instead. For Google Sign-In, install the
CI-signed APK from the [Releases](https://github.com/Commando-swent/Commando/wiki/Releases) page.

Checks used by CI:

```bash
./gradlew ktfmtCheck
./gradlew check
bash scripts/ci/run-firebase-emulator-tests.sh
```

The emulator script runs `firebase-tools` through `npx`, so no global Firebase CLI is needed. A plain
`./gradlew connectedCheck` skips the emulator-backed Android journeys (order persistence, order
lifecycle, account isolation). With an Android emulator running, use the same command as CI:

```bash
npx --yes firebase-tools@15.32.1 emulators:exec --non-interactive --project demo-commando \
  --config firebase.json --only auth,firestore \
  './gradlew connectedCheck -Pandroid.testInstrumentationRunnerArguments.firebaseEmulatorHost=10.0.2.2'
```

The Stripe functions have their own setup in [`functions/README.md`](functions/README.md).

## Contributing

- Read the wiki first: [Git conventions](https://github.com/Commando-swent/Commando/wiki/Git-Conventions),
  [naming](https://github.com/Commando-swent/Commando/wiki/Naming-Conventions), [PR description template](https://github.com/Commando-swent/Commando/wiki/PR-Description-Template),
  [code review](https://github.com/Commando-swent/Commando/wiki/Code-review) and the
  [communication protocol](https://github.com/Commando-swent/Commando/wiki/Communication-Protocol-&-Time-and-Place-Meetings).
- One issue (or sub-issue) per PR. Branch from `main` (`feature/…`, `fix/…`, `docs/…`), write
  Conventional Commits (subject at most 50 characters), and open a draft PR early.
- A PR stays within 650 changed lines, needs at least one approval, green CI and SonarCloud (at
  least 90% coverage on new code, no new issue), and is merged by its author with a merge commit.
- AI agents follow [`AGENTS.md`](AGENTS.md) and [`docs/agent-workflows.md`](docs/agent-workflows.md);
  AI assistance is disclosed in PRs and reviewed by a teammate.

## Development notes

Gradle verifies dependency checksums in local builds and CI. See
[dependency verification](docs/dependency-verification.md) before updating dependency versions or
responding to a checksum failure.

### Password reset (#397)

"Forgot password?" on the login form asks Firebase (`sendPasswordResetEmail`) to email a reset
link to the trimmed address. The app shows the same "Check your inbox" message for unknown or
disabled accounts, so it never reveals whether an email is registered. The request does not change
the session and the app stores no password or token: the new password is chosen on Firebase's
hosted page with its default email template. Network, rate-limit and other errors offer a retry.

### Campus verification (#529)

Only verified accounts ending exactly in `@epfl.ch` (any case) enter the app, email or Google.
`CampusEligibility` holds the rule; `isCampusVerified` in `firestore.rules` mirrors it for client
creates and updates, while reads and owners deleting their own data are unchanged. Sign-up and
profile email changes refuse other addresses; other signed-in accounts see Verify your email, where
non-EPFL accounts can only switch account. The rules read `email_verified` from the ID token, so
checking again, and each session start of an eligible account, forces a new token; existing
unverified accounts must verify before writing again.

### Android backup

Android backup and Android-to-Android transfer do not carry Command'o's app-managed files
to a restored installation. See the [storage policy and restore checks](docs/android-backup.md).

### Firebase emulator tests

See [Firestore ratings](docs/ratings.md) for the rating schema, security policy and retry behavior.

Firebase emulator tests are grouped by the environment they require:

Under `app/src/test/java`, put each suite in its Kotlin package directory ending in:

- `emulator/auth/` for the Auth emulator.
- `emulator/firestore/adapter/` for Firestore with permissive test-only rules.
- `emulator/firestore/security/` for Firestore and Auth with production rules from `firebase.json`.

Name each test file `*EmulatorTest.kt` and place it under the matching profile. CI discovers and
runs the profile automatically. Security-rules tests must be named `*SecurityRulesEmulatorTest.kt`
and placed in the `firestore/security` profile.

The Kotlin package must match its profile directory. Connect Firebase SDK clients using
`FIRESTORE_EMULATOR_HOST` and/or `FIREBASE_AUTH_EMULATOR_HOST` for the selected profile.

Run every detected profile locally with:

```bash
bash scripts/ci/run-firebase-emulator-tests.sh
```

The security profile is enabled only when `firebase.json` explicitly points to the production
`firestore.rules` file at the repository root.

### App language and Profile support

Profile → Language offers English and French. The choice uses Android app locales
(`AppCompatDelegate`), with AndroidX automatic storage on Android 12 and earlier.
It applies to this app installation, across accounts, and survives recreation and
restart. Android 13+ also exposes these languages in system app settings. Product
names and user-entered data are not translated.

With both debug APKs installed on a dedicated Android API 28–32 emulator, verify
AndroidX storage across process restart with `bash scripts/ci/check-app-language-restart.sh SERIAL`.

Profile → Help & FAQ displays expandable answers and the support email address
`info.commando@gmail.com`, which users can select and copy.
FAQ answers describe the implemented functionality and need team content review.

### App navigation journey test

`AppJourneyTest` runs on an Android device or emulator and follows the connected #130 journey:
email sign-in → available trips → mock map and back → trip details → catalogue → review and
cart retention on Back → submission → My Orders → Order Details → profile editing → mode
switch → trip publication → My Trips → trip details → requester orders → sign-out.

It uses the real navigation graph, screens and ViewModels with in-memory authentication, trip
and product fixtures, with an explicitly injected Orders fake. It checks the demo journey;
it does not validate Firebase persistence, Google OAuth or profile photo uploads. Those
integrations have separate tests. No production account or network connection is needed.

With a device or emulator connected, run only this journey with:

```bash
./gradlew connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.commando.app.ui.navigation.AppJourneyTest
```

The existing CI `connectedCheck` step also discovers it automatically. The instrumented report
is generated under `app/build/reports/androidTests/connected/debug/`.

### Persistent Orders Android check (#145)

The authenticated app uses `OrderRepositoryFirestore` by default; tests may inject a fake.
`PersistentOrderJourneyTest` uses named Firebase clients in `demo-commando`, production rules,
and a fresh authenticated client to check save → My Orders → Details and server persistence.
It skips unless explicitly enabled; it does not test a deployed Firebase project.
CI starts the Auth/Firestore emulators around `connectedCheck` and supplies
`firebaseEmulatorHost=10.0.2.2`, so this persistence journey runs alongside the other Android tests.

With Auth/Firestore emulators running and an Android emulator connected:

```bash
./gradlew connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.commando.app.ui.navigation.PersistentOrderJourneyTest \
  -Pandroid.testInstrumentationRunnerArguments.firebaseEmulatorHost=10.0.2.2 \
  -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
```

Use `firebase emulators:exec --project demo-commando --only auth,firestore '<command above>'`
to run with the checked-in rules. HTTP is allowed only for local emulator hosts in debug builds.
The test saves `cache/persistent-order.png` in the target app for visual inspection.
See `ORDERS_FIRESTORE.md` for schema, error semantics and production deployment prerequisites.

#### Complete order lifecycle Android check

`OrderLifecycleJourneyTest` drives two email/password accounts through the production app:
commando login → publish trip → requester login → catalogue search/quantities → submit →
owner accept → purchase checklist → ready for handoff → requester receipt → DELIVERED after
navigation and a fresh server client. Both accounts re-read the final order and unchanged trip;
role/state-specific controls and rejected repository/forged SDK transitions are checked.
Auth, trips, products and orders use the Auth/Firestore emulators and checked-in rules. Only
accounts and a unique importer-owned product are seeded; every trip/order mutation uses the UI.
Selectors reuse test tags and localized resources; saved IDs, item prices and quantities come
from the fixture and persisted snapshots. No production credentials or deployment are needed.

Run the command above with the class replaced by
`com.commando.app.ui.navigation.OrderLifecycleJourneyTest`. CI's existing `connectedCheck`
automatically includes it when `firebaseEmulatorHost` is provided. The test skips without that
argument. This does not validate Google OAuth, physical location or deployed production rules.

#### Stripe payment Android check

`StripePaymentJourneyTest` pays an order through the production callables and webhook: the
Commando accepts the requester's terms, the requester pays by card in Checkout, the signed
`payment_intent.succeeded` event confirms the payment, then the handoff and receipt end in
DELIVERED. Only Stripe's servers are replaced. In the Functions emulator of a `demo-*` project,
`COMMANDO_EMULATOR_STRIPE=true` in `functions/.env.local` selects
`functions/src/emulator-stripe-provider.js`, and the test plays Stripe's part
(`EmulatorStripe.kt`): it completes the intent and signs the webhook event. Deployed functions
never use the stand-in, so this test does not prove that the Stripe sandbox account works.
The journey stops at DELIVERED; it does not validate a successful payout. The payout triggers
remain enabled, but the stand-in does not implement charges or transfers, so an attempted
emulator payout can fail and retry without contacting Stripe.

Write the two emulator-only files as CI does, then add `functions` to the emulators and pass the
webhook secret:

```bash
npm --prefix functions ci
printf '%s\n' COMMANDO_EMULATOR_STRIPE=true STRIPE_TEST_PUBLISHABLE_KEY=pk_test_emulator > functions/.env.local
printf '%s\n' STRIPE_TEST_SECRET_KEY=sk_test_emulator_fixture STRIPE_WEBHOOK_SECRET=whsec_emulator_fixture > functions/.secret.local
firebase emulators:exec --project demo-commando --only auth,firestore,functions \
  './gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.commando.app.ui.navigation.StripePaymentJourneyTest -Pandroid.testInstrumentationRunnerArguments.firebaseEmulatorHost=10.0.2.2 -Pandroid.testInstrumentationRunnerArguments.stripeWebhookSecret=whsec_emulator_fixture'
```

The test skips without `stripeWebhookSecret`.

The instrumentation configuration excludes legacy `protobuf-lite` from Espresso-contrib, which
otherwise shadows Firestore's runtime ([Android Test issue #999](https://github.com/android/android-test/issues/999)).

### Android namespace

Source packages, generated resources and the installed application ID use
`com.commando.app`; Gradle calls the project `Commando`. The matching Firebase Android
client retains the existing trusted signing certificates. This identity installs separately
from older `com.android.sample` APKs; see [Android identity and validation](docs/android-namespace.md).
