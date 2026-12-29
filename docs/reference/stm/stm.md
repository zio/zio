---
id: stm
slug: stm.md
title: STM
description: "STM[E, A] is a transactional effect supporting atomic operations with automatic rollback, error handling, and retry-based composition."
keywords:
  - "Atomic Transactions"
  - "Software Transactional Memory"
  - "Transaction Rollback"
  - "Retry Semantics"
  - "STM Composition"
  - "Transactional Effects"
---

An `STM[E, A]` represents an effect that can be performed transactionally resulting in a failure `E` or a success `A`. There is a more powerful variant `ZSTM[R, E, A]` which supports an environment type `R` like [`ZIO[R, E, A]`](../core/zio/zio.md).

The `STM` (and `ZSTM` variant) data-type is _not_ as powerful as the `ZIO[R, E, A]` datatype as it does not allow you to perform arbitrary effects. These are because actions inside STM actions can be executed an arbitrary amount of times (and rolled-back as well). Only STM actions and pure computation may be performed inside a memory transaction. 

No STM actions can be performed outside a transaction, so you cannot accidentally read or write a transactional data structure outside the protection of `STM.atomically` (or without explicitly `commit`ting the transaction). For example:

```scala mdoc:silent
import zio._
import zio.stm._

def transferMoney(from: TRef[Long], to: TRef[Long], amount: Long): STM[String, Long] =
  for {
    senderBal <- from.get
    _         <- if (senderBal < amount) STM.fail("Not enough money")
                 else STM.unit
    _         <- from.update(existing => existing - amount)
    _         <- to.update(existing => existing + amount)
    recvBal   <- to.get
  } yield recvBal

val program: IO[String, Long] = for {
  sndAcc  <- STM.atomically(TRef.make(1000L))
  rcvAcc  <- STM.atomically(TRef.make(0L))
  recvAmt <- STM.atomically(transferMoney(sndAcc, rcvAcc, 500L))
} yield recvAmt
```

`transferMoney` describes an atomic transfer process between a sender and a receiver. The transaction will fail if the sender does not have enough of money in their account. This means that individual accounts will be debited and credited atomically. If the transaction fails in the middle, the entire process will be rolled back, and it will appear that  nothing has happened.

Here, we see that `STM` effects compose using a for-comprehension and that wrapping an `STM` effect with `STM.atomically` (or calling `commit` on any STM effect) turns the `STM` effect into a `ZIO` effect which can be executed. 

STM transactions compose sequentially. By using `STM.atomically` (or `commit`), the programmer identifies atomic transaction in the sense that the entire set of operations within `STM.atomically` appears to take place indivisibly.

## Errors

`STM` supports errors just like `ZIO` via the error channel. In `transferMoney`, we saw an example of an error (`STM.fail`). 

Errors in `STM` have abort semantics: if an atomic transaction encounters an error, the transaction is rolled back with no effect.

## `retry`

`STM.retry` is central to making transactions composable when they may block. For example, if we wanted to ensure that the money transfer took place when the sender had enough of money (instead of failing right away), we can use `STM.retry` instead:

```scala mdoc:silent
def transferMoneyNoMatterWhat(from: TRef[Long], to: TRef[Long], amount: Long): STM[String, Long] =
  for {
    senderBal <- from.get
    _         <- if (senderBal < amount) STM.retry else STM.unit
    _         <- from.update(existing => existing - amount)
    _         <- to.update(existing => existing + amount)
    recvBal   <- to.get
  } yield recvBal
```

`STM.retry` will abort and retry the entire transaction until it succeeds (instead of failing like the previous example).

Note that the transaction runs again only after another transaction has used one of its `TRef`s; if what it reads has not changed, it calls `STM.retry` again and goes back to waiting.

There are many other variants of the `STM.retry` combinator like `STM.check` so rather than writing `if (senderBal < amount) STM.retry else STM.unit`, you can replace it with `STM.check(senderBal >= amount)`: `STM.check` lets the transaction go on when its condition is `true`, and retries it otherwise.

## Composing alternatives

STM transactions compose sequentially so that both STM effects are executed. However, STM transactions can also compose transactions as alternatives so that only one STM effect is executed by making use of `orTry` on STM effects. 

Provided we have two STM effects `sA` and `sB`, you can express that you would like to compose the two using `sA orTry sB`. The transaction would first attempt to run `sA` and if it retries then `sA` is abandoned with no effect and then `sB` runs; a failure of `sA` is not caught (use `orElse` to run `sB` in that case too). Now if `sB` also retries then the entire call retries. However, it waits for the transactional data structures to change that are involved in either `sA` or `sB`. 

Using `orTry` is an elegant technique that can be used to determine whether or not an STM transaction needs to block. For example, we can take `transferMoneyNoMatterWhat` and turn it into an STM transaction that will fail immediately if the sender does not have enough of money instead of retrying by doing:

```scala mdoc:silent
def transferMoneyFailFast(from: TRef[Long], to: TRef[Long], amount: Long): STM[String, Long] =
    transferMoneyNoMatterWhat(from, to, amount) orTry STM.fail("Sender does not have enough of money")
```

This will cause the transfer to fail immediately if the sender does not have money because of the semantics of `orTry`.

## More Combinators

`ZSTM` shares many operators with `ZIO`, such as `map`, `flatMap`, `catchAll` and `zip`. The ones below exist only for transactions, or behave differently inside them.

To commit the examples in this section and print their results, we use a small helper:

```scala mdoc:silent
def run[E, A](effect: IO[E, A]): Either[E, A] =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(effect.either).getOrThrowFiberFailure()
  }
```

### Running a Workflow After the Commit

A transaction cannot run a `ZIO` workflow, because the transaction may run many times before it commits. `STM.onCommit` registers a workflow that runs once, after the transaction has committed, for side effects such as logging or notifying another service. Workflows registered in one transaction run in the order they were registered, and `ZSTM#commit` returns when they are done:

```scala mdoc
run(for {
  log    <- Ref.make(List.empty[String])
  stock  <- TRef.make(3).commit
  _      <- (stock.update(_ - 1) *> STM.onCommit(log.update("sold one" :: _))).commit
  events <- log.get
  left   <- stock.get.commit
} yield (events, left))
```

The registered workflows follow the writes of the transaction:

- When the transaction fails with `STM.fail`, dies or is interrupted, its writes to `TRef`s are thrown away and the workflows do not run
- When the transaction runs again, because it waited with `STM.retry` or because another transaction changed a `TRef` it read, only the workflows registered by its last run are kept
- When `ZSTM#orElse` or `ZSTM#orTry` abandons its first transaction to run the second one, the workflows of the first one are thrown away with its writes
- Operators that recover from a failure and keep the writes, such as `ZSTM#catchAll` and `ZSTM#either`, keep the workflows too

Here the transaction waits until `ready` is `true`, and the update of `log` runs after it commits:

```scala mdoc
run(for {
  log    <- Ref.make(List.empty[String])
  ready  <- TRef.make(false).commit
  waiter <- (ready.get.flatMap(STM.check(_)) *> STM.onCommit(log.update("ready" :: _))).commit.fork
  _      <- ready.set(true).commit
  _      <- waiter.join
  events <- log.get
} yield events)
```

The workflows cannot be interrupted: once the transaction has committed, an interruption of the fiber waits until they are done. To run a long workflow that can be interrupted, run it after `ZSTM#commit` instead. When a workflow dies, the ones registered after it do not run and `ZSTM#commit` dies with the same defect, but the writes of the transaction stay committed.

### Conditional Transactions

`ZSTM#when` and `ZSTM#unless` run a transaction only when a plain `Boolean` is `true` or `false`, and return its result in an `Option`. `ZSTM#whenSTM`, `ZSTM#unlessSTM` and `STM.ifSTM` take the condition as a transaction instead, so it can read a `TRef`:

```scala mdoc
run((for {
  open  <- TRef.make(true)
  count <- TRef.make(0)
  _     <- STM.ifSTM(open.get)(count.update(_ + 1), STM.unit)
  _     <- count.update(_ + 10).unlessSTM(open.get)
  value <- count.get
} yield value).commit)
```

To wait for a condition instead of skipping the work, `ZSTM#retryUntil` retries the transaction until its result satisfies a predicate, `ZSTM#retryWhile` retries it while its result satisfies a predicate, and `ZSTM#collectSTM` retries until a partial function is defined for the result. Like `STM.check`, they wait for a `TRef` that the transaction read to change before running it again.

### Repeating and Folding

`STM.replicateSTM(n)(stm)` runs a transaction `n` times and collects the results. `STM.foldLeft` and `STM.foldRight` fold a collection with a function that returns a transaction, and `STM.mergeAll` runs a collection of transactions and combines their results:

```scala mdoc
run((for {
  next  <- TRef.make(100)
  ids   <- STM.replicateSTM(3)(next.getAndUpdate(_ + 1))
  total <- STM.foldLeft(ids)(0)((sum, id) => STM.succeed(sum + id))
} yield (ids.toList, total)).commit)
```

### Committing Partial Work

A failing transaction normally commits nothing, as described in [Errors](#errors). `ZSTM#commitEither` commits the changes the transaction made before it failed, and then fails with the same error:

```scala mdoc
run(for {
  attempts <- TRef.make(0).commit
  result   <- (attempts.update(_ + 1) *> STM.fail("rejected")).commitEither.either
  count    <- attempts.get.commit
} yield (result, count))
```

With `ZSTM#commit` in place of `ZSTM#commitEither`, the count would stay at 0.

## See Also

- [Introduction to Software Transactional Memory](index.md) — STM enables composable atomic transactions on memory with atomicity, consistency, and isolation guarantees for concurrent programs.
