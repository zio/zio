---
id: semaphore
title: Semaphore
description: "A synchronization primitive that safely manages permit-based fiber coordination with automatic release guarantees."
keywords:
  - "Permit Management"
  - "Fiber Synchronization"
  - "Counting Semaphore"
  - "Concurrent Access Control"
  - "Binary Semaphore"
  - "Resource Blocking"
---

import ThemedImage from '@theme/ThemedImage';

A `Semaphore` lets fibers synchronize with `Semaphore#withPermit`, which acquires a permit before an effect runs and releases it when the effect ends. The number of free permits is an atomic counter, and the fibers that wait for permits get them in the order in which they asked.

## Operations

For example, a synchronization of asynchronous tasks can be done via acquiring and releasing a semaphore with a given number of permits it can spend. When the acquire operation cannot be performed due to no more available `permits` in the semaphore, such task is semantically blocked, until the `permits` value is large enough again:

```scala mdoc:silent
import zio._
import zio.Console._

val task = for {
  _ <- printLine("start")
  _ <- ZIO.sleep(2.seconds)
  _ <- printLine("end")
} yield ()

val semTask = (sem: Semaphore) => for {
  _ <- sem.withPermit(task)
} yield ()

val semTaskSeq = (sem: Semaphore) => (1 to 3).map(_ => semTask(sem))

val program = for {
  sem <- Semaphore.make(permits = 1)
  _   <- ZIO.collectAllPar(semTaskSeq(sem))
} yield ()
```

<ThemedImage
  alt="A Semaphore made with Semaphore.make(permits = 1); fibers A, B and C each call withPermit(task), in that order, time going from left to right. A gets the permit and its task runs. B and C ask while A's task runs, and wait; once all three have asked, available is 0 and awaiting is 2. When A's task ends, the permit goes to B, and B's task runs. When B's task ends, the permit goes to C. The permit comes back when the task ends: it succeeds, fails or is interrupted. A fiber interrupted while it waits keeps no permit. withPermits(n) takes n permits in the same order."
  sources={{
    light: '/img/semaphore-fifo-light.svg',
    dark: '/img/semaphore-fifo-dark.svg',
  }}
/>

With one permit, the three tasks run one after another, and the permit goes to waiting fibers in the order they asked.

A binary semaphore is a special case of a counting semaphore, which can hand out several permits at once. `Semaphore#withPermits(n)` acquires `n` permits for the duration of an effect, so the semaphore must have been created with at least `n` permits:

```scala mdoc:silent
val semTaskN = (sem: Semaphore) => for {
  _ <- sem.withPermits(5)(task)
} yield ()

val programN = for {
  sem <- Semaphore.make(permits = 5)
  _   <- semTaskN(sem)
} yield ()
```

Permits are handed to waiting fibers in the order they asked. A request for more permits than the semaphore was created with never completes, and the fibers that ask after it wait behind it. `withPermits(0)` runs the effect without waiting, and a negative number of permits makes the effect die with an `IllegalArgumentException`. `Semaphore.make` does not check its argument: with a negative number of permits, `Semaphore#available` returns that number and `Semaphore#withPermit` waits.

<ThemedImage
  alt="A Semaphore made with Semaphore.make(permits = 2), time going from left to right. Fiber A calls withPermit and holds 1 permit. Fiber B calls withPermits(2) and waits; fiber C calls withPermit and waits too; once C has asked, available is 0 and awaiting is 2. When A is done, it is B's turn and B holds 2 permits. When B is done, it is C's turn. B takes the free permit at once and waits for the second; C waits behind B. Requests are served in the order they came, even small ones behind a big one. A request for more permits than the semaphore was made with never completes."
  sources={{
    light: '/img/semaphore-line-light.svg',
    dark: '/img/semaphore-line-dark.svg',
  }}
/>

Requests are served in the order they came: C's request for one permit waits behind B's request for two.

The guarantee of `Semaphore#withPermit` (and its corresponding counting version `Semaphore#withPermits`) is that each acquisition will be followed by the equivalent number of releases, regardless of whether the task succeeds, fails, or is interrupted. A fiber that is interrupted while it waits for permits does not keep any of them.

### Trying Without Waiting

`Semaphore#tryWithPermit` and `Semaphore#tryWithPermits(n)` run the effect only when the permits are available right now, and return `None` without waiting otherwise. Here the outer `Semaphore#withPermit` holds the only permit, so `Semaphore#tryWithPermit` returns `None`:

```scala mdoc:silent
val tried: UIO[Option[String]] = for {
  sem    <- Semaphore.make(permits = 1)
  result <- sem.withPermit(sem.tryWithPermit(ZIO.succeed("ran")))
} yield result
```

### Scoped Permits

`Semaphore#withPermitScoped` and `Semaphore#withPermitsScoped(n)` acquire permits as part of a `Scope` and release them when the scope closes, so one acquisition can span several effects:

```scala mdoc:silent
val scopedWork: UIO[Unit] = for {
  sem <- Semaphore.make(permits = 2)
  _   <- ZIO.scoped {
           sem.withPermitsScoped(2) *> ZIO.debug("holding both permits")
         }
} yield ()
```

### Inspecting a Semaphore

`Semaphore#available` returns the number of free permits, and `Semaphore#awaiting` returns the number of fibers waiting for permits. Both return what was true at the moment they ran; other fibers can change it right after.

`Semaphore.unsafe.make(permits)` creates a semaphore outside of a ZIO effect and needs an implicit `Unsafe`. For coordination that `Semaphore` does not offer, such as taking permits from several semaphores in one atomic step, use [`TSemaphore`](../../stm/tsemaphore.md) in an STM transaction.

## See Also

- [Fiber](../../fiber/index.md) — lightweight concurrency mechanism that Semaphore synchronizes between
- [Ref.Synchronized](./refsynchronized.md) — a `Ref` whose effectful updates run one at a time, built on a one-permit `Semaphore`
- [Migrate from Cats Effect to ZIO](../../../guides/migrate/from-cats-effect.md) — shows how `cats.effect.std.Semaphore` maps to `zio.Semaphore`, and how a binary semaphore replaces `cats.effect.std.Mutex`.
