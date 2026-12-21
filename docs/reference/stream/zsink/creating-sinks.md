---
id: creating-sinks
title: "Creating Sinks"
---

```scala mdoc:invisible
import zio._
import zio.stream._
import zio.Console._
import java.io.IOException
import java.nio.file.{Path, Paths}
```

The `zio.stream` provides numerous kinds of sinks to use.

## Common Constructors

**ZSink.head** — It creates a sink containing the first element, returns `None` for empty streams:

```scala mdoc:silent:nest
val sink: ZSink[Any, Nothing, Int, Int, Option[Int]] = ZSink.head[Int]
val head: ZIO[Any, Nothing, Option[Int]]             = ZStream(1, 2, 3, 4).run(sink)
// Result: Some(1)
``` 

**ZSink.last** — It consumes all elements of a stream and returns the last element of the stream:

```scala mdoc:silent:nest
val sink: ZSink[Any, Nothing, Int, Nothing, Option[Int]] = ZSink.last[Int]
val last: ZIO[Any, Nothing, Option[Int]]                 = ZStream(1, 2, 3, 4).run(sink)
// Result: Some(4)
```

**ZSink.count** — A sink that consumes all elements of the stream and counts the number of elements fed to it:

```scala mdoc:silent:nest
val sink : ZSink[Any, Nothing, Int, Nothing, Long] = ZSink.count
val count: ZIO[Any, Nothing, Long]                 = ZStream(1, 2, 3, 4, 5).run(sink)
// Result: 5
```

**ZSink.sum** — A sink that consumes all elements of the stream and sums incoming numeric values:

```scala mdoc:silent:nest
val sink : ZSink[Any, Nothing, Int, Nothing, Int] = ZSink.sum[Int]
val sum: ZIO[Any, Nothing, Int]                 = ZStream(1, 2, 3, 4, 5).run(sink)
// Result: 15
```

**ZSink.take** — A sink that takes the specified number of values and results in a [`Chunk`](../chunk.md) data type:

```scala mdoc:silent:nest
val sink : ZSink[Any, Nothing, Int, Int, Chunk[Int]] = ZSink.take[Int](3)
val taken: ZIO[Any, Nothing, Chunk[Int]]             = ZStream(1, 2, 3, 4, 5).run(sink)
// Result: Chunk(1, 2, 3)
```

**ZSink.drain** — A sink that ignores its inputs:

```scala mdoc:silent:nest
val drain: ZSink[Any, Nothing, Any, Nothing, Unit] = ZSink.drain
```

**ZSink.timed** — A sink that executes the stream and times its execution:

```scala mdoc:silent
val timed: ZSink[Any, Nothing, Any, Nothing, Duration] = ZSink.timed
val elapsedSeconds: ZIO[Any, Nothing, Long] =
  ZStream(1, 2, 3, 4, 5)
    .schedule(Schedule.fixed(2.seconds))
    .run(timed)
    .map(_.getSeconds)
// Result: 10
```

**ZSink.foreach** — A sink that executes the provided effectful function for every element fed to it:

```scala mdoc:silent:nest
val printer: ZSink[Any, IOException, Int, Int, Unit] =
  ZSink.foreach((i: Int) => printLine(i))
val printed: ZIO[Any, IOException, Unit]             =
  ZStream(1, 2, 3, 4, 5).run(printer)
```

`ZSink.foreachChunk` runs the function once per chunk instead of once per element. `ZSink.foreachWhile` and `ZSink.foreachChunkWhile` stop as soon as the function returns `false`. With `ZSink.foreachWhile`, the element for which the function returns `false` and the rest of its chunk become leftovers. The following sink prints elements until it reaches a negative one:

```scala mdoc:silent:nest
val printWhilePositive: ZSink[Any, IOException, Int, Int, Unit] =
  ZSink.foreachWhile[Any, IOException, Int] { i =>
    if (i >= 0) printLine(i).as(true) else ZIO.succeed(false)
  }

val printedPositive: ZIO[Any, IOException, Unit] =
  ZStream(1, 2, -3, 4).run(printWhilePositive)
// Prints: 1, 2
```

## From Success and Failure

Similar to the `ZStream` data type, we can create a `ZSink` using `fail` and `succeed` methods.

A sink that doesn't consume any element from its upstream and succeeds with a value of `Int` type:

```scala mdoc:silent:nest
val succeed: ZSink[Any, Any, Any, Nothing, Int] = ZSink.succeed(5)
```

A sink that doesn't consume any element from its upstream and intentionally fails with a message of `String` type:

```scala mdoc:silent:nest
val failed : ZSink[Any, String, Any, Nothing, Nothing] = ZSink.fail("fail!")
```

## Collecting

To create a sink that collects all elements of a stream into a `Chunk[A]`, we can use `ZSink.collectAll`:

```scala mdoc:silent:nest
val stream    : UStream[Int]    = ZStream(1, 2, 3, 4, 5)
val collection: UIO[Chunk[Int]] = stream.run(ZSink.collectAll[Int])
// Output: Chunk(1, 2, 3, 4, 5)
```

We can collect all elements into a `Set`:

```scala mdoc:silent:nest
val collectAllToSet: ZSink[Any, Nothing, Int, Nothing, Set[Int]] = ZSink.collectAllToSet[Int]
val set: ZIO[Any, Nothing, Set[Int]] = ZStream(1, 3, 2, 3, 1, 5, 1).run(collectAllToSet)
// Output: Set(1, 3, 2, 5)
```

Or we can collect and merge them into a `Map[K, A]` using a merge function. In the following example, we use `(_:Int) % 3` to determine map keys, and we provide the `_ + _` function to merge multiple elements with the same key:

```scala mdoc:silent:nest
val collectAllToMap: ZSink[Any, Nothing, Int, Nothing, Map[Int, Int]] = ZSink.collectAllToMap((_: Int) % 3)(_ + _)
val grouped: ZIO[Any, Nothing, Map[Int, Int]] = ZStream(1, 3, 2, 3, 1, 5, 1).run(collectAllToMap)
// Output: Map(1 -> 3, 0 -> 6, 2 -> 7)
```

**ZSink.collectAllN** — Collects incoming values into a chunk of maximum size of `n`. `ZStream#run` runs the sink once, so the result is the first chunk; the remaining elements are discarded:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5).run(
  ZSink.collectAllN(3)
)
// Result: Chunk(1, 2, 3)
```

To split the whole stream into chunks, use `ZStream#transduce`, which runs the sink again on the remaining elements each time it completes:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5).transduce(
  ZSink.collectAllN[Int](3)
)
// Output: Chunk(1, 2, 3), Chunk(4, 5)
```

**ZSink.collectAllWhile** — Accumulates incoming elements into a chunk as long as they verify the given predicate. The first element that fails the predicate is not consumed; it stays as a leftover, together with the elements after it:

```scala mdoc:silent:nest
ZStream(1, 2, 0, 4, 0, 6, 7).run(
  ZSink.collectAllWhile[Int](_ != 0)
)
// Result: Chunk(1, 2)
```

**ZSink.collectAllToMapN** — Creates a sink accumulating incoming values into maps of up to `n` keys. Elements are mapped to keys using the function `key`; elements mapped to the same key will be merged with the function `f`:

```scala
object ZSink {
  def collectAllToMapN[Err, In, K](
    n: Long
  )(key: In => K)(f: (In, In) => In): ZSink[Any, Err, In, In, Map[K, In]]
}
```

Let's do an example:

```scala mdoc:silent:nest
ZStream(1, 2, 0, 4, 5).run(
  ZSink.collectAllToMapN[Nothing, Int, Int](10)(_ % 3)(_ + _)
)
// Output: Map(1 -> 5, 2 -> 7, 0 -> 0)
```

**ZSink.collectAllToSetN** — Creates a sink accumulating incoming values into a set of maximum size `n`. With `ZStream#run`, the result is the first set:

```scala mdoc:silent:nest
ZStream(1, 2, 1, 2, 1, 3, 0, 5, 0, 2).run(
  ZSink.collectAllToSetN(3)
)
// Result: Set(1, 2, 3)
```

With `ZStream#transduce`, the sink runs again on the remaining elements, so each run emits one set:

```scala mdoc:silent:nest
ZStream(1, 2, 1, 2, 1, 3, 0, 5, 0, 2).transduce(
  ZSink.collectAllToSetN[Int](3)
)
// Output: Set(1, 2, 3), Set(0, 5, 2)
```

## Folding

Basic fold accumulation of received elements:

```scala mdoc:silent
ZSink.foldLeft[Int, Int](0)(_ + _)
```

A fold with short-circuiting has a termination predicate that determines the end of the folding process:

```scala mdoc:silent
ZStream.iterate(0)(_ + 1).run(
  ZSink.fold(0)(sum => sum <= 10)((acc, n: Int) => acc + n)
)
// Output: 15
```


**ZSink.foldWeighted** — Creates a sink that folds incoming elements until adding the next one would exceed `max`, as measured by `costFn`; that element is left over. The sink completes once. With `ZStream#transduce`, it runs again on the remaining elements, so each run emits one group:

```scala
object ZSink {
  def foldWeighted[In, S](z: => S)(costFn: (S, In) => Long, max: Long)(
    f: (S, In) => S
  ): ZSink[Any, Nothing, In, In, S] = ???
}
```

In the following example, the cost function gives each element a weight of one. Once three elements are folded, the next one would push the total weight above `max`, so the sink completes and `ZStream#transduce` starts a new run with that element. As a result, the stream is grouped into chunks of three elements:

```scala mdoc:silent:nest
ZStream(3, 2, 4, 1, 5, 6, 2, 1, 3, 5, 6)
  .transduce(
    ZSink
      .foldWeighted(Chunk[Int]())(
        (_, _: Int) => 1,
        3
      ) { (acc, el) =>
        acc ++ Chunk(el)
      }
  )
// Output: Chunk(3,2,4),Chunk(1,5,6),Chunk(2,1,3),Chunk(5,6)
```

Another example is when we want to group elements whose sum is equal to or less than a specific number:

```scala mdoc:silent:nest
ZStream(1, 2, 2, 4, 2, 1, 1, 1, 0, 2, 1, 2)
  .transduce(
    ZSink
      .foldWeighted(Chunk[Int]())(
        (_, i: Int) => i.toLong,
        5
      ) { (acc, el) =>
        acc ++ Chunk(el)
      }
  )
// Output: Chunk(1,2,2),Chunk(4),Chunk(2,1,1,1,0),Chunk(2,1,2)
```

:::caution
The `ZSink.foldWeighted` cannot decompose elements whose weight is more than the `max` number. So elements that have an individual cost larger than `max` will force the sink to cross the `max` cost. In the last example, if the source stream was `ZStream(1, 2, 2, 4, 2, 1, 6, 1, 0, 2, 1, 2)` the output would be `Chunk(1,2,2),Chunk(4),Chunk(2,1),Chunk(6),Chunk(1,0,2,1),Chunk(2)`. As we see, the `6` element crossed the `max` cost.

To decompose these elements, we should use the `ZSink.foldWeightedDecompose` function.
:::

**ZSink.foldWeightedDecompose** — As we saw in the previous section, we need a way to decompose elements that make the aggregate cross `max` into smaller elements. This version of fold takes the `decompose` function and enables us to do that:

```scala
object ZSink {
  def foldWeightedDecompose[In, S](
    z: => S
  )(costFn: (S, In) => Long, max: => Long, decompose: In => Chunk[In])(
    f: (S, In) => S
  ): ZSink[Any, Nothing, In, In, S] = ???
}
```

In the following example, we break down elements that are bigger than 5, using the `decompose` function:

```scala mdoc:silent:nest
ZStream(1, 2, 2, 2, 1, 6, 1, 7, 2, 1, 2)
  .transduce(
    ZSink
      .foldWeightedDecompose(Chunk[Int]())(
        (_, i: Int) => i.toLong,
        5,
        (i: Int) =>
          if (i > 5) Chunk(i - 1, 1) else Chunk(i)
      )((acc, el) => acc ++ Chunk.succeed(el))
  )
// Output: Chunk(1,2,2),Chunk(2,1),Chunk(5),Chunk(1,1),Chunk(5),Chunk(1,1,2,1),Chunk(2)
```

**ZSink.foldUntil** — Creates a sink that folds incoming elements until specific `max` elements have been folded. With `ZStream#run`, the result is the fold of the first `max` elements:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
  .run(ZSink.foldUntil(0, 3)(_ + _))
// Result: 6
```

With `ZStream#transduce`, the sink folds each group of `max` elements in turn:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
  .transduce(ZSink.foldUntil[Int, Int](0, 3)(_ + _))
// Output: 6, 15, 24, 10
```

**ZSink.foldLeft** — This sink will fold the inputs until the stream ends, resulting in one element:

```scala mdoc:silent:nest
val total: ZIO[Any, Nothing, Int] =
  ZStream(1, 2, 3, 4).run(ZSink.foldLeft[Int, Int](0)(_ + _))
// Output: 10
```

## More Constructors

The sections above show the common constructors. The `ZSink` companion object has more, grouped here by purpose:

| Constructor                                                       | What the sink does                                                                                           |
| ----------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------ |
| `ZSink.collectAllUntil(p)`, `ZSink.collectAllUntilZIO(p)`         | Collects elements up to and including the first one that satisfies `p`                                       |
| `ZSink.collectAllWhileZIO(p)`                                     | Collects elements while an effectful predicate holds                                                         |
| `ZSink.collectAllToMapValue(key)(value)(merge)`                   | Collects elements into a `Map`, with separate functions for keys and values; values of equal keys are merged |
| `ZSink.collectAllToMapValueN(n)(key)(value)(merge)`               | Like `ZSink.collectAllToMapValue`, and stops after `n` distinct keys                                         |
| `ZSink.dropUntil(p)`, `ZSink.dropUntilZIO(p)`                     | Drops elements up to and including the first one that satisfies `p`, and leaves the rest over                |
| `ZSink.foldLeftZIO(z)(f)`                                         | Folds every element with an effectful function                                                               |
| `ZSink.foldUntilZIO(z, max)(f)`                                   | Folds effectfully until `max` elements have been folded                                                      |
| `ZSink.foldLeftChunks(z)(f)`, `ZSink.foldLeftChunksZIO(z)(f)`     | Folds whole chunks instead of single elements                                                                |
| `ZSink.foldChunks(z)(cont)(f)`, `ZSink.foldChunksZIO(z)(cont)(f)` | Folds whole chunks while `cont` holds; `cont` is checked after each chunk                                    |
| `ZSink.foldWeightedZIO`, `ZSink.foldWeightedDecomposeZIO`         | Effectful versions of `ZSink.foldWeighted` and `ZSink.foldWeightedDecompose`                                 |
| `ZSink.serviceWithSink[S](f)`, `ZSink.environmentWithSink[R](f)`  | Builds the sink from a service or from the environment                                                       |
| `ZSink.fromPush(push)`                                            | Builds a sink from a low-level push function over optional chunks; you rarely need it                        |

`ZSink.collectAllUntil` suits input that is split by a terminator, such as lines that end with a marker:

```scala mdoc:silent:nest
val untilEnd: UIO[Chunk[String]] =
  ZStream("a", "b", "END", "c").run(ZSink.collectAllUntil[String](_ == "END"))
// Output: Chunk(a, b, END)
```

## From ZIO

The `ZSink.fromZIO` creates a single-value sink produced from a ZIO workflow:

```scala mdoc:silent:nest
val sink = ZSink.fromZIO(ZIO.succeed(1))
```

## From File

:::note
File sinks (`ZSink.fromPath`, `ZSink.fromFile`, `ZSink.fromFileName` and `ZSink.fromFileURI`) are available on the JVM and Scala Native. `ZSink.fromOutputStream` and `ZSink.fromOutputStreamScoped` are available only on the JVM. Scala.js has neither.
:::

The `ZSink.fromPath` creates a file sink that consumes byte chunks and writes them to the specified file. By default, it creates the file or truncates it if it exists, starts writing at position `0`, and returns the number of bytes written:

```scala mdoc:silent:nest
def fileSink(path: Path): ZSink[Any, Throwable, String, Byte, Long] =
  ZSink
    .fromPath(path)
    .contramapChunks[String](_.flatMap(_.getBytes))

val result = ZStream("Hello", "ZIO", "World!")
  .intersperse("\n")
  .run(fileSink(Paths.get("file.txt")))
```

## From OutputStream

The `ZSink.fromOutputStream` creates a sink that consumes byte chunks, writes them to the `OutputStream` and returns the number of bytes written. It does not close the `OutputStream`:

```scala mdoc:silent:nest
ZStream("Application", "Error", "Logs")
  .intersperse("\n")
  .run(
    ZSink
      .fromOutputStream(java.lang.System.err)
      .contramapChunks[String](_.flatMap(_.getBytes))
  )
```

## From Queue

A queue has a finite or infinite buffer size, so they are useful in situations where we need to consume streams as fast as we can and then do some batching operations on consumed messages. By using `ZSink.fromQueue`, we can create a sink that is backed by a queue; it enqueues each element into the specified queue:

```scala mdoc:silent:nest
val myApp: IO[IOException, Unit] =
  for {
    queue    <- Queue.bounded[Int](32)
    producer <- ZStream
      .iterate(1)(_ + 1)
      .schedule(Schedule.fixed(200.millis))
      .run(ZSink.fromQueue(queue))
      .fork
    consumer <- queue.take.flatMap(printLine(_)).forever.fork
    _        <- producer.zip(consumer).join
  } yield ()
```

## From Hub

`Hub` is an asynchronous data type in which a publisher can publish their messages to that and subscribers can subscribe to take messages from the `Hub`. The `ZSink.fromHub` takes a `Hub` and returns a `ZSink` which publishes each element to that `Hub`.

In the following example, the `sink` consumes elements of the `producer` stream and publishes them to the `hub`. We have two consumers that are subscribed to that hub, and they are taking its elements forever:

```scala mdoc:silent:nest
val myApp: ZIO[Any, IOException, Unit] =
  for {
    promise <- Promise.make[Nothing, Unit]
    hub <- Hub.bounded[Int](1)
    sink <- ZIO.succeed(ZSink.fromHub(hub))
    producer <- ZStream
      .iterate(0)(_ + 1)
      .schedule(Schedule.fixed(1.seconds))
      .run(sink)
      .fork
    consumers <- ZIO.scoped {
      hub.subscribe.zip(hub.subscribe).flatMap { case (left, right) =>
        for {
          _ <- promise.succeed(())
          f1 <- left.take.flatMap(e => printLine(s"Left Queue: $e")).forever.fork
          f2 <- right.take.flatMap(e => printLine(s"Right Queue: $e")).forever.fork
          _ <- f1.zip(f2).join
        } yield ()
      }
    }.fork
    _ <- promise.await
    _ <- producer.zip(consumers).join
  } yield ()
```

## See Also

- [ZSink](index.md) — Foundational introduction to ZSink data type and concepts.
- [Sink Operations](operations.md) — Transforming and combining sinks.
- [Leftovers](leftovers.md) — What happens to the elements a sink does not consume.
- [ZPipeline](../zpipeline.md) — Turning a sink into a pipeline with `ZPipeline.fromSink`.
