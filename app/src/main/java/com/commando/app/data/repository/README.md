# Repository domains

Contracts, Firestore adapters, decoders and fakes stay together by domain:

| Directory | Responsibility |
| --- | --- |
| `catalogue` | Product browsing/search and product failures |
| `chat` | Confirmed order conversation history and messages |
| `location` | Commando position sharing and tracking |
| `notifications` | Inbox materialization and preferences |
| `orders` | Order lifecycle, negotiation, substitutions, delivery and shopping checklist |
| `payments` | Payment, refund, checkout and payout-onboarding boundaries |
| `profile` | Public names, photos and usual delivery location |
| `ratings` | Feedback and reliability aggregates |
| `trips` | Trip lifecycle and saved searches |
| `common` | Raw Firestore transport, query/failure helpers and `RepositoryResult<T, E>` |

Domain result names are type aliases to the single shared implementation; each alias retains
its own error type. Construct and match `RepositoryResult.Success` / `RepositoryResult.Error`.
Shared infrastructure does not depend on any domain. Explicit imports show necessary domain
collaboration (for example, orders checking payments and trip counters).

UI operations use `ui/common/UiOperations.kt`: `runUiOperation` maps ordinary failures and
rethrows cancellation; `LoadingGuard` suppresses duplicate loads before coroutine dispatch.
Session/revision guards and domain-specific timeout reconciliation remain at their existing
boundaries. A common helper must not convert an uncertain write into a successful result.

AI assistance: OpenAI Codex.
