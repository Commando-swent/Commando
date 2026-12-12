# Order synchronization — #667

AI assistance: OpenAI Codex.

Base: `980880e99c0953e87aa85df73c5fe9f2ee8fb67f`; validation date: 12 December 2026.

The existing Order Details route read once and refreshed on return, so a remote decision did not update the open screen. The new navigation regression fails with main's original OrdersRoutes.kt (missing REJECTED node) and passes with the visible-route subscription. It drives the real Compose navigation and ViewModel through a deterministic remote-order fixture.

The repository observes one document using the client SDK. Cached/pending snapshots are unconfirmed; confirmed updates are checked against the participant and session. Leaving the resumed route removes the subscription. Retry and reconnect reattach after a terminal listener error. Session end cancels the old subscription.

Automated checks include remote acceptance/rejection/cancellation, route disposal/resume, account isolation, denial, failed-stream recovery, and SDK metadata/Auth-listener cleanup. The production-rule emulator case uses separately authenticated verified clients: the requester observes owner decisions and cancellation; an outsider is denied.

## Scope and remaining validation

No Firestore rules, schema, server mutations or dependencies change. Emulator evidence uses local demo Firebase and production rules; it does not establish deployed-project behavior. A manual two-device Android journey on the final APK remains pending. No manual/device evidence or actual personal time is asserted.

## Commands

- `./gradlew ktfmtCheck check assembleDebug assembleDebugAndroidTest`
- Under local Auth/Firestore emulators: `./gradlew :app:testDebugUnitTest -PfirebaseEmulatorProfile=firestoreSecurity --tests '*ObservationSecurityRulesEmulatorTest'` (the branch-specific test).

The emulator profile enforces zero skipped tests. No `connectedCheck` or manual final-APK journey is claimed.
