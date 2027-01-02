---
id: spec
title: "Spec"
---

## Constructors

Most of the time we create a spec with the `test` and `suite` constructors, which are described in [Test Hierarchies and Organization](test-hierarchies-and-organization.md). A `Spec` is built from five kinds of nodes, and the `Spec` companion object has a constructor for each of them besides `test`:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

val first: Spec[Any, Nothing] =
  test("first")(assertTrue(1 + 1 == 2))

val second: Spec[Any, Nothing] =
  test("second")(assertTrue(2 + 2 == 4))

// `+` puts two specs next to each other, as `suite` does without a label
val both: Spec[Any, Nothing] = first + second

// `Spec.empty` has no tests
val nothing: Spec[Any, Nothing] = Spec.empty

// `Spec.labeled` gives a spec a label, as `suite` does for its specs
val labeled: Spec[Any, Nothing] = Spec.labeled("a labeled spec", both)

// `Spec.multiple` combines a chunk of specs
val multiple: Spec[Any, Nothing] = Spec.multiple(Chunk(first, second))

// `Spec.exec` sets the execution strategy of the tests in a spec
val sequential: Spec[Any, Nothing] = Spec.exec(ExecutionStrategy.Sequential, multiple)

// `Spec.scoped` builds a spec with an effect that can use a `Scope`
val scoped: Spec[Any, Nothing] =
  Spec.scoped[Any](ZIO.succeed(multiple))
```

## Dependencies on Other Services

Just like the `ZIO` data type, the `Spec` requires an environment of type `R`. When we write tests, we might need to access a service through the environment. `R` lists the services that the tests need: any user-defined services, plus the services of `TestEnvironment` (`Annotations`, `Live`, `Sized` and `TestConfig`) and `Scope`. The standard services (`Clock`, `Console`, `Random` and `System`) and the test services `TestClock`, `TestConsole`, `TestRandom` and `TestSystem` are always available in a test without appearing in `R`.

## Using Standard Test Services

All standard test services are located at the `zio.test` package. They are test implementation of standard ZIO services. The use of these test services enables us to test functionality that depends on printing to or reading from a console, randomness, timings, and, also the system properties.

Let's see how we can test the `sayHello` function, which uses the `Console` service:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.Assertion._

import java.io.IOException

def sayHello: ZIO[Any, IOException, Unit] =
  Console.printLine("Hello, World!")

suite("HelloWorldSpec")(
  test("sayHello correctly displays output") {
    for {
      _      <- sayHello
      output <- TestConsole.output
    } yield assertTrue(output == Vector("Hello, World!\n"))
  }
)
```

There is a separate section in the documentation pages that covers [all built-in test services](services/index.md).

## Providing Layers

A test or a suite of tests can be provided with any dependencies in a similar way to how a ZIO data type can. The `Spec` data type has these methods for it:

| Method                                | Description                                                                                       |
|---------------------------------------|---------------------------------------------------------------------------------------------------|
| `provide(layers*)`                    | Builds the whole environment from the layers, checked at compile time. Returns a `Spec[Any, E]`. |
| `provideSome[R0](layers*)`            | Provides part of the environment and leaves `R0`, checked at compile time.                       |
| `provideLayer(layer)`                 | Provides the environment with one layer that produces all of it.                                  |
| `provideSomeLayer[R0](layer)`         | Provides part of the environment with one layer and leaves `R0`.                                  |
| `provideEnvironment(env)`             | Provides the environment as a `ZEnvironment` value.                                               |
| `provideSomeEnvironment[R0](f)`       | Builds the environment from a smaller `ZEnvironment[R0]` with a function.                         |
| `updateService[M](f)`                 | Updates one service in the environment of every test.                                             |
| `updateServiceAt[Service](key)(f)`    | Updates a service stored in a `Map[Key, Service]` in the environment.                             |

On Scala 3 there is also `provideSomeAuto`, which leaves the part of the environment it cannot build. In the example, the tests need a `Database` and a `Cache`:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

trait Database
trait Cache

val databaseLayer: ULayer[Database] = ZLayer.succeed(new Database {})
val cacheLayer: ULayer[Cache]       = ZLayer.succeed(new Cache {})

val spec: Spec[Database with Cache, Nothing] =
  test("needs both services") {
    ZIO.service[Database].zip(ZIO.service[Cache]).as(assertCompletes)
  }

val provided: Spec[Any, Nothing]      = spec.provide(databaseLayer, cacheLayer)
val partly: Spec[Database, Nothing]   = spec.provideSome[Database](cacheLayer)
val byLayer: Spec[Any, Nothing]       = spec.provideLayer(databaseLayer ++ cacheLayer)
```

The layers are built once for each test, so the tests do not share their services. To share a layer between the tests, use the methods that end with `Shared`, which are described in [Sharing Layers within the Same File](sharing-layers-within-the-same-file.md).

## Sharing Layers Between Multiple Specs

ZIO Test has the ability to share layers between multiple specs. This is useful when we want to have some common services available for all tests. We have two ways to do this:

1. Using `Spec#provideXYZShared` methods, which is useful to share layers between multiple specs that are residing in the same file.
2. Using the `bootstrap` layer, which is useful to share layers between multiple specs that are residing in different files.

## Operations

In ZIO Test, specs are just values like other data types in ZIO. So we can filter, map or manipulate these data types. In this section, we are going to learn some of the most important operations on the `Spec` data type:

### Filtering and Transforming

These methods return a new spec. The filters return an `Option`, which is `None` when no test is left and the spec has no scoped node (a node that acquires resources, such as one created by `provideLayerShared`):

```scala mdoc:compile-only
import zio.test.{test, _}
import zio.test.TestAspect._

val spec: Spec[Any, Nothing] =
  suite("calculator")(
    test("add")(assertTrue(1 + 1 == 2)) @@ tag("fast"),
    test("divide")(assertTrue(4 / 2 == 2)) @@ tag("slow")
  )

// keep the specs whose label satisfies the predicate
val addOnly: Option[Spec[Any, Nothing]] = spec.filterLabels(_ == "add")

// keep the tests with a tag, or without one
val fast: Option[Spec[Any, Nothing]]    = spec.filterTags(_ == "fast")
val notSlow: Option[Spec[Any, Nothing]] = spec.filterNotTags(_ == "slow")

// change every label
val upper: Spec[Any, Nothing] = spec.mapLabel(_.toUpperCase)
```

`filterAnnotations` keeps the tests by one of their annotations, `mapError` changes the error type of the spec, and `annotate` and `annotated` add annotations to the tests. These methods are the ones the `-t`, `-tags` and `-ignore-tags` [command-line arguments](running-tests.md#command-line-arguments) use.

### Running Specs Conditionally

`Spec#when` runs the spec only if a condition is `true`, and `Spec#whenZIO` takes an effect that produces the condition. The condition is evaluated for each test:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

val spec: Spec[Any, Nothing] =
  suite("only on Linux")(
    test("uses /proc")(assertCompletes)
  ).when(java.lang.System.getProperty("os.name") == "Linux")

val spec2: Spec[Any, Nothing] =
  suite("when the effect says so")(
    test("a test")(assertCompletes)
  ).whenZIO(ZIO.succeed(false))
```

When the condition is `false`, the tests are reported as ignored. A suite that has a shared layer, as `provideLayerShared` creates, is replaced by an empty spec without acquiring its layer, so its tests do not appear in the report at all. See [Conditional Aspects](aspects/conditional-aspects.md) for the test aspects that make a test depend on the environment.

### Traversing a Spec

To write our own runner or report, `Spec#foldScoped` folds a spec bottom-up with an effectful function that receives each node with its children already folded, and `Spec#foreachExec` runs every test and maps each result with one function for failures and another for successes, keeping the shape of the spec. `Spec#foreach` is `Spec#foreachExec` with sequential execution as the default. Most specs never need them, since ZIO Test runs specs on its own.

## What a Test Body Can Be

`test` accepts a body that is a `TestResult`, a `ZIO` or `ZSTM` effect that produces one, or an `Either` whose `Right` holds one. The implicit `TestConstructor` instances decide this, and also the environment and error type of the resulting spec. In the same way, `SuiteConstructor` lets `suite` take specs, collections of specs, or effects that produce one spec or a collection of specs, and `CheckConstructor` lets the function passed to `check` and its variants return a `TestResult`, an effect or an `Either`. We do not use these type classes directly; they appear in compiler messages when a body has a type that none of them accepts:

```scala mdoc:compile-only
import zio._
import zio.stm._
import zio.test.{test, _}

val pure: Spec[Any, Nothing]        = test("pure")(assertTrue(1 + 1 == 2))
val effect: Spec[Any, Nothing]      = test("effect")(ZIO.succeed(assertTrue(true)))
val transaction: Spec[Any, Nothing] = test("stm")(TRef.make(1).flatMap(_.get).map(n => assertTrue(n == 1)))
val either: Spec[Any, String]       = test("either")(Right(assertTrue(true)): Either[String, TestResult])
```

## Spec Base Classes

A spec object extends `ZIOSpecDefault`, or `ZIOSpec[R]` when it builds a shared environment `R` in its `bootstrap` layer, as described in [Sharing Layers Between Multiple Files](sharing-layers-between-multiple-files.md). Both extend `ZIOSpecAbstract`, the base class that ZIO Test runs. It holds the `spec`, the `bootstrap` layer that builds its `Environment`, and the `aspects` applied to the whole spec. `ZIOSpecAbstract` is a `ZIOApp`, so a spec object also runs as a main program: `ZIOSpecAbstract#run` reads the test arguments from the command line, runs the spec, and succeeds with the summary of the run, or fails when a test fails so that the program exits with a non-zero code. A method that accepts any spec object, such as one that combines several, takes a `ZIOSpecAbstract`.

## Spec-Level Aspects

A spec object can also declare test aspects that apply to the whole spec, by overriding `aspects`. The default is `timeoutWarning(60.seconds)`. Two spec objects can be combined with `<>` into one that runs both specs, each with its own `aspects`, in an environment that is built from both `bootstrap` layers. See [Aspects for the Whole Spec](aspects/timing-out-tests.md#aspects-for-the-whole-spec).
