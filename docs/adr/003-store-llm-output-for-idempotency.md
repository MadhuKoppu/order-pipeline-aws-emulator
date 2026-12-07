# ADR 003: Store the LLM's output to make a non-deterministic step idempotent

- **Status:** Accepted
- **Date:** 2026-12-06

## Context

Each `OrderPlaced` event now gets an **order insight**: a risk level (`LOW`, `MEDIUM`, `HIGH`), up to three reasons and a summary of at most 200 characters, produced by an LLM.

The receipt step is idempotent because it is **deterministic**: the same event always gives the same bytes at the same key. An LLM call is not. Asked twice about the same order, a model can answer `LOW` once and `MEDIUM` the next time. With SQS redelivering messages, a naive implementation would:

- pay for a model call on every delivery: with 3 redeliveries, 4 calls for one order (measured in this repo with the store disabled: 4 generator calls for 1 order + 3 replays, against 1 with the store);
- risk overwriting a stored assessment with a different one, so the API could show `LOW` and later `MEDIUM` for the same order.

## Decision

Make the *system* deterministic even though the *function* is not: **generate once, store the result, reuse it forever.**

In `OrderInsightService.ensureInsight(event)`, called inline in the processor between the receipt and the processed marker:

1. `GetItem` from `order-insights` (strongly consistent). If an insight exists, reuse it and make no model call (`ai.insight.calls{outcome=reused}`).
2. Otherwise generate it: primary generator with a 5 s timeout and one retry on timeout or error; validate the structured output; on timeout, error or invalid output use the rule-based `FallbackInsightGenerator` with `source=FALLBACK`. This step never throws.
3. `PutItem ... attribute_not_exists(orderId)`. If the write loses a race, re-read and use the winner's insight, so every reader sees one answer.

The S3 receipt contains nothing from the model, so it stays byte-for-byte deterministic.

### Inline (a), not a separate consumer (b)

| | (a) Inline in the processor (chosen) | (b) Separate consumer (SNS → second SQS queue) |
|---|---|---|
| Latency | Adds the model call (up to 2 × timeout) to every order's processing | Receipt path unaffected; the insight arrives later |
| Failure isolation | A slow model delays receipts; mitigated by timeout + fallback, never a failure | A model outage cannot touch receipts at all; its own DLQ and retries |
| Cost | No extra infrastructure | SNS topic, a second queue, DLQ, another consumer to run and watch |
| Complexity | One consumer, one place to read | Fan-out, two idempotency stories, eventual consistency between receipt and insight |

At this project's scale, (a) is simpler and the timeout + fallback keep the blast radius small. **(b) is the scale-up path**: when insight latency starts to matter for receipt SLAs, when a different team owns the AI step, or when more consumers need `OrderPlaced`, publish to SNS and give the insight its own queue, keeping exactly this store-then-reuse logic.

## Rejected alternatives

| Alternative | Why rejected |
|---|---|
| **Call the model on every delivery, overwrite the result** | Pays per delivery and lets the stored answer change under readers. |
| **`temperature=0` for determinism** | Reduces variance but does not guarantee identical output across calls, model versions or providers. Still pays per delivery. |
| **Lock (claim) the order before calling the model** | Avoids two calls in a race, but a crash while holding the claim needs lease expiry logic, which is exactly the marker-first problem from ADR 001. A rare duplicate call is cheaper than a lock. |
| **Use the processed marker as the insight cache** | Couples two concerns; the marker is written last on purpose, after the insight. |
| **Cache in memory** | Lost on restart and not shared between instances. |

## Consequences

- One model call per order in the normal case; at most one extra call per concurrent race, whose result is discarded (`ai.insight.race.lost`).
- A `FALLBACK` insight is stored permanently, like any other. Re-assessing those later is a backfill job (conditional update `WHERE source = FALLBACK`), not something a redelivery should do.
- The model's worst-case wait must stay inside the SQS visibility timeout; `PipelineProperties` refuses to start otherwise.
- `InsightIdempotencyIT` asserts exactly one generator call and one record for two deliveries; `InsightFallbackIT` asserts a hanging model still yields a receipt and a `FALLBACK` insight.
