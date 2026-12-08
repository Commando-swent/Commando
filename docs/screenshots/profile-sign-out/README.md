# Profile settings and sign-out boundary

Android 14 / API 34, `CommandoS9Api34` emulator, 320 × 480 dp viewport (960 × 1440 pixels at 480 dpi). Debug APK version 1.0 (1).

The production `AppScaffold` and `ProfileScreen` are rendered with sample account data and an injected `AuthException.Network` sign-out failure; no real authentication or provider operation is performed. The test scrolls Help into view, verifies that the complete row and the minimum-48-dp sign-out button are visible, checks separation from each other and bottom navigation, then checks each click callback independently.

- Before: production screen from main `68594a92`, three-button navigation, system font scale 2.0. The stronger full-height assertion fails because the fixed sign-out error leaves Help only partially visible.
- After: application code `be67d3be`. The failure feedback scrolls with settings and is revealed after lifecycle restoration; sign-out remains fixed below a bounded viewport with a reserved gap.
- `normal` uses system font scale 1.0; `max` uses 2.0. Both navigation modes pass with both text sizes. The screenshots show Help scrolled fully into view; the error can be scrolled into view separately.
- Emulator size, density, font scale and navigation mode were restored after capture.

AI assistance: OpenAI Codex prepared the reproduction, layout fix, regression tests and captures.

The JVM regression also reserves 48 dp of additional bottom inset at maximum text size. It fails against main with the same full-visibility assertion and passes with the fix, so the CI regression does not depend on the runner’s default screen/navigation configuration.
