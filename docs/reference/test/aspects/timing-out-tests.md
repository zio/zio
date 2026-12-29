---
id: timing-out-tests
title: "Timing-out Tests"
---

The `timeout` test aspect takes a duration and times out each test. If the test runs longer than the given duration, it fails with a timeout, with a message showing that the timeout was exceeded. The failure is reported without waiting for the interruption of the test to finish:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("effects can be safely interrupted") {
  for {
    _ <- ZIO.attempt(println("Still going ...")).forever
  } yield assertTrue(true)
} @@ TestAspect.timeout(1.second)
```

By applying a `timeout(1.second)` test aspect, this will work with ZIO's interruption mechanism. So when we run this test, you can see a ton of print lines, and after a second, the `timeout` aspect will interrupt that.

## What the Timeout Reports

The `timeout` aspect measures the duration on the live clock. So `TestClock.adjust` does not make a test time out, and a test that waits on the `TestClock` without anyone adjusting it still times out after the real duration. A test that runs longer is interrupted and fails with a `TestTimeoutException`, a defect whose message names the duration:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("a test that takes too long") {
  Live.live(ZIO.sleep(5.seconds)).as(assertCompletes)
} @@ TestAspect.timeout(1.second)
```

The report is:

```
- a test that takes too long
Timeout of 1 s exceeded.
```

The failure is reported as soon as the time is up, without waiting for the test to finish being interrupted: the aspect disconnects the test from the report. Interruptible effects stop at once. The interruption continues in the background: code in an uninterruptible region runs until it finishes, and then the finalizers of the test run, so they can still print or run after the failure has been reported.

## Timeout Warnings

The `timeoutWarning` aspect does not stop the test. When a test takes longer than the given duration, it logs a warning and the test keeps running. The duration is measured in real time. The warning names the test, and suggests using `TestAspect.timeout`:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("a slow test") {
  Live.live(ZIO.sleep(2.seconds)).as(assertCompletes)
} @@ TestAspect.timeoutWarning(1.second)
```

The output (the log line is abridged):

```
message="Test a slow test has taken more than 1 s to execute. If this is not expected, consider using TestAspect.timeout to timeout runaway tests for faster diagnostics." ...
+ a slow test
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 2 s 299 ms
```

## Tests That Must Not Terminate

The `nonTermination(duration)` aspect requires a test to not terminate within the given duration. The test passes when `timeout(duration)` stops it, and it fails when the test succeeds or fails earlier:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("a test that never ends") {
  ZIO.never.as(assertCompletes)
} @@ TestAspect.nonTermination(1.second)
```

## Aspects for the Whole Spec

Every spec object (`ZIOSpecDefault` or `ZIOSpec`) applies the aspects of its `aspects` method to the whole spec, in order. The default is `TestAspect.timeoutWarning(60.seconds)`, so each test that runs longer than 60 seconds logs a warning. To use other spec-wide aspects, we override `aspects`, which replaces the default:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

object MySpec extends ZIOSpecDefault {
  override def aspects: Chunk[TestAspectAtLeastR[Environment with TestEnvironment]] =
    Chunk(TestAspect.timeoutWarning(10.seconds), TestAspect.timeout(30.seconds))

  def spec = suite("a spec with spec-wide aspects")(
    test("a test") {
      assertCompletes
    }
  )
}
```
