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

Requested status: **Accepted**, with the rationale above. **The issue is still Open;
acceptance is a merge prerequisite for #607 / #611.** A green PR quality gate does not
establish that this existing issue has been accepted.

On 7 December 2026, the review follow-up verified the authenticated account
`adamoujlouq-muzgs@github`: its Organizations page lists no organization memberships,
and the issue list disables “Status: Open, click to change”. A Sonar administrator for
`commando-swent` must either accept this issue with the rationale above or arrange the
required organization/project issue-management access. GitHub organization membership
and successful CI do not demonstrate that this Sonar access is available.

After the status is changed, verify this exact issue is Accepted and record the actor,
date and Sonar activity reference here before checking the acceptance criterion and
resolving the review thread. Until then, keep both open. Lint checks, Sonar rules and
coverage thresholds remain enabled; no baseline, suppression or report filter is added.

AI assistance: OpenAI Codex drafted this decision and the related cleanup.
