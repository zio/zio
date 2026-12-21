---
id: running-a-channel
title: "Running a Channel"
---

To run a channel, we use the `ZChannel#run*` instance methods. Each of them turns the channel into a ZIO effect that runs the channel until it finishes with a done value or fails with an error.

## What Each Method Requires

A channel can run on its own only when it does not need input: every run method requires the input element type `InElem` to be `Any`, which is the case for channels that never read, such as `ZChannel.writeAll(1, 2, 3)`. The methods differ in what they do with the output elements and in the effect they return:

| Method                      | Requirement on the channel              | Returned effect                                 |
| --------------------------- | --------------------------------------- | ----------------------------------------------- |
| `ZChannel#runCollect`       | reads no input                          | `ZIO[Env, OutErr, (Chunk[OutElem], OutDone)]`   |
| `ZChannel#runDrain`         | reads no input                          | `ZIO[Env, OutErr, OutDone]`                     |
| `ZChannel#run`              | reads no input and writes no output     | `ZIO[Env, OutErr, OutDone]`                     |
| `ZChannel#runScoped`        | reads no input and writes no output     | `ZIO[Env with Scope, OutErr, OutDone]`          |
| `ZChannel#runIn(scope)`     | reads no input and writes no output     | `ZIO[Env, OutErr, OutDone]`                     |

"Writes no output" means that `OutElem` is `Nothing`. A channel that writes elements, such as `ZChannel.writeAll(1, 2, 3)`, does not compile with `ZChannel#run`; we either collect its output, drain it, or pipe it into a channel that consumes it.

## Collecting and Draining the Output

`ZChannel#runCollect` collects every element the channel writes and returns them together with the done value. `ZChannel#runDrain` discards the elements and returns only the done value:

```scala mdoc:compile-only
import zio.stream._

ZChannel.writeAll(1, 2, 3).runCollect.debug
// Output: (Chunk(1,2,3),())

ZChannel.writeAll(1, 2, 3).runDrain.debug
// Output: ()
```

## Running a Channel That Writes No Output

`ZChannel#run` runs a channel whose output is already consumed. In the following example, `sum` reads every element and returns their total as its done value, so the piped channel writes nothing and `ZChannel#run` can run it:

```scala mdoc:compile-only
import zio.stream._

def sum(acc: Int): ZChannel[Any, Any, Int, Any, Nothing, Nothing, Int] =
  ZChannel.readWith(
    (i: Int) => sum(acc + i),
    (_: Any) => ZChannel.succeed(acc),
    (_: Any) => ZChannel.succeed(acc)
  )

(ZChannel.writeAll(1, 2, 3) >>> sum(0)).run.debug
// Output: 6
```

`ZChannel#run` closes the channel before its effect completes, so every finalizer of the channel has run by then.

## Running in a Scope

`ZChannel#runScoped` runs the channel like `ZChannel#run`, but attaches its finalizers to the current `Scope`: resources the channel still holds when it finishes are released when that scope closes, not when the channel ends. Finalizers that run before the channel finishes, such as those of the left side of `*>`, are not delayed. The returned effect needs a `Scope`, which `ZIO.scoped` provides:

```scala mdoc:compile-only
import zio._
import zio.stream._

val channel: ZChannel[Any, Any, Any, Any, Nothing, Nothing, Int] =
  ZChannel.fromZIO(ZIO.succeed(42))

val result: UIO[Int] = ZIO.scoped[Any](channel.runScoped)
```

`ZChannel#runIn(scope)` does the same with an explicit scope instead of the one in the environment. The channel's remaining finalizers run when we close that scope:

```scala mdoc:compile-only
import zio._
import zio.stream._

val channel: ZChannel[Any, Any, Any, Any, Nothing, Nothing, Int] =
  ZChannel.fromZIO(ZIO.succeed(42))

val result: UIO[Int] =
  for {
    scope <- Scope.make
    n     <- channel.runIn(scope)
    _     <- scope.close(Exit.unit)
  } yield n
```
