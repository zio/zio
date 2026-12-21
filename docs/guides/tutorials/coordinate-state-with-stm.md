---
id: coordinate-state-with-stm
title: "Coordinate Shared State with STM"
sidebar_label: "Coordinate Shared State with STM"
description: "Build a small seat booking service with TRef and TMap: atomic bookings, both-or-neither pairs, waiting for a free seat, and alternatives with orElse."
keywords:
  - "Software Transactional Memory"
  - "Shared State"
  - "Concurrency"
  - "TRef"
  - "TMap"
  - "STM.check"
---

Welcome! In this tutorial we build a small **seat booking service** for a cinema, one step at a time. Many customers book at the same time, each from their own fiber. Some want one seat, some want two seats next to each other, and some are happy to wait until a seat becomes free. By the end, no seat is ever sold twice, a pair of seats is booked whole or not at all, and a waiting customer gets a seat the moment it is free.

You should know basic Scala and how to write a ZIO program, and have met fibers and `Ref`, for example in [Basic Concurrency](../../overview/basic-concurrency.md) and [Build a Concurrent Job Processor](./build-a-concurrent-job-processor.md). That tutorial counts results with one `Ref`, and one `Ref` is enough when all the state is one value that changes in one step. This tutorial starts where that stops being true. ZIO's [Software Transactional Memory](../../reference/stm/index.md) (STM) reference explains the theory; we link each part of it at the step where it helps.

## Learning Objectives

By the end of this tutorial, you will understand:

- Why reading a `Ref`, checking the value, and then writing it is a race between fibers
- How a transaction built from a `TRef` and run with `ZSTM#commit` makes the check and the write one step
- How two transactions combine into one, so that both happen or neither does
- How `STM.check` makes a fiber wait until a condition holds, without polling
- How `ZSTM#orElse` tries an alternative, and why side effects belong after `ZSTM#commit`

We learn these through:

1. Check, Then Act, with a `Ref`
2. One Transaction with `TRef` and `ZSTM#commit`
3. A `TMap` of Seats and Two Bookings as One Transaction
4. Waiting for a Free Seat with `STM.check`
5. Alternatives with `ZSTM#orElse`
6. Side Effects Belong After the Commit
7. Putting It Together

We recommend reading from top to bottom. Each section builds on the one before.

## Background

A booking has two parts: it checks that the seat is free, and then it writes the new owner. If two fibers check the same free seat before either of them writes, both believe they got it. Reading the seat, checking it and writing it must happen as one step that no other fiber can interrupt.

A _transaction_ gives us that step. Inside a transaction we read and write _transactional variables_ such as `TRef` and `TMap`. ZIO keeps a private log of these reads and writes, and changes nothing that other fibers can see until the transaction ends. Then it _commits_: it checks that nothing the transaction read was changed by another fiber in the meantime, and writes everything at once. If something was changed, it throws the log away and runs the transaction again. [How Does it Work?](../../reference/stm/index.md#how-does-it-work) shows this life cycle in a diagram.

## Setup

The code needs only ZIO core, which contains STM:

```scala
// ZIO core, including zio.stm
libraryDependencies += "dev.zio" %% "zio" % "@VERSION@"
```

Our cinema has seats named `A1`, `A2` and so on, and customers named `ada`, `bob`, `cy`, `dee` and `eve`. A booking that finds the seat taken fails with `SeatTaken`, which says who owns the seat. Every snippet below starts from these imports:

```scala mdoc:silent
import zio._
import zio.stm._

final case class SeatTaken(seat: String, owner: String)
```

The example project adds two helpers: `Cinema.seatingPlan` prints who owns which seat, and `Log` prints a message with the time since the program started, in tenths of a second, so we can see when things happen.

<details>
  <summary>The shared helpers: <code>Cinema.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Cinema.scala:show-line-numbers
```

</details>

## 1. Check, Then Act, with a `Ref`

Let's start the way many programs start: the seats are a `Map` from seat to owner, kept in a [`Ref`](../../reference/concurrency/primitives/ref.md). To book a seat, we read the map, check that the seat has no owner, and write the new owner:

```scala mdoc:compile-only
def book(seats: Ref[Map[String, String]], seat: String, customer: String): IO[SeatTaken, Unit] =
  for {
    current <- seats.get
    _ <- current.get(seat) match {
           case Some(owner) => ZIO.fail(SeatTaken(seat, owner))
           case None        => ZIO.unit
         }
    _ <- ZIO.yieldNow // let other fibers run between the check and the write
    _ <- seats.update(_.updated(seat, customer))
  } yield ()
```

The code above:

- `Ref#get` reads the whole map, and the `match` fails with `SeatTaken` when the seat already has an owner
- `ZIO.yieldNow` lets other fibers run at this point. We add it so that the race shows up on every run. In a real service, any work between the check and the write, such as a call to a payment service, opens the same gap
- `Ref#update` writes the new owner. It is atomic on its own, but it does not know about the check that came before it

`Step1RefRace` starts five fibers with `ZIO.foreachPar`, one for each customer, and each of them books seat `A1`. It prints the result of each booking with `ZIO#either`, which turns a failure into a `Left` and a success into a `Right`, and then the seats. The output is:

```text
ada: Right(())
bob: Right(())
cy: Right(())
dee: Right(())
eve: Right(())
seats: A1: dee
```

All five customers are told that they booked `A1`, but the seat belongs to only one of them. Each fiber read the map while `A1` was still free, and each write replaced the one before it. Which customer ends up with the seat changes from run to run.

For this one booking, a `Ref` has a fix: `Ref#modify` runs the check and the write as one function on the current value, as one atomic step. That works while everything a booking needs fits in one value and one call. Section 3 shows where it stops working, and Section 4 shows something a `Ref` cannot do at all.

<details>
  <summary><code>Step1RefRace.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Step1RefRace.scala:show-line-numbers
```

</details>

## 2. One Transaction with `TRef` and `ZSTM#commit`

Now we write the same booking as a transaction. A [`TRef`](../../reference/stm/tref.md) is the transactional version of a `Ref`: its methods do not return a `ZIO` effect but an `STM` value, a description of a step inside a transaction. `STM[E, A]` is a transaction that can fail with an `E` or succeed with an `A`. We combine `STM` values with a for-comprehension just like `ZIO` effects:

```scala mdoc:compile-only
def book(seats: TRef[Map[String, String]], seat: String, customer: String): STM[SeatTaken, Unit] =
  for {
    current <- seats.get
    _ <- current.get(seat) match {
           case Some(owner) => STM.fail(SeatTaken(seat, owner))
           case None        => STM.unit
         }
    _ <- seats.update(_.updated(seat, customer))
  } yield ()
```

The code above:

- `TRef#get` and `TRef#update` read and write the map inside the transaction. The code is the same as in Section 1, with `STM` in place of `ZIO`
- `STM.fail` fails the transaction with `SeatTaken`, and `STM.unit` lets it go on
- There is no `ZIO.yieldNow`: a transaction cannot run a `ZIO` effect in the middle

An `STM` value does nothing until we run it. `ZSTM#commit` turns it into a `ZIO` effect that runs the transaction and commits it. `TRef.make` also returns an `STM` value, so we commit it too:

```scala mdoc:compile-only
def book(seats: TRef[Map[String, String]], seat: String, customer: String): STM[SeatTaken, Unit] = ???

val bookAda: IO[SeatTaken, Unit] =
  for {
    seats <- TRef.make(Map.empty[String, String]).commit
    _     <- book(seats, "A1", "ada").commit
  } yield ()
```

`Step2TRef` runs the same five fibers as Section 1, each one with `book(seats, "A1", customer).commit`. The output is:

```text
ada: Left(SeatTaken(A1,bob))
bob: Right(())
cy: Left(SeatTaken(A1,bob))
dee: Left(SeatTaken(A1,bob))
eve: Left(SeatTaken(A1,bob))
seats: A1: bob
```

Exactly one customer gets the seat, and the other four fail with `SeatTaken`, which tells them who has it. Fibers still run the transaction at the same time. When one of them commits its booking, any other run that read the map before that commit can no longer commit: ZIO throws it away and runs it again, and this time it sees the owner. Again, the winner changes from run to run.

<details>
  <summary><code>Step2TRef.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Step2TRef.scala:show-line-numbers
```

</details>

## 3. A `TMap` of Seats and Two Bookings as One Transaction

A whole `Map` in one `TRef` works, but each booking has to read the whole map and write a new one. A [`TMap`](../../reference/stm/tmap.md) is a transactional map that reads and writes one entry at a time, like a `Map` whose entries can take part in transactions. From here on, the seats live in a `TMap`, and we rewrite `book` with it:

```scala mdoc:silent
def book(seats: TMap[String, String], seat: String, customer: String): STM[SeatTaken, Unit] =
  seats.get(seat).flatMap {
    case Some(owner) => STM.fail(SeatTaken(seat, owner))
    case None        => seats.put(seat, customer)
  }
```

`TMap#get` returns the owner of a seat as an `Option`, and `TMap#put` sets the owner. Now a couple wants two seats next to each other. They want both seats or neither: one seat on its own is no use to them. We already have a transaction that books one seat, so we combine two of them with `ZSTM#*>`, which runs the first and then the second:

```scala mdoc:silent
def bookPair(seats: TMap[String, String], first: String, second: String, customer: String): STM[SeatTaken, Unit] =
  book(seats, first, customer) *> book(seats, second, customer)
```

The result is not two transactions but one bigger transaction. When we commit it, both bookings commit together. When the second booking fails, the whole transaction fails, and its first write is thrown away with it. Errors in a transaction abort it, as [Errors](../../reference/stm/stm.md#errors) in the reference says.

Let's compare this with a `Ref`. `Ref#modify` makes one booking atomic, and we combine two such bookings in the same way:

```scala mdoc:compile-only
def bookWithRef(seats: Ref[Map[String, String]], seat: String, customer: String): IO[SeatTaken, Unit] =
  seats.modify { current =>
    current.get(seat) match {
      case Some(owner) => (Left(SeatTaken(seat, owner)), current)
      case None        => (Right(()), current.updated(seat, customer))
    }
  }.absolve

def bookPairWithRef(seats: Ref[Map[String, String]], first: String, second: String, customer: String): IO[SeatTaken, Unit] =
  bookWithRef(seats, first, customer) *> bookWithRef(seats, second, customer)
```

`Ref#modify` returns the `Either` and the new map from one function, and `ZIO#absolve` turns a `Left` into a failure. Each call to `bookWithRef` is atomic, but `bookPairWithRef` is two separate steps. `Step3TMap` lets Ada book `A1` and `A2`, and then lets Bob try `A3` and `A2`, once with each version. The output is:

```text
With Ref:
  ada books A1 and A2: Right(())
  bob books A3 and A2: Left(SeatTaken(A2,ada))
  seats: A1: ada, A2: ada, A3: bob
With TMap:
  ada books A1 and A2: Right(())
  bob books A3 and A2: Left(SeatTaken(A2,ada))
  seats: A1: ada, A2: ada
```

Bob's booking fails both times, but with the `Ref`, he still owns `A3`, a seat that nobody asked for on its own. To avoid that, we would have to write `bookPairWithRef` again as one function inside one `Ref#modify`, and do the same for every other combination. With the `TMap`, `A3` stays free. We wrote `book` once, and every combination of it is atomic too. This is what the reference means by [composable concurrency](../../reference/stm/index.md#composable-concurrency).

<details>
  <summary><code>Step3TMap.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Step3TMap.scala:show-line-numbers
```

</details>

## 4. Waiting for a Free Seat with `STM.check`

The show is sold out, and Cy wants seat `A1`, which belongs to Ada. Cy is happy to wait for it. With a `Ref`, the fiber would have to check again and again, maybe with a sleep in between: that is _polling_, and it either wastes work or reacts late. A transaction can wait instead. `STM.check` takes a condition. When the condition is `true`, the transaction goes on. When it is `false`, the transaction _retries_: ZIO throws away its log and suspends the fiber, without blocking a thread, until another transaction commits a change to a `TRef` that this transaction read. Then it runs the transaction again:

```scala mdoc:silent
def bookWhenFree(seats: TMap[String, String], seat: String, customer: String): USTM[Unit] =
  for {
    owner <- seats.get(seat)
    _     <- STM.check(owner.isEmpty)
    _     <- seats.put(seat, customer)
  } yield ()

def cancel(seats: TMap[String, String], seat: String): USTM[Unit] =
  seats.delete(seat)
```

The code above:

- `USTM[Unit]` is an `STM` that cannot fail. Instead of failing with `SeatTaken`, `bookWhenFree` waits
- `STM.check(owner.isEmpty)` retries while the seat has an owner. The transaction read the seat with `TMap#get`, so a change to that seat wakes it
- `TMap#delete` removes the owner of a seat, which is how a customer cancels a booking

`Step4WaitForSeat` forks a fiber that runs `bookWhenFree(seats, "A1", "cy").commit` and then logs that Cy booked the seat. One second later, the main fiber cancels Ada's booking. The output is:

```text
[0.0s] cy waits for A1
[1.0s] ada cancels A1
[1.0s] cy booked A1
[1.0s] seats: A1: cy
```

Cy's fiber waits for a whole second without doing any work, and books the seat as soon as Ada cancels. `STM.check` is built on `STM.retry`, which retries unconditionally, and `ZSTM#retryUntil` retries until the result of a transaction passes a test; [`STM.retry`](../../reference/stm/stm.md#retry) in the reference covers them.

<details>
  <summary><code>Step4WaitForSeat.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Step4WaitForSeat.scala:show-line-numbers
```

</details>

## 5. Alternatives with `ZSTM#orElse`

Customers often have a second choice: "seat `A1`, or else `B1`". `ZSTM#orElse` runs one transaction, and when it fails or retries, it throws away that transaction's writes and runs a second one instead:

```scala mdoc:compile-only
def bookA1OrB1(seats: TMap[String, String], customer: String): STM[SeatTaken, Unit] =
  book(seats, "A1", customer) orElse book(seats, "B1", customer)
```

Because the alternatives are transactions too, they can be any of the transactions we have built so far. Dee wants a pair, `A3` and `A2`, or else the pair `B2` and `B3`, and Eve waits for `A1`, but takes `B4` if `A1` is not free right now:

```scala mdoc:compile-only
def bookForDee(seats: TMap[String, String]): STM[SeatTaken, Unit] =
  bookPair(seats, "A3", "A2", "dee") orElse bookPair(seats, "B2", "B3", "dee")

def bookForEve(seats: TMap[String, String]): STM[SeatTaken, Unit] =
  bookWhenFree(seats, "A1", "eve") orElse book(seats, "B4", "eve")
```

`Step5OrElse` starts with `A1` booked by Ada and `A2` by Bob. It runs these three bookings, one after another, and a fourth one for Fay, who wants `A1`, or else `A2`. The output is:

```text
cy wants A1, else B1: Right(())
dee wants A3 and A2, else B2 and B3: Right(())
eve waits for A1, else takes B4: Right(())
fay wants A1, else A2: Left(SeatTaken(A2,bob))
seats: A1: ada, A2: bob, B1: cy, B2: dee, B3: dee, B4: eve
```

Let's read it line by line:

- Cy's first choice fails with `SeatTaken`, so `ZSTM#orElse` books `B1`
- Dee's first pair writes `A3` and then fails on `A2`. `ZSTM#orElse` throws away the write to `A3`, as the seating plan shows, and books `B2` and `B3`
- Eve's first choice does not fail, it retries. `ZSTM#orElse` treats a retry like a failure and runs the second choice at once, so Eve gets `B4` instead of waiting
- Fay's two choices both fail. The result is the error of the second one

<details>
  <summary><code>Step5OrElse.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Step5OrElse.scala:show-line-numbers
```

</details>

## 6. Side Effects Belong After the Commit

A transaction can run more than once before it commits: ZIO runs it again after a conflict with another fiber, and after every wake-up from `STM.check`. Its reads and writes of transactional variables are safe to repeat, because ZIO throws them away on each new run. A side effect, such as printing, sending an email or charging a card, cannot be thrown away. The `STM` type has no way to run a `ZIO` effect, which keeps most side effects out. `STM.succeed` with a function that prints gets around that, so let's do it once to see what happens:

```scala mdoc:compile-only
def bookWhenFreeNoisy(seats: TMap[String, String], seat: String, customer: String): USTM[Unit] =
  for {
    owner <- seats.get(seat)
    _     <- STM.succeed(println(s"$customer checks $seat")) // a side effect: do not do this
    _     <- STM.check(owner.isEmpty)
    _     <- seats.put(seat, customer)
  } yield ()
```

The right place for a side effect is after `ZSTM#commit`, in the `ZIO` world. There it runs once, and only when the transaction has committed:

```scala mdoc:compile-only
def bookAndTell(seats: TMap[String, String]): UIO[Unit] =
  bookWhenFree(seats, "A1", "cy").commit *> Console.printLine("cy booked A1").orDie
```

`Step6AfterCommit` does both, with the log in place of `println`: Cy waits for `A1`, and Ada cancels it after one second. The output is:

```text
[0.0s] cy checks A1
[1.1s] ada cancels A1
[1.1s] cy checks A1
[1.1s] cy booked A1
```

The check inside the transaction prints twice: once when the transaction first runs and retries, and once when Ada's cancellation wakes it. Under heavy contention it can print many more times. The line after `ZSTM#commit` prints once. Waiting for one second took two runs, not thousands: that is the difference from polling. The reference lists other things to keep out of transactions in [Implication of Using STM](../../reference/stm/index.md#implication-of-using-stm).

<details>
  <summary><code>Step6AfterCommit.scala</code></summary>

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/Step6AfterCommit.scala:show-line-numbers
```

</details>

## 7. Putting It Together

The complete example combines all the steps into a `BookingService` class. Its transactions are private building blocks: booking one seat, booking a pair, and waiting until a seat is free. Its public methods combine them, commit the result as one transaction, and log after the commit. Unlike the sections, the `TMap` is hidden inside the service, `BookingService#bookPair` takes a second pair as an alternative with `ZSTM#orElse`, and the private pair transaction returns the booked seats with `ZSTM#as` so the log can name them. `BookingService#bookWhenFree` builds the wait from a private `waitUntilFreeTx` followed by `TMap#put`, and `BookingService#cancel` logs that the seat is free again. A failed booking is turned into a log line with `ZIO#catchAll` instead of `ZIO#either`, three customers race for one seat, and Dee waits for another:

```scala mdoc:embed:zio-examples/stm/src/main/scala/stmtutorial/CompleteExample.scala:show-line-numbers
```

The output is:

```text
[0.0s] ada booked A1 and A2
[0.0s] bob booked B1 and B2
[0.0s] cy got no seats: B1 belongs to bob
[0.0s] dee waits for A1
[0.1s] eve booked A4
[0.1s] 1 of 3 customers got A4
[1.2s] A1 is free again
[1.2s] dee booked A1
[1.2s] seats: A1: dee, A2: ada, A4: eve, B1: bob, B2: bob
```

Bob's first pair overlaps with Ada's, so he gets his second choice. Cy asks for the same two pairs and gets neither. Exactly one of the three racing customers gets `A4`, though which one changes from run to run, and Dee gets `A1` as soon as Ada's booking is cancelled.

## Ref, Semaphore or STM?

ZIO has several tools for state that many fibers share. Each fits a different job:

| When we need...                                                                      | We use                                                                         |
| ------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------ |
| One value that every fiber updates in one step, such as a counter                    | [`Ref`](../../reference/concurrency/primitives/ref.md), with `Ref#update` or `Ref#modify` |
| At most N fibers in one piece of code at a time, such as N open connections          | [`Semaphore`](../../reference/concurrency/primitives/semaphore.md)                        |
| Several values that change together, operations that combine, or waiting for a state | STM, with `TRef`, `TMap` and the other transactional data types                |

STM costs more than a `Ref`: ZIO keeps a log for every transaction, and a transaction that many fibers fight over may run many times. Keep transactions small and quick, and keep slow work outside of them.

## Running the Examples

All runnable code from this tutorial is in [`zio-examples/stm/src/main/scala/stmtutorial/`](https://github.com/zio/zio/tree/series/2.x/zio-examples/stm/src/main/scala/stmtutorial). From the `zio-examples/stm` folder, run any file with `sbt "runMain stmtutorial.<ObjectName>"`, for example `sbt "runMain stmtutorial.Step4WaitForSeat"`. There is one file for each of Sections 1 to 6, named `Step1RefRace` to `Step6AfterCommit`, and `CompleteExample` for Section 7. `Cinema.scala` holds the helpers that every step shares. The times in the output, and the winner of each race, can differ from run to run.

## What You've Learned

In this tutorial, you learned:

- Why reading a `Ref`, checking the value and then writing it lets several fibers act on the same old value
- How a transaction built from a `TRef` reads and writes as one step when it runs with `ZSTM#commit`, and how ZIO runs it again after a conflict
- How a `TMap` holds many values, and how `ZSTM#*>` combines two transactions into one, so that both happen or neither does
- How `STM.check` suspends a fiber until another transaction changes what it read, without polling
- How `ZSTM#orElse` throws away the writes of a failed or retried transaction and runs an alternative
- Why side effects inside a transaction can run many times, and how running them after `ZSTM#commit` runs them once

You now have a booking service whose operations stay correct however many customers book at once, built from small transactions that combine freely.

## Where to Go Next

- To learn how a transaction runs and commits, read the [STM introduction](../../reference/stm/index.md), and for more operators, read [`STM`](../../reference/stm/stm.md)
- To go deeper on the data types, read the reference pages for [`TRef`](../../reference/stm/tref.md) and [`TMap`](../../reference/stm/tmap.md), and see [`TQueue`](../../reference/stm/tqueue.md) and [`TSemaphore`](../../reference/stm/tsemaphore.md) for other transactional data types
- To see `Ref`, `Queue` and `Promise` at work in a worker pool, read [Build a Concurrent Job Processor](./build-a-concurrent-job-processor.md)
