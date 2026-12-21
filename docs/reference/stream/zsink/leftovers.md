---
id: leftovers
title: "Leftovers"
---

```scala mdoc:invisible
import zio._
import zio.stream._
```

## What Leftovers Are

A sink reads its input a whole chunk at a time, so it can finish while holding elements that it did not use: these are its leftovers, of type `L` in `ZSink[R, E, In, L, Z]`. Where they go depends on how the sink is used:

- `ZStream#run` discards them, together with the rest of the stream.
- Sequential composition (`ZSink#zip`, `ZSink#zipWith`, `ZSink#flatMap`) feeds the leftovers of the first sink to the second sink, before the rest of the input.
- `ZStream#transduce` feeds them to the next run of the same sink.

## Collecting Leftovers

`ZSink#collectLeftover` returns the leftovers along with the result, as a tuple:

```scala mdoc:silent:nest
val s1: ZIO[Any, Nothing, (Chunk[Int], Chunk[Int])] =
  ZStream(1, 2, 3, 4, 5).run(
    ZSink.take(3).collectLeftover
  )
// Output: (Chunk(1, 2, 3), Chunk(4, 5))


val s2: ZIO[Any, Nothing, (Option[Int], Chunk[Int])] =
  ZStream(1, 2, 3, 4, 5).run(
    ZSink.head[Int].collectLeftover
  )
// Output: (Some(1), Chunk(2, 3, 4, 5))
```

The leftovers contain only the unused elements of the chunks that the sink read, not the rest of the stream. Both outputs above hold all remaining elements only because `ZStream(1, 2, 3, 4, 5)` is a single chunk. When the stream has two chunks, `ZSink.take(3)` reads only the first one, and nothing is left over:

```scala mdoc:silent:nest
val s3: ZIO[Any, Nothing, (Chunk[Int], Chunk[Int])] =
  ZStream.fromChunks(Chunk(1, 2, 3), Chunk(4, 5)).run(
    ZSink.take[Int](3).collectLeftover
  )
// Output: (Chunk(1, 2, 3), Chunk())
```

## Ignoring Leftovers

If we don't need leftovers, we can drop them by using `ZSink#ignoreLeftover`. It does not read the rest of the stream; the dropped elements are not passed to any sink that runs after it:

```scala mdoc:silent:nest
ZSink.take[Int](3).ignoreLeftover
```
