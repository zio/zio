---
id: parallel-operators
title: "Parallel Operators"
---

## Parallel Zipping

`ZSink#zipPar` runs two sinks in parallel on the same input and combines their results in a tuple; `Unit` results are dropped, so zipping two `Unit` sinks gives a `Unit` result. `ZSink#zipWithPar` combines the results with a function instead. Plain `ZSink#zip` is not parallel: it runs the second sink after the first one completes (see [Sink Operations](operations.md)). The following sink writes every record to two systems at the same time:

```scala mdoc:invisible
case class Record()
```

```scala mdoc:silent:nest
import zio._
import zio.stream._

val kafkaSink: ZSink[Any, Throwable, Record, Record, Unit] =
  ZSink.foreach[Any, Throwable, Record](record => ZIO.attempt(???))

val pulsarSink: ZSink[Any, Throwable, Record, Record, Unit] =
  ZSink.foreach[Any, Throwable, Record](record => ZIO.attempt(???))

val bothSinks: ZSink[Any, Throwable, Record, Record, Unit] =
  kafkaSink zipPar pulsarSink
```

## Racing

`ZSink#race` runs two sinks in parallel on the same input and returns the outcome of the one that finishes first, whether it succeeds or fails:

```scala mdoc:silent:nest
val firstSink: ZSink[Any, Throwable, Record, Record, Unit] =
  kafkaSink race pulsarSink
```

To know which sink finished first, use `ZSink#raceBoth`: its result is a `Left` with the result of the first sink or a `Right` with the result of the second one.
