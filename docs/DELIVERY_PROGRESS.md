# Delivery progress (#573)

AI assistance: OpenAI Codex. Local implementation; no production deployment.

`deliveryProgress/{orderId}` contains `state` and server `updatedAt`. Participants
can get their document; only the campus-verified `updateDeliveryProgress` callable
writes it. The Commando can update active ACCEPTED/READY_FOR_HANDOFF orders.
The state never marks an order delivered or bypasses the payment/handoff gate.
The first ARRIVED transition atomically creates `{orderId}_COMMANDO_ARRIVED` in
`orderEvents`; retries and later returns to ARRIVED preserve its read identity.
The existing notification inbox handles preferences and opens Order Details.
Android displays confirmed server snapshots and disables writes offline.

Before release: deploy the callable and rules together, then verify arrival on two
verified campus accounts with the CI APK in EN/FR. Local tests do not prove that
production journey. Later problem reports and payout integration build on this PR.

Implemented Compose captures: [English](screenshots/delivery-progress/en.png), [French](screenshots/delivery-progress/fr.png).
