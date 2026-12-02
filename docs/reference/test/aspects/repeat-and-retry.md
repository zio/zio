---
id: "repeat-and-retry"
title: "Repeat and Retry"
description: "Test aspects for repeating tests on a schedule and retrying failures until success with configurable policies."
keywords:
  - "TestAspect"
  - "Repetition"
  - "Retrying"
  - "Schedule"
---

There are some situations where we need to repeat a test with a specific schedule, or our tests might fail, and we need to retry them until we make sure that our tests pass. ZIO Test has the following test aspects for these scenarios:

All of these test aspects run their schedule on the live clock, not on the `TestClock`, so a schedule such as `Schedule.spaced(100.millis)` waits for real time, and `TestClock.adjust` does not move it. They also restore the state of the test services, such as the `TestClock` and the `TestRandom`, before each run. For the aspects that run a test a fixed number of times, see [`nonFlaky` and `flaky`](flaky-and-non-flaky-tests.md).

## Repeat 

The `repeat` test aspect takes a `schedule` and repeats a test based on it. The test passes if it passes every time:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

test("repeating a test based on the scheduler to ensure it passes every time") {
  ZIO.debug("repeating successful tests")
    .map(_ => assertTrue(true))
} @@ TestAspect.repeat(Schedule.recurs(5))
```

## Retry

If our test fails occasionally, we can retry failed tests by providing a `schedule` to the `retry` test aspect:

For example, the following test retries a maximum of five times. The test fails on its first two runs, because the counter is below 3, and passes on the third run. Once a successful assertion is made, the test passes. The counter lives outside the test, so the aspect does not reset it between runs:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }
import java.util.concurrent.atomic.AtomicInteger

val attempts = new AtomicInteger(0)

test("retrying a failing test based on the schedule until it succeeds") {
  ZIO.suspendSucceed {
    val n = attempts.incrementAndGet()
    ZIO.debug(s"attempt $n").as(assertTrue(n >= 3))
  }
} @@ TestAspect.retry(Schedule.recurs(5))
```

The output:

```
attempt 1
attempt 2
attempt 3
+ retrying a failing test based on the schedule until it succeeds - retried: 2
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 413 ms
```

## Eventually

The `eventually` test aspect keeps retrying a test until it passes, with no limit, regardless of how many times it fails. Any failure causes a retry: a failed assertion, an error or a defect. Because a test that never passes would make the spec run forever, we combine `eventually` with `timeout`. To retry a bounded number of times, we use [`flaky`](flaky-and-non-flaky-tests.md) or `retry` with a schedule:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }
import java.util.concurrent.atomic.AtomicInteger

val attempts = new AtomicInteger(0)

test("retrying a failing test until it succeeds") {
  ZIO.suspendSucceed {
    val n = attempts.incrementAndGet()
    ZIO.debug(s"attempt $n").as(assertTrue(n >= 3))
  }
} @@ TestAspect.eventually @@ TestAspect.timeout(5.seconds)
```

The output:

```
attempt 1
attempt 2
attempt 3
+ retrying a failing test until it succeeds
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 361 ms
```

## Repeating on the Live Clock

The `repeat` schedule waits on the live clock, so a spaced schedule takes real time. The following test runs three times, with 100 milliseconds between the runs:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

test("repeating a test every 100 milliseconds") {
  ZIO.debug("run").as(assertCompletes)
} @@ TestAspect.repeat(Schedule.spaced(100.millis) && Schedule.recurs(2))
```

The output:

```
run
run
run
+ repeating a test every 100 milliseconds - repeated: 3
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 605 ms
```

The `repeated` annotation is 3 for these three runs: `repeat` annotates every step of its schedule, including the last step, which ends it.
