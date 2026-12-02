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
