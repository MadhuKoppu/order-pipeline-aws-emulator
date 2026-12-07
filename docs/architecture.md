# Architecture: order pipeline with an idempotent AI insight step

This document describes what the system does, how it is built, how it fails, and what a production version on AWS would look like. Decisions are recorded as ADRs in [`docs/adr/`](adr/).

## 1. Context

A retail order service accepts orders over HTTP, stores them, and processes each one asynchronously: it writes a receipt and produces a short **risk insight** with an LLM. Processing is driven by an SQS queue, which delivers **at least once**. The design goal is that every order ends up with **exactly one receipt and exactly one insight**, whatever the number of deliveries, crashes or model failures.

Everything runs locally against **AWS Emulator** (AWS's open-source emulator for DynamoDB, SQS and S3). The LLM is pluggable: a deterministic mock by default, or OpenAI, Anthropic or a local Ollama model.

## 2. Requirements

### Functional

| # | Requirement |
|---|---|
| F1 | `POST /orders` validates and stores an order (customer, currency, 1 to 100 lines, optional `customerNote` up to 500 characters) and returns `201` with its `orderId`. |
| F2 | `GET /orders/{id}` returns the stored order, or `404`. |
| F3 | Each placed order produces one receipt at `s3://order-receipts/receipts/{orderId}.json`. |
| F4 | Each placed order gets one `OrderInsight`: `riskLevel` (LOW, MEDIUM, HIGH), 1 to 3 `reasons`, a `summary` of at most 200 characters, `source` (LLM or FALLBACK), `model`, `createdAt`. |
| F5 | `GET /orders/{id}/insight` returns the stored insight, or `404` while it is not ready. |

### Non-functional

| # | Requirement | How it is met |
|---|---|---|
| N1 | **Idempotent processing**: duplicates never create a second receipt, insight or model call | Deterministic S3 key and content; insight stored once with a conditional write and reused; conditional processed marker ([ADR 001](adr/001-effect-first-marker-last.md), [ADR 003](adr/003-store-llm-output-for-idempotency.md)) |
| N2 | **No lost work**: a crash at any point is recovered by redelivery | Effect first, marker last, delete last |
| N3 | **The AI never blocks the pipeline** | 5 s timeout per attempt, one retry, then a rule-based fallback; the insight step never throws |
| N4 | **Untrusted input stays data** | Order data delimited and escaped in the prompt; model output validated before storage |
| N5 | **No secrets in the repo** | Keys only from environment variables; `.env.example` has placeholders |
| N6 | **Observable** | Micrometer counters and timers, JSON (ECS) logs with ids only, never prompts |
| N7 | **Testable without AWS or an API key** | Emulator integration tests; `AI_PROVIDER=mock` by default |

## 3. C4 model

### System context

```mermaid
C4Context
    title System context: order pipeline
    Person(customer, "Customer / client app", "Places orders, reads orders and insights")
    System(pipeline, "Order pipeline", "Spring Boot 4.2 service: API, SQS consumer, insight step")
    System_Ext(aws, "AWS (emulated locally)", "DynamoDB, SQS, S3 via AWS Emulator")
    System_Ext(llm, "LLM provider", "OpenAI, Anthropic or Ollama; mock by default")
    Rel(customer, pipeline, "POST /orders, GET /orders/{id}, GET /orders/{id}/insight", "HTTPS/JSON")
    Rel(pipeline, aws, "Stores orders, queues events, writes receipts", "AWS SDK v2")
    Rel(pipeline, llm, "Asks for a risk insight, once per order", "HTTPS, structured JSON output")
```

### Containers

```mermaid
C4Container
    title Containers: order pipeline
    Person(customer, "Customer / client app")
    System_Boundary(app, "Order pipeline (one Spring Boot process)") {
        Container(api, "REST API", "Spring MVC", "Validates orders, serves orders and insights")
        Container(consumer, "Order event consumer", "SDK v2 long-poll loop", "Receive, process, delete")
        Container(insight, "Insight service", "Spring AI ChatClient", "Lookup, generate with timeout/retry/fallback, conditional save")
    }
    ContainerDb(orders, "orders", "DynamoDB", "Orders by orderId")
    ContainerQueue(queue, "order-events", "SQS standard queue", "OrderPlaced events")
    ContainerDb(receipts, "order-receipts", "S3", "receipts/{orderId}.json")
    ContainerDb(insights, "order-insights", "DynamoDB", "One insight per orderId")
    ContainerDb(processed, "processed-events", "DynamoDB", "Processed marker per orderId")
    System_Ext(llm, "LLM provider", "OpenAI / Anthropic / Ollama / mock")
    Rel(customer, api, "HTTP/JSON")
    Rel(api, orders, "PutItem / GetItem")
    Rel(api, queue, "SendMessage OrderPlaced")
    Rel(api, insights, "GetItem (read insight)")
    Rel(consumer, queue, "ReceiveMessage / DeleteMessage")
    Rel(consumer, receipts, "1. PutObject")
    Rel(consumer, insight, "2. ensureInsight")
    Rel(insight, insights, "GetItem / conditional PutItem")
    Rel(insight, llm, "chat call, 5s timeout")
    Rel(consumer, processed, "3. conditional PutItem")
```

## 4. Sequence: order → SQS → consumer → LLM → stores

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant API as REST API
    participant O as DynamoDB orders
    participant Q as SQS order-events
    participant W as Consumer + processor
    participant S3 as S3 order-receipts
    participant I as DynamoDB order-insights
    participant L as LLM (or mock)
    participant P as DynamoDB processed-events

    C->>API: POST /orders
    API->>O: PutItem order
    API->>Q: SendMessage OrderPlaced
    API-->>C: 201 Created {orderId}

    W->>Q: ReceiveMessage (long poll 20s)
    Q-->>W: OrderPlaced (invisible for 30s)
    W->>S3: 1. PutObject receipts/{orderId}.json (deterministic)
    W->>I: 2a. GetItem orderId (consistent)
    alt insight already stored (redelivery)
        I-->>W: stored insight -> reused, no model call
    else first time
        W->>L: 2b. prompt with <order_data> (timeout 5s, 1 retry)
        alt valid structured answer
            L-->>W: {riskLevel, reasons, summary} -> validated, source=LLM
        else timeout / error / invalid output
            W->>W: rule-based fallback, source=FALLBACK
        end
        W->>I: 2c. PutItem attribute_not_exists(orderId)
        opt lost a race
            W->>I: GetItem -> use the winner's insight
        end
    end
    W->>P: 3. PutItem attribute_not_exists(orderId)
    Note over W,P: ConditionalCheckFailed = duplicate (counted, not an error)
    W->>Q: 4. DeleteMessage (only after 1-3 succeeded)

    C->>API: GET /orders/{id}/insight
    API->>I: GetItem
    API-->>C: 200 insight (or 404 not ready)
```

## 5. Data model

All three tables use on-demand capacity and a single partition key, `orderId` (string).

| Store | Key | Attributes | Written by | Write rule |
|---|---|---|---|---|
| DynamoDB `orders` | `orderId` | `customerId`, `currency`, `lines` (list of maps: `sku`, `quantity`, `unitPrice`), `total`, `placedAt`, `customerNote` (only when present) | API | Plain `PutItem` (new UUID per order) |
| DynamoDB `order-insights` | `orderId` | `riskLevel`, `reasons` (list, in order), `summary`, `source`, `model`, `createdAt` | Consumer | `attribute_not_exists(orderId)`: first writer wins, never overwritten |
| DynamoDB `processed-events` | `orderId` | `processedAt` | Consumer | `attribute_not_exists(orderId)`: the "done" marker |
| S3 `order-receipts` | `receipts/{orderId}.json` | `orderId`, `customerId`, `currency`, `lines`, `total`, `placedAt` | Consumer | Overwrite with identical bytes (content only from the event) |

The `OrderPlaced` SQS message carries `type`, `version` (1), `orderId`, `customerId`, `currency`, `lines`, `total`, `placedAt` and an optional `customerNote`. `orderId` is the idempotency key everywhere.

## 6. Security model

| Concern | Control |
|---|---|
| **Secrets** | LLM keys only from environment variables (`OPENAI_API_KEY`, `ANTHROPIC_API_KEY`); `.env.example` holds placeholders; nothing secret is committed. AWS credentials come from the SDK default chain: the emulator's per-run file locally, an IAM role in production. `emulator-env.sh` unsets real AWS credential variables so a local run cannot reach a real account. |
| **TLS trust** | The emulator's self-signed CA is trusted only in the `emulator` profile and only by the AWS SDK's HTTP client (a Spring SSL bundle), never JVM-wide. |
| **Input validation** | Bean Validation on the API (sizes, currency pattern, decimal precision, note length up to 500); the consumer re-validates every message and drops malformed ones. |
| **Prompt injection** | `customerNote` is customer-controlled text that reaches the model. The system prompt declares everything inside `<order_data>` untrusted and tells the model to ignore instructions there. The data is JSON with `<` and `>` escaped, so a note cannot close the tag, and it is passed as a template parameter, so braces are not template syntax. |
| **Output validation** | The answer must parse into a record with an enum `riskLevel`; then `InsightValidator` enforces 1 to 3 reasons of at most 120 characters, a summary of at most 200 characters, and no links, markup or control characters. Anything else is discarded and the rule-based fallback is stored. |
| **Data minimisation** | The prompt carries only what the assessment needs (no `customerId`). Logs carry ids, outcomes, model names and error types, never prompts, model text or order contents. |
| **What the emulator does not prove** | IAM and resource policies are not evaluated locally; they must be tested on real AWS. |

## 7. Failure modes

| Failure | What happens | Result | Proven by |
|---|---|---|---|
| **LLM down or erroring** | Attempt 1 fails, one retry, then the rule-based fallback; `ai.insight.fallback{reason=error}` | Receipt and marker written, insight `source=FALLBACK`, message deleted, no `failed` outcome | `OrderInsightServiceTest`, `OrderEventProcessorTest` |
| **LLM slow (timeout)** | Each attempt abandoned after `AI_TIMEOUT`; fallback after 2 attempts; `reason=timeout` | Same as above, within about 2 × timeout | `InsightFallbackIT` (hanging model, 300 ms timeout) |
| **LLM returns invalid output** | Parse or validation fails; not retried; fallback; `reason=invalid_output` | Same as above | `InsightValidatorTest`, `LlmInsightGeneratorTest` |
| **Duplicate message** | Receipt rewritten with identical bytes; stored insight reused (no model call); marker write fails conditionally | `duplicate` counted, one receipt, one insight, one model call | `DuplicateMessageIT`, `InsightIdempotencyIT` |
| **Two deliveries at once** | Both may call the model; one conditional insight write wins; the loser re-reads it | One stored insight, seen by everyone; `ai.insight.race.lost` | `OrderInsightServiceTest` |
| **Crash mid-step** | Message not deleted; reappears after the visibility timeout; every step before the marker is idempotent | Work completed on redelivery, nothing lost | `CrashRecoveryIT` |
| **Model wait longer than the visibility timeout** | Prevented: the app refuses to start if `timeout × (1 + retries) ≥ visibility timeout` | No mid-call redelivery | `PipelinePropertiesTest` |
| **Poison message** (not JSON, wrong type, missing fields) | Logged with a 200-character excerpt, counted `malformed`, deleted | Queue keeps moving | `MalformedMessageIT` |
| **S3 or DynamoDB down** | Exception, message not deleted, consumer backs off on receive errors | Retried by redelivery | `OrderEventProcessorTest` |
| **Publish fails after the order is saved** (dual write) | Order exists, no event, client gets 5xx | Known gap; outbox or Streams in production (below) | n/a |

## 8. Production version on AWS

What changes when this leaves the laptop:

```mermaid
flowchart LR
    client([Client]) --> apigw[API Gateway / ALB]
    apigw --> api[Order API<br/>ECS Fargate]
    api -->|PutItem| orders[(DynamoDB orders<br/>Streams on)]
    orders -->|DynamoDB Streams| pipe[EventBridge Pipe]
    pipe --> sns{{SNS order-placed}}
    sns --> q1[[SQS receipts]]
    sns --> q2[[SQS insights]]
    sns --> q3[[SQS inventory]]
    q1 --> rc[Receipt consumer] --> s3[(S3 receipts)]
    q2 --> ic[Insight consumer] --> bedrock[Amazon Bedrock]
    ic --> insights[(DynamoDB order-insights)]
    q1 -.redrive.-> dlq1[[DLQ]]
    q2 -.redrive.-> dlq2[[DLQ]]
    api & rc & ic --> cw[CloudWatch metrics, logs, alarms<br/>X-Ray traces]
```

- **Managed LLM: Amazon Bedrock.** Spring AI has a Bedrock Converse starter, so this is a new `AI_PROVIDER` value, not a rewrite. Traffic stays inside AWS (VPC endpoint), auth is the task's IAM role instead of an API key, and Bedrock Guardrails add a second layer of prompt-injection and content filtering on top of `InsightValidator`.
- **IAM least privilege.** One role per consumer. The insight consumer gets `dynamodb:GetItem` and `dynamodb:PutItem` on `order-insights` only, `bedrock:InvokeModel` on one model ARN, and `sqs:ReceiveMessage`/`DeleteMessage`/`ChangeMessageVisibility` on its queue. No `CreateTable`, no `s3:*`. `EmulatorBootstrap` is replaced by infrastructure as code (CDK or Terraform).
- **Dead-letter queues.** A redrive policy with `maxReceiveCount` of 5 on each queue, plus an alarm on DLQ depth. Malformed messages go there instead of being deleted, so they can be inspected and replayed.
- **Outbox / DynamoDB Streams.** Closes the dual-write gap in `POST /orders`: the API writes only the order, and DynamoDB Streams (through an EventBridge Pipe) publishes `OrderPlaced`. No order without an event, no event without an order.
- **SNS fan-out.** The inline insight step moves to its own queue and consumer (the scale-up path in ADR 003). Receipts no longer wait on the model; each consumer has its own retries, DLQ, scaling and IAM role, and new consumers (inventory, fraud review) subscribe without touching the API.
- **CloudWatch and X-Ray.** Micrometer exports to CloudWatch: alarms on `ai.insight.fallback` rate (model health), `ai.insight.latency` p99, `order.events{outcome=failed}`, queue age and DLQ depth. ECS logs are already JSON (ECS format) for Logs Insights queries. X-Ray (through OpenTelemetry) traces API → SQS → consumer → Bedrock.
- **Cost budget per order.** One model call per order, by design. Measured locally with `qwen2.5:1.5b` on Ollama: see the token figures in [`../LEARNINGS.md`](../LEARNINGS.md#measured-numbers). Per-order model cost = input tokens × input price + output tokens × output price, multiplied by **1**, not by the number of deliveries, because the stored insight is reused. Set an AWS Budget on Bedrock spend and alarm when `ai.insight.tokens` per hour exceeds orders per hour × expected tokens per order: that catches a regression that silently starts calling the model per delivery.
- **TTL on `processed-events`** to bound the deduplication table; keep `order-insights` as long as the order.
