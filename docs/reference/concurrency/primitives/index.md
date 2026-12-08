---
id: index
title: "Concurrency Primitives"
description: "Guide to ZIO's concurrency primitives: Ref, Ref.Synchronized, Promise, Semaphore, Queue and Hub, and how to choose between them."
keywords:
  - "Concurrency Primitives"
  - "Ref"
  - "Promise"
  - "Semaphore"
  - "Queue"
  - "Hub"
  - "Fiber Coordination"
---

import ThemedImage from '@theme/ThemedImage';

When several fibers share data or wait for each other, they need a safe way to do it. ZIO provides a small set of concurrency primitives for this job. Each one solves a specific coordination problem, and all of them work safely with many fibers at once, without locks.

This page introduces the primitives in the Concurrency Primitives section and helps you choose one. For the general ideas behind them, such as shared state, message passing and the lock-free model, read [Introduction to Concurrent Programming in ZIO](../index.md).

## Overview

A concurrency primitive is a building block that a fiber uses to share a value or to wait for another fiber, without managing locks by hand. [Ref](./ref.md) and [Promise](./promise.md) are the two basic primitives. The others are built on top of them, so the whole set shares the same safety guarantees.

## Choosing a Primitive

To choose a primitive, start from the question your fibers need answered. The table maps each common question to the primitive that fits it:

The picture shows the same choice as the table, starting from what the fibers need to do.

<ThemedImage
  alt="Start with the question: what do the fibers need to do? To share one value, use Ref, or Ref.Synchronized if the update runs an effect. To wait for one event, use Promise. To limit how many fibers run at once, use Semaphore. To send each message to one consumer, use Queue. To send every message to all consumers, use Hub. To change several values in one atomic step, use STM (TRef, TQueue, and so on). To keep a value private to each fiber, use FiberRef. To wait for N events, use CountdownLatch from zio-concurrent."
  sources={{
    light: '/img/primitives-choice-light.svg',
    dark: '/img/primitives-choice-dark.svg',
  }}
/>

The picture starts from the question each fiber faces and names the primitive that fits it.

| Question                                                       | Primitive                                    |
| -------------------------------------------------------------- | -------------------------------------------- |
| Share one value and update it with a pure function?            | [Ref](./ref.md)                              |
| Share one value and update it with an effect, such as a query? | [Ref.Synchronized](./refsynchronized.md)     |
| Wait until one event happens, exactly once?                    | [Promise](./promise.md)                      |
| Allow at most N fibers into a section at the same time?        | [Semaphore](./semaphore.md)                  |
| Pass each message to exactly one of many consumers?            | [Queue](./queue.md)                          |
| Deliver each message to every subscriber?                      | [Hub](./hub.md)                              |
| Change several values in one atomic step?                      | [STM](../../stm/index.md)                       |
| Wait until N events have happened?                             | [CountdownLatch](../../sync/countdownlatch.md)  |

## The Primitives

Each primitive has its own page with the full list of operations. The descriptions below give the idea behind each one.

### Ref

`Ref` holds a single value that many fibers can read and update. Every update is atomic, so two fibers that update the same `Ref` never overwrite each other's changes. `Ref#update` takes a pure function, so its update cannot run effects.

### Ref.Synchronized

`Ref.Synchronized` works like `Ref`, but its update can run an effect, such as a database call. `Ref.Synchronized#updateZIO` runs the effect and then stores the new value. Updates run one at a time, so an effect in one update finishes before the next update starts.

### Promise

A `Promise` is a variable that starts empty and can be completed exactly once, with either a success or a failure. A fiber that calls `Promise#await` suspends until the promise is completed. Use a `Promise` to hand over a result or to signal that an event has happened.

### Semaphore

A `Semaphore` holds a fixed number of permits. `Semaphore#withPermit` takes a permit before an effect runs and gives it back when the effect ends, including when the effect fails or is interrupted. If no permit is free, the fiber waits until one is released. A semaphore with one permit works as a mutex.

### Queue

A `Queue` passes values between fibers. `Queue#offer` adds a value, and `Queue#take` removes the oldest one. Each value is received by exactly one taker. A bounded queue suspends `Queue#offer` when it is full, which slows down producers that are faster than their consumers. Other constructors drop new values or the oldest values when the queue is full.

### Hub

A `Hub` broadcasts values. Each value published to a hub is received by every subscriber, not by just one of them. Like a `Queue`, a `Hub` can be bounded, dropping, sliding or unbounded, and each strategy decides what happens when the hub is full.

## How the Primitives Relate

`Ref` and `Promise` are the foundation. `Semaphore` is built from both of them. `Ref.Synchronized` uses a semaphore with a single permit internally, which is why its updates run one at a time. `Queue` and `Hub` are built from lock-free queues and `Promise`.

None of these primitives are transactional. A change that spans two of them is not atomic, so another fiber can observe the intermediate state. When you need several values to change together, use [STM](../../stm/index.md) instead.

## Related Topics

- [Introduction to Concurrent Programming in ZIO](../index.md) explains the shared-state and message-passing models behind these primitives.
- [Synchronization](../../sync/index.md) covers higher-level tools such as `ReentrantLock`, `CountdownLatch`, `CyclicBarrier`, `MVar` and the concurrent collections.
- [STM](../../stm/index.md) provides transactional versions of these primitives for changes across several of them.
- [Fibers](../../fiber/index.md) describes the fibers that these primitives coordinate.
