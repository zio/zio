---
id: operations
title: "Sink Operations"
---

Having created the sink, we can transform it with provided operations.

## contramap

Contramap is a simple combinator to change the domain of an existing function. While _map_ changes the co-domain of a function, the _contramap_ changes the domain of a function. So the _contramap_ takes a function and maps over its input.

This is useful when we have a fixed output, and our existing function cannot consume those outputs. So we can use _contramap_ to create a new function that can consume that fixed output. Assume we have a `ZSink.sum` that sums incoming numeric values, but we have a `ZStream` of `String` values. We can convert the `ZSink.sum` to a sink that can consume `String` values;

```scala mdoc:silent:nest
import zio._
import zio.stream._

val numericSum: ZSink[Any, Nothing, Int, Nothing, Int]    = 
  ZSink.sum[Int]
val stringSum : ZSink[Any, Nothing, String, Nothing, Int] = 
  numericSum.contramap((x: String) => x.toInt)

val sum: ZIO[Any, Nothing, Int] =
  ZStream("1", "2", "3", "4", "5").run(stringSum)
// Output: 15
```

`ZSink#contramapChunks` does the same for whole input chunks: it takes a function of type `Chunk[In1] => Chunk[In]`. It is how a sink of bytes, such as `ZSink.fromPath`, is turned into a sink of strings in [Creating Sinks](creating-sinks.md).

## dimap

A `dimap` is an extended `contramap` that additionally transforms sink's output:

```scala mdoc:silent:nest
import zio._
import zio.stream._

// Convert its input to integers, do the computation and then convert them back to a string
val sumSink: ZSink[Any, Nothing, String, Nothing, String] =
  numericSum.dimap[String, String](_.toInt, _.toString)
  
val sum: ZIO[Any, Nothing, String] =
  ZStream("1", "2", "3", "4", "5").run(sumSink)
// Output: 15
```

## Filtering

Sinks have `ZSink#filterInput` for filtering incoming elements:

```scala mdoc:silent:nest
import zio._
import zio.stream._

ZStream(1, -2, 0, 1, 3, -3, 4, 2, 0, 1, -3, 1, 1, 6)
  .transduce(
    ZSink
      .collectAllN[Int](3)
      .filterInput[Int](_ > 0)
  )
// Output: Chunk(Chunk(1,1,3),Chunk(4,2,1),Chunk(1,1,6),Chunk())
```

## Mapping the Result

`ZSink#map` transforms the result of a sink, `ZSink#mapZIO` transforms it with an effect, and `ZSink#mapError` transforms its error. To describe the number of elements a stream has:

```scala mdoc:silent:nest
import zio._
import zio.stream._

val described: ZIO[Any, Nothing, String] =
  ZStream(1, 2, 3).run(ZSink.count.map(n => s"$n elements"))
// Result: "3 elements"
```

## Sequencing Sinks

`ZSink#zip` runs two sinks one after the other: the first sink runs until it completes, then the second one runs on the rest of the input, starting with the first sink's [leftovers](leftovers.md). The results are combined in a tuple. `ZSink#zipWith` combines them with a function instead, and `ZSink#flatMap` chooses the second sink from the result of the first. To read the first element and then collect the remaining ones:

```scala mdoc:silent:nest
import zio._
import zio.stream._

val headAndRest: ZSink[Any, Nothing, Int, Int, (Option[Int], Chunk[Int])] =
  ZSink.head[Int].zip(ZSink.collectAll[Int])

val split: ZIO[Any, Nothing, (Option[Int], Chunk[Int])] =
  ZStream(1, 2, 3, 4).run(headAndRest)
// Result: (Some(1), Chunk(2, 3, 4))
```

To run two sinks on the same input at the same time, use `ZSink#zipPar` (see [Parallel Operators](concurrency-and-parallelism.md)).

## Other Operations

A few more operations change how a sink runs:

- `ZSink#orElse` switches to another sink when this one fails with a typed error. The input that the failed sink already consumed is not fed to the other sink.
- `ZSink#collectAll` runs the sink repeatedly and collects its results into a `Chunk`.
- `ZSink#timed` adds the time the sink took to its result, as a `(Z, Duration)` tuple.
- `ZSink#summarized` runs an effect when the sink starts and again when it completes, and adds a value computed from the two to the result.

These operations transform a sink in other ways:

| Operation                                   | What it does                                                                                       |
| ------------------------------------------- | -------------------------------------------------------------------------------------------------- |
| `ZSink#contramapChunksZIO`                  | Transforms each input chunk with an effectful function                                             |
| `ZSink#dimapChunks`, `ZSink#dimapChunksZIO` | Transforms the input chunks and the result together                                                |
| `ZSink#filterInputZIO`                      | Keeps only the inputs that satisfy an effectful predicate                                          |
| `ZSink#mapLeftover`                         | Transforms the leftovers that the sink emits                                                       |
| `ZSink#foldSink`, `ZSink#foldCauseSink`     | Continues with one sink on success and another on failure; the leftovers feed the next sink        |
| `ZSink#collectAllWhileWith(z)(p)(f)`        | Runs the sink repeatedly while its results satisfy `p`, folding them with `f`                      |
| `ZSink#findZIO(f)`                          | Runs the sink repeatedly until a result satisfies an effectful predicate, and returns it in `Some` |
| `ZSink#splitWhere(p)`                       | Ends the sink at the first element after the first that satisfies `p`, and leaves it over          |

A chunk transformation (`ZSink#contramapChunks` and its variants) must preserve chunking-invariance: the result must not depend on how the input is split into chunks.
