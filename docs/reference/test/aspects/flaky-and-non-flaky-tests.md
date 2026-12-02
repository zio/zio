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

Additionally, there is a `TestAspect.flaky` test aspect which retries a test until it succeeds.
