# Notification storage and order events — #201 / #204

AI assistance: OpenAI Codex (implementation, tests and documentation, including c440b5b).

NotificationRepository uses authenticated session identity, SERVER reads and account-change guards.
Screens cannot supply recipients or publish events directly. #204 publishes events through order
writes; #202 adds state management. The inbox supports EN/FR and Order Details navigation. No push/background delivery.

orderEvents/{orderId}_{eventType} stores immutable orderId, recipientId, type and occurredAt.
Types: ORDER_PLACED, ORDER_ACCEPTED, ORDER_REJECTED, ORDER_READY_FOR_HANDOFF and ORDER_CANCELLED.
Additional owner cancellation IDs are `{orderId}_ORDER_CANCELLED_{ownerUid}`; legacy IDs remain readable.
Valid future types are skipped; extra fields ignored.
The trusted expiry callable publishes a requester `ORDER_EXPIRED` (`{orderId}_ORDER_EXPIRED`).
It uses the order-decisions preference and opens Order Details.
Malformed required fields still fail. Order creation publishes ORDER_PLACED in the same batch;
Accept/Reject publishes its event in the same transaction. Rules require both writes together,
validate the persisted transition and recipient, and deny event updates/deletes. Repeated decisions
read the final state without publishing again. Recipient storage tests use admin-seeded events;
integration tests exercise real authenticated order writes.
ORDER_PLACED targets the trip owner; legacy SDK Accept/Reject and ACCEPTED -> READY_FOR_HANDOFF target
the requester.
Negotiated Accept/Reject (`negotiateOrder`) targets the proposer of the decided offer, so a
requester's answer to a Commando counteroffer notifies the Commando; the inbox text says "your offer" (#681).
Readiness atomically publishes ORDER_READY_FOR_HANDOFF. Requester PENDING cancellation and owner ACCEPTED
cancellation atomically publish ORDER_CANCELLED to both participants: canonical requester ID and suffixed owner ID.
Required refunds must be CONFIRMED before cancellation commits; denied/uncommitted transitions publish nothing.
Authorized retries preserve events and publish nothing. READY_FOR_HANDOFF -> DELIVERED publishes no event.

users/{uid}/notificationPreferences/settings stores newOrders/orderDecisions (both default true).
Saves specify only changed toggles; transactions preserve other-device updates and initialize defaults.
users/{uid}/notifications/{eventId} copies its event with visible/isRead. First processing reads current
preferences transactionally; muted records prevent replay, while existing entries retain visibility/read.
ORDER_PLACED uses newOrders; all other supported events use orderDecisions, including handoff/cancellation.

Rules enforce recipient privacy, typed settings, canonical identity, immutable content and read-to-true.
Refresh reloads full recipient history and processes unseen events sequentially; reads/latency grow.
Results sort newest first, then ID (no composite index). Follow-up: pagination/incremental sync
preserving ordering/deduplication (proposal, not implemented).
Run ./gradlew check assembleDebug and Firebase emulator profiles; these do not verify deployed rules.

## Shared Firebase cutover for #206

The repository contains one strict policy, `firestore.rules`; there is no additive or transitional
policy. New builds publish order events and need these rules. Older builds omit events and their
order creation/decisions are denied after this policy is deployed. Mixed builds are not supported.

Yasmine Bennani, the PR author, publishes the rules from merged `main` immediately after #206 merges.
She coordinates the cutover with the team and Firebase project administrator. Confirm deployment
access and a team update window before merging; this is a merge prerequisite. Merging, CI and
emulator runs do not publish rules to the shared backend.

1. Before merging, pause shared-app order operations with the team, arrange the new APK update,
   and retain the previous release SHA, APK and deployed rules for rollback.
2. Immediately after #206 merges, the confirmed publisher checks out clean `main`, pulls the merged
   revision and verifies the Firebase target against the app configuration (`command-o`). Deploy
   only the checked-in rules: `firebase deploy --only firestore:rules --project command-o`.
3. Allow rule propagation, then use the matching new APK to create an order and exercise Accept
   and Reject. Verify the intended recipient, one canonical event per operation and retry safety.
   Emulator success alone does not establish that the deployed backend is ready.
4. Update the team's old APKs before resuming order operations. Record the merged SHA, publisher,
   deployed rules revision and smoke-test results in the PR.
5. If checks fail, keep order operations paused and restore the previous rules and matching APK
   together; reverting only one side leaves an incompatible client/policy pair.

No shared-backend deployment is performed by this PR's local preparation.
[Firebase deployment reference](https://firebase.google.com/docs/rules/manage-deploy).

## Shared Firebase cutover for #509

Publisher: Marwa Saidi. The team agreed to deploy immediately after #515 approval and merge.
Deployment access, tester APK distribution and owner approval of obsolete-client limitations are confirmed.
The #206 publisher assignment above is historical. #509 has no runtime publication switch.

#449 prerequisite completed: Ghali deployed its rules and initialized 46 legacy trip counters on
November 26. Independent read-only verification on `command-o` found 48 trips, 49 orders and 0 counters
to set. No additional trip-counter backfill is required for this cutover.

1. Before cutover, distribute the #511 compatibility reader to supported testers, pause shared order
   operations, and retain the previous release SHA, APK and deployed rules. Installation is not enforced.
2. Immediately after #515 approval and merge, Marwa Saidi checks out clean merged `main`, verifies target
   `command-o`, and deploys its checked-in rules: `firebase deploy --only firestore:rules --project command-o`.
3. Allow propagation and update testers to the matching #509 APK before resuming. New publishers fail
   against old rules; old incomplete writes fail against new rules. Mixed builds are not guaranteed.
4. Smoke-test placement, Accept/Reject, readiness, both cancellation actors/recipients, retry deduplication
   and refund-blocked cancellation. Record release SHA, publisher, rules revision, tester updates and results.
5. If checks fail, keep operations paused and restore matching rules/APK together. Inventory events and
   inbox records already published: rollback does not undo committed order changes or notifications.
   Preserve those records and their read/visibility state; do not delete or replay them. Verify the rollback
   reader/rules can handle retained data before resuming; the original APK may require a compatible reader.

CI and emulator results do not establish shared-backend readiness. This documentation update performs no deployment.

## Notification state management — #202

NotificationsViewModel loads inbox and preferences independently and clears both on session changes.
Saves are serialized per page: its UI must disable mutation controls while Content.isSaving is true.
Other pages remain usable. Further writes on the saving page are ignored, rather than queued.
Preference saves send only changed toggles, then reload authoritative settings from all devices.
Failed saves preserve confirmed data and their retry action. A refresh requested during a save is
resumed after either save outcome; inbox refreshes preserve failed read retries and save errors.
The S5 screen increment renders these states with EN/FR resources and disables page mutation
controls during saves. Profile opens the inbox and preferences; order links forward the full ID
to the existing Order Details route. The authenticated graph owns the repository and page models.
After a successful save, a background reload keeps confirmed content visible. A failed reload
has its own retry feedback; retrying it reads again without repeating the successful write.
The inbox renders all five supported event types; other proposed lifecycle events remain out of scope.

## Inbox reading and refresh — #510

Opening schedules an unread entry's persistent read and navigates immediately, even if that write fails.
Only server-confirmed success marks it read; failed writes retain their read retry, which never navigates.
Writes stay serialized: other unread opens and explicit read actions are unavailable while saving;
already-read orders remain openable. Sticky feedback explains saving and keeps errors/retry reachable.
ProfileRoutes remembers its opener with current state and checks lifecycle, session and back-stack identity.
The inbox entry's VM survives pushing Details (and checkout); composition exit does not cancel its write.
Popping the inbox entry, session end or process death can cancel work. Reopening reloads persisted state;
this is not a durable background-write queue. Cached Details requires a prior confirmation in this session.
Cancellation cannot roll back a transaction already committed; later reads resolve uncertain outcomes.
RefreshOnResume/manual requests during saving coalesce into one refresh after either outcome.
Preference-only reloadAfterSuccess still requires persistence success. Refresh retains saveError and retry;
only refresh success clears refreshError. Retry saving recovers the write; Refresh retries a read.
Counts derive from confirmed visible entries, including zero. Cancelled reads cannot publish stale results;
confirmed server snapshots replace the inbox without client-side read-state merging.
Both [Source.SERVER](https://firebase.google.com/docs/reference/android/com/google/firebase/firestore/Source) queries reject cached/pending metadata as OrderError.Unknown, never partial/empty success.
Materialization awaits transactional preference filtering/commit. Reads are not an atomic snapshot or live sync.
Cards show dated history; Order Details supplies current status.

AI assistance: OpenAI Codex.

## Replacement proposals — #656

AI assistance: Claude Code.

`REPLACEMENT_PROPOSED` tells the requester that the Commando proposed a replacement for one item
(#490), since the proposal expires after `REPLACEMENT_ANSWER_WINDOW_MINUTES`. It uses the
order-decisions preference and opens Order Details, like the other requester events.

- One event per proposed item: `orderEvents/{orderId}_REPLACEMENT_PROPOSED_{key}`, where `key` is
  the item's document key (lowercase hex SHA-256 of its product ID, as for
  `replacementProposals/{key}`), because a product ID may contain `/`. The event fields are the
  usual four; `OrderNotificationEvent.itemKey` carries the key, and the inbox entry uses the same ID.
- `proposeReplacement` writes the event in the transaction that creates the proposal and its photo.
  The rules deny the proposal without its event and the event without a proposal created in the same
  write, so a later, repeated or stand-alone event is refused. Only the trip owner of an `ACCEPTED`
  order publishes it, only to the order's requester, with `occurredAt` equal to the write time.
  Only the requester reads it; nobody updates or deletes it.
- Older builds decode an unknown type only from a `{orderId}_{type}` ID, so they report this
  suffixed ID as malformed and fail their inbox refresh while such an event exists. Testers must
  update their APK with the rules deployment.
