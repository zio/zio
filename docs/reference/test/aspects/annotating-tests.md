---
id: annotating-tests
title: "Annotating Tests"
---

## Measuring Execution Time

We can annotate the execution time of each test using the `timed` test aspect:


```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

suite("a timed suite")(
  test("A")(Live.live(ZIO.sleep(100.millis)).map(_ => assertTrue(true))),
  test("B")(assertTrue(true)),
  test("C")(assertTrue(true))
) @@ TestAspect.timed 
```

After running the test suite, the output should be something like this:

```
+ a timed suite
  + B - 55 ms
  + A - 118 ms
  + C - 55 ms
3 tests passed. 0 tests failed. 0 tests ignored.

Executed in 445 ms
```

The suite line carries no duration: only the tests are annotated. The tests run in parallel, so they can be reported in any order, and the durations differ from run to run.

## Tagging

ZIO Test allows us to define some arbitrary tags. By labeling tests with one or more tags, we can categorize them, and then, when running tests, we can filter tests according to their tags.

Let's tag all slow tests and run them separately:

```scala mdoc:invisible
import zio.test.{test, _}

val longRunningAssertion        = assertTrue(true)
val anotherLongRunningAssertion = assertTrue(true)
```

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

object TaggedSpecsExample extends ZIOSpecDefault {
  def spec =
    suite("a suite containing tagged tests")(
      test("a slow test") {
        longRunningAssertion
      } @@ TestAspect.tag("slow", "math"),
      test("a simple test") {
        assertTrue(1 + 1 == 2)
      } @@ TestAspect.tag("math"),
      test("another slow test") {
        anotherLongRunningAssertion
      } @@ TestAspect.tag("slow")
    )
}
```

By adding the `-tags slow` argument to the command line, we will only run the slow tests:

```
sbt> testOnly TaggedSpecsExample -- -tags slow
```

The output would be (here without the `[info]` prefix that sbt adds to each line):

```
+ a suite containing tagged tests
  + a slow test - tagged: "slow", "math"
  + another slow test - tagged: "slow"
2 tests passed. 0 tests failed. 0 tests ignored.

Executed in 318 ms
```

Run tests tagged with `slow` for the entire project:

```
sbt> testOnly -- -tags slow
```
