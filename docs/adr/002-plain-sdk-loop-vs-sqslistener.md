# ADR 002: A plain AWS SDK v2 polling loop instead of `@SqsListener`

- **Status:** Accepted
- **Date:** 2026-12-05

## Context

Spring Cloud AWS offers `@SqsListener`, which hides polling, threading and message deletion behind an annotation and an acknowledgement mode. This project exists to demonstrate the receive → process → delete sequence and what happens when it is interrupted. It also targets Spring Boot 4.2, and every extra integration library has to keep pace with Boot's major versions.

## Decision

`OrderEventConsumer` is about 100 lines of plain SDK v2 code on one platform thread:

- `ReceiveMessage` with long polling (20 s wait, up to 5 messages, 30 s visibility timeout);
- each message handed to `OrderEventProcessor`;
- `DeleteMessage` called explicitly after a successful `process(...)`, never otherwise;
- exponential backoff (1 s up to 30 s) when `ReceiveMessage` itself fails;
- `SmartLifecycle` for graceful shutdown: stop polling, finish the in-flight batch, bounded by `shutdown-timeout`.

## Rejected alternatives

| Alternative | Why rejected |
|---|---|
| **Spring Cloud AWS `@SqsListener`** | Its acknowledgement modes (`ON_SUCCESS`, `ALWAYS`, `MANUAL`) make the deletion point implicit, and the point of this repo is to make it explicit and testable. One more dependency to keep aligned with Boot 4.2. |
| **AWS Lambda with an SQS event source** | Good for production (see `docs/architecture.md`), but not runnable inside a Spring Boot app against the local emulator, and it moves batching and deletion into the platform. |
| **Async SDK client with Netty** | More throughput than this service needs, and the Netty client is excluded from the build to keep one HTTP stack. |

## Consequences

- The deletion point is one visible line (`OrderEventConsumer#handle`), easy to reason about in reviews and interviews.
- Concurrency is one thread; scaling means more instances (or more threads, with the same idempotent processor).
- Features a framework would give for free (visibility extension for long tasks, batch delete, per-message concurrency) are not here. The AI step is bounded by a timeout check at startup (`timeout x attempts < visibility timeout`) instead of a visibility heartbeat.
- Moving to `@SqsListener` later is a contained change: the processor stays as it is.
