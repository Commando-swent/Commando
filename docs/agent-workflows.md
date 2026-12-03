# Reusable agent workflows

These tool-agnostic checklists complement [`AGENTS.md`](../AGENTS.md). They are referenced resources,
not automatically discovered skills: open the matching section when `AGENTS.md` or a human directs
you here. Git and PR mechanics remain in the Wiki.

## Implement a GitHub issue

**Inputs:** issue and acceptance criteria, base revision, constraints, available emulator/services.

1. Read `AGENTS.md`, the issue and only the mapped documents relevant to the feature.
2. Inspect affected production code, callers, interfaces, fakes and existing tests. List affected
   files, contracts, dependencies, risks and unresolved assumptions.
3. Propose the smallest plan and test strategy. Ask a human about consequential product,
   architecture, data, dependency or deployment decisions.
4. Implement focused changes using existing patterns. Preserve production/fake parity and add
   regression coverage for main, failure and risk-specific cases.
5. Run the narrow checks during development and the contract-required checks before handoff.
6. Self-review the diff for unrelated edits, security, stale async results, concurrency, account
   isolation, localization and needless complexity.

**Output:** acceptance-criteria mapping, changed files and decisions, actual command results,
remaining risks/assumptions, unperformed validation and human approvals required.

## Independently review a change

**Inputs:** issue and acceptance criteria, repository revision, diff, claimed test results. Start in a
fresh context when possible; do not rely on the implementer's conclusions.

1. Read `AGENTS.md` and the relevant contracts, then inspect surrounding production code and tests.
2. Check correctness, authorization, data exposure, account/session changes, concurrent and stale
   results, retries/idempotency, lifecycle recreation, localization and architectural boundaries.
3. Confirm fakes match production constraints and tests prove side effects/call counts, denial paths
   and regressions rather than only rendered happy states.
4. Identify duplicated code, unnecessary complexity and missing validation. Verify claimed results
   from evidence; run focused checks when available.
5. Classify each evidence-backed finding as **blocking** or **optional**. Do not approve or merge.

**Output:** findings first with file/line and impact, then open questions, verification performed and
residual risk. If no findings remain, say so and name the untested risks.

## Investigate a bug or requested change

**Inputs:** reproduction or review comment, expected behavior, relevant logs/screenshots, revision.

1. Reproduce or trace the failure before editing. Follow the value and side effect across UI,
   ViewModel, repository, backend/rules and tests; inspect every caller of the shared code involved.
2. State the root-cause hypothesis and evidence. Distinguish a code defect from a contract, fixture,
   environment or deployment mismatch.
3. Fix the root cause once at the narrowest shared boundary. Preserve error handling and validation;
   do not broaden the task into cleanup.
4. Add a regression that fails for the original case, including timing, recreation, direct SDK or
   call-count assertions when those expose the defect.
5. Re-run the focused regression and affected contract checks. For requested changes, map each review
   thread to the change or a reasoned response and request re-review.

**Human intervention:** required when expected behavior is ambiguous, the fix changes a shared
contract, data/deployment coordination is needed, or evidence cannot distinguish competing causes.

**Output:** root cause and evidence, fix and regression, actual verification, remaining limits and
review threads needing a human response.

AI assistance: OpenAI Codex drafted these workflows; teammate review is required.
