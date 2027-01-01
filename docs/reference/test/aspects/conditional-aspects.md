---
id: conditional
title: "Conditional Aspects"
---

When we apply a conditional aspect, it will run the spec only if the specified predicate is satisfied.

The aspects for environment variables are:

- **`ifEnv`** — Only runs a test if the specified environment variable satisfies the specified assertion.
- **`ifEnvSet`** — Only runs a test if the specified environment variable is set.
- **`ifEnvNotSet`** — Only runs a test if the specified environment variable is not set.
- **`ifEnvOption`** — Only runs a test if the optional value of the specified environment variable satisfies the specified assertion, which takes an `Option[String]`. Unlike `ifEnv`, its assertion also sees the case where the variable is not set.

The aspects for Java properties have the same shape:

- **`ifProp`** — Only runs a test if the specified Java property satisfies the specified assertion.
- **`ifPropSet`** — Only runs a test if the specified Java property is set.
- **`ifPropNotSet`** — Only runs a test if the specified Java property is not set.
- **`ifPropOption`** — Only runs a test if the optional value of the specified Java property satisfies the specified assertion, which takes an `Option[String]`.

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

test("a test that will run if the product is deployed in the testing environment") {
  ???
} @@ ifEnv("ENV")(_ == "testing")

test("a test that will run if the java.io.tmpdir property is available") {
  ???
} @@ ifPropSet("java.io.tmpdir")
```

## Live System and Ignored Tests

These aspects read the environment variables and Java properties from the live `System`, not from the `TestSystem` service. So `TestSystem.putEnv` and `TestSystem.putProperty` have no effect on them.

When the condition does not hold, the aspect behaves like [`ignore`](ignoring-tests.md): the tests are reported as ignored. If the variable or property is not set, `ifEnv` and `ifProp` ignore the tests as well. A part of the spec that acquires resources, such as one built with `provideLayerShared`, is dropped without acquiring them, and its tests are not reported.

Here is a suite that uses the aspects, and its output when the `ENV` variable is not set:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

suite("conditional tests")(
  test("runs only in the testing environment") {
    assertCompletes
  } @@ TestAspect.ifEnv("ENV")(_ == "testing"),
  test("runs if the java.io.tmpdir property is set") {
    assertCompletes
  } @@ TestAspect.ifPropSet("java.io.tmpdir"),
  test("runs if the ENV variable is not set") {
    assertCompletes
  } @@ TestAspect.ifEnvNotSet("ENV"),
  test("runs unless the product is deployed in production") {
    assertCompletes
  } @@ TestAspect.ifEnvOption("ENV")(_.forall(_ != "production"))
)
```

```
+ conditional tests
  - runs only in the testing environment - ignored: 1
  + runs if the java.io.tmpdir property is set
  + runs unless the product is deployed in production
  + runs if the ENV variable is not set
3 tests passed. 0 tests failed. 1 tests ignored.

Executed in 389 ms
```
