---
id: restoring-state-of-test-services
title: "Restoring State of Test Services"
---

ZIO Test has some test aspects which restore the state of given restorable test services, such as `TestClock`, `TestConsole`, `TestRandom` and `TestSystem`, to their starting state after the test is run. Note that these test aspects are only useful when we are repeating tests: each test starts with fresh test services, so a test needs no restoring to be independent of the other tests.

The aspects that repeat or retry a test, `nonFlaky`, `flaky`, `repeat`, `retry` and `eventually`, already restore the state of all test services after each run, by applying `restoreTestEnvironment`. We need the `restore*` aspects only when we repeat a test in another way, such as with our own aspect, as in the example below.

Here is a list of restore methods:

- `TestAspect.restore`
- `TestAspect.restoreTestClock`
- `TestAspect.restoreTestConsole`
- `TestAspect.restoreTestRandom`
- `TestAspect.restoreTestSystem`
- `TestAspect.restoreTestEnvironment`

Let's try an example. Assume we have written the following test aspect, which repeats the test 5 times:

```scala mdoc:invisible:nest
import zio._
import zio.test._
import zio.test.TestAspect._

def repeat5 =
  new PerTest[Nothing, Any, Nothing, Any] {
    override def perTest[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(
      implicit trace: Trace
    ): ZIO[R, TestFailure[E], TestSuccess] =
      test.repeatN(5)
  }
```

When we run a test with this testing aspect, on each try, we have a polluted test environment:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }
import java.util.concurrent.TimeUnit

suite("clock suite")(
  test("adjusting clock") {
    for {
      clock <- ZIO.clock
      _     <- TestClock.adjust(1.second)
      time  <- clock.currentTime(TimeUnit.SECONDS).debug("current time")
    } yield assertTrue(time == 1)
  } @@ repeat5
)
```

This test fails in the second run:

```
+ clock suite
current time: 1
current time: 2
  - adjusting clock
    ✗ 2 was not equal to 1
    time == 1
    time = 2
    ...

0 tests passed. 1 tests failed. 0 tests ignored.
```

The output is abridged: the location line and the repeated summary of the failure are left out.

It failed because of the first run of the test changed the state of the `TestClock` service, so on the next run, the initial state of the test is not zero. In such a situation, when we are repeating a test, after each run we can restore the state of the test to its initial state, using `TestAspect.restore*` test aspects:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }
import java.util.concurrent.TimeUnit

suite("clock suite")(
  test("adjusting clock") {
    for {
      clock <- ZIO.clock
      _     <- TestClock.adjust(1.second)
      time  <- clock.currentTime(TimeUnit.SECONDS).debug("current time")
    } yield assertTrue(time == 1)
  } @@ TestAspect.restoreTestClock @@ repeat5
)
```

The output of running this test would be as follows:

```
+ clock suite
current time: 1
current time: 1
current time: 1
current time: 1
current time: 1
current time: 1
  + adjusting clock
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 428 ms
```

## Restoring Your Own State

The `TestAspect.restore` aspect restores any `Restorable`, not only the test services. A `Restorable` is a service with one method, `save`, of type `UIO[UIO[Unit]]`. Running `save` records the current state of the service and returns an effect that puts the service back in that state. After each run of the test, `restore` runs that effect.

For example, here is a counter that can be restored. It is incremented by the test, and restored to its starting value after each of the three runs, so every run prints `counter: 1`:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }
import java.util.concurrent.atomic.AtomicInteger

final class Counter extends Restorable {
  private val value = new AtomicInteger(0)

  def increment(): Int = value.incrementAndGet()

  def save(implicit trace: Trace): UIO[UIO[Unit]] =
    ZIO.succeed {
      val saved = value.get
      ZIO.succeed(value.set(saved))
    }
}

val counter = new Counter

test("a counter that is restored after each run") {
  ZIO.succeed(counter.increment()).debug("counter").as(assertCompletes)
} @@ TestAspect.restore(ZIO.succeed(counter)) @@ TestAspect.repeat(Schedule.recurs(2))
```

The output:

```
counter: 1
counter: 1
counter: 1
+ a counter that is restored after each run - repeated: 3
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 393 ms
```
