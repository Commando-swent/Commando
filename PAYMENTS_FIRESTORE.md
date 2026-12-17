# Payment and refund persistence

The current Android checkout uses trusted Stripe sandbox callables. The first sections
below describe the historical client-simulation adapter and its compatibility window;
they do not describe the current provider checkout. See “Sandbox checkout cutover”
before changing the deployed configuration. Transfers go to connected test balances,
and no real bank payment is supported.

The shared repository processes simulated payments and refunds without accepting
amounts, identities or credentials from the caller. No real money is transferred.

## Documents

- `payments/{orderId}`: `orderId`, `requesterId`, integer `amountCents`, `method`
  (`TWINT`/`CARD`), `status` (`PENDING`/`CONFIRMED`/`FAILED`/`UNCERTAIN`).
  Captured products plus commission stay immutable; the payment ID is the order ID.
- `refunds/{orderId}`: `operationId` (`refund-{orderId}`), `orderId`, `paymentId`
  (order ID), `requesterId`, `requestedBy`, integer `amountCents`, `status` and
  server `updatedAt`. Refunds use the same four outcomes.

Participants can get these documents; listing/deletion is denied. Only the
authenticated requester can create a payment for an ACCEPTED order. The transaction
derives its amount from the persisted items and commission. The simulation settles
synchronously, so clients may only write `CONFIRMED` or `FAILED`. Confirmed payments are
read-only; a failed payment may retry the same order-based ID and change its simulated
method. `PENDING` and `UNCERTAIN` are reserved for a future trusted server or provider
callback, which must also reconcile them; the client returns such records unchanged and
never reprocesses them. No client-created record can block handoff, cancellation or retry.

## Lifecycle and rollout

Only a legacy pending requester or an accepted-order owner can initiate a refund.
Payment and refund transactions derive identity/amount from order, trip, payment and
refund reads. Retries keep the operation; confirmed refunds are read-only. PENDING,
FAILED and UNCERTAIN refunds cannot authorize terminal cancellation. Rules use saved
refunds to block forward transitions; captured pending orders cannot be edited or
rejected.
A recorded payment must be CONFIRMED before READY_FOR_HANDOFF. Legacy orders with
no payment remain compatible; globally requiring a payment belongs to #420.
The existing order repository owns cancellation and its event (#403/#404).
Client CONFIRMED writes are simulation-only. Before #407 or a real provider,
confirmation must move to a trusted server and client confirmation writes be denied.

Coordinate/deploy production rules before #407. Simulation callbacks must remain
pure because transactions retry; no real provider is called. Emulator validation
does not establish deployed-backend behavior. Bind identity to one permanent session.

## Offline contract (#426 / #407)

All payment/refund operations require server transactions: cached records cannot
satisfy offline reads, and refunds are not queued. A transport failure returns
`PaymentError.UNKNOWN`, never a missing record or confirmed refund. Keep the order
unchanged, show retry feedback, and reconcile persisted state after reconnection
before retrying the same operation; a lost response may follow a server commit.

## Order Details refund integration (#407)

Order Details reuses its payment read, then reads the refund separately. Paid cancellation
waits for CONFIRMED; PENDING/UNCERTAIN only allow status reconciliation. A failed refund may
retry the same operation. Session changes discard private feedback; offline copies hide it.
`supportsRefundRequests` defaults to false: the current client-simulated Firestore adapter
cannot initiate refunds from this flow. A trusted backend from #505 must explicitly enable
commands before paid cancellation is activated. Existing confirmed refunds remain readable.

## Stripe Connect sandbox (#484)

Stripe Connect is the provider for the S8 sandbox. The platform creates a CHF
PaymentIntent and binds the accepted order to the verified Swiss connected
account of its trip owner. The funds flow uses separate charges and transfers.
The charge is on the platform test account. On confirmed delivery, the payout
triggers reserve and reconcile a transfer to the connected test balance using the
recorded beneficiary and transfer group. This is not a real bank disbursement.

The backend calculates the amount from the persisted accepted order items and
commission in integer cents. If the negotiation work changes how its accepted
revision is materialized, #487 and #484 must keep this calculation and the
Firestore handoff rule aligned before exposing checkout.

The existing `payments/{orderId}` document provides participant-only status.
A Stripe reservation sets that record to `PENDING` before calling the provider.
Stripe-owned records carry `provider: "stripe"` and cannot be overwritten by
the simulated client. They also reject simulated refund writes. The old
payment/refund paths support existing simulated orders during development.
Use trusted confirmation for provider checkout and remove the simulated write
path before making provider payments mandatory.

Private `stripePayments/{orderId}` and `stripeBeneficiaries/{uid}` documents
hold stable operation IDs and Stripe references. Firebase clients cannot read or
write them. Stripe calls run outside Firestore transactions and use the
persisted operation ID as their idempotency key. After an unresolved create
passes the replay window, the operation requires reconciliation rather than a
new Stripe charge. The app resets private checkout or onboarding state on
session changes.

A signed event or authenticated server retrieval can reconcile the reserved intent only
when it matches the reserved currency, amount, method, beneficiary and operation.
Only a signed success event can write `CONFIRMED`; authenticated retrieval alone
does not confirm a successful charge. Confirmation requires the full CHF amount
to have been received and ends retries for that payment. A decline keeps the same intent available for retry. A canceled
intent becomes `FAILED`. Retrying an accepted order after cancellation checks the
order and beneficiary again before creating a replacement intent. Events for the
canceled attempt cannot change its replacement.

See [the payment backend setup](functions/README.md) for the callable contract,
local test commands and live activation requirements.

The Android payment journey replaces only Stripe's servers, with
`functions/src/emulator-stripe-provider.js`. The Functions select it only in the
emulator of a `demo-*` project that sets `COMMANDO_EMULATOR_STRIPE=true` in
`functions/.env.local`, a file that is never deployed. Its intents live in the
admin-only `emulatorStripePaymentIntents` collection. See the README's Stripe
payment Android check.

## Trusted Stripe refunds (#505)

AI assistance: OpenAI Codex for the refund implementation and tests.

The shared Stripe backend exposes `startStripeRefund({orderId})` and
`getStripeRefundStatus({orderId})` in `europe-west6`. Both require the existing verified
EPFL session. Extra fields (including amounts/statuses) are rejected. Only the
accepted-order Commando can start/retry; either participant can reconcile. Stripe
payments are created only for accepted orders, so pending requester orders cannot
start a Stripe refund.
The full amount comes from the captured Stripe payment. These calls return `{status}`
using the four existing refund outcomes; status is null if no Stripe operation exists.
Legacy simulated records remain the responsibility of the existing repository.

Public `refunds/{orderId}` keeps the existing eight-field schema and stable
`refund-{orderId}` identity. Server-only `stripeRefunds/{orderId}` binds a private
attempt to the captured payment operation/intent, amount and provider refund ID.
The transaction reserves the public refund before contacting Stripe, so existing
rules reject a competing handoff. If handoff wins first, reservation is ineligible.
Provider calls run outside retryable transactions. This backend never changes an
order, publishes cancellation events or cancels a trip.

After a failed or lost create reply, immediately search Stripe refunds by the
captured intent and attempt metadata: Stripe can replay a cached `500` even when
the refund exists. A match goes through the same capture, amount and identity checks
as a signed event. An empty lookup preserves a terminal result committed by a webhook
for the same attempt; otherwise it records UNCERTAIN, never absence. Empty and nonempty
responses return `aborted` if the requested attempt changed in flight; inconsistent data
on the current attempt remains `data-loss`. Refresh status after an aborted response.
Reconciliation retrieves a known refund or resumes the same idempotent attempt
within 23 hours, repeating the lookup if creation fails. After that window it only
searches, without issuing another refund. An unresolved expired attempt needs operator
investigation. Only a verified definitive failure permits a new private
attempt. Delayed events from earlier attempts are ignored; CONFIRMED never regresses.
The existing signed webhook also accepts refund.created/updated/failed, checking
capture identity, amount and currency before updating the public record.

Callable errors preserve Firebase codes: unauthenticated, permission-denied,
not-found, invalid-argument, data-loss and unavailable. A failed-precondition includes
`details.reason` NOT_CAPTURED or INELIGIBLE. Android maps these to PaymentError;
transport failures must keep cancellation blocked until a successful reconciliation.

Rollout: deploy the backend and matching rules before enabling Android commands.
Stripe-backed payment/refund client writes remain denied. Sandbox keys are required;
no live settlement or deployment is included here. Local Auth/Firestore/Functions
tests use a fake provider and signed webhook fixtures. They do not establish a real
Stripe sandbox refund or deployed-project behavior; replay with the team's sandbox
configuration before closing that validation task.

## Android provider recovery (#506 / #507)

AI assistance: OpenAI Codex for integration code and tests.

`StripeRefundPaymentRepository` decorates the existing session-bound repository.
Order Details keeps its single payment/refund section, controller and cancellation
operations. A refund read calls getStripeRefundStatus before reading the authorized
server document; a start calls startStripeRefund and reads that same document.
No amount, caller identity or local confirmation is sent. Malformed replies, a missing
record after a reported refund and account changes fail closed. Callable errors map
to the existing PaymentError values, and coroutine cancellation propagates.

Pending/uncertain refunds offer reconciliation, and failed attempts use the existing
retry action. Reconnect, navigation return and ViewModel retention reuse the current
refresh/session handling. If the status callable is missing or temporarily unavailable,
authorized server refund reads remain available through the existing repository; new commands are
blocked until a successful status refresh. Permission/validation errors still fail
closed. Deploy #505's backend/rules to enable Stripe commands; no local simulation
or cached confirmation is used during rollout.

Trip cancellation retains its open-order guard: resolve each eligible order through
Order Details, then cancel the trip once all affected orders are terminal. A partial
refund does not cancel the trip or repeat already completed per-order operations.
There is no new aggregate cancellation policy or dashboard. Local integration tests
cover this sequence and lost-reply recovery; the configured real sandbox Android
journey and device rotation remain to be replayed with the team setup.


## Negotiated Stripe checkout and handoff (#486)

AI assistance: OpenAI Codex.

For orders with `paymentDueAt` (#603), checkout stops admitting attempts and handing out usable
client secrets at the server deadline. Either participant's status refresh then uses #571's
abandonment recovery to cancel actionable intents without further requester action. Recovery
only retrieves or looks up intents after the deadline; it never replays creation. Processing,
unverified success and lookup failures block expiry. A PaymentSheet already presented may still settle.
Only a definitive cancellation or missing-intent release permits expiry; late-capture refund
evidence blocks a new expiry. Existing expiry replays preserve the order and its recovery state.

C1 ([negotiation persistence](ORDERS_FIRESTORE.md#versioned-negotiation-and-frozen-terms-550-c1))
requires checkout and handoff to validate `orders/{orderId}.agreedTerms` against its shape,
two distinct participants, revision, agreed fee and items-plus-fee total. The handoff time can be past.
New Stripe attempts use that total and record `termsRevision` on the private reservation.
An actionable versioned resume requires the same revision and the same amount in the agreement,
reservation and public payment. Confirmed status remains readable. Only a verified Stripe success
event writes `CONFIRMED`. Status reads and PaymentSheet completion can request a refresh.

`startStripePayment` blocks unresolved reservations without `termsRevision` before contacting Stripe.
Confirmed status, historical reads, verified webhook reconciliation and cancellation of known intents
remain available. Without an `intentId`, recovery looks up the original provider intent and
retains the pending or uncertain status if its outcome cannot be proved. Checkout does not
recreate an unversioned intent.

`orderSettlements/{orderId}` is participant-readable and server-writable.
It stores the order and requester IDs, agreed revision, captured cents, final
amount, confirmed refunded cents and settlement status. The backend reads
the replacement proposals for every frozen item. A pending answer blocks
preparation, an accepted replacement uses its bounded price, and declined or
expired proposals count as skipped. A "Skip it" item the Commando confirmed not
buying (`orders/{orderId}/skippedItems`) is not charged either. Settling closes
the proposal and skip sets.
A positive difference reserves one private `stripeHandoffRefunds/{orderId}`
attempt. Firebase rules require a Stripe-confirmed payment and a confirmed
settlement with captured − refunded = final. A cancellation after a confirmed
partial refund reserves only the remaining capture. The requester can refresh
Order Details to reconcile an existing difference refund through
`getStripeRefundStatus`. The backend retries the frozen difference only after
Stripe reports a definitive failure. A lookup with an uncertain outcome reuses
the original reservation. Only the Commando can create the initial settlement or
cancel an accepted order. The partial refund stays in `orderSettlements` and is
never returned as a cancellation refund.

### Sandbox checkout cutover

Stripe checkout is required by default. The rules deny SDK acceptance, simulated
payment writes and simulated handoff unless `paymentConfig/checkout.stripeRequired`
is explicitly `false`. A missing, malformed or `true` config keeps Stripe required,
so a project that never set the flag cannot let a requester self-confirm a payment.
Order rejection remains available. The Android build uses the negotiation callable
for acceptance and Stripe for checkout. Completed simulated payments remain readable
as historical receipts; this rollout does not migrate legacy payments into Stripe.

To finish an outstanding legacy order with an older build, an administrator may
temporarily set `stripeRequired: false` with trusted access, then set it back to
`true` or delete the document. Open it only while payment deadline enforcement
is off: SDK acceptance would create undated orders (see `ORDERS_FIRESTORE.md`).
The rules give clients no read or write access to `paymentConfig`. Emulator
suites that exercise the legacy path open this window in their fixtures; the
default is covered by production-rule tests.

## First authorized cancellation time (#488 / #646)

New trusted cancellation reservations store the server-generated Firestore timestamp
`stripeRefunds/{orderId}.cancellationRequestedAt` in the same transaction as the first
public refund and private attempt, before calling Stripe. Eligibility, actor, captured
payment and remaining amount are validated before that write. Read-only status checks,
unauthorized callers and ineligible requests do not create it.

The field belongs to the cancellation, not the provider attempt: request retries,
replacement attempts after a definitive provider failure, lookups and signed webhook
reconciliation preserve the original value. Provider completion time remains separate.
Only trusted backend code writes this private record; existing client read/write denial
remains unchanged. Present null, malformed or future cancellation timestamps block cancellation
both with and without a proposed reliability increment; they never classify as an early request.

Historical operations without the field keep it absent, including on replacement; no
request time is invented or backfilled. #646's reliability classifier falls back to the final
cancellation's server `request.time` when the field is absent, preserving historical penalties.
When present, the trusted first request time controls the grace period. Deploy this writer before
enabling that classifier; merging code does not deploy Functions, rules or data migrations.
No deployment is included here.

## Recovering checkout and paying delivered orders (#571)

AI assistance: OpenAI Codex.

A requester can abandon a Stripe attempt from checkout. The backend first marks the
reservation as abandoned to stop presenting a new client secret. If the provider response
did not contain an intent ID, the backend retries the original creation key inside the safe
23-hour window, before any payment deadline, or finds the original intent by its metadata.
Participant status refreshes also abandon attempts at the payment deadline or retry-window end.
A processing intent or failed lookup keeps cancellation blocked. After 24 hours, a complete
lookup with no match can release an abandoned versioned
attempt with no stored intent ID; before then, an empty lookup remains unresolved.
A released or provider-cancelled attempt allows a new checkout with a new operation ID only
before the payment deadline; afterwards the Commando can expire it. The expired key is never replayed.

If a verified success reaches an already cancelled order without an ordinary cancellation
refund, the backend refunds the full capture through the reserved operation in
`stripeLateCaptureRefunds/{orderId}`. Only the backend can read or write it. Webhook retries and
refund events reconcile the same operation. For a terminal failure or an expired lookup
with no result, an operator must match the sandbox PaymentIntent and refund using the
stored intent ID, operation metadata and amount. If Stripe confirms the refund failed or
no refund exists, verify the remaining refundable balance and issue the outstanding refund
from that same payment in the sandbox Dashboard. Record the replacement refund ID with
the incident. The failed application operation remains an audit record. Never reset the
reservation or replay an expired key to force a second refund.

The receipt-confirmation transition to `DELIVERED` triggers payout. The backend checks the
Stripe capture, confirmed settlement, current beneficiary, and problem-report status while
reserving the transfer. It verifies the captured and refunded cents against Stripe before
creating the transfer. `stripeOrderPayouts/{orderId}` stores the private operation and provider
IDs. The operation never creates again after the safe idempotency window, but can reconcile a
transfer found by its exact group and metadata. The recipient's `orderPayouts/{orderId}` holds only
the order and beneficiary IDs, final CHF cents, status and update timestamp. The beneficiary can
query their history from the server. Firebase clients cannot write either collection.
An open problem report resolves on receipt confirmation, on a refund confirmed after the report,
or when the order is cancelled; a cancelled order never pays out.

`PENDING` is awaiting provider reconciliation, `SENT` means Stripe accepted the transfer to
the connected account, and `NO_PAYOUT` means the settled amount was zero. Bank disbursement
follows the connected account's Stripe payout schedule. The backend writes
`orderEvents/{orderId}_PAYOUT_SENT` atomically with `SENT`, so inbox taps open Order Details.
