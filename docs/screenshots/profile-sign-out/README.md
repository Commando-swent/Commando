# Profile settings and sign-out boundary

Android 14 / API 34, `CommandoS9Api34` emulator, 320 × 480 dp viewport (960 × 1440 pixels at 480 dpi). Debug APK version 1.0 (1).

The production `AppScaffold` and `ProfileScreen` are rendered with sample account data and an injected `AuthException.Network` sign-out failure; no real authentication or provider operation is performed. The test scrolls Help into view, verifies that the complete row and the minimum-48-dp sign-out button are visible, checks separation from each other and bottom navigation, then checks each click callback independently.

- Before: production screen from main `68594a92`, three-button navigation, system font scale 2.0. The stronger full-height assertion fails because the fixed sign-out error leaves Help only partially visible.
- After: application code `be67d3be`. The failure feedback scrolls with settings and is revealed after lifecycle restoration; sign-out remains fixed below a bounded viewport with a reserved gap.
- `normal` uses system font scale 1.0; `max` uses 2.0. Both navigation modes pass with both text sizes. The screenshots show Help scrolled fully into view; the error can be scrolled into view separately.
- Emulator size, density, font scale and navigation mode were restored after capture.

AI assistance: OpenAI Codex prepared the reproduction, layout fix, regression tests and captures.

The JVM regression also reserves 48 dp of additional bottom inset at maximum text size. It fails against main with the same full-visibility assertion and passes with the fix, so the CI regression does not depend on the runner’s default screen/navigation configuration.

## Normal-size Android device captures (PR #642 follow-up)

`device-profile.png`, `device-settings.png` and `device-error.png` are direct,
unretouched screenshots from the Android 14 / API 34 emulator at 1080 × 2400 px,
420 dpi, 100% system font scale and gesture navigation. They show the production
ProfileScreen and AppScaffold from code revision `e8547fcd` executing on Android.
No mockup, generated image, crop or Robolectric rendering is used for these files.

The test profile (Alex Morgan / alex@epfl.ch) is sample data. The failure capture
comes from a controlled network-error callback after tapping Sign out; it is not
a real account/sign-out operation. The native capture asserts that the entire
error message and fixed Sign out button are visible. A separate capture shows
Help and the lower settings before the failure. Button ripple animations finish
before capture. The temporary capture harness is not shipped in the application.

The older compact/200% images above remain stress-test evidence and are not
normal-font examples of the app. The PR now leads with these normal-size native
captures instead of a clipped stress-case comparison.
