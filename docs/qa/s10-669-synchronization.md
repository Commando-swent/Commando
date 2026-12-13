# Order synchronization — #669

AI assistance: OpenAI Codex.

Base: `980880e99c0953e87aa85df73c5fe9f2ee8fb67f`; validation date: 12 December 2026.

The existing Incoming Orders route loaded on entry/resume, so a new remote order was absent from the open list. The new navigation regression fails with main's original OrdersRoutes.kt (missing incoming_orders_card_remote-order node) and passes with the visible-route subscription. It also checks remote cancellation without duplicate rows.

The repository query is filtered by trip ID and validates the owner, decoded trip IDs and session. Unconfirmed snapshots do not become confirmed empty lists. New snapshots invalidate older reads and public-name work. Explicit refresh and reconnect restart failed subscriptions; leaving the resumed route or ending the session cancels observation.

Automated checks include new/repeated/cancelled orders, route disposal/resume, account isolation, filtering, malformed snapshots, and failed-stream recovery. The production-rule emulator case uses separate verified owner/requester/outsider clients to check creation, cancellation, denial and quiet sign-out.

## Scope and remaining validation

No Firestore rules, schema, server mutations or dependencies change. Emulator evidence uses local demo Firebase and production rules; it does not establish deployed-project behavior. A manual two-device Android journey on the final APK remains pending. No manual/device evidence or actual personal time is asserted.

## Commands

- `./gradlew ktfmtCheck check assembleDebug assembleDebugAndroidTest`
- Under local Auth/Firestore emulators: `./gradlew :app:testDebugUnitTest -PfirebaseEmulatorProfile=firestoreSecurity --tests '*ObservationSecurityRulesEmulatorTest'` (the branch-specific test).

The emulator profile enforces zero skipped tests. No `connectedCheck` or manual final-APK journey is claimed.

## Review follow-up — 13 December 2026

Observation failures classified as network unavailable now preserve the confirmed session rows, names and timestamp. Permission and invalid-data errors still invalidate that copy. Repository failure cases are split into focused tests. Targeted repository, Incoming Orders and navigation checks passed: 63 tests, zero failures/errors/skips; ktfmtCheck passed. Manual final-APK two-device submission/cancellation validation remains pending and is not replaced by these automated results.
