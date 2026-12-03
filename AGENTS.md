# Command'o agent instructions

Command'o is an Android application written in Kotlin and Jetpack Compose. Firebase Auth,
Firestore and Cloud Functions support authenticated multi-user flows; location is the main phone
sensor. Human contributors remain responsible for every merged change.

## Before editing

1. Read the issue, acceptance criteria and linked discussion; state unresolved assumptions.
2. Inspect affected production code, callers, interfaces, existing fakes and nearby tests. Search all
   uses before changing a shared contract.
3. Load only the task-relevant sources from the map below. Do not invent project practices.
4. Report intended files, boundaries, dependencies, risks and verification. Ask before a
   consequential product, architecture, data or deployment decision.

## Sources of truth

| Need | Source |
| --- | --- |
| Architecture and feature boundaries | [Wiki architecture](https://github.com/Commando-swent/Commando/wiki/Architecture-Diagram) and the affected package under `app/src/main/java/com/commando/app/` |
| Git, issues, PRs and review | [Git conventions](https://github.com/Commando-swent/Commando/wiki/Git-Conventions), [code review](https://github.com/Commando-swent/Commando/wiki/Code-review), [PR template](https://github.com/Commando-swent/Commando/wiki/PR-Description-Template) |
| Agent lifecycle and task checklists | [Agentic workflow](https://github.com/Commando-swent/Commando/wiki/Agentic-Development-Workflow), [`docs/agent-workflows.md`](docs/agent-workflows.md) |
| Test layout and Firebase profiles | [`README.md`](README.md#firebase-emulator-tests), [emulator runner](scripts/ci/run-firebase-emulator-tests.sh) |
| CI commands | [`.github/workflows/ci.yml`](.github/workflows/ci.yml) |
| Orders, payments and notifications | [`ORDERS_FIRESTORE.md`](ORDERS_FIRESTORE.md), [`PAYMENTS_FIRESTORE.md`](PAYMENTS_FIRESTORE.md), [`NOTIFICATIONS.md`](NOTIFICATIONS.md) |
| Offline, session and connectivity | [`docs/offline-writes.md`](docs/offline-writes.md), [`docs/offline-chat.md`](docs/offline-chat.md), [`docs/session-cache.md`](docs/session-cache.md), [`docs/connectivity.md`](docs/connectivity.md) |
| Firestore helpers, location and ratings | [`FIRESTORE_HELPERS.md`](FIRESTORE_HELPERS.md), [`LIVE_POSITIONS.md`](LIVE_POSITIONS.md), [`docs/ratings.md`](docs/ratings.md) |

## Non-negotiable boundaries

- Compose UI receives state and callbacks; ViewModels own presentation state; repository interfaces
  isolate data sources. Models live in `model/`; data repository contracts, implementations and fakes
  generally live in `data/repository/`. Reuse the affected interface's existing fake wherever it lives.
- Navigation stays in `CommandoApp` with destinations in `CommandoScreens.kt`; screens do not own a
  `NavController`.
- Expose read-only `StateFlow` and keep `MutableStateFlow` private. Publish state atomically and
  reject late results from an old account, trip or request.
- Preserve account isolation. Firestore's disk cache is shared across accounts; session caches, write
  gates and authorization checks are security boundaries.
- Connectivity is a UI hint, not proof of server success. Preserve stable intent IDs, transaction
  idempotency and reconciliation. `PENDING` or `UNCERTAIN` must not trigger a duplicate payment or write.
- For client SDK access, Firestore rules are the authorization boundary. Validate identities, fields
  and transitions there; cover allow and deny cases with production-rule emulator tests.
- Firestore rules protect client SDK access only; privileged Cloud Functions using the Admin SDK
  bypass them. Authenticate and authorize server-side, revalidate business invariants, and cover
  denial paths in Functions tests.
- Keep domain calculations and mutations out of composables. Reuse resources and test tags; update
  both `values/` and `values-fr/` for applicable user-visible text.
- Do not add a dependency, abstraction, broad refactor or infrastructure without task need and human
  approval. Never weaken validation, rules or tests to pass a check.
- Never commit credentials, API keys, webhook secrets or sensitive local configuration. Use the
  documented secret mechanism or ignored local files, and inspect the final diff for secrets.

## Work and verification

Open the matching checklist in [`docs/agent-workflows.md`](docs/agent-workflows.md). Make the smallest
focused change, preserve production/fake parity and add a regression for changed behavior. For
security or concurrency risk, trace actors, trusted data, mutation boundaries, retries, cancellation,
account changes and stale responses; request an independent review.

Run narrow checks while iterating, then every check required by the affected contract. Report commands
and actual outcomes; never report an unexecuted or skipped check as passing.

```bash
./gradlew ktfmtCheck
./gradlew assemble
./gradlew :app:testDebugUnitTest
./gradlew check
bash scripts/ci/run-firebase-emulator-tests.sh
./gradlew connectedCheck
```

- Follow the Firebase profile package and naming contract in `README.md`; use
  `*SecurityRulesEmulatorTest.kt` for production-rule suites.
- Run production-rule emulator tests for authorization or persisted-transition changes, including
  adversarial direct SDK writes.
- A standalone `connectedCheck` can skip Firebase-backed journeys. Run persistent journeys with the
  Auth/Firestore emulators and instrumentation arguments documented in `README.md` and CI; report
  skipped suites explicitly. Run relevant device tests for navigation, lifecycle, sensors or Compose.
- For build, CI, Functions or tool changes, mirror the affected job in `.github/workflows/ci.yml` or
  the command documented beside that tool. State unavailable emulators, credentials or services.

## Human boundary and handoff

Stop for human approval before changing product requirements, public architecture or repository
contracts; adding dependencies or infrastructure; migrating, deleting or backfilling data; deploying
Firebase rules, Functions or releases; accepting mixed-version risk; publishing, pushing, approving
or merging. Agents never approve their own work.

Hand off acceptance criteria covered, changed files and decisions, app-wide interactions, risks and
assumptions, tests added, exact results, skipped validation and approvals still required. Disclose
material AI assistance in the PR template and preserve existing `AI assistance: <tool>.` attribution
in substantially agent-authored files. Never fabricate evidence, results or AI involvement.
