---
id: execution-strategy
title: "Execution Strategy"
---

ZIO Test has two different strategies to run members of a test suite: _sequential_ and _parallel_. Accordingly, there are test aspects for specifying the execution strategy:

## Parallel

By default, ZIO Test runs the members of a suite in parallel, up to 4 at a time. The `TestAspect.parallel` aspect removes this limit, so all members of the suite run at once:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

suite("Parallel")(
  test("A")(Live.live(ZIO.attempt("Running Test A").delay(1.second)).debug.map(_ => assertTrue(true))),
  test("B")(ZIO.attempt("Running Test B").debug.map(_ => assertTrue(true))),
  test("C")(Live.live(ZIO.attempt("Running Test C").delay(500.millis)).debug.map(_ => assertTrue(true)))
) @@ TestAspect.parallel
```

After running this suite, we have the following output:

```
Running Test B
Running Test C
Running Test A
+ Parallel
  + A
  + B
  + C
```

To change the degree of the parallelism, we can use the `parallelN` test aspect. It takes the number of fibers and executes the members of a suite in parallel up to the specified number of concurrent fibers. For example, `suite @@ parallelN(2)` runs at most two members at a time.

## Sequential

To execute them sequentially, we can use the `sequential` test aspect:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

suite("Sequential")(
  test("A")(Live.live(ZIO.attempt("Running Test A").delay(1.second)).debug.map(_ => assertTrue(true))),
  test("B")(ZIO.attempt("Running Test B").debug.map(_ => assertTrue(true))),
  test("C")(Live.live(ZIO.attempt("Running Test C").delay(500.millis)).debug.map(_ => assertTrue(true)))
) @@ TestAspect.sequential
```

And here is the output:

```
Running Test A
Running Test B
Running Test C
+ Sequential
  + A
  + B
  + C
```

## Setting the Strategy Directly

The `sequential`, `parallel` and `parallelN` aspects are built on `TestAspect.executionStrategy`, which takes an `ExecutionStrategy` value: `ExecutionStrategy.Sequential`, `ExecutionStrategy.Parallel` or `ExecutionStrategy.ParallelN(n)`. For example, `executionStrategy(ExecutionStrategy.ParallelN(2))` is the same as `parallelN(2)`.

## Which Strategy Wins

An execution strategy aspect sets the strategy only for suites that have not set one yet. A suite that does not set its own strategy uses the one of the suite around it. When we apply several of these aspects to the same suite, the one applied first wins. In the following example, the suite runs sequentially, because `sequential` is applied before `parallel`:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

suite("Sequential wins")(
  test("A")(Live.live(ZIO.sleep(100.millis)).as(assertCompletes)),
  test("B")(Live.live(ZIO.sleep(100.millis)).as(assertCompletes))
) @@ TestAspect.sequential @@ TestAspect.parallel
```

We counted how many tests of a suite of ten tests ran at the same time. With the default strategy, 4 tests ran at the same time; with `parallelN(2)`, 2; with `parallel`, 10; with `sequential @@ parallel`, 1; and with `parallel @@ sequential`, 10, because `parallel` was applied first.

## Fibers and Threads

The `forked` aspect runs each test on its own separate fiber. The `blocking` aspect runs each test on the blocking thread pool, which is useful for tests that contain blocking code:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

suite("Fibers and threads")(
  test("a test on its own fiber") {
    ZIO.fiberId.map(id => assertTrue(id.ids.nonEmpty))
  } @@ TestAspect.forked,
  test("a test with blocking code") {
    ZIO.attemptBlocking(Thread.sleep(10)).as(assertCompletes)
  } @@ TestAspect.blocking
)
```
