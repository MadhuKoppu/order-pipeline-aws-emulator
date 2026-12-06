# order-pipeline-aws-emulator

A Spring Boot 4.2 order service that stores orders in **DynamoDB**, publishes `OrderPlaced` events to **SQS**, and runs an idempotent consumer that writes receipts to **S3**. It is developed and tested entirely against **[AWS Emulator](https://github.com/aws/aws-emulator)**, AWS's open-source local emulator. No AWS account is involved at any point.

## What it is

- `POST /orders` validates the request, writes the order to the `orders` table, and sends an `OrderPlaced` message to the `order-events` queue. It returns `201 Created` with the `orderId`.
- `GET /orders/{id}` reads the order back from DynamoDB, or returns `404`.
- `OrderEventConsumer` long-polls the queue. For each message it writes `receipts/{orderId}.json` to S3 and records the order in `processed-events`, and it handles duplicates, crashes and malformed messages safely.
- The test suite runs against the live emulator: unit tests with Surefire, emulator integration tests with Failsafe.

## Why I built it

I've built order and inventory microservices in retail. A recurring pain was the feedback loop for AWS integration code: tests against real AWS are slow, need credentials and cost money, and mocks don't catch wire-level mistakes. I wanted a **zero-cost, fast local loop** where integration tests talk to real AWS APIs.

I also wanted to revisit **idempotent consumers**, this time on SQS instead of Kafka. SQS delivers at least once and has no consumer offsets to lean on, so correctness depends entirely on the order of operations in the consumer.

## What's new here

- **AWS Emulator.** The first public release was v1.0.250 on 7 Nov 2026. It serves the AWS APIs over HTTPS on `127.0.0.1:9297` with a self-signed CA, and publishes a per-service fidelity score with every release.
- **Spring Boot 4.2.0**, on Spring Framework 7, Jackson 3 (`tools.jackson.*`) and JUnit 6.
- **AWS SDK for Java v2 (2.60.0)**, which picks up `AWS_ENDPOINT_URL` from the environment. The application code has no `endpointOverride`.

## Architecture

```mermaid
flowchart LR
    client([HTTP client]) -->|POST /orders| api[OrderController]
    client -->|GET /orders/id| api
    api --> svc[OrderService]
    svc -->|PutItem / GetItem| orders[(DynamoDB<br/>orders)]
    svc -->|SendMessage OrderPlaced| q[[SQS<br/>order-events]]
    q -->|ReceiveMessage<br/>long poll 20s| consumer[OrderEventConsumer]
    consumer --> proc[OrderEventProcessor]
    proc -->|1. PutObject<br/>receipts/orderId.json| s3[(S3<br/>order-receipts)]
    proc -->|2. conditional PutItem<br/>attribute_not_exists| processed[(DynamoDB<br/>processed-events)]
    consumer -->|3. DeleteMessage| q

    subgraph emulator [AWS Emulator in Docker, 127.0.0.1:9297]
        orders
        q
        s3
        processed
    end
```

| Package | Responsibility |
|---|---|
| `api` | REST controller, request records with Bean Validation, RFC 9457 problem details |
| `domain` | `Order`, `OrderLine`, `OrderPlacedEvent` records; `OrderService`; repository/publisher ports |
| `consumer` | SQS poller, idempotent processor, receipt and processed-event ports |
| `infra` | AWS SDK clients, DynamoDB/SQS/S3 adapters, emulator-only bootstrap |

## Idempotency design

SQS is at-least-once: a message can arrive twice after a visibility timeout, after a crash before `DeleteMessage`, or after a producer retry. The consumer makes every step safe to repeat, and **the order of the steps is the design**:

1. **Write `receipts/{orderId}.json` to S3.** The key is deterministic and the content comes only from the event, never from "now". A repeat overwrites the same object with the same bytes, so this step is naturally idempotent.
2. **Record `orderId` in `processed-events` with a conditional write** (`attribute_not_exists(orderId)`). DynamoDB guarantees only one writer wins. A `ConditionalCheckFailedException` means a duplicate, which is logged and counted.
3. **`DeleteMessage` only after steps 1 and 2 succeed.** A crash anywhere before this just means redelivery, and steps 1 and 2 tolerate that.

**Why not mark "processed" first?** If the consumer recorded the orderId and then crashed before the S3 write, the redelivered message would look like a duplicate and be skipped. The receipt would never be written. Marking first silently turns at-least-once delivery into at-most-once processing. With the idempotent side effect first and the "done" marker last, a crash costs only one repeated, harmless S3 write.

Malformed messages (not JSON, wrong type, missing or invalid fields) are logged with an excerpt, counted, and deleted, so they can't block the queue. With a dead-letter queue (see Next steps) they would be dead-lettered instead.

The consumer is a plain SDK v2 loop rather than Spring Cloud AWS `@SqsListener`. That's deliberate: the listener's acknowledgement modes hide exactly the receive → process → delete sequence this project is about.

## Setup

You need Docker, the AWS CLI v2 and JDK 21. Run the scripts in bash; on Windows, use Git Bash.

```bash
./scripts/start-emulator.sh                              # build image, run, wait for /__admin/health
source ./scripts/emulator-env.sh                         # point CLI/SDK at the emulator, unset real AWS creds
./scripts/make-truststore.sh                             # .local/emulator-truststore.p12 for the JVM
aws sts get-caller-identity                              # -> account 000000000000
```

Notes from setting this up:

- **AWS doesn't publish an emulator image.** `docker/Dockerfile` follows the documented one: it installs the RPM on Amazon Linux 2023.
- **Bind address.** Inside the container the emulator must listen on `0.0.0.0` (`EMULATOR_BIND_ADDRESS`) for Docker port mapping to work. The script still publishes it only on the host's `127.0.0.1`.
- **Credentials and certificates are per run.** The emulator writes them to `~/.aws/emulator/9297/`, regenerates them on every start and deletes them on stop. `make-truststore.sh` checks the CA fingerprint and rebuilds the trust store when it changes.
- **The generated `config` has a container-only `ca_bundle` path** (`/home/emulator/...`) when the volume is mounted the Windows way. `emulator-env.sh` sets `AWS_CA_BUNDLE`, which takes precedence.
- **The emulator CA is trusted only in the `emulator` Spring profile, and only by the AWS SDK's HTTP client,** through a Spring SSL bundle. The JVM-wide trust store is never changed, and production config never references the certificate.

## How to run

```bash
./scripts/start-emulator.sh
source ./scripts/emulator-env.sh && ./scripts/make-truststore.sh
./mvnw spring-boot:run -Dspring-boot.run.profiles=emulator   # creates table/queue/bucket if missing
./mvnw verify                                                # unit + emulator integration tests
./scripts/demo.sh                                            # with the app running: order -> receipt -> duplicate skipped
./scripts/start-emulator.sh --stop
```

The integration tests (tag `emulator`, `*IT`):

| Test | Proves |
|---|---|
| `OrderApiRoundTripIT` | POST then GET round-trips through DynamoDB; 404 and 400-with-field-errors |
| `OrderToReceiptIT` | An order placed over HTTP ends up as a receipt in S3 |
| `DuplicateMessageIT` | The same `OrderPlaced` sent twice gives exactly one receipt and one `processed-events` record |
| `CrashRecoveryIT` | A crash after the S3 write but before the processed record: redelivery completes and the receipt is kept |
| `MalformedMessageIT` | Malformed messages are skipped and valid ones are still processed |

The emulator is shared state, so each test class creates its own table, queue and bucket with a random suffix. Tests wait with Awaitility; there are no `Thread.sleep` calls.

## Demo

With the app running, `./scripts/demo.sh` walks through the whole flow:

1. `POST /orders` creates an order and returns its `orderId`.
2. `GET /orders/{id}` reads it back from DynamoDB.
3. The consumer writes `receipts/{orderId}.json` to S3, and the script prints it.
4. The script sends the **same** `OrderPlaced` event to the queue again, simulating a redelivery.
5. The duplicate is skipped: the `duplicate` counter goes up, and there is still exactly one receipt and one `processed-events` record.

Set `DEMO_PAUSE=0` to run it without pauses between steps.

## Fidelity scores checked

Scores come from the `scores.json.gz` asset of AWS Emulator **v1.0.1046** (scored 2026-12-04, checked 2026-12-05). I counted the fidelity tests that involve only that service:

| Service | Passed / total | Score |
|---|---|---|
| DynamoDB | 2242 / 2418 | 92.7% |
| SQS | 383 / 398 | 96.2% |
| S3 | 1662 / 1943 | 85.5% |

The operations this project uses had no `501 NotImplemented` results; their failing tests were about validation error messages for invalid input. The one relevant 501 is `ListObjectsV2` **with** the `x-amz-optional-object-attributes` header, which this project doesn't send. No operation returned 501 during the test runs.

## What the emulator does NOT prove

- **IAM.** The emulator doesn't evaluate IAM or resource-based policies. A passing test here says nothing about whether the service's role can actually call DynamoDB, SQS or S3.
- **Accounts.** There is a single account (`000000000000`), so cross-account access isn't exercised.
- **Regions.** Resources aren't kept separate by Region, so there's no cross-Region behaviour, replication or failover.
- **Performance.** Resources live in memory, and the docs say not to use it for load or long-running tests. Latency, throttling and quotas aren't real.

**Test security, IAM and anything Region- or quota-dependent on real AWS before production.**

## Next steps

- **Transactional outbox, or DynamoDB Streams,** to close the dual-write gap in `POST /orders`. Today, if `SendMessage` fails after `PutItem`, the order exists but has no event.
- **Dead-letter queue** via an SQS redrive policy. Check the redrive tests in the fidelity report first: two redrive behaviours fail in v1.0.1046.
- **SNS → SQS fan-out** with a second `inventory-reservation` consumer.
- **GitHub Actions** installing the emulator's Linux package and running `./mvnw verify`.
- **A TTL on `processed-events`,** so the deduplication window is bounded.
