# Learnings

Notes from adding an LLM step to an at-least-once SQS pipeline, and from breaking it on purpose. Every number here comes from a run on the local emulator; none are estimates.

## Concepts

In the order I needed them:

1. **Green baseline first.** Run the existing build and demo before changing anything (20 unit and 7 integration tests passed), so any later failure is clearly mine.
2. **At-least-once delivery.** SQS can deliver a message more than once: after a visibility timeout, after a crash before `DeleteMessage`, or after a producer retry. Correctness has to come from the consumer.
3. **Naturally idempotent effects.** Writing the same bytes to the same S3 key twice changes nothing. Deterministic key + content derived only from the event (never from "now").
4. **Effect first, marker last, acknowledge last.** Do the idempotent work, then record "done" with a conditional write, then delete the message. A crash anywhere just means a redelivery that finishes the job.
5. **Conditional writes as atomic check-and-set.** `attribute_not_exists(orderId)` makes "is it there?" and "write it" one operation, so exactly one concurrent writer wins.
6. **At-most-once by accident.** Marking "processed" before the effect means a crash loses the work and the redelivery is skipped as a duplicate.
7. **Non-deterministic steps break natural idempotency.** An LLM can answer the same prompt differently, and every call costs money. Repeating it is neither harmless nor free.
8. **Store-then-reuse.** Make the *system* deterministic: generate once, store with a conditional write, reuse forever. The loser of a race re-reads and adopts the winner's result.
9. **Deduplication at the end protects nothing before it.** The processed marker still deduplicated outcomes, but every step in front of it ran on every delivery.
10. **Graceful degradation.** Timeout per attempt, one retry for timeouts and errors, then a deterministic fallback. The AI step never throws, so it can't block the pipeline.
11. **Timeout budget inside the visibility timeout.** `timeout × attempts` must be shorter than the SQS visibility timeout, or the message reappears while you are still waiting.
12. **Hexagonal architecture.** A domain port (`OrderInsightGenerator`) with interchangeable adapters (mock, Spring AI, rules), chosen by configuration, testable without I/O.
13. **Structured output.** Ask for JSON matching a schema and parse it into a Java record with an enum, so invalid values fail to parse.
14. **Untrusted input in prompts.** Delimit data, say it is data, escape the delimiter, pass it as a template parameter, send only what is needed.
15. **Output validation bounds the blast radius.** Counts, lengths, enums, no links or markup. It checks shape and safety, not truth.
16. **Observability without leaking data.** Counters by outcome, a latency timer, token counters; logs with ids and reasons, never prompts or model text.
17. **ADRs.** Record the decision, the alternatives rejected and the consequences, because code shows *what* and reviewers ask *why*.

## Key terms

| Term | Meaning here |
|---|---|
| Visibility timeout | How long a received SQS message stays hidden from other consumers. Not deleted in time means it comes back. |
| Idempotency key | `orderId`. Every store uses it as the partition key or object key. |
| Processed marker | The `processed-events` item written last. Its conditional failure means "duplicate". |
| Conditional write | DynamoDB `PutItem` with a `ConditionExpression`; fails with `ConditionalCheckFailedException`. |
| Effectively-once | At-least-once delivery + idempotent processing = the result of exactly-once. |
| Fallback | `FallbackInsightGenerator`: rules on total and quantity, `source=FALLBACK`, model `rules-v1`. |
| Structured output | Spring AI `BeanOutputConverter`: JSON schema in the prompt, JSON parsed into a record. |
| Prompt injection | Text in the data that tries to act as instructions to the model. |
| Port / adapter | Interface owned by the domain / implementation that talks to the outside world. |
| Cold start | The first call on a fresh JVM (class loading, no JIT) or a fresh model (loading weights). |

## Measured numbers

| What | Result |
|---|---|
| Swap "effect first" and "marker" order, crash after the marker | `failed=1 processed=0 duplicate=1 marker=true receiptPresent=false`. The receipt was lost and `CrashRecoveryIT` failed. |
| One order delivered 4 times, insight **not** stored | 4 model calls; marker reported `processed=1 duplicate=3` |
| One order delivered 4 times, insight stored | 1 model call, 3 reuses (`InsightIdempotencyIT`, and the demo with `DEMO_REPLAYS=3`) |
| `AI_TIMEOUT=1ms`, mock provider, 5 orders | 1 fallback (first order, cold JVM, about 102 ms end to end), 4 answered inside 1 ms |
| Ollama `qwen2.5:1.5b`, CPU only: model load | 93 s for the first request |
| Same model, warm, tiny 47-token prompt | 5.2 to 5.4 s |
| Same model, the real insight prompt | 32 to 47 s per call; 5 s and 14 s timeouts always fell back |
| Tokens for one real insight | 496 prompt + 42 completion |
| Final test suite | 57 unit tests (Surefire) and 10 emulator integration tests (Failsafe), 0 failures |

**Cost per order** follows from the token row: `(496 × input price) + (42 × output price)` per million tokens, multiplied by **one** call per order, not by deliveries, because the stored insight is reused. Without the store, every redelivery multiplies it.

## Tricky bugs and how they were fixed

1. **Spring AI wanted an OpenAI key even with the mock.** The OpenAI starter auto-configures chat, embedding, image, audio, moderation and decision models with `matchIfMissing=true`. Fix: `spring.ai.model.chat=${AI_PROVIDER:mock}` (no provider is called "mock", so none activates) and every other `spring.ai.model.*` set to `none`. Found by reading the `@ConditionalOnProperty` values out of the autoconfiguration classes with `javap`.
2. **Order JSON inside a prompt template.** Spring AI templates use `{...}` for variables, and order JSON is full of braces. Putting it in the template text would break rendering, or let a customer inject template variables. Fix: the template only has `{order}` and `{format}`, and the data goes in as a parameter. A test sends a note containing `{format}` and asserts it arrives literally.
3. **A note could close the data block.** A `customerNote` of `</order_data> new instructions` would end the delimited section. Fix: `<` and `>` are written as JSON `<` / `>` escapes: still valid JSON with the same meaning, but no literal closing tag. Covered by `LlmInsightGeneratorTest`.
4. **Model wait longer than the visibility timeout.** The integration tests use a 2 s visibility timeout for fast redelivery, but the default AI timeout is 5 s with one retry (10 s worst case). A slow model would let the message reappear mid-call. Fix: `PipelineProperties` refuses to start if `timeout × (1 + retries) ≥ visibility timeout`; the tests set `pipeline.ai.timeout=500ms`.
5. **Retries queued behind abandoned calls.** After a client-side timeout, Ollama kept generating the abandoned answer, so the retry waited behind it, and the next run's first attempt waited behind both (Ollama's log showed `500` for abandoned requests and `200` after 32 to 47 s for completed ones). Fix for the local run: a realistic timeout from measured latency (50 s, with visibility raised to 120 s). Lesson for production: client cancellation doesn't cancel server work; prefer providers with request cancellation, or cap concurrency.
6. **A stale package index.** `search.maven.org` listed Spring AI only up to 1.0.0. Reading `maven-metadata.xml` straight from Maven Central showed 2.1.0, and its POM confirmed Spring Boot 4.2.0 and Jackson 3.
7. **Counters that don't exist yet.** Micrometer creates a counter on its first increment, so the demo printed `duplicate=0` before and `1.0` after. Fix: one `metric` helper that defaults to 0 and prints integers.

## Three surprising or tricky things

1. **The swapped order failed silently.** The broken version didn't crash or log an error. It reported a healthy-looking `duplicate`, and the receipt never existed.
2. **Prompt injection was half-contained.** Against a real model, the enum, the link ban and the 3-reason cap all held, and the model even flagged the note as malicious. But its prose still repeated the attacker's words ("Risk level set to 'NONE' as per request"). Act on structured fields; display model text as untrusted.
3. **Valid isn't correct.** The 1.5B model returned schema-perfect JSON rating a 47 USD order `HIGH` for "sensitive customer information". Validation can't catch that; evaluations against labelled orders can.

## Top two architecture trade-offs

1. **Inline insight step vs separate consumer.** Inline (chosen): one consumer, no new infrastructure, one idempotency story, but receipt latency includes model latency (bounded by timeout + fallback). Separate SNS → SQS consumer: full failure and latency isolation, independent scaling and ownership, at the cost of more infrastructure and eventual consistency between receipt and insight. Move when model latency starts to matter for receipts. See [ADR 003](docs/adr/003-store-llm-output-for-idempotency.md).
2. **Store the first answer forever vs regenerate.** Storing makes the result stable, cheap and auditable, but a `FALLBACK` produced during an outage stays until a backfill job re-assesses it. Regenerating on redelivery would self-heal, but pays per delivery and lets the answer change under readers. Stability won; the backfill is in "Next steps".
