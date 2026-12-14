# Order synchronization — #669

AI assistance: OpenAI Codex.

Base: `980880e99c0953e87aa85df73c5fe9f2ee8fb67f`; validation date: 12 December 2026.

The existing Incoming Orders route loaded on entry/resume, so a new remote order was absent from the open list. The new navigation regression fails with main's original OrdersRoutes.kt (missing incoming_orders_card_remote-order node) and passes with the visible-route subscription. It also checks remote cancellation without duplicate rows.

The repository query is filtered by trip ID and validates the owner, decoded trip IDs and session. Unconfirmed snapshots do not become confirmed empty lists. New snapshots invalidate older reads and public-name work. Explicit refresh and reconnect restart failed subscriptions; leaving the resumed route or ending the session cancels observation.

Automated checks include new/repeated/cancelled orders, route disposal/resume, account isolation, filtering, malformed snapshots, and failed-stream recovery. The production-rule emulator case uses separate verified owner/requester/outsider clients to check creation, cancellation, denial and quiet sign-out.

## Scope and remaining validation

No Firestore rules, schema, server mutations or dependencies change. Emulator evidence uses local demo Firebase and production rules; it does not establish deployed-project behavior. A native two-device APK journey was completed on 14 December 2026, as recorded below. It validates the local variant against demo Firebase with production rules; it does not validate deployed Firebase, Google OAuth or release signing. No actual personal time is asserted.

## Commands

- `./gradlew ktfmtCheck check assembleDebug assembleDebugAndroidTest`
- Under local Auth/Firestore emulators: `./gradlew :app:testDebugUnitTest -PfirebaseEmulatorProfile=firestoreSecurity --tests '*ObservationSecurityRulesEmulatorTest'` (the branch-specific test).

The emulator profile enforces zero skipped tests. No additional `connectedCheck` run is claimed. The native paired-device APK journey below is separate from these automated checks.

## Review follow-up — 13 December 2026

Observation failures classified as network unavailable now preserve the confirmed session rows, names and timestamp. Permission and invalid-data errors still invalidate that copy. Repository failure cases are split into focused tests. Targeted repository, Incoming Orders and navigation checks passed: 63 tests, zero failures/errors/skips; ktfmtCheck passed. Two-device APK validation was still pending at this earlier handoff; it was completed separately on 14 December below.

## Two-device APK journey — 14 December 2026

**Result: passed on two independent Android emulator instances.** This is an agent-operated native
UI journey using `adb input`, not a Robolectric test or an instrumentation test with a fake
repository. The owner remained on the resumed Incoming Orders route throughout submission and
cancellation: no owner refresh, navigation, restart or other input occurred after the empty state.

### Exact build and environment

- Application code: `52ab58acc0292aeb39442b632acb1686ff25228d` (the reviewed PR head).
  This follow-up changes only QA evidence; it does not change the tested application code.
- Build: `./gradlew :app:assembleLocal` passed. APK: `app-local.apk`, package
  `com.commando.app.local`, SHA-256
  `fef5343c29a124d8c365bec90b1d4f67c5ba63afb34baa5e3a86e3b3d6efbb6c`.
- Owner: `emulator-5556`; requester: `emulator-5558`. Both are independent read-only Pixel_10a
  AVD instances on Android 17 / API 37; exact fingerprints are in [build.json](s10-669-two-device/build.json).
- Two distinct synthetic `@epfl.ch` accounts were created and marked email-verified in the local
  Auth emulator, then signed into through the APK's email/password UI. Sanitized account evidence:
  [accounts.json](s10-669-two-device/accounts.json). No tokens or passwords are included.
- Firebase project: `demo-commando`, local Auth/Firestore, checked-in production rules from the
  same application commit. Only setup fixtures (accounts, profiles, one future trip and one
  catalogue product) were seeded; the order creation and cancellation were performed through
  the requester APK and enforced by those rules.

### Steps and observations

1. Owner signs in, switches to Commando, opens its trip and **View orders**. The screen confirms
   **No orders on this trip yet**. Keep this screen open for the rest of the journey.
2. Requester signs in on the other device, finds the same trip, adds **QA Milk** in Catalogue,
   opens Review Order and taps **Place order**. The requester sees **Your order is sent**.
3. Without touching the owner device, its open Incoming Orders list displays exactly one
   **PENDING** row for order `f0974103-7538-4a03-b15c-6bbb594d671b` and requester **Requester QA669**.
4. Requester opens My Orders, selects the order, taps **Cancel order** and confirms cancellation.
5. Without touching the owner device, the same row changes to **CANCELLED**. Its order ID is
   unchanged. Both native UI hierarchies contain exactly one matching order row; independent
   Firestore snapshots contain exactly one order document before and after cancellation.

| Owner: empty, left open | Owner: automatic submission update | Owner: automatic cancellation update |
| --- | --- | --- |
| <img src="s10-669-two-device/owner-before.png" width="220" alt="Owner incoming orders empty before remote submission"> | <img src="s10-669-two-device/owner-pending.png" width="220" alt="One pending order appeared automatically"> | <img src="s10-669-two-device/owner-cancelled.png" width="220" alt="The same single order row changed to cancelled"> |

Requester evidence: [Review](s10-669-two-device/requester-review.png),
[confirmation](s10-669-two-device/requester-sent.png),
[cancellation](s10-669-two-device/requester-cancelled.png).

Machine-readable checks and timestamps: [result.json](s10-669-two-device/result.json),
[UI before cancellation](s10-669-two-device/owner-pending.xml),
[UI after cancellation](s10-669-two-device/owner-cancelled.xml),
[server PENDING snapshot](s10-669-two-device/orders-pending.json),
[server CANCELLED snapshot](s10-669-two-device/orders-cancelled.json).

### Limits

These are two Android emulators, not physical handsets. The tested local APK has the same reviewed
application sources but uses the existing local Firebase routing/package variant and debug signing.
This does not establish deployed-project behavior, release signing or real Google sign-in.
No Firebase deployment or production account/data changes were made. Human teammate review of
this scoped evidence remains required; this report is not a human test attestation.
