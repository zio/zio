---
id: passing-failed-tests 
title: "Passing Failed Tests"
---

The `failing` aspect makes a test that failed for any reason pass.

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("passing a failing test") {
  assertTrue(false)
} @@ TestAspect.failing
```

If the test passes this aspect will make it fail. The test dies with a `RuntimeException` whose message is `did not fail as expected`:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("failing a passing test") {
  assertTrue(true)
} @@ TestAspect.failing
```

It is also possible to pass a failing test on a specified failure. The `failing` aspect takes a predicate over the `TestFailure`. If the test fails and the predicate returns `true`, the test passes. If the predicate returns `false`, the failure is reported unchanged. If the test passes, it dies with the same `RuntimeException` as above:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("a test that will only pass on a specified failure") {
  ZIO.fail("Boom!").map(_ => assertTrue(true))
} @@ TestAspect.failing[String] {
  case TestFailure.Assertion(_, _) => false
  case TestFailure.Runtime(cause: Cause[String], _) => cause match {
    case Cause.Fail(value, _)
      if value == "Boom!" => true
    case _ => false
  }
}
```

With a predicate that rejects the failure, the test fails with the original error. For example, when the test above fails with `Boom!` but the predicate only accepts `Other`, the report is (abridged: the location lines are left out):

```
- a failure that the predicate rejects
  java.lang.String: Boom!
  ...
```
