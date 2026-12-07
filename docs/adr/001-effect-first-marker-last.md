# ADR 001: Effect first, "processed" marker last

- **Status:** Accepted
- **Date:** 2026-12-05 (revised 2026-12-06 to add the insight step)

## Context

The consumer reads `OrderPlaced` events from SQS. SQS standard queues deliver **at least once**: the same message can arrive again after a visibility timeout, after a crash before `DeleteMessage`, or when the producer retries a send. The consumer has to produce exactly one receipt per order anyway.

No transaction spans S3, DynamoDB and SQS, so atomicity is off the table. The only thing under the consumer's control is the **order** in which it performs its steps.

## Decision

For each message, in this order:

1. **Write the receipt** to S3 at `receipts/{orderId}.json`. The key and the bytes are derived only from the event, so repeating the write is harmless.
2. **Ensure the order insight** exists in `order-insights` (see [ADR 003](003-store-llm-output-for-idempotency.md)).
3. **Mark the order processed** in `processed-events` with `PutItem ... attribute_not_exists(orderId)`. Exactly one delivery wins; the rest get `ConditionalCheckFailedException` and are counted as duplicates.
4. **Delete the message**, only after steps 1 to 3 returned normally.

Any exception before step 4 leaves the message on the queue, and SQS redelivers it after the visibility timeout.

## Rejected alternatives

| Alternative | Why rejected |
|---|---|
| **Marker first, then the effect** ("claim, then work") | A crash between the two leaves a marker with no receipt. The redelivery sees the marker, is skipped as a duplicate, and the receipt is never written. Measured in this repo: with the order swapped and a crash injected after the marker, the result was `failed=1 processed=0 duplicate=1 marker=true receiptPresent=false`. The metrics looked healthy and the receipt was gone for good. |
| **Delete the message first, then process** | Turns at-least-once delivery into at-most-once processing: any crash loses the order. |
| **Check `processed-events` with GetItem, then write** | Check-then-act is a race. Two concurrent deliveries both see "absent" and both proceed. The conditional write makes the check and the write one atomic operation. |
| **SQS FIFO with content-based deduplication** | Deduplicates only within a 5-minute window and only on the producer side; it does not cover a consumer crash before delete. Also lowers throughput. Still worth combining with this design, not a replacement. |

## Consequences

- A crash costs one repeated S3 `PutObject` with identical bytes, which is cheap and invisible.
- Every step before the marker **must** be idempotent on its own. That is a rule for future changes: anything added before the marker (like the insight step) needs its own idempotency story.
- `processed-events` grows forever until a TTL is added (listed in README "Next steps").
- `CrashRecoveryIT` guards the order: swapping the steps makes it fail.
