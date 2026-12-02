---
id: counter
title: "Counter"
---

A `Counter` is a metric that adds up the amounts it is updated with. A typical use of this metric would be to track the number of a certain type of request received.

With a counter, the quantity of interest is the cumulative value over time, as opposed to a [gauge](gauge.md) where the quantity of interest is the value as of a specific point in time.

## API

With one of the following constructors, we can create a counter of `Long`, `Double` or `Int` type:

```scala
object Metric {
  def counter(name: String): Counter[Long] = ???
  def counterDouble(name: String): Counter[Double] = ???
  def counterInt(name: String): Counter[Int] = ???
}
```

## Use Cases

We use the counter metric type for any value that only increases, such as request counts. A counter adds each update to its count and does not reject negative amounts, so a negative update decreases the count. Feed a counter only amounts that are zero or more, and use a [gauge](gauge.md) for a value that can go down.

So when we should use counters?

- When we want to track a value over time, that only goes up
- When we want to measure the increasing rate of something, how fast something is growing, such as request rates.

Here are some of the use cases:

- Request Counts
- Completed Tasks
- Error Counts

## Examples

Create a counter named `countAll` which is incremented by `1` every time it is invoked:

```scala mdoc:silent:nest
import zio._
import zio.metrics._
val countAll = Metric.counter("countAll").fromConst(1)
```

Now the counter can be applied to any effect. Note, that the same aspect can be applied to more than one effect. In the example we would count the sum of executions of both effects in the for comprehension:

```scala mdoc:silent:nest
val myApp = for {
  _ <- ZIO.unit @@ countAll
  _ <- ZIO.unit @@ countAll
} yield ()
```

Or we can apply them in recurrence situations:

```scala mdoc:silent:nest
(zio.Random.nextLongBounded(10) @@ Metric.counter("request_counts")).repeatUntil(_ == 7)
```

Create a counter named `countBytes` that can be applied to effects producing a `Long` (for effects producing a `Double`, create it with `Metric.counterDouble`):

```scala mdoc:silent:nest
val countBytes = Metric.counter("countBytes")
```

Now we can apply it to effects producing a `Long` (in a real application the value might be the number of bytes read from a stream or something similar):

```scala mdoc:silent:nest
val myApp = Random.nextLongBetween(0, 100) @@ countBytes
```

## Incrementing a Counter Directly

To update a counter without applying it to an effect, a counter has two operators: `Metric.CounterSyntax#increment` adds 1, and `Metric.CounterSyntax#incrementBy` adds the given amount. A new counter starts at `0.0`, and `Metric#value` returns its state as a `MetricState.Counter`, whose `count` is a `Double` whatever the input type of the counter:

```scala mdoc:compile-only
import zio._
import zio.metrics._

val requests = Metric.counter("requests")

val program: UIO[Double] =
  for {
    _     <- requests.increment
    _     <- requests.incrementBy(5L)
    state <- requests.value
  } yield state.count
```

Here `program` returns `6.0`.
