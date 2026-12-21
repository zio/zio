---
id: consuming-streams
title: "Consuming Streams"
---

We consume a stream by running it, which turns it into a `ZIO` effect. For example, `ZStream#foreach` runs the stream and passes each element to an effectful callback:

```scala mdoc:silent
import zio._
import zio.Console._
import zio.stream._

val result: Task[Unit] = ZStream.fromIterable(0 to 100).foreach(printLine(_))
```

## Using a Sink

To consume a stream using `ZSink` we can pass `ZSink` to the `ZStream#run` function:

```scala mdoc:silent
val sum: UIO[Int] = ZStream(1,2,3).run(ZSink.sum)
```

## Using Fold

The `ZStream#runFold` method (and variants such as `ZStream#runFoldWhile`) folds over the values of the stream and returns a `ZIO` effect containing the result:

```scala mdoc:silent:nest
val s1: ZIO[Any, Nothing, Int] = ZStream(1, 2, 3, 4, 5).runFold(0)(_ + _)
val s2: ZIO[Any, Nothing, Int] = ZStream.iterate(1)(_ + 1).runFoldWhile(0)(_ <= 5)(_ + _)
```

## Using Foreach

Using `ZStream#foreach` is another way of consuming elements of a stream. It takes a callback of type `O => ZIO[R1, E1, Any]` which passes each element of a stream to this callback:

```scala mdoc:silent:nest
ZStream(1, 2, 3).foreach(printLine(_))
```

## Using run* Shortcuts

For the most common sinks, `ZStream` has `run*` methods that run the stream with that sink. Each returns a `ZIO` effect:

| Method                    | Result                                                     | Stops                                                   |
| ------------------------- | ---------------------------------------------------------- | ------------------------------------------------------- |
| `ZStream#runCollect`      | `Chunk[A]` with all elements                               | when the stream ends                                    |
| `ZStream#runDrain`        | `Unit`; the elements are discarded                         | when the stream ends                                    |
| `ZStream#runHead`         | `Option[A]` with the first element                         | after the first element                                 |
| `ZStream#runLast`         | `Option[A]` with the last element                          | when the stream ends                                    |
| `ZStream#runCount`        | `Long`, the number of elements                             | when the stream ends                                    |
| `ZStream#runSum`          | the sum of the elements (needs a `Numeric`)                | when the stream ends                                    |
| `ZStream#mkString`        | `String`, the `toString` of each element concatenated      | when the stream ends                                    |
| `ZStream#runForeach`      | `Unit`; runs the callback for each element                 | when the stream ends                                    |
| `ZStream#runForeachChunk` | `Unit`; runs the callback for each chunk                   | when the stream ends                                    |
| `ZStream#runForeachWhile` | `Unit`; runs the callback for each element                 | when the callback returns `false` or the stream ends    |
| `ZStream#runScoped`       | the sink's result; the stream's resources stay open        | when the sink is done; resources close with the `Scope` |
| [`ZStream#peel`](#peeling-off-a-prefix) | the sink's result and the rest of the stream, in a `Scope` | when the sink is done                                   |

`ZStream#runHead` stops after the first element, so it also works on an infinite stream. `ZStream#runForeachScoped`, `ZStream#runForeachChunkScoped`, `ZStream#runForeachWhileScoped`, `ZStream#runFoldScoped` and the other `…Scoped` variants work like `ZStream#runScoped`: they need a `Scope` and keep the stream's resources open until it closes.

To run the same stream with several shortcuts:

```scala mdoc:silent:nest
val numbers = ZStream(1, 2, 3, 4, 5)

val all: UIO[Chunk[Int]]    = numbers.runCollect // Chunk(1, 2, 3, 4, 5)
val first: UIO[Option[Int]] = numbers.runHead    // Some(1)
val last: UIO[Option[Int]]  = numbers.runLast    // Some(5)
val count: UIO[Long]        = numbers.runCount   // 5
val total: UIO[Int]         = numbers.runSum     // 15
val text: UIO[String]       = numbers.mkString   // "12345"
```

## Effectful and Scoped Folds

`ZStream#runFold` takes a pure function. `ZStream#runFoldZIO` takes a function that returns a `ZIO`, so each step can use services or fail, and `ZStream#runFoldWhileZIO` adds a condition that stops the fold early. Their `Scoped` variants (`ZStream#runFoldScopedZIO`, `ZStream#runFoldWhileScoped` and `ZStream#runFoldWhileScopedZIO`) keep the stream's resources open until the enclosing `Scope` closes:

```scala mdoc:silent:nest
val savedCount: UIO[Int] =
  ZStream("a", "b", "c").runFoldZIO(0)((count, line) => ZIO.logInfo(s"saving $line").as(count + 1))
```

## Peeling Off a Prefix

`ZStream#run` feeds the whole stream to a sink and gives back only the sink's result. `ZStream#peel` feeds the stream to a sink only until the sink is done, then hands back two things: the sink's result, and a stream with everything that is left. Use it when the first part of a stream is different from the rest, for example a header line followed by data rows, a handshake followed by messages, or a few elements to inspect before we decide how to process the others.

`ZStream#peel` is a method of `ZStream`, and its signature is:

```scala
final class ZStream[-R, +E, +A] {
  def peel[R1 <: R, E1 >: E, A1 >: A, Z](
    sink: => ZSink[R1, E1, A1, A1, Z]
  ): ZIO[R1 with Scope, E1, (Z, ZStream[Any, E, A1])]
}
```

The sink must leave the elements it did not use as leftovers, so its input and leftover types are both `A1`. The stream is read only once: the sink consumes the prefix, and the returned stream continues with the same data. We reach the same goal with `ZStream#take` followed by `ZStream#drop` only by running the source twice, which is wrong for a source that cannot be replayed (a socket, a queue, a one-shot read).

### Reading a Header, Then the Rows

Take a stream of CSV lines. `ZSink.head` finishes after the first element, so `ZStream#peel` returns the header line as an `Option[String]` and a stream of the data lines:

```scala mdoc:silent:nest
val csvLines = ZStream("id,name", "1,Ann", "2,Bob")

val headerAndRows: ZIO[Any, Nothing, (Option[String], Chunk[List[String]])] =
  ZIO.scoped {
    csvLines.peel(ZSink.head[String]).flatMap { case (header, rows) =>
      rows.map(_.split(",").toList).runCollect.map(parsed => (header, parsed))
    }
  }
```

Running `headerAndRows` gives `Some("id,name")` and the two parsed rows, `List("1", "Ann")` and `List("2", "Bob")`.

### The Rest Is Valid Only Inside the Scope

`ZStream#peel` runs the sink on a background fiber and connects the returned stream to it. That fiber belongs to the `Scope` in the environment, as the `R1 with Scope` in the signature shows, and when the scope closes it is interrupted. So the returned stream is valid only inside the scope: we run it before the scope closes, and return its result, not the stream itself. The stream is also meant to be run once.

```scala mdoc:silent:nest
val firstTwoAndTotal: ZIO[Any, Nothing, (Chunk[Int], Int)] =
  ZIO.scoped {
    ZStream(1, 2, 3, 4, 5).peel(ZSink.take[Int](2)).flatMap { case (firstTwo, rest) =>
      rest.runSum.map(sumOfRest => (firstTwo, sumOfRest))
    }
  }
```

Here the scope covers both `ZStream#peel` and `rest.runSum`. Running it gives `Chunk(1, 2)` and `12`.

If the stream's own resources (a file, a connection) are acquired in a `ZStream.scoped` or `ZStream.acquireReleaseWith`, they stay open until the enclosing scope closes, so the rest can keep reading from them.

### Leftovers Start the Rest

The sink reads the stream chunk by chunk, so it can take part of a chunk. What it does not use is its leftovers, and the returned stream starts with them. In the example below the whole input is one chunk, `Chunk(1, 2, 3, 4, 5)`, and `ZSink.take(2)` uses only its first two elements:

```scala mdoc:silent:nest
val leftoversFirst: ZIO[Any, Nothing, (Chunk[Int], Chunk[Int])] =
  ZIO.scoped {
    ZStream
      .fromChunk(Chunk(1, 2, 3, 4, 5))
      .peel(ZSink.take[Int](2))
      .flatMap { case (taken, rest) => rest.runCollect.map(remaining => (taken, remaining)) }
  }
```

Running it gives `Chunk(1, 2)` for the taken part and `Chunk(3, 4, 5)` for the rest: the leftovers `3, 4, 5` come first, then whatever the stream still has, which here is nothing. If the stream ends before the sink is done, the sink's result is built from what it received and the rest is empty: `ZStream(1, 2).peel(ZSink.take(5))` gives `Chunk(1, 2)` and an empty rest.

### Failures

If the sink fails, `ZStream#peel` fails with the sink's error. If the stream fails before the sink is done, `ZStream#peel` fails with the stream's error. In both cases there is no rest to read:

```scala mdoc:silent:nest
val sinkFails: ZIO[Any, String, Chunk[Int]] =
  ZIO.scoped(ZStream(1, 2, 3).peel(ZSink.fail("sink failed")).map(_._1))

val streamFailsFirst: ZIO[Any, String, Chunk[Int]] =
  ZIO.scoped(ZStream.fail("stream failed").peel(ZSink.collectAll[Int]).map(_._1))
```

Running `sinkFails` fails with `"sink failed"`, and running `streamFailsFirst` fails with `"stream failed"`. The second sink, `ZSink.collectAll`, needs to read input, so it sees the stream's failure before it can finish.

A sink that handles the stream's failure itself, for example with `ZSink#foldCauseSink`, decides the result instead, as with `ZStream#run`. If the sink succeeds, the rest fails with the stream's error.

## Into a Queue or Hub

To hand the elements to code that reads a queue, a stream can fill one:

| Method                                | Result                                                                              |
| ------------------------------------- | ----------------------------------------------------------------------------------- |
| `ZStream#toQueue(capacity)`           | A bounded `Dequeue[Take[E, A]]`, filled in the background while the `Scope` is open |
| `ZStream#toQueueDropping(capacity)`   | Like `ZStream#toQueue`; when the queue is full, new chunks are dropped              |
| `ZStream#toQueueSliding(capacity)`    | Like `ZStream#toQueue`; when the queue is full, the oldest chunk is dropped         |
| `ZStream#toQueueUnbounded`            | Like `ZStream#toQueue`, with an unbounded queue                                     |
| `ZStream#toQueueOfElements(capacity)` | A `Dequeue[Exit[Option[E], A]]` with one entry per element instead of per chunk     |
| `ZStream#toHub(capacity)`             | A `Hub[Take[E, A]]` that many subscribers can read                                  |
| `ZStream#runIntoQueue(queue)`         | Offers every `Take` to a queue we already have, and completes when the stream ends  |
| `ZStream#runIntoHub(hub)`             | Publishes every `Take` to a hub we already have                                     |

The `ZStream#toQueue*` and `ZStream#toHub` methods need a `Scope`: they fill the queue on a background fiber, and closing the scope stops it. `ZStream#runIntoQueueScoped`, `ZStream#runIntoQueueElementsScoped` and `ZStream#runIntoHubScoped` are the scoped versions of the `runInto*` methods. A [`Take`](creating-zio-streams.md#from-a-queue-of-take-values) holds a chunk, the end of the stream, or a failure, and `ZStream.fromQueue(queue).flattenTake` turns such a queue back into a stream.

## Into Java Types

Some Java and Scala APIs read from an `InputStream`, a `Reader` or an `Iterator`. These methods return one that pulls from the stream, valid while the `Scope` is open:

| Method                  | Stream type                | Result                                                       |
| ----------------------- | -------------------------- | ------------------------------------------------------------ |
| `ZStream#toInputStream` | Bytes, error a `Throwable` | A `java.io.InputStream`                                      |
| `ZStream#toReader`      | Chars, error a `Throwable` | A `java.io.Reader`                                           |
| `ZStream#toIterator`    | Any                        | An `Iterator[Either[E, A]]`; a failure ends it with a `Left` |

When the stream fails, a read from the `InputStream` or `Reader` throws the stream's error, and a defect is thrown as a `FiberFailure`.

Reading from them blocks the calling thread while the stream produces the next chunk, so they belong on the blocking executor:

```scala mdoc:silent:nest
import java.io.{BufferedReader, InputStreamReader}

val firstLine: ZIO[Any, Throwable, String] =
  ZIO.scoped {
    ZStream.fromIterable("hello\nworld".getBytes).toInputStream.flatMap { in =>
      ZIO.attemptBlocking(new BufferedReader(new InputStreamReader(in)).readLine())
    }
  }
```

## Pulling Elements by Hand

`ZStream#toPull` returns, inside a `Scope`, an effect that pulls the next chunk each time it runs. It fails with `None` when the stream ends and with `Some(e)` when it fails. You rarely need it; it is a low-level building block for integrations that drive a stream from outside, and `ZStream.fromPull` turns such an effect back into a stream.
