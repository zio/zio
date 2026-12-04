---
id: rate-limit-calls
title: "Limit the Rate of Calls to an External Service"
sidebar_label: "Limit the Rate of Calls"
description: "Make at most N calls per second to a remote API: throttle a stream with throttleShape, or share a token-bucket limiter built from Queue and Schedule."
keywords:
  - "Rate Limiting"
  - "Token Bucket"
  - "throttleShape"
  - "throttleEnforce"
  - "Queue"
  - "Schedule"
---

<!-- Outline (to be replaced section by section):

Intro: goal (at most N calls per interval), three situations, decision table.

## The Problem
- A remote API allows N calls per second and answers 429 above that.
- "Before": ZIO.foreach with ZIO.sleep between calls: serial, adds call time to the gap, not shared.

## Prerequisites
- zio + zio-streams, links to Semaphore / ZStream / Schedule references.

## Rate Is Not the Same as Concurrency
- Semaphore(5) with 200 ms calls: 15 calls start within 0.4 s. Link H-2.

## Limiting a Stream of Calls with throttleShape
- rechunk(1).throttleShape(5, 1.second)(_.size).mapZIOPar(n)(call): timestamps.
- Token bucket: starts with `units` tokens, refills `units` per `duration`.
- mapZIO vs mapZIOPar when calls are slower than the gap.
- burst: tokens saved while idle.

## Why the Stream Needs rechunk(1)
- Cost is per chunk. Without rechunk: `_.size` waits then sends all; `_ => 1` limits nothing.

## Dropping Calls Instead of Delaying Them with throttleEnforce

## Sharing One Limit Across the Program
- RateLimiter built from Queue.dropping + refill fiber (forkScoped) inside ZLayer.scoped.
- Exact semantics: full bucket at start, one token per interval/n, FIFO waiters, counts starts,
  shutdown interrupts waiters. No-burst setting: make(1, interval / n).

## Combining a Rate Limit with a Concurrency Limit
- permits.withPermit(limiter(call)).

## Retrying When the Server Still Says 429
- limiter(call).retry(...) so each retry takes a new token. Link Schedule tutorial.

## Choosing Between Them (table)
## Running the Examples
## Going Further
-->
