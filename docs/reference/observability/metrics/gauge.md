---
id: gauge
title: "Gauge"
---

A `Gauge` is a metric representing a single numerical value that may be _set_ or _adjusted_. A typical use of this metric would be to track the current memory usage.

With a gauge, the quantity of interest is the current value, as opposed to a counter where the quantity of interest is the cumulative values over time.

A gauge is a named variable of type _Double_ that can change over time. It can either be set to an absolute value or relative to the current value.

## API

```scala
object Metric {
  def gauge(name: String): Gauge[Double] = ???
}
```

## Use Case

The gauge metric type is the best choice for things that their values can go down as well as up, such as queue size, and we don't want to query their rates. Thus, they are used to measuring things that have a particular value at a certain point in time:

- Memory Usage
- Queue Size
- In-Progress Request Counts
- Temperature

## Examples

Create a gauge that can be set to absolute values, it can be applied to effects yielding a `Double`:

```scala mdoc:silent:nest
import zio._
import zio.metrics._
val absoluteGauge = Metric.gauge("setGauge")
```

Now we can apply this gauge to effects producing a `Double`. We can instrument an effect with any number of aspects if the type constraints are satisfied; here we also count each run with a `countAll` counter, as on the [Counter](counter.md) page:

```scala mdoc:silent:nest
val countAll = Metric.counter("countAll").fromConst(1)

for {
  _ <- Random.nextDoubleBetween(0.0d, 100.0d) @@ absoluteGauge @@ countAll
} yield ()
```

## Setting and Adjusting a Gauge

A gauge can also be changed without applying it to an effect. `Metric.GaugeSyntax#set` and `Metric#update` replace the value, just like `effect @@ gauge` does with the success value; `Metric.GaugeSyntax#increment`, `Metric.GaugeSyntax#incrementBy`, `Metric.GaugeSyntax#decrement`, `Metric.GaugeSyntax#decrementBy` and `Metric#modify` add to or subtract from the current value. A new gauge starts at `0.0`:

```scala mdoc:compile-only
import zio._
import zio.metrics._

val activeConnections = Metric.gauge("active_connections")

val program: UIO[(Double, Double)] =
  for {
    _        <- activeConnections.set(10.0)
    _        <- activeConnections.increment
    _        <- activeConnections.decrementBy(4.0)
    adjusted <- activeConnections.value
    _        <- ZIO.succeed(3.0) @@ activeConnections
    replaced <- activeConnections.value
  } yield (adjusted.value, replaced.value)
```

Here `program` returns `(7.0, 3.0)`: the adjustments take the gauge from `10.0` to `7.0`, and the aspect then replaces the value with `3.0`.
