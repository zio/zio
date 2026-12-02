---
id: flaky-and-non-flaky-tests
title: "Flaky and Non-flaky Tests"
---

Whenever we deal with concurrency issues or race conditions, we should ensure that our tests pass consistently. The `nonFlaky` is a test aspect to do that.

It will run a test several times, and if all those times pass, it will pass, otherwise, it will fail. By default, it repeats the test 100 times after the first run, so a passing test runs 101 times. It stops at the first failure.

The `TestRandom` service starts every run from the same seed, because `nonFlaky` restores the state of the test services before each run. A test that draws random numbers from it draws the same numbers on every run. To draw new numbers on each run, we apply the `nondeterministic` aspect before `nonFlaky`. The following test fails on the first run that draws zero, which is likely to happen within 101 runs:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

test("random value is always greater than zero") {
  for {
    random <- Random.nextIntBounded(100)
  } yield assertTrue(random > 0)
} @@ nondeterministic @@ nonFlaky
```

The `nonFlaky(n)` test aspect repeats the test `n` times after the first run, so a passing test runs `n + 1` times, or twice when `n` is 0 or less. The following test passes on every run, so it runs three times:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import java.util.concurrent.atomic.AtomicInteger

val runs = new AtomicInteger(0)

test("a test that passes on every run") {
  ZIO.suspendSucceed {
    val n = runs.incrementAndGet()
    ZIO.debug(s"run $n").as(assertCompletes)
  }
} @@ TestAspect.nonFlaky(2)
```

The output is as follows. The `repeated` annotation counts the runs after the first one:

```
run 1
run 2
run 3
+ a test that passes on every run - repeated: 2
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 325 ms
```

## Flaky Tests

Additionally, there is a `TestAspect.flaky` test aspect which retries a test until it succeeds. It gives up after a limit: the number of retries is the `retries` setting, 100 by default, so a test that keeps failing runs 101 times and then fails with its last error. The `flaky(n)` test aspect uses `n` instead: a test that keeps failing runs `n + 1` times, or twice when `n` is 0 or less. We can also change the limit for `flaky` with the `retries` test aspect, which must come after `flaky`, as the [configuration page](configuring-tests.md) explains.

Both aspects restore the state of the test services, such as the `TestClock` and the `TestRandom`, after each attempt. The following test fails on its first two runs and passes on the third:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import java.util.concurrent.atomic.AtomicInteger

val runs = new AtomicInteger(0)

test("a test that fails on its first two runs") {
  ZIO.suspendSucceed {
    val n = runs.incrementAndGet()
    ZIO.debug(s"run $n").as(assertTrue(n >= 3))
  }
} @@ TestAspect.flaky
```

The output is as follows. The `retried` annotation counts the retries that failed: the second run failed and the third passed, so it shows `retried: 1`. A test that fails once and passes on its first retry has no `retried` annotation:

```
run 1
run 2
run 3
+ a test that fails on its first two runs - retried: 1
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 310 ms
```

To retry a test with a schedule, or without a limit, see [Repeat and Retry](repeat-and-retry.md).
