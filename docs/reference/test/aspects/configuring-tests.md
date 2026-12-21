---
id: configuring-tests 
title: "Configuring Tests"
---

To run cases, there are some [default configuration settings](../services/test-config.md) which are used by test runner, such as _repeats_, _retries_, _samples_ and _shrinks_. We can change these settings using test aspects:

| Setting   | Test aspect  | Default | Read by                                             |
|-----------|--------------|---------|-----------------------------------------------------|
| _repeats_ | `repeats(n)` | 100     | `nonFlaky`                                          |
| _retries_ | `retries(n)` | 100     | `flaky`                                             |
| _samples_ | `samples(n)` | 200     | `check` and `checkPar`                              |
| _shrinks_ | `shrinks(n)` | 1000    | the `check` functions, when they shrink a failure   |

An aspect sets a value for the aspects applied before it, so `repeats` and `retries` must come after `nonFlaky` and `flaky` in an `@@` chain.

## Number of Repeats

The `repeats(n: Int)` test aspect runs each test with the number of times to repeat tests to ensure they are stable set to the specified value. On its own it does nothing: it only sets the value that the `nonFlaky` test aspect reads. So we write `test @@ nonFlaky @@ repeats(5)`, with `repeats` after `nonFlaky`:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

test("repeating a test") {
  ZIO.attempt("Repeating a test to ensure its stability")
    .debug
    .map(_ => assertTrue(true))
} @@ TestAspect.nonFlaky @@ TestAspect.repeats(5)
```

## Number of Retries

The `retries(n: Int)` test aspect runs each test with the number of times to retry flaky tests set to the specified value. On its own it does nothing: it only sets the value that the `flaky` test aspect reads. So we write `test @@ flaky @@ retries(5)`, with `retries` after `flaky`.

## Number of Samples

The `samples(n: Int)` test aspect runs each test with the number of sufficient samples to check for a random variable set to the specified value.

The `check` and `checkPar` functions run their test on up to that many samples, and `check` stops at the first failure. The `checkN` and `checkAll` functions do not read this setting: `checkN` takes the number of samples as an argument, and `checkAll` runs its test on every value of the generators.

Let's change the number of default samples in the following example:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

test("customized number of samples") {
  for {
    ref <- Ref.make(0)
    _ <- check(Gen.int)(_ => assertZIO(ref.update(_ + 1))(Assertion.anything))
    value <- ref.get
  } yield assertTrue(value == 50)
} @@ TestAspect.samples(50)
```

## Maximum Number of Shrinks

The `shrinks(n: Int)` test aspect runs each test with the maximum number of shrinkings to minimize large failures set to the specified value.

When a `check` finds a failing sample, it tries to shrink the sample: it looks for a smaller value that still fails. This setting limits how much shrinking is done. With `shrinks(0)`, the failure is not shrunk and the first failing sample is reported:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

suite("shrinks")(
  test("default shrinking") {
    check(Gen.int(0, 1000))(n => assertTrue(n < 10))
  },
  test("without shrinking") {
    check(Gen.int(0, 1000))(n => assertTrue(n < 10))
  } @@ TestAspect.shrinks(0)
)
```

The output, abridged to the two failure reports, shows the shrunk value in the first test and the first failing sample in the second:

```
+ shrinks
  - default shrinking
    Test failed after 1 iteration with input: 10
    Original input before shrinking was: 775
    ✗ 10 was not less than 10
    n < 10
    n = 10

  - without shrinking
    Test failed after 1 iteration with input: 775
    ✗ 775 was not less than 10
    n < 10
    n = 775

0 tests passed. 2 tests failed. 0 tests ignored.
```

## Aspects for Each Sample

The `checks` test aspect applies a `ZIOAspect` to the effect that `check` runs for each generated sample, in all the checks of the test. The aspect has the type `TestAspect.CheckAspect`, a `ZIOAspect` from `TestResult` to `TestResult`. In the following example, the aspect prints a line after each sample is checked:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

val logSample: TestAspect.CheckAspect =
  new ZIOAspect[Nothing, Any, Nothing, Any, TestResult, TestResult] {
    def apply[R, E, A >: TestResult <: TestResult](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
      zio.tap(_ => ZIO.debug("checked one sample"))
  }

test("a check with an aspect for every sample") {
  check(Gen.int(0, 100)) { n =>
    ZIO.succeed(assertTrue(n >= 0))
  }
} @@ TestAspect.samples(3) @@ TestAspect.checks(logSample)
```

The output shows one line for each of the three samples:

```
checked one sample
checked one sample
checked one sample
+ a check with an aspect for every sample
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 608 ms
```

The `checksZIO` test aspect is the same, but it takes an effect that builds the aspect. The effect runs before each test, so the aspect can hold state that belongs to one test, such as a `Ref`. The aspect is composed with the check aspect that is already in effect.
