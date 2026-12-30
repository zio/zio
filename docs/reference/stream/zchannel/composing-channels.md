---
id: composing-channels
title: "Composing Channels"
---

We can write more complex channels by connecting channels together and by composing `ZChannel.read*` operators recursively. Most examples on this page connect a producer channel to a consumer channel with `>>>`, so the page starts with the two operators that connect channels: `ZChannel#pipeTo` and `ZChannel#pipeToOrFail`.

## Piping Channels With `ZChannel#pipeTo`

`ZChannel#pipeTo` connects two channels: everything the first channel writes to its output port becomes the input of the second channel. We call the first channel the upstream and the second channel the downstream. `ZChannel#>>>` is the symbolic alias of `ZChannel#pipeTo`:

```scala
sealed trait ZChannel[-Env, -InErr, -InElem, -InDone, +OutErr, +OutElem, +OutDone] {
  def pipeTo[Env1 <: Env, OutErr2, OutElem2, OutDone2](
    that: => ZChannel[Env1, OutErr, OutElem, OutDone, OutErr2, OutElem2, OutDone2]
  ): ZChannel[Env1, InErr, InElem, InDone, OutErr2, OutElem2, OutDone2]

  def >>>[Env1 <: Env, OutErr2, OutElem2, OutDone2](
    that: => ZChannel[Env1, OutErr, OutElem, OutDone, OutErr2, OutElem2, OutDone2]
  ): ZChannel[Env1, InErr, InElem, InDone, OutErr2, OutElem2, OutDone2]
}
```

The upstream's three output types become the downstream's three input types: its error type `OutErr` becomes the downstream's `InErr`, its element type `OutElem` becomes `InElem`, and its done type `OutDone` becomes `InDone`. The piped channel keeps the input side of the upstream and the output side of the downstream, so it writes what the downstream writes and ends the way the downstream ends.

Think of a pipe between two rooms: whatever comes out of room A, good or bad, goes into room B. Elements, the done value and errors all reach the downstream, and the downstream decides what to do with each of them.

Piping moves three kinds of values from the upstream to the downstream: elements, the done value, and errors. The next sections look at each of them.

### Elements and Done Values

The downstream reads the upstream's elements one at a time, for example with `ZChannel.readWith` or `ZChannel.readWithCause`. When the upstream finishes, the downstream's done handler receives the upstream's done value. The piped channel ends with the downstream's done value, so the upstream's done value reaches the result only when the downstream returns it.

In the following example, `times10` writes each input multiplied by ten and ends with the sum of its inputs together with the upstream's done value:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val producer: ZChannel[Any, Any, Any, Any, Nothing, Int, String] =
    ZChannel.writeAll(1, 2, 3).as("upstream done")

  def times10(sum: Int): ZChannel[Any, ZNothing, Int, String, Nothing, Int, (Int, String)] =
    ZChannel.readWithCause(
      (i: Int) => ZChannel.write(i * 10) *> times10(sum + i),
      (cause: Cause[ZNothing]) => ZChannel.refailCause(cause),
      (done: String) => ZChannel.succeed((sum, done))
    )

  def run = (producer >>> times10(0)).runCollect.debug
}
// Output:
// (Chunk(10,20,30),(6,upstream done))
```

The input error type of `times10` is `ZNothing`, the same input error type that the channels of `ZSink` and `ZPipeline` use: the channel never receives a typed error, and `ZChannel.refailCause` passes any other cause on. With `Nothing` in that position instead, Scala 2 cannot infer the types of `ZChannel.write(i * 10) *> times10(sum + i)`.

### When the Downstream Stops Early

The downstream drives the piped channel: the upstream runs only when the downstream reads from it. When the downstream finishes before it has read everything, the upstream does not produce its remaining elements. The downstream's finalizers run first, then the upstream's finalizers.

In the following example, `numbers` can produce five elements, but `firstTwo` reads only two of them. `ZChannel.read` reads one element, and fails with `None` when the upstream ends first:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val numbers: ZChannel[Any, Any, Any, Any, Nothing, Int, Unit] =
    ZChannel
      .writeAll(1, 2, 3, 4, 5)
      .mapOutZIO(i => Console.printLine(s"producing $i").orDie.as(i))
      .ensuring(Console.printLine("producer finalizer").orDie)

  val firstTwo: ZChannel[Any, Any, Int, Any, None.type, Nothing, (Int, Int)] =
    (ZChannel.read[Int] <*> ZChannel.read[Int])
      .ensuring(Console.printLine("consumer finalizer").orDie)

  def run = (numbers >>> firstTwo).runCollect.debug
}
// Output:
// producing 1
// producing 2
// consumer finalizer
// producer finalizer
// (Chunk(),(1,2))
```

The upstream produces only the two elements that the downstream reads. The downstream writes nothing, so the collected output is empty, and the piped channel ends with the downstream's done value `(1,2)`.

### Upstream Failures

With `ZChannel#pipeTo`, an upstream failure is a typed input error for the downstream. `ZChannel.readWith` passes it to its error handler, and the downstream decides what happens next: it can recover, fail with another error, or fail with the same error.

In the following example, `sumOrRecover` adds up its inputs and recovers when the upstream fails:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val failing: ZChannel[Any, Any, Any, Any, String, Int, Unit] =
    ZChannel.writeAll(1, 2) *> ZChannel.fail("boom")

  def sumOrRecover(sum: Int): ZChannel[Any, String, Int, Any, Nothing, Nothing, String] =
    ZChannel.readWith(
      (i: Int) => sumOrRecover(sum + i),
      (e: String) => ZChannel.succeed(s"recovered from $e after summing $sum"),
      (_: Any) => ZChannel.succeed(s"sum is $sum")
    )

  def run = (failing pipeTo sumOrRecover(0)).run.exit.debug
}
// Output:
// Success(recovered from boom after summing 3)
```

Defects and interruptions are not typed errors. `ZChannel.readWith` does not call its error handler for them, so the downstream fails with the same cause. A downstream that needs to see them reads with `ZChannel.readWithCause`, whose handler receives the whole `Cause`.

## Piping Channels With `ZChannel#pipeToOrFail`

The channels inside `ZSink` and `ZPipeline` have the input error type `ZNothing`, so they never receive a typed error from their upstream. `ZChannel#pipeTo` cannot connect an upstream that can fail to such a channel, because the upstream's error type must be the downstream's input error type, and the code does not compile. `ZChannel#pipeToOrFail` connects them. The downstream sees an upstream failure as a defect, and when it passes that defect on, the piped channel fails with the upstream's original error:

```scala
sealed trait ZChannel[-Env, -InErr, -InElem, -InDone, +OutErr, +OutElem, +OutDone] {
  def pipeToOrFail[Env1 <: Env, OutErr1 >: OutErr, OutElem2, OutDone2](
    that: => ZChannel[Env1, Nothing, OutElem, OutDone, OutErr1, OutElem2, OutDone2]
  ): ZChannel[Env1, InErr, InElem, InDone, OutErr1, OutElem2, OutDone2]
}
```

The downstream's input error type is `Nothing`, and every channel fits there, whatever its own input error type. The error type `OutErr1` of the piped channel is a supertype of the upstream's error type, because the piped channel can fail with an error of either channel. Elements, done values and early stops work the same way as with `ZChannel#pipeTo`.

Think of a pipe with an emergency bypass: goods go through room B, but a fire alarm from room A skips room B and goes straight to the building's exit. Room B still hears the alarm on the way out: the downstream receives the failure as a defect, its finalizers run, and a downstream that reads with `ZChannel.readWithCause` can still stop the alarm, as the next sections show.

This is the operator that ZIO Streams uses to run a stream into a sink: `ZStream#run` pipes the stream's channel into the sink's channel with `ZChannel#pipeToOrFail`. A stream that fails makes the run fail with the stream's own error, and the sink's finalizers still run.

### How the Downstream Sees an Upstream Failure

With `ZChannel#pipeToOrFail`, the downstream never receives the upstream's typed error. It receives a defect (`Cause.Die`) instead, which wraps the upstream's cause. `ZChannel.readWith` does not call its error handler for a defect, so the downstream fails with that defect, and `ZChannel#pipeToOrFail` turns it back into the upstream's original cause.

The `sumOrRecover` channel from the previous section recovers under `ZChannel#pipeTo`, but not under `ZChannel#pipeToOrFail`:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val failing: ZChannel[Any, Any, Any, Any, String, Int, Unit] =
    ZChannel.writeAll(1, 2) *> ZChannel.fail("boom")

  def sumOrRecover(sum: Int): ZChannel[Any, String, Int, Any, Nothing, Nothing, String] =
    ZChannel.readWith(
      (i: Int) => sumOrRecover(sum + i),
      (e: String) => ZChannel.succeed(s"recovered from $e after summing $sum"),
      (_: Any) => ZChannel.succeed(s"sum is $sum")
    )

  def run =
    for {
      a <- (failing pipeTo sumOrRecover(0)).run.exit
      _ <- Console.printLine(s"pipeTo:       $a")
      b <- (failing pipeToOrFail sumOrRecover(0)).run.exit
      _ <- Console.printLine(s"pipeToOrFail: $b")
    } yield ()
}
// Output:
// pipeTo:       Success(recovered from boom after summing 3)
// pipeToOrFail: Failure(Fail(boom,StackTrace.none))
```

A downstream that reads with `ZChannel.readWithCause` receives the defect in its handler. In the following example, `inspect` prints what it receives and then fails with the same cause:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val failing: ZChannel[Any, Any, Any, Any, String, Int, Unit] =
    ZChannel.writeAll(1, 2) *> ZChannel.fail("boom")

  lazy val inspect: ZChannel[Any, ZNothing, Int, Any, String, Nothing, Unit] =
    ZChannel.readWithCause(
      (_: Int) => inspect,
      (cause: Cause[ZNothing]) =>
        ZChannel.fromZIO(
          Console.printLine(s"isDie = ${cause.isDie}, failureOption = ${cause.failureOption}").orDie
        ) *> ZChannel.refailCause(cause),
      (_: Any) => ZChannel.unit
    )

  def run = (failing pipeToOrFail inspect).run.exit.debug
}
// Output:
// isDie = true, failureOption = None
// Failure(Fail(boom,StackTrace.none))
```

The result of the piped channel depends on what the downstream does with that cause:

- If the downstream fails with the cause it received, as `ZChannel.readWith` and `ZChannel.refailCause` do, the piped channel fails with the upstream's original cause.
- If the downstream combines the cause with failures of its own, the piped channel fails with the combined cause, in which the upstream's original cause replaces the defect.
- If the downstream fails with a cause of its own, or recovers and succeeds, the piped channel ends the way the downstream ends.

Sinks behave the same way. A sink that passes an upstream failure on and inspects its error cause on the way, for example with `ZSink#mapErrorCause`, sees that failure as a defect.

### Finalizers When the Upstream Fails

Because an upstream failure ends the downstream too, both channels release their resources. The downstream's finalizers run first, then the upstream's finalizers, and the piped channel fails after both:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val failing: ZChannel[Any, Any, Any, Any, String, Int, Unit] =
    (ZChannel.writeAll(1, 2) *> ZChannel.fail("boom"))
      .ensuring(Console.printLine("producer finalizer").orDie)

  lazy val drain: ZChannel[Any, ZNothing, Int, Any, Nothing, Nothing, Unit] =
    ZChannel.readWithCause(
      (i: Int) => ZChannel.fromZIO(Console.printLine(s"read $i").orDie) *> drain,
      (cause: Cause[ZNothing]) => ZChannel.refailCause(cause),
      (_: Any) => ZChannel.unit
    )

  def run =
    (failing pipeToOrFail drain.ensuring(Console.printLine("consumer finalizer").orDie)).run.exit.debug
}
// Output:
// read 1
// read 2
// consumer finalizer
// producer finalizer
// Failure(Fail(boom,StackTrace.none))
```

## Choosing Between `ZChannel#pipeTo` and `ZChannel#pipeToOrFail`

Both operators connect the same two channels; they differ only in who handles an upstream failure:

|                                  | `ZChannel#pipeTo`                     | `ZChannel#pipeToOrFail`                                              |
| -------------------------------- | ------------------------------------- | -------------------------------------------------------------------- |
| Downstream sees upstream errors? | Yes, as a typed error                 | Only as a sealed `Cause.Die` box it should not open                  |
| Who decides the final error?     | The downstream                        | The upstream's error wins, when the downstream passes the failure on |
| Typical use                      | Channel → channel that handles errors | Stream → sink (`ZStream#run`)                                        |

ZIO Streams uses both operators, and its own methods show when each one fits:

| The downstream                                                                                                        | Operator                          | Used by                                                                                                                                    |
| --------------------------------------------------------------------------------------------------------------------- | --------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ |
| handles or observes the upstream's typed errors                                                                       | `ZChannel#pipeTo`, `ZChannel#>>>` | `ZStream#pipeThroughChannel`, `ZStream#tapErrorCause`                                                                                      |
| never receives typed errors (input error type `ZNothing`), like a sink or pipeline channel, and the upstream can fail | `ZChannel#pipeToOrFail`           | `ZStream#run`, `ZStream#runScoped`, `ZStream#pipeThrough`, `ZStream#pipeThroughChannelOrFail`, `ZPipeline#>>>`, `ZSink#contramapChunksZIO` |

Use `ZChannel#pipeTo` when the downstream is written to react to the upstream's errors, for example to recover from them or to translate them. Use `ZChannel#pipeToOrFail` when the downstream should only process elements, and an upstream failure should end the piped channel with the upstream's own error. When the upstream cannot fail (its error type is `Nothing`), `ZChannel#pipeTo` also connects it to a downstream with the input error type `ZNothing`, as `times10` does above and as `ZSink#contramapChunks` does.

`ZStream#pipeThroughChannel` and `ZStream#pipeThroughChannelOrFail` show the difference at the stream level. The `recovering` channel converts its inputs to strings and, when its upstream fails, writes a last element and ends:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val stream: ZStream[Any, String, Int] = ZStream(1, 2) ++ ZStream.fail("boom")

  lazy val recovering: ZChannel[Any, String, Chunk[Int], Any, Nothing, Chunk[String], Any] =
    ZChannel.readWith(
      (in: Chunk[Int]) => ZChannel.write(in.map(_.toString)) *> recovering,
      (e: String) => ZChannel.write(Chunk(s"stopped: $e")),
      (_: Any) => ZChannel.unit
    )

  def run =
    for {
      a <- stream.pipeThroughChannel(recovering).runCollect.exit
      _ <- Console.printLine(s"pipeThroughChannel:       $a")
      b <- stream.pipeThroughChannelOrFail(recovering).runCollect.exit
      _ <- Console.printLine(s"pipeThroughChannelOrFail: $b")
    } yield ()
}
// Output:
// pipeThroughChannel:       Success(Chunk(1,2,stopped: boom))
// pipeThroughChannelOrFail: Failure(Fail(boom,StackTrace.none))
```

## Simple Echo Channel

Assume we want to read a value from the input port and then print it to the console, we can use the `ZChannel.readWith` operator to do this:

```scala mdoc:compile-only
import zio._
import zio.stream._

val producer = 
  ZChannel.write(1)
  
val consumer = 
  ZChannel.readWith(
    (i: Int) => ZChannel.fromZIO(Console.printLine("Consumed: " + i)),
    (_: Any) => ZChannel.unit,
    (_: Any) => ZChannel.unit
  )

(producer >>> consumer).run
// Output:
// Consumed: 1
```

## Echo Channel Forever

We can also recursively compose channels to create a more complex channel. In the following example, we are going to continuously read values from the console and write them back to the console:

```scala mdoc:compile-only
import zio._
import zio.stream.ZChannel

import java.io.IOException

object MainApp extends ZIOAppDefault {
  val producer: ZChannel[Any, Any, Any, Any, IOException, String, Nothing] =
    ZChannel
      .fromZIO(Console.readLine("Please enter some text: "))
      .flatMap(i => ZChannel.write(i) *> producer)

  val consumer: ZChannel[Any, Any, String, Any, IOException, Nothing, Unit] =
    ZChannel.readWith(
      (i: String) => i match {
        case "exit" => ZChannel.unit
        case _ => ZChannel.fromZIO(Console.printLine("Consumed: " + i)) *> consumer
      },
      (_: Any) => ZChannel.unit,
      (_: Any) => ZChannel.unit
    )

  def run = (producer >>> consumer).run
}

// Output:
// Please enter some text: Foo
// Consumed: Foo
// Please enter some text: Bar
// Consumed: Bar
// Please enter some text: Baz
// Consumed: Baz
// Please enter some text: exit
```

## Replicator Channel

In this example, we are going to create a channel that writes each input value twice to the output port:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  lazy val doubler: ZChannel[Any, Any, Int, Any, Nothing, Int, Unit] =
    ZChannel.readWith(
      (i: Int) => ZChannel.writeAll(i, i) *> doubler,
      (_: Any) => ZChannel.unit,
      (_: Any) => ZChannel.unit
    )
  def run = (ZChannel.writeAll(1,2,3,4,5) >>> doubler).runCollect.debug
}
// Output:
//   (Chunk(1,1,2,2,3,3,4,4,5,5),())
```

## Counter Channel

We can keep state by passing it through recursive calls. For example, we can create a channel that counts the values it has read and finally returns the count as its done value:

```scala mdoc:compile-only
import zio._
import zio.stream._

object MainApp extends ZIOAppDefault {
  val counter = {
      def count(c: Int): ZChannel[Any, Any, Int, Any, String, Int, Int] =
        ZChannel.readWith(
          (i: Int) => ZChannel.write(i) *> count(c + 1),
          (_: Any) => ZChannel.fail("error"),
          (_: Any) => ZChannel.succeed(c)
        )

      count(0)
    }

  def run = (ZChannel.writeAll(1, 2, 3, 4, 5) >>> counter).runCollect.debug
}

// Output:
// (Chunk(1,2,3,4,5),5)
```

## Dedupe Channel

Sometimes we want to remove duplicate values from the input port. We need to have a state that keeps track of the values that have been seen. So if a value is seen for the first time, we can write it to the output port. If a value is duplicated, we can ignore it:

```scala mdoc:compile-only
import zio._
import zio.stream._

import scala.collection.immutable.HashSet

object MainApp extends ZIOAppDefault {
  val dedup =
    ZChannel.fromZIO(Ref.make[HashSet[Int]](HashSet.empty)).flatMap { ref =>
      lazy val inner: ZChannel[Any, Any, Int, Any, Nothing, Int, Unit] =
        ZChannel.readWith(
          (i: Int) =>
            ZChannel
              .fromZIO(ref.modify(s => (s contains i, s incl i)))
              .flatMap {
                case true  => ZChannel.unit
                case false => ZChannel.write(i)
              } *> inner,
          (_: Any) => ZChannel.unit,
          (_: Any) => ZChannel.unit
        )
      inner
    }

  def run =
    (ZChannel.writeAll(1, 2, 2, 3, 3, 4, 2, 5, 5) >>> dedup).runCollect.debug
}
// Output:
// (Chunk(1,2,3,4,5),())
```

## Buffered Channel

`ZChannel.buffer(empty, isEmpty, ref)` keeps one pending value in `ref`. If `ref` holds a non-empty value (one for which `isEmpty` returns `false`), the channel first writes it and resets `ref` to `empty`; otherwise it reads from its input and writes each element through unchanged. `ZChannel.bufferChunk(ref)` does the same with `Chunk.empty` as the empty value.

Assume we have a channel written as follows:

```scala mdoc:silent
import zio._
import zio.stream._

def buffered(input: Int) =
  ZChannel
    .fromZIO(Ref.make(input))
    .flatMap { ref =>
      ZChannel.buffer[Any, Int, Unit](
        0,
        i => if (i == 0) true else false,
        ref
      )
    }
```

If the buffer is empty (zero value), the `buffered` channel passes the `1` to the output port:

```scala mdoc:compile-only
(ZChannel.write(1) >>> buffered(0)).runCollect.debug
// Output: (Chunk(1),())
```

If the buffer holds a non-empty value, the channel writes that value first and then passes the `1` through:

```scala mdoc:compile-only
(ZChannel.write(1) >>> buffered(2)).runCollect.debug
// Output: (Chunk(2,1),())
```
