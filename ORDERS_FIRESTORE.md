# Orders persistence — #145

AI assistance: OpenAI Codex; #147 trip-owner query and #193 checklist: Claude Code. Shared-contract choices below remain subject to teammate review.

`orders/{id}` stores `tripId`, `requesterId`, `items` (productId/name/unitPriceCents/quantity and optional sizeText),
`commissionCents`, `status` and `createdAt`. The document ID is the Order ID.
Money uses integer CHF cents; Kotlin and rules reject duplicate products, invalid quantities and Int
overflow. Orders contain 1–5 distinct products (MAX_ORDER_PRODUCTS), permitting exhaustive rules
validation without loops. Catalogue and Review explain oversized drafts and disable continuation or
submission until a product is removed; quantities do not count toward this distinct-product limit.
Creation derives the requester from the session, writes PENDING and a server timestamp, and confirms
the saved snapshot through a SERVER read. The trip must be PUBLISHED with a strictly future departure;
the rules enforce eligibility at write time, independently of the preliminary application lookup.
New orders on the authenticated requester's own trip are forbidden: the production adapter returns
InvalidData before writing, and rules also reject direct SDK writes. Existing stored orders and
read access remain unchanged; this creation guard performs no migration or decision transition.
The shared fake also rejects self-orders when a TripRepository is injected, checks the returned trip
ID and session after lookup, and never inserts on lookup failure. Without an injected lookup, creation
keeps standalone fixture behavior. This optional fake check does not emulate production trip timing
or publication validation; those remain enforced by the production adapter and rules.

## Multi-store trip capacity — #569 Part 1

New trips keep `store` and add canonical `storeIds`, immutable `capacity`, `acceptedOrderCount`, and
absolute `returnAt`. Legacy trips remain one-store and unlimited. Accepted orders (paid or unpaid)
occupy capacity until eligible cancellation; pending requests do not. The transactional counter is
separate from C6's `openOrderCount`; rules reject direct, closed, or over-capacity acceptance.

`handoffLocation`/`returnAt` default `OrderTerms.location`/`at`; existing counter-offers remain.
C1's mutually accepted, immutable `agreement.terms` stays authoritative—no handoff mode is added.

Requester queries filter `requesterId == uid`, then sort by createdAt descending / ID ascending locally.
The automatic single-field index suffices; no composite Orders index is required by these queries.
Detail reads allow the requester or the associated trip's current owner. Deletes, and updates other
than the lifecycle transitions below, remain denied.

## Versioned negotiation and frozen terms (#550, C1)

`orders/{id}.revision` is a nonnegative 32-bit integer. An absent revision means zero.
`orderOffers/{id}` stores `revision`, `proposerId`, `feeCents`, `location`, `at` and `status`
(`OPEN`, `AGREED` or `DECLINED`). The fee is nonnegative integer CHF cents, the location is
nonblank and at most 1,000 characters, and `at` is a Firestore timestamp after the Unix epoch.
Revision zero is requester-authored. Both actors must be distinct persisted order participants.

Verified participants use `proposeOrderTerms` and `respondToOrderTerms`. The other participant acts
on the current `OPEN` revision while the order is `PENDING`, the trip is `PUBLISHED` and there is
no payment or refund document. A proposal advances the revision. A valid requester edit also
advances it, so actions for the old revision abort. With an absent offer or a structurally valid
older `OPEN` offer, the current implicit offer uses the requester, order fee and trip handoff.
Malformed, future and incompatible stored offers fail closed.

For #790, the negotiation transaction checks each new proposal against the pending order’s
current `commissionCents`. Equality is allowed, including zero. A higher counteroffer does not
raise the minimum. A requester edit changes the minimum for the new revision.
A lower proposal returns `invalid-argument`. Accepting a legacy low offer returns
`failed-precondition` before reserving capacity. The recipient can still replace or decline it.
Neither denial creates a receipt or event. Exact receipt replays and frozen agreements are
unchanged. Firestore rules deny all client writes to offers and receipts, including batches.
The callable enforces the minimum because its Admin SDK writes bypass those rules.

For #590, the Android mapper must apply these same fallback rules. Its server rescheduling guard
must compare the validated offer timestamp with the current trip schedule before acceptance.

`orderOffers/{id}/operations/{operationId}` is a server-only, create-once receipt containing
`signature`, which binds the actor, action, expected revision and proposal fields or decision.
After participant authorization, exact replay succeeds without writes even after revision advance.
Conflicting reuse is rejected. Clients have participant-only offer reads and no receipt access.

Acceptance freezes `orders/{id}.agreedTerms` with `revision`, `proposerId`, `acceptedBy`, `feeCents`,
`location`, `at` and `totalCents` (items plus fee), and updates commission, provider and order
status. Acceptance and decline each commit the offer, order, receipt and canonical decision event
together. Decline also decrements the open-order count. Later lifecycle writes preserve the agreement.
See [checkout and the legacy cutover](PAYMENTS_FIRESTORE.md#negotiated-stripe-checkout-and-handoff-486).

### Payment deadline (#603)

AI assistance: OpenAI Codex.

Mutual acceptance through `respondToOrderTerms` writes the immutable Firestore timestamp
`orders/{id}.paymentDueAt` in the same transaction as the frozen terms, decision event and receipt.
The deadline is 30 minutes after the trusted Functions clock sample for the successful acceptance.
Exact replay preserves it. Historical accepted orders without a deadline retain their existing
behavior and never expire for nonpayment. A present malformed deadline fails decoding.
At the deadline, the Commando can call `expireUnpaidOrder({orderId})` for a definitively unpaid
accepted order. The transaction sets `expiredUnpaid: true`, releases trip counters and publishes
requester `ORDER_EXPIRED` without a reliability write. Exact replay returns the stored result.
The Commando first refreshes payment status to recover abandoned checkout via #571. Missing
intent IDs require lookup; a definitive empty lookup releases versioned attempts only after the existing
24-hour safety window. Unresolved payments and late-capture refunds block a new expiry.

The order fake checks public payment identity, Stripe failure, refund absence and modeled settlement
evidence. Its models do not contain private Stripe reservations or late-capture refund records,
the trip open-order counter, or atomic expiry events. A matching FAILED Stripe fixture therefore
assumes definitive provider recovery; Functions and production-rule tests verify those guarantees.

Stripe checkout is required by default, so direct SDK acceptance cannot create an undated order.
Keep it required while deadlines are enforced: do not set `paymentConfig/checkout.stripeRequired`
to `false`.

## Shared Sprint 4 lifecycle contract

| Source | Action | Target | Actor |
| --- | --- | --- | --- |
| PENDING | Accept | ACCEPTED | Associated trip owner |
| PENDING | Reject | REJECTED | Associated trip owner |
| PENDING | Cancel | CANCELLED | Order requester |
| ACCEPTED | Mark ready for handoff | READY_FOR_HANDOFF | Associated trip owner |
| READY_FOR_HANDOFF | Confirm receipt | DELIVERED | Order requester |
| ACCEPTED | Cancel accepted order (#388) | CANCELLED | Associated trip owner |

READY_FOR_HANDOFF and DELIVERED are implemented by #194. No other transition is valid. A repeated request whose stored status is
already the requested target is idempotent and returns Success without writing. If a competing or
earlier action produced any other status, the operation returns AlreadyDecided with the latest persisted
order. Every transition must run in a Firestore transaction, change only `status`, re-check the active
session, and be enforced independently by production rules. Consequently, cancellation racing with an
owner decision has exactly one winner; the loser receives the persisted winner rather than overwriting it.

`decideOrder(id, ACCEPT/REJECT)` atomically validates ownership and changes only PENDING status to
ACCEPTED/REJECTED. Identical finals return Success; opposite finals return AlreadyDecided(persistedOrder),
without writing. Rules denials reconcile only authorized final snapshots through a read-only transaction.
Decisions ignore trip status/time and deny legacy self-orders, which remain readable.

#194: `markReadyForHandoff(id)` uses the same owner-authorized transaction infrastructure to change
only ACCEPTED to READY_FOR_HANDOFF. Ownership comes from the persisted associated trip; requesters,
outsiders and legacy self-orders are denied before idempotency or conflict details are returned.
Authorized repeats at READY_FOR_HANDOFF return Success(persistedOrder) without writing; every other
status returns AlreadyDecided(persistedOrder), which means an invalid transition, not a terminal order.
Only status changes: items, requester, trip, commission and creation timestamp stay immutable.
Rules independently enforce both owner transition edges and deny repeated direct writes. Transactions
read current order/trip state and recheck session identity on retries; permission denials reconcile
through an authorized read-only transaction without retrying the denied write. Missing/unreadable
documents retain the existing error mapping. Committed status survives fresh repositories/restarts;
session loss or cancellation cannot undo a commit, but ended sessions cannot display its late result.
Order Details shares one saving/outcome state for decisions and readiness, displays persisted results,
uses authoritative conflicts, and keeps confirmed content on recoverable failures for retry.

Integration with #206: order creation and Accept/Reject publish their canonical notification event
atomically with the order write. Cancellation and readiness also publish their required events (#509)
without removing earlier placement events. Checklist eligibility remains ACCEPTED only, so ready orders leave its aggregation while
saved purchased quantities remain. Ghali/team must agree quantity accounting across lifecycle changes.
No shopping-completion prerequisite or trip-status/time restriction is added.
`cancelOrder(id)` atomically verifies requester ownership and changes only PENDING to CANCELLED.
Repeating cancellation returns the persisted CANCELLED order without another write. This requester operation
cannot cancel accepted or rejected orders. A trip owner, outsider or signed-out caller cannot use it on the requester's
order. Cancelled orders remain queryable history; no document or immutable order field is deleted.

#194 receipt confirmation: `confirmReceipt(id)` authorizes the persisted requester before any outcome
and atomically changes only READY_FOR_HANDOFF to DELIVERED. Authorized DELIVERED repeats return
Success without writing; other statuses return AlreadyDecided with the persisted order. Owners who
are not the requester and unrelated callers are denied, including repeats and conflicts. Rules enforce
the exact transition and status-only changes independently, rejecting repeated direct writes and
reversals. No delivery timestamp, payment, reward, or trip completion is introduced.
The receipt transaction reads the trip owner before writing the delivery reliability counts.
Order Details also requires a readable trip; it exposes confirmation only to the ready order's requester,
disables it while saving, and displays repository-confirmed results through the shared mutation state. Session
changes suppress late results but cannot undo committed delivery. Older clients that do not recognize
DELIVERED cannot decode delivered orders; coordinate application and production rules rollout.

Integration boundaries: requester and owner cancellation retain distinct authorization policies.
Creation publishes ORDER_PLACED to the owner; Accept/Reject and readiness publish their matching events
to the requester. Both cancellations require requester and owner events in the same transaction (#509).
DELIVERED publishes no event; existing events remain immutable across all transitions.
Checklist eligibility remains ACCEPTED only, so ready orders leave its aggregation while
saved purchased quantities remain. Ghali/team must agree quantity accounting across lifecycle changes.
No shopping-completion prerequisite or trip-status/time restriction is added.

#147: `getOrdersForTrip(tripId)` checks the trip owner, then queries `tripId == id` and sorts locally
like requester queries. Rules allow that list only when the caller owns `trips/{tripId}`; an unfiltered
or foreign-trip query is denied. The automatic single-field index suffices.

All operations check session identity before/after suspension. Cancellation propagates. Missing documents
return NotFound when readable; a lookup denied by rules remains PermissionDenied (including an
unreadable/missing trip). Unavailable/network failures use Unknown. Retry uncertain decisions with the
same ID/intent, even from a fresh repository. Cancellation/session loss cannot undo committed writes;
their results are withheld from ended sessions. Server reads intentionally fail offline.

Rules enforce identity, eligible trip, exact order/item fields, nonblank product IDs/names, integer
prices/quantities, line and overall Int totals including commission, unique products, timestamp,
initial status and immutability. Snapshots are requester-supplied estimates, not certified catalogue prices.
The optional `items[].sizeText` captures the store's package label at selection time. Omit it
when unknown. Rules accept a nonblank string of at most 100 characters. Older orders remain
readable, and totals continue to use the stored unit price and quantity. Release the compatible
Firestore rules before an app build that writes the new field. Older app versions can read new
orders, but a pending-order edit from an older build can omit the label when replacing the item list.
Malformed stored snapshots fail decoding. The 5-product schema bound requires shared-contract review.

Review creates one order ID per intent and saves it, with the exact items and commission, in the order
session's saved state and in private per-account device preferences before the first attempt (#620,
#728). Every retry reuses that ID: the repository first
looks the ID up on the server and recovers an already-committed order before checking current trip
eligibility or writing. Network and unknown failures, as well as cancellation, keep the intent because
they may follow a commit; any other returned error releases it and unlocks the current basket.
Successful confirmation releases it, so a later intentional identical purchase is distinct.
Submissions are serialized. The intent survives leaving Review, process death, a swipe-away, force stop
and reboot: the account's next session restores it, keeps the basket locked and reconciles it by ID on
Retry. A completed sign-out drops it, and another account never reads it (see `docs/offline-writes.md`).

Run `./gradlew check assembleDebug` and `bash scripts/ci/run-firebase-emulator-tests.sh`.
The Orders security profile tests the real SDK/adapter with production rules and explicit SERVER reads.
Before production activation, the Firebase project owner must review and deploy rules/indexes to the
confirmed project, then record an Android persistence check. No production deployment is performed or
claimed by these changes. Local emulator success is not evidence of production configuration.

#193: `shoppingChecklists/{tripId}/items/{key}` stores only the trip owner's purchase progress: one
document per checked product, with its `productId`, the `quantity` it was checked for and a server
`updatedAt`. The key is the lowercase hex SHA-256 of the product ID, so IDs that order rules accept
but document IDs cannot hold (with '/', '.', '..', over 1500 bytes) still work.
Products and quantities are recomputed from the trip's ACCEPTED orders (`buildShoppingChecklist`), so
orders are never copied. An item stays checked only while its checked quantity covers the current
requirement. Checking writes the product's document and unchecking deletes it, so toggles never touch
other products, there is no product limit, and unchecking before any save is a no-op. Rules allow
reads and writes only to the owner of `trips/{tripId}`, with exact fields, a key matching the
product ID's hash, a positive integer quantity and a server timestamp.

## Paid multi-store shopping progress (#593)

The old `shoppingChecklists/{tripId}/items/*` documents stay stored but are ignored; rules now keep
them readable to the trip owner and deny every write. This deliberately
resets visible progress at rollout: product totals cannot be assigned safely to individual paid order
lines, and migrating them could mark a late-confirmed quantity as purchased.

Per-order-line progress is written only by `setShoppingChecklistPurchased`:

- `shoppingChecklists/{tripId}/lineGroups/{itemKey}`, where `itemKey` is lowercase SHA-256 of the
  globally unique `<storeId>:<productId>` order snapshot ID. It stores `productId`, derived `storeId`,
  server `updatedAt`, and `lines`, a map keyed by lowercase SHA-256 of `orderId + "/" + productId`.
  Each line has immutable `orderId`, boolean `purchased`, positive integer `version`, stable
  `lastOperationId` and server `updatedAt`. Absence means unpurchased version zero. A line whose
  replacement was accepted keeps its key; the app shows it unpurchased while its `updatedAt` is not
  after the proposal's `proposedAt`, so a tick of the original product never buys the replacement.
- `shoppingChecklists/{tripId}/operations/{operationId}` is an immutable backend-only receipt with
  `actorId`, `itemKey`, sorted `lineKeys`, boolean `purchased`, `expectedVersions`, `resultVersions` (by order ID)
  and server `createdAt`.

In one transaction, the callable first returns the durable receipt of a replayed operation ID, even
after later operations or a later change to the order; reusing the ID for a different payload is
rejected. Otherwise it reads and verifies the authenticated trip owner, immutable order lines and
provider-confirmed Stripe payments, then updates one line-group document and creates its receipt, so
an order changed before the commit retries the transaction. All lines in the displayed group change
atomically. A CAS mismatch changes nothing. Trip status is not checked: the owner keeps ticking while
the trip is closed or completed, and a trip is only cancelled once none of its orders is ACCEPTED.
Client rules allow the owner to read line groups and deny every direct write and every receipt read,
avoiding Rules document-access and multi-write limits.

## Structured chat delay notices

Delay notices reuse `orders/{orderId}/messages/{messageId}` with immutable `senderId`, `createdAt`, `text` and `delayMinutes` (whole minutes late, 1–240). The structured duration drives localized rendering; the fixed readable `text` fallback keeps older text-only clients useful.

Only the persisted trip owner can create a notice for an `ACCEPTED` or `READY_FOR_HANDOFF` order on a `PUBLISHED` or `IN_PROGRESS` trip. Closing a trip to new orders permits coordination; `CANCELLED` and `COMPLETED` trips reject new notices. Participant history remains readable, and identical committed same-ID retries do not write again.

Unknown send outcomes retain the original ID and duration for reconciliation. Definitive failures discard both; a subsequent text send uses the typed draft, while the delay-specific retry explicitly submits the failed duration with a new ID.

### Notification reader compatibility prerequisite

The compatibility APK accepts legacy and recipient-suffixed cancellation IDs, preserving stored read
state and visibility. It does not publish additional events or change Firestore rules. Unknown canonical
future event types are skipped. Neutral cancellation wording supports either recipient.
Release this reader before #509 activation. Installation is not enforced: obsolete APKs may reject
suffixed IDs, and strict activation rules reject their incomplete writes. Mixed-version compatibility
is not guaranteed; the agreed #509 cutover below coordinates rules deployment and APK updates.

## Commando cancellation of accepted orders — #388 / #401

AI assistance: Claude Code.

`cancelAcceptedOrder(id)` uses the shared transition transaction with source `ACCEPTED`, target `CANCELLED` and persisted-owner authorization:
only the associated trip owner, excluding self-orders, changes ACCEPTED to CANCELLED. Authorized repeats
at CANCELLED return Success without writing; every other status returns AlreadyDecided(persistedOrder).
The transition commits atomically with an `orderEvents/{id}_ORDER_CANCELLED` event addressed to the
requester and an `orderEvents/{id}_ORDER_CANCELLED_{ownerUid}` event addressed to the persisted trip owner.
Rules require both events alongside the status/counter changes; denied writes roll back the whole transaction.

Trusted times come from the server, never from the device: the acceptance time is the `occurredAt` of the
existing `ORDER_ACCEPTED` event and the cancellation time is the `occurredAt` of `ORDER_CANCELLED`.
`isPenaltyFreeCancellation(acceptedAt, cancelledAt)` classifies a cancellation strictly within
`COMMANDO_CANCELLATION_GRACE` (10 minutes) as penalty-free; the reliability score (#387) consumes it.
For paid Stripe cancellations the reliability rules use the first trusted request time instead
of the final cancellation event. Unpaid expiry has its own transition and does not count.
Both recipients use the existing order-decisions preference. READY_FOR_HANDOFF and later cannot be cancelled.
With no payment or a FAILED payment, cancellation requires no refund document; otherwise rules require
a matching CONFIRMED refund and payment. #407/#506 own orchestration. Pending, failed or uncertain
refunds cannot commit cancellation or its events.

### Notification publication and rollout — #509

Requester PENDING cancellation publishes the same two cancellation events. Owner UIDs come from the
trip read inside the order transaction, never caller input. ACCEPTED → READY_FOR_HANDOFF atomically
publishes `{id}_ORDER_READY_FOR_HANDOFF` for the requester. All event times are server timestamps.
Read-back and idempotent repeats publish nothing; refund confirmation alone publishes nothing.
Negotiated acceptance and rejection reuse `{id}_ORDER_ACCEPTED` and `{id}_ORDER_REJECTED`.
The negotiated event goes to the offer proposer. Legacy decision events go to the requester.
Historical events remain readable without migration or backfill; the additional owner cancellation ID
is validated against its recipient during decoding and against trip ownership by rules.
Both new events use `orderDecisions`; visibility is fixed at first materialization, including permanent
muted records. Reprocessing preserves stored visibility and read state. No inbox storage changes are needed.
Publisher: Marwa Saidi; the team agreed to deploy immediately after #515 approval and merge.
Deployment access, tester APK distribution and owner approval of obsolete-client limitations are confirmed.
Follow the [#509 cutover](NOTIFICATIONS.md#shared-firebase-cutover-for-509), including retained-event handling on rollback.
Publication has no runtime switch: every #509 build publishes these events and requires matching rules.
Distribute the compatibility reader first; no minimum-version enforcement exists and installation cannot
be forced. Old readers may reject suffixed IDs, old incomplete writes are denied by new rules, and new
publishers fail against old rules. The owner-approved cutover accounts for these obsolete-client limitations.
No historical cancellation replay is attempted. #420 owns mandatory-payment handoff policy; #506 owns paid
finalization/recovery. Trusted provider refund confirmation remains a dependency beyond simulated rules.

A race between `cancelAcceptedOrder` and `markReadyForHandoff` on two devices leaves exactly one winner:
the loser returns AlreadyDecided(persistedOrder), and `ORDER_CANCELLED` exists only if the cancellation won.

After an unavailable/deadline-exceeded cancellation write, the adapter re-reads the same order in a
read-only, actor-authorized transaction. A persisted CANCELLED result is an idempotent success;
a competing status uses the existing AlreadyDecided result. An unchanged source status keeps the
original error. Recovery never resubmits the write or retries a failed recovery read, and session
checks still apply. The server-validated late-cancellation alternative uses the same recovery path.
When cancelling a published trip, an unresolved refund keeps its order ACCEPTED and the trip
PUBLISHED. Resolve each order separately, then cancel the trip through its existing open-order guard.
Confirmed refunds,
cancellation events and counter changes already committed are preserved on retries. Provider
confirmation and deployment remain dependent on #505/#484; this recovery does not enable refunds.

## Trip cancellation — #396 / #449

AI assistance: Claude Code.

`transitionTrip(id, TripTransition.CANCEL)` lets the trip owner withdraw a PUBLISHED trip (PUBLISHED to
CANCELLED) through the same transaction as Close and Complete. Like Complete, it is refused with
`OrdersStillOpen` while an order is PENDING, ACCEPTED or READY_FOR_HANDOFF, so the owner must first
settle them (reject, cancel or deliver). A cancelled trip leaves discovery, refuses new orders and
order edits, and stays readable by id so requesters keep the trip of their past orders.

Rules cannot query orders, so each trip counts them in `openOrderCount`: creating an order adds one
and settling it removes one, in the same atomic write that names the order in the private
`tripOrderCounterWrites/{tripId}` (unreadable, so the trip exposes no order ID). Publication must set
it to 0. The
rules require that move, refuse any other counter change, and allow Cancel and Complete only at zero,
even for a direct write. The transition transaction re-reads the counter, so an order placed after the
order query still refuses with `OrdersStillOpen`. The counter never goes below zero.

Trips written before #449 have no counter: they cannot be cancelled or completed, and their open
orders cannot be settled, until `tools/trip-counters/backfill.mjs` sets it from their orders.
Rollout (Ghali, in one sitting; older app versions cannot create or settle orders under these rules,
and this version cannot under the old ones):

1. Release the app version that includes #449 on GitHub Releases and have every tester install it.
   Older APKs are then refused (publishing a trip, placing or settling an order), never half-applied.
2. Deploy the rules: `firebase deploy --only firestore:rules --project command-o`.
3. Set the counters: `node tools/trip-counters/backfill.mjs --project command-o` (dry run), then the
   same with `--write`. A trip changed meanwhile fails its commit; rerun until no counter is left.

## Meetup proposals (#389)

A chat message may carry `meetup: {location, at, response}` instead of `delayMinutes`, with readable fallback text. The Firestore adapter normalizes `at` to microsecond precision before writing and comparing retries. The trip owner creates a future PENDING proposal on an active trip and order. Only the requester can finalize it as ACCEPTED or DECLINED; rules preserve the location/time and require server `respondedAt`. Concurrent replies cannot overwrite the first decision. Identical creation/response retries are read-only, including after expiry or delivery. History remains participant-only and permanent; this does not change the trip’s configured handoff point.

## Grocery substitutions (#490)

Three subcollections under `orders/{orderId}` hold the data; the order document is unchanged. Each
item document is keyed by `documentKey(productId)`, the SHA-256 of the ordered product ID (as in the
shopping checklist). Only the requester and the owner of the order's trip can read them, in any
order status.

- `substitutionPreferences/{key}`: `ASK_ME` or `SKIP`, written by the requester while the order is `PENDING`.
- `productPhotos/REFERENCE_{key}`: the requester's private photo of the wanted item (1..204800
  bytes, `MAX_PRODUCT_PHOTO_BYTES`), written while the order is `PENDING`. Photos cannot be listed
  or deleted.
- `replacementProposals/{key}`: the Commando's replacement for an unavailable item, with `name`
  (non-blank, at most 100 UTF-16 code units, `MAX_REPLACEMENT_NAME_LENGTH`), `unitPriceCents`
  (>= 0), `response: "PENDING"` and a server `proposedAt`. The trip owner writes it while the
  order is `ACCEPTED`, together with `productPhotos/REPLACEMENT_{key}` and the requester's
  `orderEvents/{orderId}_REPLACEMENT_PROPOSED_{key}` (#656, see NOTIFICATIONS.md), and only if the
  item is not `SKIP` (no saved preference means "Ask me"). The app sends all three in one
  transaction that reads the order first, so a send made offline fails instead of being queued and
  replayed later. There is one proposal per item; nobody deletes it.
- Only the requester answers a proposal: `response` becomes `ACCEPTED` or `DECLINED` with a server
  `respondedAt`, once, while the order is `ACCEPTED` and before `proposedAt` plus 5 minutes
  (`REPLACEMENT_ANSWER_WINDOW_MINUTES`, mirrored in the rules). The first answer wins. `EXPIRED` is
  never stored: the app derives it from `proposedAt`, and the rules refuse a late answer by server
  time. Without an answer the item is skipped.
- `skippedItems/{key}`: a "Skip it" item the Commando confirmed not buying, with `productId` and a
  server `skippedAt`. Only the trip owner creates it, once, while the order is `ACCEPTED` and not
  settled, and only if the requester's saved preference is `SKIP`; nobody changes or deletes it.
  The app sends it in one transaction, never queued offline. The shopping callable refuses to tick
  a skipped line, and the handoff settlement does not charge it.
- An answer never changes the order's `items` or `totalCents` (handoff needs
  `payment.amountCents == totalCents`). The proposal keeps the replacement's `unitPriceCents`; the
  price difference is paid or refunded at checkout, in a separate payment issue.

Like the order itself, which clients cannot delete, preferences, photos, proposals and skips are
kept after the order ends. Deleting order data, photos included, belongs to a separate retention issue.

The rules are not live until they are deployed.

## Private handoff instructions (#557)

`orders/{orderId}/handoff/details` stores `instructions` (at most 200 characters, `""` when cleared)
and `updatedAt` (server time). The order's requester and the owner of its trip can read it, and only
the campus-verified requester can write it, while the order is `ACCEPTED` or `READY_FOR_HANDOFF`.
Before acceptance and after the order ends (`DELIVERED`, `CANCELLED`, `REJECTED`), both are denied;
the document stays in Firestore but no client can read it. Lists and deletes are denied.
`HandoffDetailsRepositoryFirestore` reads with `Source.SERVER` and saves in a transaction, which is
never queued offline. Offline, the order details screen shows the account's last confirmed copy from
`SessionCache`, read-only.
