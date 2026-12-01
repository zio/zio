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
| `ZStream#peel`            | the sink's result and the rest of the stream, in a `Scope` | when the sink is done                                   |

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
