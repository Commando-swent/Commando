# Android runtime target decision

The current APK keeps `targetSdk = 34`. `compileSdk = 37` only selects the compile
platform; it does not validate the runtime behavior changes enabled by a higher target.
The Android CI emulator currently runs API 34.

The `OldTargetApi` warning is valid. The requested decision is to accept it for the
current course APK rather than change the runtime target during a code-quality cleanup.
This does not establish compliance with any app-store publication requirements.

Before raising the target in a separate change, build the signed APK and validate sign-in,
navigation/insets, notifications, location and payment return flows on API 34 and the new
target's Android version. A successful compile or JVM suite alone is insufficient.

## Sonar tracking

Issue: [OldTargetApi / AaE_JZrTMQ5O23nWoOOa](https://sonarcloud.io/project/issues?id=Commando-swent_Commando&issues=AaE_JZrTMQ5O23nWoOOa&open=AaE_JZrTMQ5O23nWoOOa).

Requested status: **Accepted**, with the rationale above. The authenticated Sonar session
available during implementation exposes the status as read-only; the status change remains
pending for a project member with issue-management access. This document does not claim the
Sonar issue has already been accepted. Lint checks, Sonar rules and coverage thresholds remain
enabled; no baseline, suppression or report filter is added.

AI assistance: OpenAI Codex drafted this decision and the related cleanup.
