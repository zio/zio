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

To leave out the tests that have a tag, we use the `-ignore-tags` argument. The runner removes the tests with an ignored tag first, and then keeps the tests with one of the `-tags` tags. Each of the two arguments can be given several times. For example, to run the slow tests that are not tagged with `math`:

```
sbt> testOnly TaggedSpecsExample -- -tags slow -ignore-tags math
```

The output would be (again without the `[info]` prefix):

```
+ a suite containing tagged tests
  + another slow test - tagged: "slow"
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 438 ms
```

## Custom Annotations

The `tag` and `timed` aspects are built on annotations. An annotation is a value attached to a test, which the test runner combines and the report can show. We can define our own annotation with `TestAnnotation`, giving it a name, an initial value, and a function that combines two values:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

val owner = TestAnnotation[Set[String]]("owner", Set.empty, _ union _)

test("a test with an owner") {
  assertCompletes
} @@ TestAspect.annotate(owner, Set("payments-team"))
```

The `TestAspect.annotate` aspect adds a value to the annotation of each test it is applied to. A test can also add to its own annotations, and read them, with the `Annotations` service:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

val steps = TestAnnotation[Int]("steps", 0, _ + _)

test("a test that records its own annotation") {
  for {
    _ <- Annotations.annotate(steps, 1)
    _ <- Annotations.annotate(steps, 2)
    n <- Annotations.get(steps)
  } yield assertTrue(n == 3)
}
```

The default report shows only the annotations `ignored`, `repeated`, `retried`, `tagged` and `timing`. A custom annotation does not appear in it, so we read it in the test itself.

## Built-in Annotations

These annotations are defined in `TestAnnotation`:

| Annotation | Type                                           | What it holds                                                                                                                                                                  | Shown in the report                                  |
|------------|------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------|
| `ignored`  | `Int`                                          | The number of ignored tests.                                                                                                                                                   | `ignored: 1`                                         |
| `output`   | `Chunk[ConsoleIO]`                             | The lines that the test printed and read with the `TestConsole`.                                                                                                               | In the report of a failed test, as its console output |
| `repeated` | `Int`                                          | How many times `nonFlaky` or `repeat` repeated the test. `nonFlaky` adds 1 for each run after the first one. `repeat` adds 1 for each step of its schedule, including the last step, which ends it. | `repeated: 2`                                        |
| `retried`  | `Int`                                          | How many times `flaky` or `retry` retried the test. `flaky` adds 1 for each retry that fails, so a test that fails once and passes on the first retry has no `retried` annotation. `retry` adds 1 for each failure that its schedule handles. | `retried: 1`                                         |
| `tagged`   | `Set[String]`                                  | The tags of the test, set by `TestAspect.tag`.                                                                                                                                 | `tagged: "slow", "math"`                             |
| `timing`   | `TestDuration`                                 | The time the test took, set by `TestAspect.timed`, measured on the live clock.                                                                                                 | The duration, such as `118 ms`                       |
| `fibers`   | `Either[Int, Chunk[AtomicReference[...]]]`     | The fibers that the test forked: the sets that ZIO Test tracks while the test runs, and their number afterwards. Spec objects track them for every test.                       | Not shown                                            |


A `TestDuration` is either zero or the interval between two instants. `TestDuration#render` formats it for a report, and `TestDuration#toDuration` and `TestDuration#toMillis` convert it for our own checks. While a test runs, `Annotations.supervisedFibers` returns the fibers recorded in the `fibers` annotation, other than the calling fiber, which helps when looking for fibers that a test forgot to join or interrupt.
