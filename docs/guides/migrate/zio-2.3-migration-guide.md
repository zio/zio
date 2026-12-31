---
id: zio-2.3-migration-guide
title: "ZIO 2.3 Migration Guide"
sidebar_label: "Migration from ZIO 2.2 to 2.3"
description: "What to check when upgrading from ZIO 2.2 to ZIO 2.3: the new requirements, and the code that behaves differently"
---

This guide is for the developers of applications and libraries that use ZIO 2.2 and want to upgrade to ZIO 2.3. To migrate from ZIO 1, read the [ZIO 2.x Migration Guide](migration-guide.md) first.

:::caution
ZIO 2.3.0 isn't released yet. Its changes are still under review, so this list can change until the release. The plan is in https://github.com/zio/zio/issues/11876.
:::

ZIO 2.3 needs a more recent JDK and a more recent Scala. It doesn't remove or change any public method in the bytecode, so a library that was compiled with ZIO 2.2 works with ZIO 2.3 without a new release. Two kinds of changes can concern your own code:

- [One method has another type](#what-stops-compiling). The compiler finds it for you.
- [Some code compiles but behaves differently](#what-behaves-differently). You have to look for it.

## How to Upgrade

1. **Check the [requirements](#requirements)**: the JDK and the Scala version.
2. **Upgrade ZIO** and run a clean build.
3. **Search your code** for the operators in [What Behaves Differently](#what-behaves-differently). The [last section](#how-to-find-the-affected-code) lists what to search for.

## Requirements

| | ZIO 2.2 | ZIO 2.3 |
| --- | --- | --- |
| JDK | 11 or later | 17 or later |
| Scala 2 | 2.12 and 2.13 | 2.13 |
| Scala 3 | 3.3 or later | 3.9 or later |

- **JDK 17:** ZIO 2.3 is compiled for Java 17, so an older JVM can't load it. See https://github.com/zio/zio/pull/11909.
- **Scala 3.9:** an older Scala 3 compiler, 3.3 LTS included, can't read ZIO 2.3. It reports an error such as `TASTy signature has wrong version` or `Forward incompatible TASTy file`. See https://github.com/zio/zio/pull/11909.
- **Scala 2.12 is no longer supported:** move to Scala 2.13 or 3 first, or stay on ZIO 2.2. See https://github.com/zio/zio/pull/11920.
- **`scala-collection-compat` no longer comes with `zio`:** if your code imports `scala.collection.compat` and doesn't declare this dependency, add it to your build. See https://github.com/zio/zio/pull/11920.

```scala
libraryDependencies += "org.scala-lang.modules" %% "scala-collection-compat" % "<version>"
```

## What Stops Compiling

### `ZSink.serviceAt` Returns a Sink

`ZSink.serviceAt` returned a `ZStream` by mistake. It now returns a `ZSink`. If you used the stream, call `ZStream.serviceAt`. See https://github.com/zio/zio/pull/11911.

Before:

```scala
val stream: ZStream[Map[String, Int], Nothing, Option[Int]] = ZSink.serviceAt[Int]("key")
```

After:

```scala mdoc:compile-only
import zio.stream._

val stream: ZStream[Map[String, Int], Nothing, Option[Int]]           = ZStream.serviceAt[Int]("key")
val sink: ZSink[Map[String, Int], Nothing, Any, Nothing, Option[Int]] = ZSink.serviceAt[Int]("key")
```

## What Behaves Differently

This code compiles, but its result can change. The changes that are the most likely to matter come first.

### `raceAll` and `ZIO.raceFirst` Wait for the Losers

`ZIO#raceAll`, `ZIO.raceAll` and `ZIO.raceFirst` now interrupt the losers and wait until their finalizers have run, as `race` and `ZIO#raceFirst` do. Before, they returned at once. See https://github.com/zio/zio/pull/11912.

**What to check:** a race takes longer when a loser has a slow finalizer. It never returns if a loser can't be interrupted and never ends. All the losers are interrupted at once, no longer one after the other. To return at once, as before, call `disconnect` on each effect:

```scala mdoc:compile-only
import zio._

def fastest(first: Task[String], others: List[Task[String]]): Task[String] =
  ZIO.raceAll(first.disconnect, others.map(_.disconnect))
```

### A Metric Has One Value per Tag

Setting a tag that is already set now replaces its value. Before, the metric kept both, such as `my_metric{my_tag="default", my_tag="specific"}`. See https://github.com/zio/zio/pull/11928.

```scala mdoc:compile-only
import zio._
import zio.metrics._

val counter = Metric.counter("my_metric")

ZIO.tagged("my_tag", "default") {
  ZIO.tagged("my_tag", "specific")(counter.increment)
}
// my_metric{my_tag="specific"}
```

- With nested `ZIO.tagged` calls, the inner one wins. `ZIO.taggedScoped`, and `tagged` on `ZIOAspect`, `ZStream`, `ZStreamAspect` and `ZSink`, follow the same rule.
- With several `Metric#tagged` calls, the last one wins.
- A tag of the metric wins over a tag set with `ZIO.tagged`.
- When a fiber that set a tag is joined, its value wins. When two parallel effects or two layers set the same tag, only one value stays.
- Two values for the same key in one call, such as `tagged(Set(MetricLabel("key", "a"), MetricLabel("key", "b")))`, are both kept.

**What to check:** the dashboards and alerts that use the value that is now replaced. To keep both values, use two keys.

### A Size Below 1 Is an Error in Streams

A chunk size, a parallelism or a buffer size below 1 now makes the stream die when it runs. See https://github.com/zio/zio/pull/11908.

```
java.lang.IllegalArgumentException: rechunk: n must be at least 1, but was 0
```

Before, most operators lost the elements, never ended or failed with an unrelated error. These calls worked, and now die:

- `rechunk` and `grouped`, which used 1 instead
- `mapZIOPar` with a `bufferSize` below 1, which used 1 instead
- `ZStream.fromIterable(chunk, 0)` when the collection is a `Chunk`, which ignored the size
- most operators when there was nothing to process, such as `ZStream.mergeAll(0)()`, `ZStream.empty.mapZIOPar(0)(f)` or `ZStream.fromIterable(Nil, 0)`, which returned an empty stream

**What to check:** the code that computes a size. A size taken from a collection, as in `ZStream.fromIterable(items).mapZIOPar(items.size)(f)`, only fails when the collection is empty. Set a minimum:

```scala mdoc:compile-only
import zio.stream._

def inTenChunks(stream: ZStream[Any, Nothing, Int], total: Int): ZStream[Any, Nothing, Int] =
  stream.rechunk(math.max(1, total / 10)) // `total / 10` can be 0
```

A count can still be 0: `take(0)`, `drop(0)` and `ZSink.collectAllN(0)` don't change.

### A Timeout of Zero Always Times Out

With a zero or negative duration, `timeout`, `timeoutTo`, `timeoutFail` and `timeoutFailCause` now always time out. Before, the effect and the timeout raced: a short effect nearly always won, a longer one lost. The `timeout` operators of `ZStream` follow the same rule. See https://github.com/zio/zio/pull/11907.

The effect doesn't start at all, except in an uninterruptible region, where its uninterruptible parts still run.

**What to check:** the code that computes a duration, such as the time left before a deadline, and the tests that use `timeout(Duration.Zero)` to start an effect and interrupt it.

### A List With an Incomplete Element No Longer Uses Its Default

`withDefault` and `optional` on a list or a table now apply only when the list or the table is absent. When an element exists but lacks a field, loading fails. The exception is a list that has another key next to its indices, such as `people.count` next to `people[0].name`: it still counts as absent. Before, the default replaced the whole list, which hid the mistake. See https://github.com/zio/zio/pull/11927.

```scala mdoc:compile-only
import zio._

val person = Config.string("name") ++ Config.int("age")
val people = Config.listOf("people", person).withDefault(Nil)

// "agr" is a typing mistake
ConfigProvider.fromMap(Map("people[0].name" -> "John", "people[0].agr" -> "9")).load(people)
// before: List()
// after:  fails, because people[0].age is missing
```

**What to check:** the applications that start with an incomplete list. Fix the data, or give the missing field its own default. To ignore every error, as well as the missing data, use `orElse`:

```scala mdoc:compile-only
import zio._

val person = Config.string("name") ++ Config.int("age")
val people = Config.listOf("people", person).orElse(Config.succeed(Nil))
```

### `ScopedRef#get` and `Reloadable#get` Die After a Failed Update

`ScopedRef#set` releases the old value, then acquires the new one. When the acquisition failed, `get` returned the old value, although it was already released. It now dies with an `IllegalStateException`, whose cause is the failure, until a later `set` succeeds. `Reloadable#get` does the same after a failed `reload`, and so do the services registered with `ServiceReloader`, which are built on `ScopedRef`. See https://github.com/zio/zio/pull/11935.

**What to check:** the code that ignores the failure of `set` or `reload` and continues to use the reference.

### `ZIO.readFile` and `ZIO.writeFile` Use UTF-8

On the JVM and Scala Native, they used the default charset of the platform. Since JDK 18, this default is UTF-8 unless it is configured. On JDK 17, it depends on the operating system and its settings. See https://github.com/zio/zio/pull/11914.

**What to check:** the files with characters outside ASCII, when the default charset isn't UTF-8. `ZIO.readFile` fails with an `IOException` when the file isn't valid UTF-8. To use another charset:

```scala mdoc:compile-only
import zio._
import java.nio.charset.Charset
import java.nio.file.{Files, Path}

def read(path: Path, charset: Charset): Task[String] =
  ZIO.attemptBlockingIO(Files.readString(path, charset))

def write(path: Path, text: String, charset: Charset): Task[Unit] =
  ZIO.attemptBlockingIO(Files.writeString(path, text, charset)).unit
```

### `mapZIOPar` No Longer Pulls an Element Ahead

While `n` effects are running, `mapZIOPar(n)` and `mapZIOParUnordered(n)` no longer pull the next element. Before, they pulled one more element, which then waited for an effect to end. See https://github.com/zio/zio/pull/12084.

**What to check:** a stream that takes time to produce an element, before `mapZIOPar`. It no longer prepares the next element while all the effects are running. With `mapZIOPar(1)`, producing an element and processing the previous one no longer overlap. To prepare elements ahead, add a buffer:

```scala mdoc:compile-only
import zio._
import zio.stream._

def run(stream: ZStream[Any, Nothing, Int])(f: Int => UIO[Unit]): UIO[Unit] =
  stream.buffer(1).mapZIOPar(4)(f).runDrain
```

### `haltAfter`, `interruptAfter` and `debounce` With a Zero Duration

With a zero or negative duration, the result depended on timing. See https://github.com/zio/zio/pull/11910.

- `haltAfter` and `interruptAfter` now return an empty stream, and don't run the original one.
- `debounce` now emits the last element of every chunk.

**What to check:** the code that used `haltAfter(Duration.Zero)` to get the first elements. Use `take` instead.

### Smaller Changes

- **Stack traces on Scala 3:** a trace can lose a line when a `for` ends with `x <- effect` and `yield x`. This comes from the compiler. See https://github.com/zio/zio/pull/11909.
- **`DeriveGen.instance` on Scala 3:** its argument is evaluated each time a generator is derived, instead of once. See https://github.com/zio/zio/pull/11909.
- **`ZStream.fromFile` on Scala.js:** the file is opened when the stream runs, not when it is built. See https://github.com/zio/zio/pull/11908.

## How to Find the Affected Code

This command, run at the root of your project, finds the operators that behave differently:

```bash
grep -rnE --include='*.scala' \
  'raceAll|raceFirst|tagged|ScopedRef|Reloadable|ServiceReloader|readFile|writeFile|haltAfter|interruptAfter|debounce|timeout|withDefault|optional' .
```

For the streams, also look for the sizes that are computed or read from the configuration:

```bash
grep -rnE --include='*.scala' \
  'ZStream\.(from|range|mergeAll)|rechunk|grouped|sliding|groupBy|mapZIOPar|flatMapPar|flattenPar|flattenStreamsPar|mergeAll|buffer|broadcast|toQueue|toHub|chunkSize|bufferSize|decodeChars' .
```

Both commands also report code that isn't affected. For each result, read the "What to check" paragraph of the operator.
