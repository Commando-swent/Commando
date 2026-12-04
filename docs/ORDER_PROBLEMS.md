# Order problems (#573, C7/C8)

AI assistance: OpenAI Codex. Local code only; no deploy or live payment.

`orderProblems/{orderId}` is the stable reference. The first participant report wins; retries never overwrite another participant’s evidence. The callable writes OPEN, type, description, reporterId and createdAt with ORDER_PROBLEM in one transaction. Client writes/listing are denied. Both participants can get the reference. No amount, refund, payment or order status is changed by reporting.

Deployment requires the report callable, receipt/refund/settlement resolution triggers, and rules. After a report, requester receipt confirmation (DELIVERED) or a subsequent Stripe refund confirmation resolves it; zero-amount settlements and old refunds do not. Trigger retries are idempotent; pending/uncertain outcomes leave the report open. In sandbox, agree the resolution with both participants, then confirm actual receipt or reconcile the agreed refund, and refresh both phones.

Momo’s #571 payout backend is not implemented on this base. It MUST call `requireProblemResolved(tx, db, orderId)` before reserving `orderPayouts/{orderId}` in the SAME transaction, and preserve that stable payout document. Reporting reads both documents: concurrent payout/report reservations then conflict safely. Do not enable payouts without integrating and testing this guard. This PR provides the guard, but cannot establish a full payout journey before #571 exists.
