---
id: zio-2.2-migration-guide
title: "ZIO 2.2 Migration Guide"
sidebar_label: "Migration from ZIO 2.1 to 2.2"
description: "What stops compiling, what must be recompiled and what behaves differently when upgrading from ZIO 2.1 to ZIO 2.2"
---

This guide is for the developers of applications and libraries that use ZIO 2.1 and want to upgrade to ZIO 2.2. To migrate from ZIO 1, read the [ZIO 2.x Migration Guide](migration-guide.md) first.

:::caution
ZIO 2.2.0 isn't released yet. Its changes are still under review, so this list can change until the release. The plan is in https://github.com/zio/zio/issues/11876.
:::

ZIO 2.2 breaks source and binary compatibility with ZIO 2.1 in some places. The changes are of three kinds:

- [Some code stops compiling](#what-stops-compiling). The compiler finds it for you.
- [Some libraries must be released again](#libraries-that-must-be-released-again). With an older release, an application compiles, then fails when it runs.
- [Some code compiles but behaves differently](#what-behaves-differently). You have to look for it.

## How to Upgrade

1. **Upgrade to the latest ZIO 2.1 first.** Compile your code and your tests with the `-deprecation` compiler option, and fix the warnings about ZIO. Every replacement in the [table of the removed members](#removed-members) already exists in ZIO 2.1.28, so you can do this part before ZIO 2.2 is released.
2. **Check the [requirements](#requirements)**: the JDK, the Scala version, and the libraries that you use.
3. **Upgrade ZIO and the libraries that depend on it together**, then recompile everything. Run a clean build.
4. **Fix the compilation errors**, with the help of [What Stops Compiling](#what-stops-compiling).
5. **Search your code** for the operators in [What Behaves Differently](#what-behaves-differently). The [last section](#how-to-find-the-affected-code) lists what to search for.

## Requirements

| | ZIO 2.1 | ZIO 2.2 |
| --- | --- | --- |
| JDK | 11 or later | 17 or later |
| Scala 2 | 2.12 and 2.13 | 2.13 |
| Scala 3 | 3.3 or later | 3.9 or later |

- **JDK 17:** ZIO 2.2 is compiled for Java 17, so an older JVM can't load it. See https://github.com/zio/zio/pull/11909.
- **Scala 3.9:** an older Scala 3 compiler, 3.3 LTS included, can't read ZIO 2.2. It reports `TASTy signature has wrong version`. See https://github.com/zio/zio/pull/11909.
- **Scala 2.12 is no longer supported:** move to Scala 2.13 or 3 first, or stay on ZIO 2.1. See https://github.com/zio/zio/pull/11920.
- **`scala-collection-compat` no longer comes with `zio`:** if your code imports `scala.collection.compat` and doesn't declare this dependency, add it to your build. See https://github.com/zio/zio/pull/11920.

```scala
libraryDependencies += "org.scala-lang.modules" %% "scala-collection-compat" % "<version>"
```

## Libraries That Must Be Released Again

A library that was compiled with an older ZIO can call a method that ZIO 2.2 removes or changes. Your application then compiles, but fails with an error such as `NoSuchMethodError` when it runs this call.

:::danger[`drop` Fails at Run Time in Code That Isn't Recompiled]
`ZStream#drop`, `ZPipeline#drop` and `ZPipeline.drop` now take a `Long` instead of an `Int`. **Code that calls them and isn't recompiled fails at run time**, when the stream runs:

```
java.lang.ClassCastException: class java.lang.Integer cannot be cast to class java.lang.Long
```

The parameter is passed by name, so the method has the same signature in the bytecode as before. MiMa and the tools that look for missing methods can't detect the problem. See [Find the Libraries That Call `drop`](#find-the-libraries-that-call-drop) and https://github.com/zio/zio/pull/11934.
:::

**These changes need a release that is compiled with ZIO 2.2**, even when the source doesn't change:

| The library | Why | Pull request |
| --- | --- | --- |
| calls `drop` on a `ZStream` or a `ZPipeline` | `drop` takes a `Long` | https://github.com/zio/zio/pull/11934 |
| calls `ZIO#validatePar` | it has a new implicit parameter | https://github.com/zio/zio/pull/11915 |
| uses `zio-concurrent` | the methods take an implicit `Trace` | https://github.com/zio/zio/pull/11916 |
| calls the `zio-test` assertions that compare elements | their signatures change | https://github.com/zio/zio/pull/11929 |
| builds or implements a `TestConfig` | its members change | https://github.com/zio/zio/pull/11922 |

For `drop`, the opposite fails too: a library that calls it and is compiled with ZIO 2.2 fails on ZIO 2.1. So one release can't work with both versions.

**For these changes, a release that is compiled with a recent ZIO 2.1 is enough**, and it works with both versions:

| The library | Why | Pull request |
| --- | --- | --- |
| uses a [removed member](#removed-members) | the member no longer exists: use its replacement | https://github.com/zio/zio/pull/11923 |
| is a Scala 3 library compiled with a ZIO older than 2.1.7 | its calls to `ZIO.succeed` and `ZIO.succeedBlocking` use methods that are removed | https://github.com/zio/zio/pull/11923 |
| is a Scala 3 library compiled with a ZIO older than 2.1.16 | its calls to `catchAll` and the other operators that handle errors use a `CanFail` method that is removed | https://github.com/zio/zio/pull/11923 |
| is compiled with a ZIO older than 2.1.3, and calls `someOrElse`, `someOrElseZIO` or `someOrElseSTM` | the old versions of these methods are removed | https://github.com/zio/zio/pull/11923 |
| implements `ConfigProvider` without `flatten` | `flatten` is abstract: implement it | https://github.com/zio/zio/pull/11919 |

In December 2026, the main sources of these libraries used a member that is removed or changed. This list isn't complete:

- zio-query uses `ZIO.Parallelism`.
- sttp client 4 uses `Unsafe.unsafeCompat`.
- zio-redis uses `ConcurrentMap`, from `zio-concurrent`.

If you maintain a library, run its tests with ZIO 2.2 before you publish.

## What Stops Compiling

### Removed Members

The members that were deprecated in ZIO 2.0 and 2.1 are removed: https://github.com/zio/zio/pull/11923.

| Removed | Use instead |
| --- | --- |
| `ZIO#raceAwait` | `ZIO#race` |
| `ZIO#raceFirstAwait` | `ZIO#raceFirst` |
| `!effect` | `effect.negate` |
| `ZIO#catchNonFatalOrDie` | `ZIO#catchAll` |
| `ZIO#exitCode` | nothing in a `ZIOApp`: see [below](#zioexitcode) |
| `ZIO.done(exit)` | `exit`: an `Exit` is a `ZIO`. If computing the `Exit` has side effects, `ZIO.suspendSucceed(exit)` |
| `ZIO.infinity` | `ZIO.never` |
| `ZIO.Parallelism` | `ZIO.parallelism`, `ZIO.parallelismWith`, `ZIO.withParallelism`, `ZIO.withParallelismMask` |
| `Unsafe.unsafeCompat` | `Unsafe.unsafe` |
| `ConfigProvider#kebabCaseLegacy`, `snakeCaseLegacy` | `kebabCase`, `snakeCase`. Names with digits change: see [below](#kebabcaselegacy-and-snakecaselegacy) |
| `DefaultJvmMetrics.live`, `DefaultJvmMetrics.app` | `DefaultJvmMetrics.liveV2`, `DefaultJvmMetrics.appV2`. Some metrics change their names: see [below](#jvm-metrics) |
| `MemoryPools.live` | `MemoryPools.liveV2`. Same remark |
| `ZStream.done(exit)` | `ZStream.fromZIO(exit)` |
| `ZStream#zipWithLatest` | `ZStream#zipLatestWith` |
| `Take#done` | `Take#exit` |
| `ZChannel#never` | `ZChannel.never` |
| `ZSTM#tag` | nothing: it was an internal number |
| `Spec#provideCustom`, `provideCustomShared` | `provide`, `provideShared`: see [below](#providecustom) |
| `Spec#provideCustomLayer`, `provideCustomLayerShared` | `provideLayer`, `provideLayerShared`: see [below](#providecustom) |
| `TestAspect.sized` | `TestAspect.size` |
| `TestResult.all`, `TestResult.any` | `TestResult.allSuccesses`, `TestResult.anySuccesses` |
| `TestAspect.fibers` | nothing: ZIO Test applies it to every test |
| `Runtime.addFatal`, `Runtime.defaultFatal`, `ZIO.isFatal`, `ZIO.isFatalWith`, `Differ.isFatal` | nothing: only a `VirtualMachineError` is fatal, and this can't be changed |
| `RuntimeFlag.WorkStealing`, `RuntimeFlags.workStealing`, `Runtime.enableWorkStealing` | nothing: the runtime never read this flag |

The deprecated overload of `ZChannel.mergeAllWith` is removed too. The same call compiles with the other overload.

#### `ZIO#exitCode`

Remove the call. This changes the exit code of an application that fails, because `ZIOApp` ignores the value of `run`:

- With `run = myApp.exitCode`, an application that fails prints nothing and exits with 0.
- With `run = myApp`, it logs the error and exits with 1.

Before:

```scala
object Main extends ZIOAppDefault {
  val myApp: Task[Unit] = ZIO.fail(new Exception("boom"))

  val run = myApp.exitCode
}
```

After:

```scala mdoc:compile-only
import zio._

object Main extends ZIOAppDefault {
  val myApp: Task[Unit] = ZIO.fail(new Exception("boom"))

  val run = myApp
}
```

To end with another code, call `exit(ExitCode(2))` in the application.

#### `kebabCaseLegacy` and `snakeCaseLegacy`

`kebabCase` and `snakeCase` also put a separator between a letter and a digit. A config named `myValue123` is read from `my-value-123`, and no longer from `my-value123`. Rename the keys, or keep the old names with `contramapPath`:

```scala mdoc:compile-only
import zio._

val provider: ConfigProvider = ConfigProvider.defaultProvider

// Same names as `provider.kebabCaseLegacy`. For `snakeCaseLegacy`, use "$1_$2".
val oldNames: ConfigProvider =
  provider.contramapPath(_.replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase)
```

#### JVM Metrics

The `V2` layers give eight memory metrics another name. Update the dashboards and the alerts that use them:

| Before | After |
| --- | --- |
| `jvm_memory_bytes_used` | `jvm_memory_used_bytes` |
| `jvm_memory_bytes_committed` | `jvm_memory_committed_bytes` |
| `jvm_memory_bytes_max` | `jvm_memory_max_bytes` |
| `jvm_memory_bytes_init` | `jvm_memory_init_bytes` |
| `jvm_memory_pool_bytes_used` | `jvm_memory_pool_used_bytes` |
| `jvm_memory_pool_bytes_committed` | `jvm_memory_pool_committed_bytes` |
| `jvm_memory_pool_bytes_max` | `jvm_memory_pool_max_bytes` |
| `jvm_memory_pool_bytes_init` | `jvm_memory_pool_init_bytes` |

#### `provideCustom`

Before:

```scala
spec.provideCustom(databaseLayer)
```

After, `provide` is enough for most specs. If the tests also need a service of `TestEnvironment`, such as `Live`, name it with `provideSome`:

```scala mdoc:compile-only
import zio._
import zio.test._

object DatabaseSpec extends ZIOSpecDefault {
  trait Database
  val databaseLayer: ULayer[Database] = ZLayer.succeed(new Database {})

  val simple =
    test("uses the database") {
      ZIO.service[Database].as(assertCompletes)
    }.provide(databaseLayer)

  val withLive =
    test("uses the database and the real clock") {
      ZIO.service[Database] *> ZIO.serviceWithZIO[Live](_.provide(Clock.nanoTime)).as(assertCompletes)
    }.provideSome[Live](databaseLayer)

  def spec = suite("DatabaseSpec")(simple, withLive)
}
```

In the same way, `provideCustomLayer(layer)` becomes `provideLayer(layer)`, or `provideSomeLayer[TestEnvironment](layer)`.

### Assertions Reject Unrelated Types

The assertions that compare elements no longer compile when the types have nothing in common: `contains`, `endsWith`, `hasAtLeastOneOf`, `hasAtMostOneOf`, `hasIntersection`, `hasNoneOf`, `hasOneOf`, `hasSameElements`, `hasSameElementsDistinct`, `hasSubset`, `isOneOf` and `startsWith`. On Scala 3, `equalTo` follows the same rule, as it already did on Scala 2. See https://github.com/zio/zio/pull/11929.

Such a test was often a mistake. The second one below passed without checking anything. Before:

```scala
assert(List("A", "B"))(hasSameElements(List(1, 2)))  // always failed
assert(List("A", "B"))(hasNoneOf(List(1, 2)))        // always passed
assert(List(1L, 2L))(hasSameElements(List(1, 2)))
assert(List(1, 2))(hasSameElements[Int](List(2, 1)))
```

After:

```scala mdoc:compile-only
import zio.test._
import zio.test.Assertion._

// To compare unrelated types on purpose, give one side a common type
assert(List("A", "B"))(hasNoneOf(List[Any](1, 2)))

// Use the same type of number on both sides
assert(List(1L, 2L))(hasSameElements(List(1L, 2L)))

// Remove the type argument
assert(List(1, 2))(hasSameElements(List(2, 1)))
```

Two other cases need a change:

- On Scala 3, `assert(option)(equalTo(Some(1)) && isSome)` doesn't compile when `option` is an `Option[Int]`. Write `equalTo(Option(1)) && isSome`, or `isSome && equalTo(Some(1))`.
- On Scala 2, `assert(List.empty)(hasSameElements(List.empty))` doesn't compile. Give the element type: `List.empty[Int]`.

### `ZIO#validatePar` Flattens Its Tuples

`validatePar` now combines its results as `validate` and `zipPar` do. Chained calls give a flat tuple, and a `Unit` result is dropped. A single call that returns `(A, B)` keeps its type. See https://github.com/zio/zio/pull/11915.

Before:

```scala
name.validatePar(age).validatePar(city).map { case ((n, a), c) => s"$n, $a, $c" }
```

After:

```scala mdoc:compile-only
import zio._

val name: IO[String, String] = ZIO.succeed("John")
val age: IO[String, Int]     = ZIO.succeed(42)
val city: IO[String, String] = ZIO.succeed("Sydney")

name.validatePar(age).validatePar(city).map { case (n, a, c) => s"$n, $a, $c" }

// To keep a nested tuple:
name.validateWithPar(age)((_, _)).validateWithPar(city)((_, _))
```

### `ConfigProvider#flatten` Is Abstract

A custom `ConfigProvider` must implement `flatten`. Before, a provider without it compiled, then died as soon as it was used with `kebabCase`, `nested`, `orElse` and others. The providers of ZIO, and the ones built with `ConfigProvider.fromFlat`, don't change. See https://github.com/zio/zio/pull/11919.

Before:

```scala
def logged(underlying: ConfigProvider): ConfigProvider =
  new ConfigProvider {
    def load[A](config: Config[A])(implicit trace: Trace): IO[Config.Error, A] =
      ZIO.logDebug("Loading the config") *> underlying.load(config)
  }
```

After:

```scala mdoc:compile-only
import zio._

def logged(underlying: ConfigProvider): ConfigProvider =
  new ConfigProvider {
    def load[A](config: Config[A])(implicit trace: Trace): IO[Config.Error, A] =
      ZIO.logDebug("Loading the config") *> underlying.load(config)

    def flatten: ConfigProvider.Flat = underlying.flatten
  }
```

A provider that reads its own source can implement `ConfigProvider.Flat` instead, and be built with `ConfigProvider.fromFlat`.

### `TestConfig`

These changes only concern code that implements `TestConfig` or builds one: https://github.com/zio/zio/pull/11922.

| Before | After |
| --- | --- |
| `TestConfig.TestV2(repeats, retries, samples, shrinks, checkAspect)` | `TestConfig.Test(repeats, retries, samples, shrinks, checkAspect)` |
| `TestConfig.Test(repeats, retries, samples, shrinks)` | `TestConfig.Test(repeats, retries, samples, shrinks, ZIOAspect.identity)` |
| a class that extends `TestConfig` without `checkAspect` | define `checkAspect`. `ZIOAspect.identity` was the default |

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

### `TPromise.ref` and `TSemaphore.permits` Are Private

They gave access to the internal state. Use the methods of the two types. See https://github.com/zio/zio/pull/11917.

Before:

```scala
promise.ref.get
semaphore.permits.get
```

After:

```scala mdoc:compile-only
import zio.stm._

def result(promise: TPromise[String, Int]): USTM[Option[Either[String, Int]]] = promise.poll
def permits(semaphore: TSemaphore): USTM[Long]                                = semaphore.available
```

To write, use `succeed`, `fail` and `done` on a `TPromise`, and `acquireN` and `releaseN` on a `TSemaphore`.

`STM.done` and `ZSTM.done` are removed too. They called themselves forever, so no working code uses them. See https://github.com/zio/zio/pull/11918.

### Calls to `drop` With an `Int`

They still compile. Only the `-Wnumeric-widen` option of Scala 2 reports a warning, when the count is an `Int` variable: write `drop(n.toLong)`. Even if you change nothing in the source, [your code must be recompiled](#libraries-that-must-be-released-again). See https://github.com/zio/zio/pull/11934.

## What Behaves Differently

This code compiles, but its result can change. The changes that are the most likely to matter come first.

Three removed members also change the behaviour of the code that replaces them: [`exitCode`](#zioexitcode), [`kebabCaseLegacy` and `snakeCaseLegacy`](#kebabcaselegacy-and-snakecaselegacy), and the [JVM metrics](#jvm-metrics).

### `raceAll` and `ZIO.raceFirst` Wait for the Losers

`ZIO#raceAll`, `ZIO.raceAll` and `ZIO.raceFirst` now interrupt the losers and wait until their finalizers have run, as `race` and `ZIO#raceFirst` do. Before, they returned at once. See https://github.com/zio/zio/pull/11912.

**What to check:** a race takes longer when a loser has a slow finalizer. It never returns if a loser can't be interrupted and never ends. To return at once, as before, call `disconnect` on each effect:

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

**What to check:** the dashboards and alerts that use the value that is now replaced. To keep both values, use two keys.

### `Cause#squash` Prefers a Defect to an Interruption

When a `Cause` holds a defect and an interruption, but no typed failure, `squash` now returns the defect. Before, it returned an `InterruptedException`, which hid the crash. See https://github.com/zio/zio/pull/11913.

```scala mdoc:compile-only
import zio._

val crash: UIO[Nothing] = ZIO.die(new IllegalStateException("crash"))

(crash &> ZIO.never).exit.map(_.causeOption.map(_.squash))
// before: Some(java.lang.InterruptedException: Interrupted by fibers: ...)
// after:  Some(java.lang.IllegalStateException: crash)
```

The same change applies to `squashWith`, `squashTrace` and `squashTraceWith`, and to what uses them: `Exit#toTry`, `Exit#getOrThrow`, `ZIO#absorb`, `ZIO#toFuture`, `Runtime.unsafe.runToFuture`, `ZIO#toCompletableFuture`, `ZIO#toPromiseJS` and `ZManaged#absorb`.

**What to check:** the code that expects an `InterruptedException`. For example, when a `CancelableFuture` is cancelled and a finalizer of the effect dies, the future now fails with the defect of the finalizer. To know if a cause holds an interruption, use `Cause#isInterrupted` or `Cause#isInterruptedOnly`.

### A Size Below 1 Is an Error in Streams

A chunk size, a parallelism or a buffer size below 1 now makes the stream die when it runs. See https://github.com/zio/zio/pull/11908.

```
java.lang.IllegalArgumentException: rechunk: n must be at least 1, but was 0
```

Before, most operators lost the elements, never ended or failed with an unrelated error. These calls worked, and now die:

- `rechunk` and `grouped`, which used 1 instead
- `ZStream.fromIterable(chunk, 0)` when the collection is a `Chunk`, which ignored the size

**What to check:** the code that computes a size:

```scala mdoc:compile-only
import zio.stream._

def inTenChunks(stream: ZStream[Any, Nothing, Int], total: Int): ZStream[Any, Nothing, Int] =
  stream.rechunk(math.max(1, total / 10)) // `total / 10` can be 0
```

A count can still be 0: `take(0)`, `drop(0)` and `ZSink.collectAllN(0)` don't change.

### A Timeout of Zero Always Times Out

With a zero or negative duration, `timeout`, `timeoutTo`, `timeoutFail` and `timeoutFailCause` now always time out. Before, the effect sometimes won the race, so the result changed from one run to the next. The `timeout` operators of `ZStream` follow the same rule. See https://github.com/zio/zio/pull/11907.

The effect doesn't start at all, except in an uninterruptible region, where its uninterruptible parts still run.

**What to check:** the code that computes a duration, such as the time left before a deadline, and the tests that use `timeout(Duration.Zero)` to start an effect and interrupt it.

### A List With an Incomplete Element No Longer Uses Its Default

`withDefault` and `optional` on a list or a table now apply only when the list or the table is absent. When an element exists but lacks a field, loading fails. Before, the default replaced the whole list, which hid the mistake. See https://github.com/zio/zio/pull/11927.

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

### `Cached` Releases the Values That It Replaces

See https://github.com/zio/zio/pull/11933.

| | Before | After |
| --- | --- | --- |
| A refresh succeeds | the first value was released, the next ones stayed open until the scope of the cache closed | the previous value is released, once the new one is acquired |
| A refresh fails | `get` returned the previous value, which could already be released | `get` returns the previous value, still usable |

**What to check:** during a refresh, the resources of the old and the new value are held at the same time. If a resource can only be held once, such as a port or a file lock, use a `ScopedRef`, which releases the old value first.

### `ScopedRef#get` and `Reloadable#get` Die After a Failed Update

`ScopedRef#set` releases the old value, then acquires the new one. When the acquisition failed, `get` returned the old value, although it was already released. It now dies with an `IllegalStateException`, whose cause is the failure, until a later `set` succeeds. `Reloadable#get` does the same after a failed `reload`, and so do the services registered with `ServiceReloader`, which are built on `ScopedRef`. See https://github.com/zio/zio/pull/11935.

Also, when `set` is interrupted during the acquisition, the reference now holds the new value. Before, it kept the old one, already released.

**What to check:** the code that ignores the failure of `set` or `reload` and continues to use the reference.

### `ZStream#onError` Runs When the Stream Is Interrupted

The cleanup of `ZStream#onError` now behaves like the one of `ZIO#onError`. It also runs when the stream is interrupted from outside, and it can't be interrupted. If it dies, its defect is added to the cause of the stream, instead of replacing it. See https://github.com/zio/zio/pull/11921.

**What to check:** a cleanup that should only run for a failure, such as one that sends an alert, and a slow cleanup, because an interruption now waits for it. To skip the interruptions:

```scala mdoc:compile-only
import zio._
import zio.stream._

def alertOnFailure(stream: ZStream[Any, String, Int]): ZStream[Any, String, Int] =
  stream.onError { cause =>
    ZIO.logErrorCause("The stream failed", cause).unless(cause.isInterruptedOnly)
  }
```

### `STM.onCommit` Runs Only After a Commit

The workflows registered with `STM.onCommit` now run once, and only if the transaction commits. See https://github.com/zio/zio/pull/11926.

| | Before | After |
| --- | --- | --- |
| The transaction fails, dies or is interrupted | they ran | they don't run |
| The transaction waits on `retry`, then commits | they didn't run | they run |
| `orElse` or `orTry` abandons the side that registered them | they ran | they don't run |

**What to check:**

- The workflows that must also run after a failure: run them on the result of `commit`, for example with `commit.onExit`.
- The long workflows: they can't be interrupted any more. Run them after `commit`, or mark them `interruptible`. This also applies to the fibers that they fork.

### `STM#orTry` Discards the Writes of a Transaction That Retried

When the first transaction of `orTry` (or `<|>`) retries, its writes are now discarded before the second one runs, as with `orElse`. Before, they were committed with the second one. See https://github.com/zio/zio/pull/11925.

```scala mdoc:compile-only
import zio._
import zio.stm._

def example(ref: TRef[Int]): UIO[Int] =
  ((ref.set(99) *> STM.retry) orTry ref.get).commit
// If `ref` holds 0:
// before: returns 99, and `ref` holds 99
// after:  returns 0, and `ref` still holds 0
```

**What to check:** a second transaction that needs the writes of the first one. Make these writes before `orTry`, or in the second transaction.

The same pull request fixes `orElse`, which could lose the writes made before it.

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

### `haltAfter`, `interruptAfter` and `debounce` With a Zero Duration

With a zero or negative duration, the result depended on timing. See https://github.com/zio/zio/pull/11910.

- `haltAfter` and `interruptAfter` now return an empty stream, and don't run the original one.
- `debounce` now emits the last element of every chunk.

**What to check:** the code that used `haltAfter(Duration.Zero)` to get the first elements. Use `take` instead.

### Smaller Changes

- **Stack traces on Scala 3:** a trace can lose a line when a `for` ends with `x <- effect` and `yield x`. This comes from the compiler. See https://github.com/zio/zio/pull/11909.
- **`DeriveGen.instance` on Scala 3:** its argument is evaluated each time a generator is derived, instead of once. See https://github.com/zio/zio/pull/11909.
- **Traces of `zio-concurrent`:** a fiber that waits in `CountdownLatch#await`, `ReentrantLock#lock` and the like now shows the line that called the method. See https://github.com/zio/zio/pull/11916.
- **`ScopedRef` and `Reloadable` after their scope has closed:** a value that is acquired too late is released at once, instead of never. See https://github.com/zio/zio/pull/11952.
- **`ZStream.fromFile` on Scala.js:** the file is opened when the stream runs, not when it is built. See https://github.com/zio/zio/pull/11908.

## How to Find the Affected Code

### In Your Own Code

The compiler finds what is [removed or has a new type](#what-stops-compiling). On ZIO 2.1, the `-deprecation` option finds most of the removed members in advance. It says nothing about:

- `TestConfig.TestV2`, `TPromise.ref`, `TSemaphore.permits` and `STM.done`, which aren't deprecated in ZIO 2.1
- `provideCustom` and `provideCustomShared` on Scala 2, where the compiler doesn't report that they are deprecated

This command, run at the root of your project, finds the operators that behave differently:

```bash
grep -rnE --include='*.scala' \
  'raceAll|raceFirst|tagged|squash|absorb|toFuture|runToFuture|toTry|getOrThrow|Cached\.|ScopedRef|Reloadable|onError|onCommit|orTry|<\|>|readFile|writeFile|haltAfter|interruptAfter|debounce|timeout|withDefault|optional|toCompletableFuture|toPromiseJS|ServiceReloader' .
```

For the streams, also look for the sizes that are computed or read from the configuration:

```bash
grep -rnE --include='*.scala' \
  'fromIterable|rechunk|grouped|sliding|mapZIOPar|flatMapPar|mergeAll|groupByKey|buffer|chunkSize' .
```

Both commands also report code that isn't affected. For each result, read the "What to check" paragraph of the operator.

### In the Libraries That You Use

[sbt-missinglink](https://github.com/scalacenter/sbt-missinglink) reports the calls to methods that no longer exist, in all the dependencies of a project. Run it after you upgrade ZIO:

```bash
sbt missinglinkCheck
```

It can't report the calls to `drop`: the method still exists, with the same signature in the bytecode.

### Find the Libraries That Call `drop`

This command lists the calls to `drop` on a `ZStream` or a `ZPipeline` in a jar:

```bash
jar tf library.jar | sed -n 's/\.class$//p' |
  xargs javap -c -p -cp library.jar |
  grep -E 'zio/stream/Z(Stream|Pipeline)[$]?\.drop:'
```

If it prints a line, and the library was compiled with ZIO 2.1 or older, the library needs a new release for ZIO 2.2.
