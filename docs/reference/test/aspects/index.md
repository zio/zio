---
id: index
title: "Introduction to Test Aspects"
sidebar_label: "Test Aspects"
---

import ThemedImage from '@theme/ThemedImage';

A `TestAspect` is an aspect that can be weaved into specs. We can think of an aspect as a polymorphic function, capable of transforming one test into another, possibly enlarging the environment or error type. We use them to change existing tests or even entire suites or specs that we have already created.

We can think of a test aspect as a Spec transformer. It takes one spec, transforms it, and produces another spec (`Spec => Spec`). Test aspects are applied to a test or suite using the `@@` operator:

```scala mdoc:invisible
val testAspect = zio.test.TestAspect.identity
```

```scala mdoc:compile-only
import zio.test.{test, _}

test("a single test") {
  ???
} @@ testAspect

suite("suite of multiple tests") {
  ???
} @@ testAspect
```

Test aspects encapsulate cross-cutting concerns and increase the modularity of our tests. So we can focus on the primary concerns of our tests and at the end of the day, we can apply required aspects to our tests.

The great thing about test aspects is that they are very composable. So we can chain them one after another. We can even have test aspects that modify other test aspects.

Let's say we have the following test:

```scala mdoc:compile-only
import zio.test._

test("test") {
  assertTrue(true)
}
```

We can pass this test to whatever test aspect we want. For example, to run this test only on the JVM and repeat it five times, we can write the test as below:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

repeat(Schedule.recurs(5))(
  jvmOnly(
    test("test") {
      assertTrue(true)
    }
  )
)
```

To compose the aspects, we have a very nice `@@` syntax, which helps us to write tests concisely. So the previous example can be written as follows:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

test("test") {
  assertTrue(true)
} @@ jvmOnly @@ repeat(Schedule.recurs(5))
```

When composing test aspects, **the order of test aspects is important**. So if we change the order, their behavior may change. In `test @@ a @@ b`, the aspect `a` is applied first, so it wraps the test most closely, and then `b` is applied to the result. An aspect that sets a configuration value, such as `repeats` or `retries`, only affects the aspects applied before it, so it must come after the aspect that reads the value.

<ThemedImage
  alt="test @@ a @@ b is the same as b(a(test)): a is applied first and wraps the test most closely, then b wraps the result. A setting that b makes reaches a and the test; a setting that a makes reaches only the test. So an aspect that sets a value, such as repeats or retries, must come after the aspect that reads it, such as nonFlaky. Exception: of several sequential, parallel or executionStrategy aspects, the first one applied wins. success only sees tests that the aspects inside it ignored, so it must come after ignore."
  sources={{
    light: '/img/test-aspect-order-light.svg',
    dark: '/img/test-aspect-order-dark.svg',
  }}
/>

`test @@ a @@ b` is `b(a(test))`: a setting reaches only the aspects and the test inside it.

For example, the following test runs three times: the first run, and two repeats. `repeats(2)` is applied after `nonFlaky`, so `nonFlaky` reads the value 2:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

suite("suite")(
  test("A") {
    ZIO.debug("executing test")
      .map(_ => assertTrue(true))
  },
) @@ nonFlaky @@ repeats(2)
```

The output:

```
+ suite
executing test
executing test
executing test
  + A - repeated: 2
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 557 ms
```

But in the following test, `nonFlaky` is applied after `repeats(2)`, so it reads the default of 100 repeats. The test runs 101 times: the first run, and 100 repeats:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

suite("suite")(
  test("A") {
    ZIO.debug("executing test")
      .map(_ => assertTrue(true))
  },
) @@ repeats(2) @@ nonFlaky
```

The output:

```
+ suite
executing test
executing test
executing test
...
executing test
  + A - repeated: 100
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 665 ms
```

The two orders side by side:

<ThemedImage
  alt="In test @@ nonFlaky @@ repeats(2), repeats(2) is the outer aspect: it sets TestConfig.repeats to 2 for everything inside it, nonFlaky inside it reads 2 when the test runs, and the test runs 3 times: the first run and 2 repeats. In test @@ repeats(2) @@ nonFlaky, nonFlaky is the outer aspect: it reads TestConfig.repeats outside repeats(2), gets the default 100, and the test runs 101 times; repeats(2) sets the value only for the test body, where nothing reads it."
  sources={{
    light: '/img/test-aspect-order-example-light.svg',
    dark: '/img/test-aspect-order-example-dark.svg',
  }}
/>

`repeats(2)` reaches `nonFlaky` only when it is written after `nonFlaky`, because then it wraps it.

## Examples

So let's say we have a challenge that we need to run a test, and we want to make sure there is no flaky on the JVM, and then we want to make sure it doesn't take more than 60 seconds:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

test("a test with two aspects composed together") {
  ???
} @@ jvm(nonFlaky) @@ timeout(60.seconds)
```

This is another example of a test suite showing the use of aspects to modify test behavior:

```scala mdoc:compile-only
import zio.test._
import zio.{test => _, _}
import zio.test.TestAspect._
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object MySpec extends ZIOSpecDefault {
  // Counts how often the flaky test runs. It lives outside the test, so the
  // aspects do not reset it between runs.
  private val attempts = new AtomicInteger(0)

  def spec = suite("A Suite")(
    test("A passing test") {
      assertTrue(true)
    },
    test("A passing test run for JVM only") {
      assertTrue(true)
    } @@ jvmOnly, // @@ jvmOnly only runs tests on the JVM
    test("A passing test run for JS only") {
      assertTrue(true)
    } @@ jsOnly, // @@ jsOnly only runs tests on Scala.js
    test("A passing test with a timeout") {
      assertTrue(true)
    } @@ timeout(10.seconds), // @@ timeout will fail a test that doesn't pass within the specified time
    test("A failing test... that passes") {
      assertTrue(false)
    } @@ failing, // @@ failing turns a failing test into a passing test
    test("A ignored test") {
      assertTrue(false)
    } @@ ignore, // @@ ignore marks test as ignored
    test("A test using a live service instead of the test service") {
      for {
        start <- Clock.currentTime(TimeUnit.MILLISECONDS)
        _     <- ZIO.sleep(100.millis)
        end   <- Clock.currentTime(TimeUnit.MILLISECONDS)
      } yield assertTrue(end - start >= 100)
    } @@ withLiveClock, // @@ withLiveClock uses the live Clock service from the ZIO runtime in the test
    test("A flaky test that only works on the JVM and fails on its first two runs; let's compose some aspects!") {
      ZIO.succeed(attempts.incrementAndGet()).map(n => assertTrue(n > 2))
    } @@ jvmOnly           // only run on the JVM
      @@ eventually        // @@ eventually retries a test, without any limit, until it succeeds
      @@ timeout(5.seconds) // it's a good idea to compose `eventually` with `timeout`, or the test may never end
  ) @@ timeout(60.seconds) // apply a 60-second timeout to each test of the suite
}
```

## Writing Your Own Aspects

The type of a test aspect is `TestAspect[LowerR, UpperR, LowerE, UpperE]`. It accepts the specs whose environment `R` satisfies `LowerR <: R <: UpperR` and whose error type `E` satisfies `LowerE <: E <: UpperE`. Two aliases cover the common cases:

- `TestAspectPoly` is `TestAspect[Nothing, Any, Nothing, Any]`: an aspect that works with every spec.
- `TestAspectAtLeastR[R]` is `TestAspect[Nothing, R, Nothing, Any]`: an aspect that needs at least `R` in the environment, and works with every error type.

The aspects that change each test are built from a function over the effect of one test, which has the type `ZIO[R, TestFailure[E], TestSuccess]`. There are three ways to write one:

- `TestAspect.aspect` takes such a function and makes a monomorphic aspect, which works only with the environment and error type we choose.
- `TestAspect.PerTest` is the abstract class behind the built-in per-test aspects. We extend it and implement `perTest`, which gives us full control over the types. `TestAspect.PerTest.Poly` is the alias for an aspect that works with every spec, and `TestAspect.PerTest.AtLeastR[R]` for one that needs at least `R`.
- `TestAspect.fromZIOAspect` turns a `ZIOAspect` into a test aspect that applies it to each test.

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

object OwnAspectsSpec extends ZIOSpecDefault {

  // a monomorphic aspect: it works with specs that have no environment and no errors
  val announce: TestAspect[Any, Any, Nothing, Nothing] =
    TestAspect.aspect[Any, Nothing](test => ZIO.debug("a test starts") *> test)

  // a polymorphic aspect: it works with every spec
  val announcePoly: TestAspectPoly =
    new TestAspect.PerTest.Poly {
      def perTest[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        ZIO.debug("a polymorphic test starts") *> test
    }

  def spec = suite("own aspects")(
    test("a test with a monomorphic aspect") {
      assertCompletes
    } @@ announce,
    test("a test with a polymorphic aspect") {
      assertCompletes
    } @@ announcePoly
  ) @@ TestAspect.sequential
}
```

The output:

```
+ own aspects
a test starts
  + a test with a monomorphic aspect
a polymorphic test starts
  + a test with a polymorphic aspect
2 tests passed. 0 tests failed. 0 tests ignored.
```

The next test aspect applies a `ZIOAspect` to each test. The `ZIOAspect.retry` aspect retries an effect on failure, so the test below runs again after each of its first two failures:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import java.util.concurrent.atomic.AtomicInteger

val attempts = new AtomicInteger(0)

val retryTwice: TestAspectPoly =
  TestAspect.fromZIOAspect(ZIOAspect.retry(Schedule.recurs(2)))

test("a test that passes on its third run") {
  ZIO.suspendSucceed {
    val n = attempts.incrementAndGet()
    ZIO.debug(s"attempt $n").as(assertTrue(n >= 3))
  }
} @@ retryTwice
```

## Composing Aspects

Aspects compose like specs do. The `@@` operator, `>>>` and `andThen` between two aspects build a new aspect that applies the left one first and then the right one, the same as in `test @@ a @@ b`. The `TestAspect.identity` aspect returns a spec unchanged, and it is the neutral element of the composition. We can apply an aspect to a spec with `@@`, or call the aspect like a function, which is the same as `aspect.all(spec)`:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

val stable: TestAspectPoly =
  TestAspect.flaky @@ TestAspect.timeout(30.seconds)

suite("stable tests")(
  test("a test with the composed aspect") {
    assertCompletes
  } @@ stable,
  stable(test("a test that the aspect is applied to as a function") {
    assertCompletes
  })
)
```
