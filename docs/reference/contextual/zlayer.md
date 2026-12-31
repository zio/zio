---
id: "zlayer"
title: "ZLayer"
description: "ZLayer provides composable recipes for constructing services with type-safe dependency management and asynchronous resource handling."
keywords:
  - "Layer Composition"
  - "Service Construction"
  - "Dependency Management"
  - "Resource Management"
  - "Asynchronous Construction"
  - "ZLayer Combinators"
---

import ThemedImage from '@theme/ThemedImage';

A `ZLayer[-RIn, +E, +ROut]` describes a layer of an application: every layer in an application requires some services as input `RIn` and produces some services as the output `ROut`.

We can think of a layer as mental model of an asynchronous function from `RIn` to the `Either[E, ROut]`:

```scala
type ZLayer[-RIn, +E, +ROut] = RIn => async Either[E, ROut]
```

For example, a `ZLayer[Socket & Persistence, Throwable, Database]` can be thought of as a function that map `Socket` and `Persistence` services into `Database` service:

```scala
(Socket, Persistence) => Database
```

So we can say that the `Database` service has two dependencies: `Socket` and `Persistence` services.

In some cases, a `ZLayer` may not have any dependencies or requirements from the environment. In this case, we can specify `Any` for the `RIn` type parameter. ZIO also defines type aliases for common combinations: [`ULayer`](ulayer.md) needs no input and cannot fail, [`Layer`](layer.md) needs no input and may fail with `E`, [`TaskLayer`](task-layer.md) needs no input and may fail with a `Throwable`, [`URLayer`](urlayer.md) needs `RIn` and cannot fail, and [`RLayer`](rlayer.md) needs `RIn` and may fail with a `Throwable`.

ZLayers are:

1. **Recipes for Creating Services** — They describe how to create services from given dependencies. For example, the `ZLayer[Socket & Database, Throwable, UserRepo]` is a recipe for building a service that requires `Socket` and `Database` service, and it produces a `UserRepo` service.

2. **An Alternative to Constructors** — We can think of `ZLayer` as a more powerful version of a constructor, it is an alternative way to represent a constructor. Like a constructor, it allows us to build the `ROut` service in terms of its dependencies (`RIn`).

3. **Composable** — Because of their excellent **composition properties**, layers are the idiomatic way in ZIO to create services that depend on other services. We can define layers that are relying on each other.

4. **Effectful and Resourceful** — The construction of ZIO layers can be effectful and resourceful. They can be acquired effectfully and safely released when the services are done being utilized or even in case of failure, interruption, or defects in the application.

   For example, to create a recipe for a `Database` service, we should describe how the `Database` will be initialized using an acquisition action. In addition, it may contain information about how the `Database` releases its connection pools.

5. **Asynchronous** — Unlike class constructors which are blocking, `ZLayer` is fully asynchronous and non-blocking. Note that in non-blocking applications we typically want to avoid creating something that is blocking inside its constructor.

   For example, when we are constructing some sort of Kafka streaming service, we might want to connect to the Kafka cluster in the constructor of our service, which takes some time. Blocking inside a class constructor would hold a thread for that whole time, while a layer can connect asynchronously.

6. **Parallelism** — ZIO layers can be acquired in parallel, unlike class constructors, which do not support parallelism. Layers composed horizontally, with `++` or side by side in `ZIO#provide`, are built in parallel; a layer that needs another layer's output is built after it. This reduces the initialization time of ZIO applications with a large number of independent dependencies.

   A layer may also take time to build, because `ZLayer` has the full power of the `ZIO` data type. Wrap blocking calls in `ZIO.attemptBlocking` so that they run on ZIO's blocking thread pool instead of holding one of its async threads.

7. **Resilient** — Layer construction can be resilient. So if the acquiring phase fails, we can have a schedule to retry the acquiring stage. This helps us write apps that are error-proof and respond appropriately to failures.

Let's see how we can create a layer:

## Creation

There are four main ways to create a ZLayer:
1. `ZLayer.succeed` for creating layers from simple values.
2. `ZLayer.scoped` for creating layers with _for comprehension_ style from resourceful effects.
3. `ZLayer.apply`/`ZLayer.fromZIO` for creating layers with _for comprehension_ style from effectual but not resourceful effects.
4. `ZLayer.fromFunction` for creating layers that are neither effectual nor resourceful.

Now let's look at each of these methods.

### From a Simple Value or an Existing Service

With `ZLayer.succeed` we can construct a `ZLayer` from a value. It returns a `ULayer[A]` value, which represents a layer of an application that has a service of type `A`:

```scala
object ZLayer {
  def succeed[A: Tag](a: => A): ULayer[A]
}
```

The value is a by-name parameter: it is evaluated each time the layer is built, so two `ZIO#provide` calls with the same `ZLayer.succeed(new Counter)` layer get two different counters.

Using `ZLayer.succeed` we can create a layer containing _simple value_ or a _service_:

1. To create a layer from a _simple value_:

```scala mdoc:compile-only
import zio._

case class AppConfig(host: String, port: Int)

val configLayer: ULayer[AppConfig] = ZLayer.succeed(AppConfig("localhost", 8080))
```

In the example above, we created a `configLayer` that provides us an instance of `AppConfig`.

2. To create a layer from an _existing service_:

```scala mdoc:compile-only
import zio._

trait EmailService {
  def send(email: String, content: String): UIO[Unit]
}

object EmailService {
  val layer: ZLayer[Any, Nothing, EmailService] = 
    ZLayer.succeed( 
      new EmailService {
        override def send(email: String, content: String): UIO[Unit] = ???
      }
    )
}
```

### From Non-resourceful Effects

This is the for-comprehension way of creating a ZIO service using `ZLayer.apply`:

```scala mdoc:compile-only
import zio._

trait A
trait B
trait C
case class CLive(a: A, b: B) extends C

object CLive {
  val layer: ZLayer[A & B, Nothing, C] =
    ZLayer {
      for {
        a <- ZIO.service[A]
        b <- ZIO.service[B]
      } yield CLive(a, b)
    }
}
```

### Avoiding Resources That Outlive Their Intended Scope

A layer built with `ZLayer.scoped` releases its resources when the layer is released, which is when the effect it was provided to completes. `ZLayer.apply`/`ZLayer.fromZIO` accept any `ZIO[R, E, A]`, including an effect whose `R` contains `Scope`, so a resourceful effect can end up in them by mistake. The layer then does not manage the resource: the `Scope` requirement surfaces in the layer's own `RIn`, and the resource lives as long as whichever `Scope` the caller supplies.

#### Passing a Resourceful Effect to `ZLayer.fromZIO`

For example, suppose we build a `Connection` using `ZIO.acquireRelease`, which produces a `ZIO[Scope, E, A]`, and pass it directly to `ZLayer.fromZIO`:

```scala mdoc:compile-only
import zio._

trait Connection {
  def close: UIO[Unit]
}

object Connection {
  def open: ZIO[Any, Throwable, Connection] = ???
}

val acquireConnection: ZIO[Scope, Throwable, Connection] =
  ZIO.acquireRelease(Connection.open)(_.close)

val outlivingLayer: ZLayer[Scope, Throwable, Connection] =
  ZLayer.fromZIO(acquireConnection)
```

This compiles, and `outlivingLayer` ends up with type `ZLayer[Scope, Throwable, Connection]`. The connection is released when the supplied `Scope` closes, not when the layer is released. When that `Scope` belongs to an enclosing `ZIO.scoped` block, the connection stays open after the program that uses it has finished:

```scala mdoc:compile-only
import zio._

trait Connection {
  def close: UIO[Unit]
}

object Connection {
  def open: ZIO[Any, Throwable, Connection] = ???
}

val acquireConnection: ZIO[Scope, Throwable, Connection] =
  ZIO.acquireRelease(Connection.open)(_.close)

val outlivingLayer: ZLayer[Scope, Throwable, Connection] =
  ZLayer.fromZIO(acquireConnection)

val program: ZIO[Connection, Throwable, Unit] = ZIO.unit

val otherWork: ZIO[Any, Throwable, Unit] = ZIO.unit

val runnable: ZIO[Any, Throwable, Unit] =
  ZIO.scoped {
    program.provideSome[Scope](outlivingLayer) *> otherWork
  }
```

Here the connection stays open while `otherWork` runs and closes only when `ZIO.scoped` ends. To tie the connection to the layer instead, build the layer with `ZLayer.scoped` rather than `ZLayer.fromZIO`. `ZLayer.scoped` consumes the `Scope` internally and releases the resource when the layer is released:

```scala mdoc:compile-only
import zio._

trait Connection {
  def close: UIO[Unit]
}

object Connection {
  def open: ZIO[Any, Throwable, Connection] = ???
}

val connectionLayer: ZLayer[Any, Throwable, Connection] =
  ZLayer.scoped {
    ZIO.acquireRelease(Connection.open)(_.close)
  }

val program: ZIO[Connection, Throwable, Unit] = ZIO.unit

val runnable: ZIO[Any, Throwable, Unit] =
  program.provide(connectionLayer)
```

`connectionLayer` no longer requires a `Scope` in `RIn`, and `runnable` closes the connection as soon as `program` finishes with it, so nothing outlives its intended scope.

:::note
`ZLayer.fromZIO` and `ZLayer.apply` accept an effect that requires a `Scope`, so the compiler does not flag an effect whose resource can outlive the layer. Use `ZLayer.scoped` whenever the effect you give to a layer constructor requires a `Scope`.
:::

#### Extending a Layer's Scope on Purpose

Sometimes a layer's resources are meant to outlive the effect the layer is provided to, for example when several effects should share them, or when they should stay open for the rest of the application. `ZLayer#extendScope` exists for this. It works on any layer: the resulting layer requires a `Scope` and releases the layer's resources when that `Scope` closes, instead of when the effect it is provided to completes:

```scala mdoc:compile-only
import zio._

trait Connection {
  def close: UIO[Unit]
}

object Connection {
  def open: ZIO[Any, Throwable, Connection] = ???
}

val connectionLayer: ZLayer[Any, Throwable, Connection] =
  ZLayer.scoped {
    ZIO.acquireRelease(Connection.open)(_.close)
  }

val extendedLayer: ZLayer[Scope, Throwable, Connection] =
  connectionLayer.extendScope
```

`extendedLayer` has the same `Scope` requirement in `RIn` as `outlivingLayer` earlier in this section, but here it is intentional: calling `ZLayer#extendScope` documents in the code itself that the resource's lifetime is meant to extend beyond the effect the layer is provided to, rather than being an accidental side effect of using `ZLayer.fromZIO` on a resourceful effect.

`ZLayer#extendScope` matters when the layer is provided to an effect that hands the service back to the code around it. In the following example, `ZIO#provideSomeLayer` builds the layer, `ZIO.service` returns the `Database`, and both queries run afterwards. Without `ZLayer#extendScope`, `ZIO#provideSomeLayer` would close the connection as soon as `ZIO.service` returns, before the queries run. With it, the connection closes once, when `ZIO.scoped` ends:

```scala mdoc:compile-only
import zio._

trait Database {
  def query(sql: String): Task[Int]
}

object Database {
  def connect: ZIO[Scope, Throwable, Database] = ???
}

val sharedDatabase: ZLayer[Any, Throwable, Database] =
  ZLayer.scoped(Database.connect)

val program: ZIO[Any, Throwable, (Int, Int)] =
  ZIO.scoped {
    ZIO
      .service[Database]
      .provideSomeLayer[Scope](sharedDatabase.extendScope)
      .flatMap(db => db.query("SELECT 1").zip(db.query("SELECT 2")))
  }
```

`Spec#provideLayerShared` in ZIO Test uses the same technique to share one expensive layer across every test in a suite: it builds the layer once with `ZLayer#memoize` and uses `ZLayer#extendScope`, so the layer is released when the whole suite ends rather than after each test.

### From Functions

A `ZLayer[R, E, A]` can be thought of as a function from `R` to `A`. So we can convert functions to the `ZLayer` using the `ZLayer.fromFunction` constructor.

In the following example, the `CLive` implementation requires two `A` and `B` services, and we can easily convert that case class to a `ZLayer`:

```scala mdoc:compile-only
import zio._

trait A
trait B
trait C
case class CLive(a: A, b: B) extends C

object CLive {
  val layer: ZLayer[A & B, Nothing, C] = 
    ZLayer.fromFunction(CLive.apply _)
}
```

Below is a complete working example:

```scala mdoc:compile-only
import zio._

case class DatabaseConfig()

object DatabaseConfig {
  val live = ZLayer.succeed(DatabaseConfig())
}

case class Database(databaseConfig: DatabaseConfig)

object Database {
  val live: ZLayer[DatabaseConfig, Nothing, Database] =
    ZLayer.fromFunction(Database.apply _)
}

case class Analytics()

object Analytics {
  val live: ULayer[Analytics] = ZLayer.succeed(Analytics())
}

case class Users(database: Database, analytics: Analytics)

object Users {
  val live = ZLayer.fromFunction(Users.apply _)
}

case class App(users: Users, analytics: Analytics) {
  def execute: UIO[Unit] =
    ZIO.debug(s"This app is made from ${users} and ${analytics}")
}

object App {
  val live = ZLayer.fromFunction(App.apply _)
}

object MainApp extends ZIOAppDefault {

  def run =
    ZIO
      .serviceWithZIO[App](_.execute)
      .provide(
        (((DatabaseConfig.live >>> Database.live) ++ Analytics.live >>> Users.live) ++ Analytics.live) >>> App.live
      )
}
```

```scala mdoc:invisible:reset

```

`ZLayer.fromFunction` accepts functions of 0 to 22 parameters. Each parameter is read from the environment by its type, so the layer requires every parameter type, and a function with no parameters gives a layer that requires nothing and calls the function each time the layer is built. The implicit `ZLayer.FunctionConstructor` instances work out the type of the resulting layer, which is why the result type can be left out. `ZIO.fromFunction` does the same for an effect, for functions of 1 to 22 parameters, and `ZIO.fromFunctionZIO` takes a function that returns an effect and adds that effect's environment to the requirements:

```scala mdoc:compile-only
import zio._

val greeting: ZIO[String with Int, Nothing, String] =
  ZIO.fromFunction((name: String, times: Int) => name * times)

val length: ZIO[String, Nothing, Int] =
  ZIO.fromFunctionZIO((s: String) => ZIO.succeed(s.length))
```

### Automatic Derivation

Simple layers can be derived using `ZLayer.derive`. See [Automatic ZLayer Derivation](./automatic-zlayer-derivation.md).

### More Constructors

Besides the four main ways, `ZLayer` has constructors for less common cases:

| Constructor                                 | Builds a layer that                                                                  |
| ------------------------------------------- | ------------------------------------------------------------------------------------ |
| `ZLayer.service[A]`                         | requires `A` and outputs the same `A`                                                |
| `ZLayer.environment[A]`                     | requires `A` and outputs the `ZEnvironment[A]` it receives                           |
| `ZLayer.succeedEnvironment(environment)`    | outputs every service of a `ZEnvironment` value                                      |
| `ZLayer.fromZIOEnvironment(zio)`            | runs an effect that returns a `ZEnvironment` and outputs its services                |
| `ZLayer.scopedEnvironment(zio)`             | runs a scoped effect that returns a `ZEnvironment` and outputs its services          |
| `ZLayer.fail(e)`, `ZLayer.failCause(cause)` | fails with the error `e` or the cause `cause`                                        |
| `ZLayer.die(t)`                             | dies with the throwable `t`                                                          |
| `ZLayer.empty`                              | outputs no services                                                                  |
| `ZLayer.unit`                               | outputs `Unit`                                                                       |
| `ZLayer.collectAll(layers)`                 | builds a collection of layers in parallel and outputs the results in the same order  |
| `ZLayer.foreach(in)(f)`                     | builds `f(a)` for each element in parallel and outputs the results in the same order |
| `ZLayer.suspend(layer)`                     | constructs `layer` lazily, for layers that refer to themselves                       |
| `ZLayer.debug(value)`                       | prints `value` when it is built and outputs `Unit`                                   |

`ZLayer.scopedEnvironment` is useful when one resource provides several services. In the following example, one connection is both the `Reader` and the `Writer`, and it is closed once, when the layer is released:

```scala mdoc:compile-only
import zio._

trait Reader
trait Writer

final class Connection extends Reader with Writer {
  def close: UIO[Unit] = ZIO.unit
}

val readerAndWriter: ZLayer[Any, Nothing, Reader & Writer] =
  ZLayer.scopedEnvironment {
    ZIO
      .acquireRelease(ZIO.succeed(new Connection))(_.close)
      .map(connection => ZEnvironment[Reader, Writer](connection, connection))
  }
```

`ZLayer.foreach` builds one layer per element. To build one `Shard` service per shard id, in parallel:

```scala mdoc:compile-only
import zio._

final case class Shard(id: Int)

val shards: ZLayer[Any, Nothing, List[Shard]] =
  ZLayer.foreach(List(1, 2, 3))(id => ZLayer(ZIO.succeed(Shard(id))))
```

## Composing Layers

Layers combine in two directions. `ZLayer#++` (alias `ZLayer#and`) combines two layers horizontally: it builds both in parallel, and the result has the inputs and outputs of both. `ZLayer#>>>` (alias `ZLayer#to`) combines them vertically: it feeds the outputs of the first layer into the second, so the second is built after the first and its resources are released before the first one's. `ZLayer#>+>` (alias `ZLayer#andTo`) does the same and also keeps the outputs of the first layer. [Manual Layer Construction](../di/manual-layer-construction.md) shows these operators at work, and [Automatic Layer Construction](../di/automatic-layer-construction.md) shows how `ZIO#provide` and `ZLayer.make` wire layers for us.

<ThemedImage
  alt="A stack of layers: Spoon.live at the bottom, built once and shared; Chocolate.live and Flour.live side by side on it; Cake.live on top of them; myApp on top. Build goes from the bottom to the top, then myApp runs, then release goes from the top to the bottom."
  sources={{
    light: '/img/zlayer-lifecycle-light.svg',
    dark: '/img/zlayer-lifecycle-dark.svg',
  }}
/>

`ZIO#provide` builds the layers of the [Cake example](../di/automatic-layer-construction.md) from the bottom up, runs `myApp`, then releases them from the top down.

A few more operators control how two layers are combined:

| Operator                     | What it does                                                                                                                         |
| ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| `ZLayer#<*>`                 | combines two layers like `++`, but builds them one after the other                                                                   |
| `ZLayer#+!+`                 | combines two layers in parallel like `++`, without pruning the right-hand output to its static type, so it needs no `EnvironmentTag` |
| `ZLayer#zipWithPar(that)(f)` | builds both layers in parallel and merges their output environments with `f`                                                         |
| `ZLayer#zipWith(that)(f)`    | like `ZLayer#zipWithPar`, but builds the layers one after the other                                                                         |

`ZLayer#++`, `ZLayer#+!+` and `ZLayer#zipWithPar` build the two layers in parallel, unless one of them is made with `ZLayer.succeed`, `ZLayer.succeedEnvironment` or `ZLayer.environment`. In that case the left layer is built first, then the right one, and the right one isn't built if the left one fails. In the same way, `ZLayer.foreach` and `ZLayer.collectAll` build layers made with these constructors one after the other. To compute a value in parallel with the other layer, use `ZLayer(ZIO.succeed(value))` instead of `ZLayer.succeed(value)`.

Within one build, a layer value that appears several times is built once and shared. [Layers Are Shared by Default](../di/dependency-memoization.md) covers sharing, `ZLayer#fresh` and `ZLayer#memoize`.

## Using a Layer Without `ZIO#provide`

Two more operators use a layer outside `ZIO#provide`. Applying a layer to an effect, as in `layer(effect)`, provides the layer's outputs to that effect and leaves its other requirements in place, like `ZIO#provideSomeLayer`. `ZLayer#toRuntime` builds a layer that needs no input into a scoped `Runtime`, which runs effects that need the layer's services:

```scala mdoc:compile-only
import zio._

final case class AppConfig(host: String, port: Int)

val config: ULayer[AppConfig] = ZLayer.succeed(AppConfig("localhost", 8080))

val program: ZIO[AppConfig, Nothing, Int] = ZIO.serviceWith[AppConfig](_.port)

val provided: UIO[Int] = config(program)

val runtime: ZIO[Scope, Nothing, Runtime[AppConfig]] = config.toRuntime
```

## Converting a Layer to a Scoped Value

Every `ZLayer` can be converted to a scoped `ZIO` by using `ZLayer#build`. The layer's resources are released when the `Scope` of the resulting effect closes:

```scala mdoc:compile-only
import zio._

trait Database {
  def close: UIO[Unit]
}

object Database {
  def connect: ZIO[Any, Throwable, Database] = ???
}

val database: ZLayer[Any, Throwable, Database] =
  ZLayer.scoped {
    ZIO.acquireRelease {
      Database.connect.debug("connecting to the database")
    } { database =>
      database.close
    }
  }

val scopedDatabase: ZIO[Scope, Throwable, ZEnvironment[Database]] =
  database.build
```

The overload `ZLayer#build(scope)` builds the layer into the given `Scope` and returns a `ZIO[RIn, E, ZEnvironment[ROut]]`. Each call to `ZLayer#build` builds the layer again; nothing is shared between calls.

## Falling Back to an Alternate Layer

If a layer fails with an error of type `E`, `ZLayer#orElse` builds the alternative layer instead. Defects are not caught: when the first layer dies, the resulting layer dies too:

```scala mdoc:compile-only
import zio._

trait Database

val postgresDatabaseLayer: ZLayer[Any, Throwable, Database] = ???
val inmemoryDatabaseLayer: ZLayer[Any, Throwable, Database] = ???

val databaseLayer: ZLayer[Any, Throwable, Database] =
  postgresDatabaseLayer.orElse(inmemoryDatabaseLayer)
```

## Handling Errors

Besides `ZLayer#orElse` and `ZLayer#retry`, layers have the error operators we know from `ZIO`. `ZLayer#catchAll`, `ZLayer#foldLayer`, `ZLayer#mapError`, `ZLayer#orElse` and `ZLayer#tapError` react to failures of type `E` only. `ZLayer#catchAllCause`, `ZLayer#foldCauseLayer`, `ZLayer#mapErrorCause` and `ZLayer#tapErrorCause` receive the full `Cause`, so they also see defects:

| Operator                                  | What it does                                                                   |
| ----------------------------------------- | ------------------------------------------------------------------------------ |
| `ZLayer#catchAll(f)`                      | on a failure `e`, builds the layer `f(e)` instead                              |
| `ZLayer#catchAllCause(f)`                 | like `ZLayer#catchAll`, with the full `Cause`                                         |
| `ZLayer#foldLayer(failure, success)`      | builds `failure(e)` on a failure, or `success(environment)` with the outputs   |
| `ZLayer#foldCauseLayer(failure, success)` | like `ZLayer#foldLayer`, with the full `Cause`                                        |
| `ZLayer#mapError(f)`                      | changes the error with `f`                                                     |
| `ZLayer#mapErrorCause(f)`                 | changes the whole `Cause` with `f`                                             |
| `ZLayer#orDie`, `ZLayer#!`                | turns a `Throwable` failure into a defect, so the error type becomes `Nothing` |
| `ZLayer#<>`                               | an alias for `ZLayer#orElse`                                                   |

The following example recovers from a config file that cannot be read in three ways: with defaults, with a typed error, and by turning the failure into a defect:

```scala mdoc:compile-only
import zio._

final case class AppConfig(host: String, port: Int)
final case class ConfigUnavailable(reason: String)

val fileConfig: ZLayer[Any, Throwable, AppConfig] =
  ZLayer.fromZIO(ZIO.attempt(???)) // reads the config from a file

val withDefaults: ZLayer[Any, Nothing, AppConfig] =
  fileConfig.catchAll(_ => ZLayer.succeed(AppConfig("localhost", 8080)))

val typed: ZLayer[Any, ConfigUnavailable, AppConfig] =
  fileConfig.mapError(e => ConfigUnavailable(e.getMessage))

val unchecked: ZLayer[Any, Nothing, AppConfig] =
  fileConfig.orDie
```

## Converting a Layer to a ZIO Application

Sometimes our entire application is a layer, for example an HTTP server. `ZLayer#launch` converts such a layer into a ZIO application: it builds the layer and keeps it running until it is interrupted, then releases its resources. To run a server layer as the whole application:

```scala mdoc:compile-only
import zio._

trait JsonParser
trait TemplateEngine
trait HttpServer

object JsonParserLive {
  val layer: ULayer[JsonParser] = ZLayer.succeed(new JsonParser {})
}

object TemplateEngineLive {
  val layer: ULayer[TemplateEngine] = ZLayer.succeed(new TemplateEngine {})
}

object HttpServerLive {
  val layer: URLayer[JsonParser & TemplateEngine, HttpServer] =
    ZLayer.fromFunction((_: JsonParser, _: TemplateEngine) => new HttpServer {})
}

object MainApp extends ZIOAppDefault {

  val httpServer: ZLayer[Any, Nothing, HttpServer] =
    ZLayer.make[HttpServer](
      HttpServerLive.layer,
      JsonParserLive.layer,
      TemplateEngineLive.layer
    )

  def run = httpServer.launch
}
```

## Retrying

To retry building a layer when it fails, pass a `Schedule` to `ZLayer#retry`. Only failures of type `E` are retried; a layer that dies is not. Each attempt after the first builds the layer, and the layers inside it, again. The delays between attempts use the fiber's `Clock`, so retrying does not change the layer's input type:

```scala mdoc:compile-only
import zio._

trait DatabaseConnection

val databaseLayer: ZLayer[Any, Throwable, DatabaseConnection] = ???

val retriedLayer: ZLayer[Any, Throwable, DatabaseConnection] =
  databaseLayer.retry(Schedule.fibonacci(1.second))
```

## Layer Projection

We can project out a part of `ZLayer` by providing a projection function to the `ZLayer#project` method:

```scala mdoc:compile-only
import zio._

case class Connection(host: String, port: Int) 
case class Login(user: String, password: String)

case class DBConfig(
  connection: Connection, 
  login: Login
)

val connection: ZLayer[DBConfig, Nothing, Connection] = 
  ZLayer.service[DBConfig].project(_.connection)
```

## Transforming and Debugging Layers

To change what a layer outputs, or to see what it builds, use these operators:

| Operator                               | What it does                                                                                                                                    |
| -------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| `ZLayer#map(f)`                        | transforms the output `ZEnvironment` with `f`                                                                                                   |
| `ZLayer#flatMap(f)`                    | builds the layer `f(environment)` from the outputs of this layer                                                                                |
| `ZLayer#flatten`                       | builds this layer, then builds the layer it outputs                                                                                             |
| `ZLayer#update[A](f)`                  | replaces the output service `A` with `f(service)`                                                                                               |
| `ZLayer#project(f)`                    | outputs a part of the service, as shown in [Layer Projection](#layer-projection)                                                                |
| `ZLayer#unit`                          | replaces the output with `Unit`; `ZIO#provide` and `ZLayer.make` then build the layer for its side effects instead of warning that it is unused |
| `ZLayer#debug`, `ZLayer#debug(prefix)` | prints the output `ZEnvironment` when the layer is built, or the `Cause` when it fails                                                          |
| `ZLayer#@@(aspect)`                    | applies a `ZLayerAspect`, such as `ZLayerAspect.retry(schedule)` or `ZLayerAspect.debug(prefix)`                                                |

To derive a test configuration from the production one and print it when it is built:

```scala mdoc:compile-only
import zio._

final case class AppConfig(host: String, port: Int)

val config: ULayer[AppConfig] = ZLayer.succeed(AppConfig("localhost", 8080))

val testConfig: ULayer[AppConfig] =
  config.update[AppConfig](_.copy(port = 0)).debug("test config")
```

Building `testConfig` prints a line such as `test config: ZEnvironment(AppConfig -> AppConfig(localhost,0))`.

A `ZLayerAspect` is a reusable transformation that keeps the input, error and output types of a layer, applied with `ZLayer#@@`. `ZLayerAspect.debug`, `ZLayerAspect.debug(prefix)`, `ZLayerAspect.retry(schedule)` and `ZLayerAspect.identity` are built in, and `ZLayerAspect#@@` or `ZLayerAspect#andThen` chain two aspects into one. To write our own, we implement `ZLayerAspect#apply`, which receives the layer. The six type parameters are lower and upper bounds on the input, error and output types of the layers it accepts; `Nothing` and `Any` accept every layer. An aspect that logs every failure of a layer, defects included, looks like this:

```scala mdoc:compile-only
import zio._

val logFailures: ZLayerAspect[Nothing, Any, Nothing, Any, Nothing, Any] =
  new ZLayerAspect[Nothing, Any, Nothing, Any, Nothing, Any] {
    def apply[RIn, E, ROut](layer: ZLayer[RIn, E, ROut])(implicit trace: Trace): ZLayer[RIn, E, ROut] =
      layer.tapErrorCause(cause => ZIO.logErrorCause("layer failed to build", cause))
  }

final case class Database(url: String)

val database: ZLayer[Any, Throwable, Database] =
  ZLayer.fromZIO(ZIO.attempt(Database("jdbc:postgresql://localhost/app"))) @@
    logFailures @@ ZLayerAspect.retry(Schedule.recurs(2))
```

## Tapping

We can perform a specified effect based on the success or failure result of the layer using `ZLayer#tap`/`ZLayer#tapError`. This would not change the layer's signature:

```scala mdoc:compile-only
import zio._

case class AppConfig(host: String, port: Int)

val config: ZLayer[Any, Throwable, AppConfig] =
  ZLayer.fromZIO(
    ZIO.attempt(???) // reading config from a file
  )

val res: ZLayer[Any, Throwable, AppConfig] =
  config
    .tap(cnf => ZIO.debug(s"layer acquisition succeeded with $cnf"))
    .tapError(err => ZIO.debug(s"error occurred during reading the config $err"))
```

`ZLayer#tapError` runs only for failures of type `E`; use `ZLayer#tapErrorCause` to also see defects. If the effect passed to `ZLayer#tap` fails, the layer fails with that error.
