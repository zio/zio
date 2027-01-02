---
id: test-hierarchies-and-organization
title: "Test Hierarchies and Organization"
---

A `Spec[R, E]` is the backbone of ZIO Test. All specs require an environment of type `R` and may potentially fail with an error of type `E`.

We can think of a spec as just a collection of tests. It is essentially a recursive data structure where every spec is just one individual test or a suite that itself can have multiple specs inside that each could be tests or sub suites. We can go down as far as we want in a recursive tree-like data structure.

## A Single Spec

The `test` constructor creates one single spec:

```scala mdoc:silent:nest
import zio.test._

val mySpec = test("true is true") {
  assertTrue(true)
}
```

Real tests that run some logic and return testing result are created mostly with `test` function. It expects two arguments, first one will be the label of test which will be used for visual reporting back to the user, and the body of the test which contains some testable logic specified about a target under the test.

The body of a test can have one of these types:

| Body type                | Example                                                        |
|--------------------------|----------------------------------------------------------------|
| `TestResult`             | `assertTrue(1 + 1 == 2)`                                       |
| `ZIO[R, E, TestResult]`  | `ZIO.succeed(1 + 1).map(n => assertTrue(n == 2))`              |
| `ZSTM[R, E, TestResult]` | `ZSTM.succeed(1 + 1).map(n => assertTrue(n == 2))`             |
| `Either[E, TestResult]`  | `Right(assertTrue(1 + 1 == 2))`                                |

The environment `R` and the error `E` of the body become the type parameters of the resulting `Spec[R, E]`.

## Collection of Multiple Specs

The `suite` creates a suite which contains other specs (tests or suites):

```scala mdoc:compile-only
import zio.test._

val mySuite =
  suite("A suite containing multiple tests")(
    test("the first test") {
      assertTrue(1 + 1 == 2)
    },
    test("the second test") {
      assertTrue(2 * 2 == 4)
    }
  )
```

Suites can contain other suites. We can have multiple suites and one big suite that will aggregate them all:

```scala mdoc:compile-only
import zio.test._

suite("int and string")(
  suite("int suite")(
    test("minus")(assertTrue(2 - 1 == 1)),
    test("plus")(assertTrue(1 + 1 == 2))
  ),
  suite("string suite")(
    test("concat")(assertTrue("a" + "b" == "ab")),
    test("length")(assertTrue("abc".length == 3))
  )
)
```

## Sharing a Value between Tests with `suiteAll`

The `suite` method takes the specs of the suite as its arguments, as in the following example:

```scala mdoc:compile-only
import zio.test._

object ExampleSpec extends ZIOSpecDefault {

  def spec =
    suite("some suite")(
      test("test 1") {
        val stuff = 1
        assertTrue(stuff == 1)
      },
      test("test 2") {
        val stuff = Some(1)
        assertTrue(stuff == Some(1))
      }
    )

}
```

But what if we wanted to have a suite of tests that work on a common value, e.g. the same `stuff`? ZIO provides the `suiteAll` method that helps us to share the same `stuff` between all tests. The `suiteAll` method is a member of `ZIOSpec`, so we can use it inside an object that extends `ZIOSpecDefault`, but it is not part of the `zio.test` package:

```scala mdoc:compile-only
import zio.test._

object ExampleSpec extends ZIOSpecDefault {

  def spec =
    suiteAll("some suite") {

      val stuff = "hello"

      test("test 1") {
        assertTrue(stuff.startsWith("h"))
      }

      val stuff2 = 5

      test("test 2") {
        assertTrue(stuff.length == stuff2)
      }
    }

}
```

The body of `suiteAll` is a block. Its statements that are specs (`Spec`), collections of specs (`Chunk[Spec]`) or effects that produce a `Chunk` of specs (`ZIO[R, E, Chunk[Spec]]`) become the specs of the suite, in the order they are written. All other statements, such as the `val` definitions above, stay in the block and are evaluated as they are written.

## Sharing the result of an effectful value between tests

As we saw in the previous section, the `suiteAll` method allows tests to work with common values. But what if the value is a result of some effect and we want to use it in several tests, without running the effect every time? Suites in `zio-test` can be effectual, so we can use this feature to share effectual values:

```scala mdoc:compile-only
import zio._
import zio.test._

object ExampleSpec extends ZIOSpecDefault {
  val spec =
    suite("some suite") {
      for {
        stuff <- ZIO.succeed("hello")
        stuff2 = 5
      } yield Chunk(

        test("test 1") {
          assertTrue(stuff.startsWith("h"))
        },

        test("test 2") {
          assertTrue(stuff.length == stuff2)
        }

      )
    }
}
```

The `suite` constructor accepts these arguments:

| Argument                                  | Description                                                              |
|-------------------------------------------|--------------------------------------------------------------------------|
| `Spec[R, E]`, one or more                 | The specs of the suite.                                                  |
| A collection of specs, as `List[Spec]`    | A `List`, `Chunk`, `Vector` or any other `Iterable` of specs.            |
| `ZIO[R, E, Iterable[Spec]]`               | An effect that produces the specs, as in the example above.              |
| `ZIO[R, E, Spec]`                         | An effect that produces one spec, such as another suite.                 |
| `ZSTM[R, E, Iterable[Spec]]`              | A transaction that produces the specs.                                   |

An effect that produces the specs does not run when we construct the spec. It runs when the suite is executed, in a scoped node of the spec, so the resources it acquires are released at the end of the suite. If the effect fails, the suite fails with its error and none of its tests run. The [JUnit 4 runner](junit-integration.md) runs such an effect twice.
