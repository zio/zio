---
id: before-after-around
title: "Before, After, and Around Test Aspects"
sidebar_label: "Before, After, and Around"
---

We can run an effect _before_, _after_, or _around_ every test:
- `TestAspect.before`
- `TestAspect.after`
- `TestAspect.afterFailure`
- `TestAspect.afterSuccess`
- `TestAspect.around`

```scala mdoc:invisible
import zio._
def deleteDir(dir: Option[String]): Task[Unit] = ZIO.attempt{
  val _ = dir
}
```

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }

test("before and after") {
  for {
    tmp <- System.env("TEMP_DIR")
  } yield assertTrue(tmp.contains("/tmp/test"))
} @@ TestAspect.before(
  TestSystem.putEnv("TEMP_DIR", s"/tmp/test")
) @@ TestAspect.after(
  System.env("TEMP_DIR").flatMap(deleteDir)
)
```

The `TestAspect.aroundTest` evaluates every test inside a scope. For each test, the `scoped` effect we give it runs first and returns a function. The test runs, and then the function is applied to the test's success, which gives the final result. The resources that the `scoped` effect acquires are released after the test and the function have run.

There are also `TestAspect.beforeAll`, `TestAspect.afterAll`, `TestAspect.afterAllFailure`, `TestAspect.afterAllSuccess`, and `TestAspect.aroundAll` variants.

Using `TestAspect.aroundWith` and `TestAspect.aroundAllWith` we can evaluate every test or all test between two given effects, `before` and `after`, where the result of the `before` effect can be used in the `after` effect.

## What Happens When an Effect Fails

The effects we pass to these aspects can fail, and the aspects treat such a failure in different ways:

| Aspect                                                      | When the effect fails                                                                                                  |
|-------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------|
| `before`                                                    | The test fails without running.                                                                                        |
| `after`                                                     | The effect runs after the test, whether the test passes or fails. If the test passed and the effect fails, the test fails with the error of the effect. If the test had already failed, the error of the test is reported. |
| `afterSuccess`                                              | The effect runs only after a passing test. If it fails, the test fails.                                                |
| `afterFailure`                                              | The effect runs only after a failed test. If it fails, the test fails with the error of the effect instead of its own error. |
| `around`, `aroundWith`                                      | If the `before` effect fails, the test fails without running. The `after` effect cannot fail, and it always runs.      |
| `beforeAll`, `aroundAll`, `aroundAllWith`                   | None of the tests run, and the error is reported once, as a failure of the spec, not as a failure of each test.        |

The effects of `afterAll`, `afterAllFailure` and `afterAllSuccess` cannot fail: their type has no error channel.

## Running an Effect Once for All Tests

The `beforeAll` and `afterAll` aspects run an effect a single time, before the first test and after the last one of the spec they are applied to. They are useful for expensive set-up and tear-down, such as creating and dropping a database schema:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

suite("database tests")(
  test("inserting a row") {
    ZIO.debug("inserting a row").as(assertCompletes)
  },
  test("selecting a row") {
    ZIO.debug("selecting a row").as(assertCompletes)
  }
) @@ TestAspect.sequential @@
  TestAspect.beforeAll(ZIO.debug("creating the schema")) @@
  TestAspect.afterAll(ZIO.debug("dropping the schema"))
```

The tests run one after the other because of `TestAspect.sequential`, so the output is (the `Executed in` line is left out):

```
creating the schema
+ database tests
inserting a row
  + inserting a row
selecting a row
  + selecting a row
dropping the schema
2 tests passed. 0 tests failed. 0 tests ignored.
```

:::caution
Each test has its own copy of the test services, such as `TestSystem`, `TestClock` and `TestConsole`. A change that `beforeAll` makes to one of them, for example `TestSystem.putEnv`, does not reach the tests. Use `TestAspect.before` for such a change. To share the result of an expensive set-up, such as the port of a container, use a [shared layer](../sharing-layers-within-the-same-file.md) instead of an environment variable.
:::

`afterAllFailure` runs its effect after all tests, but only if at least one test failed. `afterAllSuccess` runs its effect after all tests, but only if no test failed. For example, we can keep the data for inspection when a test fails:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

suite("database tests")(
  test("selecting a row") {
    ZIO.debug("selecting a row").as(assertCompletes)
  }
) @@ TestAspect.beforeAll(ZIO.debug("creating the schema")) @@
  TestAspect.afterAllSuccess(ZIO.debug("dropping the schema"))
```

## Checking a Post-condition

The `TestAspect.verify` aspect takes an effect that produces a `TestResult` and runs it after each test. The condition is checked only after a test passes, and the test fails if the condition does not hold. For example, we can require that a test prints nothing to the console:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("a quiet test") {
  ZIO.succeed(assertCompletes)
} @@ TestAspect.verify(TestConsole.output.map(output => assertTrue(output.isEmpty)))
```

## Providing Layers

The `TestAspect.fromLayer` and `TestAspect.fromLayerShared` aspects provide the tests with a layer that does not produce any services, such as a layer that only performs a side effect and releases it at the end. They differ in how often the layer is built:

- `fromLayer` builds the layer once for each test.
- `fromLayerShared` builds the layer once and shares it between the tests of the spec.

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

val schema: ZLayer[Any, Nothing, Unit] =
  ZLayer.scoped {
    ZIO.acquireRelease(ZIO.debug("creating the schema"))(_ => ZIO.debug("dropping the schema"))
  }

suite("database tests")(
  test("inserting a row") {
    ZIO.debug("inserting a row").as(assertCompletes)
  },
  test("selecting a row") {
    ZIO.debug("selecting a row").as(assertCompletes)
  }
) @@ TestAspect.sequential @@ TestAspect.fromLayerShared(schema)
```

The output is as follows. With `fromLayer`, the schema would be created and dropped around each of the two tests:

```
+ database tests
creating the schema
inserting a row
  + inserting a row
selecting a row
  + selecting a row
dropping the schema
2 tests passed. 0 tests failed. 0 tests ignored.
```
