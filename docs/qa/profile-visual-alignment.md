# Profile visual alignment — #797

Base: `bff48737` from `main`, 17 December 2026. Presentation-only changes in
Profile, Edit Profile and the shared settings components.

## Changes

- Reuse the app's headline typography and 20 dp content gutters, removing the
  Profile-specific 16.5 sp title override. A shared header preserves existing
  callbacks, tags and saving guards; settings Back remains outside the scroll area.
- Give Profile and Edit Profile a 104 dp avatar and a 48 dp photo-action target.
  Small review/creator avatars retain their explicit sizes and photo-free layout.
- Reuse the menu icon component for personal information. Increase menu/section
  hierarchy and place optional values below labels, with a deliberate two-line
  ellipsis, so long values do not compete horizontally with actions.
- Keep the fixed sign-out action, scroll/error restoration, account isolation,
  public-name controls, payout tracker and all data/navigation contracts.

## Comparable captures

Robolectric API 34, native graphics, the actual app theme and synthetic UI state.
Before/after use the same test fixture, viewport and locale. Normal captures use
360 × 800 dp; the French editing capture uses 320 × 640 dp and 200% font size.
The main Profile capture includes the shared scaffold; settings/edit captures
show the screen content directly. These PNGs are renderer evidence, not device
captures or proof of backend operations.

| Fixture | Before | After |
| --- | --- | --- |
| Profile | [Original](../screenshots/profile-alignment/before/profile-en.png) | [Aligned](../screenshots/profile-alignment/after/profile-en.png) |
| Edit Profile | [Original](../screenshots/profile-alignment/before/edit-en.png) | [Aligned](../screenshots/profile-alignment/after/edit-en.png) |
| Help / shared settings | [Original](../screenshots/profile-alignment/before/help-en.png) | [Aligned](../screenshots/profile-alignment/after/help-en.png) |
| Edit, French / 200% | [Original](../screenshots/profile-alignment/before/edit-large-fr.png) | [Aligned](../screenshots/profile-alignment/after/edit-large-fr.png) |

`ProfileVisualAlignmentTest` regenerates the four after captures under
`app/build/reports/profile-alignment`. It also checks the affected callbacks,
large-text scrolling, the fixed settings Back action, and a long menu value.
Existing Profile tests cover loading, missing sessions, photo failures,
save/validation states, navigation and sign-out error/scroll behavior.

## Verification

Final local results on 17 December 2026:

- `ktfmtCheck check :app:assembleDebug`: passed. The complete JVM suite ran
  **3,136 tests, zero failures/errors/skips**. Lint reported no findings in the
  Profile package. No assertions or repository build settings were weakened.
- Android 14 / API 34, `UX_P4_API34_A`, isolated 320 × 640 dp viewport:
  **7 checks passed, zero failures/skips**. Five adapted screen checks exercised
  menu/sign-out, editing/photo actions, shared settings, long values and enlarged
  text. A separate French / 200% landscape check verified FAQ expansion, scrolling
  and the fixed Back action. The existing `AppJourneyTest` also passed, including
  Profile editing and sign-out through the application graph.
- Device checks used a temporary local instrumentation harness, removed afterward.
  The application journey uses its existing injected fake repositories. This is
  UI/navigation evidence, not real authentication or Firebase persistence evidence.
  The landscape fixture does not establish full-app state restoration on recreation.
- `git diff --check`: passed. Before/after PNGs use identical fixtures.

One initial run could not initialize MockK's JVM agent in existing ViewModel
tests. Subsequent runs enable local test-JVM attachment through
`JAVA_TOOL_OPTIONS=-Djdk.attach.allowAttachSelf=true -XX:+EnableDynamicAgentLoading`.
This is an invocation-only setting; no application or Gradle configuration is
changed to work around the environment.

Remote CI/Sonar and teammate review have not been run for these local changes.
No Firebase deployment, production-account operation or real payment is involved.
