---
id: "zenvironment"
title: ZEnvironment
description: "Understand ZEnvironment, the type-level map that maintains and manages environmental services and implementations for ZIO effects."
keywords:
  - ZEnvironment
  - "Type-Level Map"
  - "Dependency Injection"
  - "Service Management"
  - "Effect Dependencies"
  - "Environmental Services"
---

A `ZEnvironment[R]` is a built-in type-level map for the [`ZIO`](../core/zio/zio.md) data type which is responsible for maintaining the environment of a `ZIO` effect. The `ZIO` data type uses this map to maintain all the environmental services and their implementations.

For example, an environment that holds an `AppConfig` and a `Database` service:

```scala mdoc:compile-only
import zio._

final case class AppConfig(host: String, port: Int)

trait Database
final case class InMemoryDatabase() extends Database

val environment: ZEnvironment[AppConfig & Database] =
  ZEnvironment[AppConfig, Database](
    AppConfig("localhost", 8080),
    InMemoryDatabase()
  )
```

This map holds each service under its type, in the order the services were added. Calling `ZEnvironment#toString` on it gives something like this:

```scala
ZEnvironment(AppConfig -> AppConfig(localhost,8080), Database -> InMemoryDatabase())
```

:::note
[Built-in services](../services/index.md) such as `Clock` and `Console` are not part of the environment. ZIO reads them from the fiber's default services, so putting them in a `ZEnvironment` does not change what `Clock.*` or `Console.*` use; see [Replacing a Built-in Service](../services/anatomy.md#replacing-a-built-in-service).
:::

From a ZIO environment point of view, we can think of `ZIO` as the following function:

```scala
type ZIO[R, E, A] = ZEnvironment[R] => Either[E, A]
// or, as an effect:
type ZIO[R, E, A] = ZEnvironment[R] => IO[E, A]
```

For example, the `ZIO[Foo & Bar, Throwable, String]` can be thought of as a function from `ZEnvironment[Foo & Bar]` to `Either[Throwable, String]`.

:::note

The `ZEnvironment` is useful for manually constructing and combining the ZIO environment. So, in most cases, we do not require working directly with this data type. So you can skip reading this page if you are not an advanced user.
:::

We can eliminate the environment of `ZIO[R, E, A]` by providing `ZEnvironment[R]` to that effect. 

Also, we can access the **whole** environment using `ZIO.environment`:

```scala mdoc:compile-only
import zio._ 
import java.io.IOException

case class AppConfig(poolSize: Int)

val myApp: ZIO[AppConfig, IOException, Unit] =
  ZIO.environment[AppConfig].flatMap { env =>
    val config  = env.get[AppConfig]
    Console.printLine(s"Application started with config: $config")
  }

val eliminated: IO[IOException, Unit] =
  myApp.provideEnvironment(
    ZEnvironment(AppConfig(poolSize = 10))
  )
```

:::note

In most cases, we do not require using `ZIO.environment` to access the whole environment or the `ZIO#provideEnvironment` to provide effect dependencies. Therefore, most of the time, we use `ZIO.service*` and other `ZIO#provide*` methods to access a specific service from the environment or provide services to a ZIO effect.
:::

## Creation

To create an empty ZIO environment:

```scala mdoc:compile-only
import zio._

val empty: ZEnvironment[Any] = ZEnvironment.empty
```

To create a ZIO environment from a simple value:

```scala mdoc:compile-only
import zio._

case class AppConfig(host: String, port: Int)
val config: ZEnvironment[AppConfig] = ZEnvironment(AppConfig("localhost", 8080))
```

## Operations

To **combine** two or multiple environment we can use `union` or `++` operator:

```scala mdoc:compile-only
import zio._

case class AppConfig(host: String, port: Int)

val app: ZEnvironment[AppConfig] =
  ZEnvironment.empty ++ ZEnvironment(AppConfig("localhost", 8080))
```

`a ++ b` first prunes `b` to its static type, dropping any services `b` holds beyond that type, and prefers `b` when both environments hold a service of the same type.

To **add** a service to an environment, replacing any service already stored under the same type:

```scala mdoc:compile-only
import zio._

case class AppConfig(host: String, port: Int)

val app: ZEnvironment[AppConfig] =
  ZEnvironment.empty.add(AppConfig("localhost", 8080))
```

To retrieve a service from the environment, we use the `ZEnvironment#get` method. `ZEnvironment#get[A]` returns the most recently added service whose type is `A` or a subtype of `A`:

```scala mdoc:compile-only
import zio._

case class AppConfig(host: String, port: Int)

val app: ZEnvironment[AppConfig] =
  ZEnvironment.empty.add(AppConfig("localhost", 8080))

val appConfig: AppConfig = app.get[AppConfig] 
```

## More Operations

`ZEnvironment` has a few more operations, mostly for code that builds or inspects environments by hand:

| Operation                                   | What it does                                                                                                                             |
| ------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| `ZEnvironment(a, b, ...)`                   | creates an environment from one to five services; `ZEnvironment()` is `ZEnvironment.empty`                                               |
| `ZEnvironment#getDynamic[A]`                | returns `Some(service)` like `ZEnvironment#get`, or `None` when there is no service of type `A`; `A` need not be part of the static type |
| `ZEnvironment#getAt(key)`                   | looks up `key` in a `Map[K, V]` service and returns an `Option[V]`                                                                       |
| `ZEnvironment#update[A](f)`                 | replaces the service `A` with `f(service)`                                                                                               |
| `ZEnvironment#updateAt(key)(f)`             | replaces the value at `key` in a `Map[K, V]` service; throws a `NoSuchElementException` when the key is absent                           |
| `ZEnvironment#prune[R1]`                    | keeps only the services whose types are in `R1`, or subtypes of them, and drops the rest                                                 |
| `ZEnvironment#unionAll(that)`               | combines two environments like `++`, without pruning `that` first                                                                        |
| `ZEnvironment#size`, `ZEnvironment#isEmpty` | the number of services, and whether there are none                                                                                       |
| `ZEnvironment#unsafe.get(tag)`              | looks a service up by its `LightTypeTag`, without a compile-time check; it needs an `Unsafe` value                                       |

`ZEnvironment.Patch` describes a change from one environment to another as a value. ZIO uses it to combine the changes that different fibers make to their environments.

To read or change the environment from inside an effect, `ZIO` has a few operators besides `ZIO.service` and `ZIO#provide`. `ZIO.environmentWith` and `ZIO.environmentWithZIO` apply a function to the whole environment, `ZIO#provideSomeEnvironment` transforms the environment before the effect sees it, and `ZIO#updateService` runs the effect with one service replaced:

```scala mdoc:compile-only
import zio._

final case class AppConfig(host: String, port: Int)

val port: URIO[AppConfig, Int] =
  ZIO.environmentWith[AppConfig](_.get[AppConfig].port)

val testPort: URIO[AppConfig, Int] =
  port.updateService[AppConfig](_.copy(port = 0))

val defaultPort: UIO[Int] =
  port.provideSomeEnvironment[Any](_ => ZEnvironment(AppConfig("localhost", 8080)))
```

## Providing Multiple Instance of the Same Interface

We can express an effect's dependency on multiple services of the type `A` which are keyed by type `K` with `Map[K, A]`. For example, the `ZIO[Map[String, Database], Throwable, Unit]` is an effect that depends on multiple `Database` versions.

To access the specified service corresponding to a specific key, we can use the `ZIO.serviceAt[Service](key)` constructor. For example, to access a `Database` service which is specified by the "inmemory" key, we can write:

```scala mdoc:invisible
import zio._
trait Database
```

```scala mdoc:silent:nest
val database: URIO[Map[String, Database], Option[Database]] =
  ZIO.serviceAt[Database]("inmemory")
```

To run an effect with the service at one key replaced, use the `ZIO#updateServiceAt` operator. When the map has no value for the key, the effect dies with a `NoSuchElementException`:

```scala mdoc:compile-only
val withTestDatabase: URIO[Map[String, Database], Option[Database]] =
  database.updateServiceAt[Database]("inmemory")(_ => new Database {})
```


### Multiple Config Example

Let's see how we can create a layer comprising multiple instances of `AppConfig`:

```scala mdoc:silent
import zio._

case class AppConfig(host: String, port: Int)

object AppConfig {
  val layer: ULayer[Map[String, AppConfig]] =
    ZLayer.succeedEnvironment(
      ZEnvironment(
        Map(
          "prod" -> AppConfig("production.myapp", 80),
          "dev" -> AppConfig("development.myapp", 8080)
        )
      )
    )
}
```

And here is the application which uses different `AppConfig` from the ZIO environment based on the value of the `APP_ENV` environment variable:

```scala mdoc:compile-only
import zio._

object MultipleConfigExample extends ZIOAppDefault {

  val myApp: ZIO[Map[String, AppConfig], String, Unit] = for {
    env <- System.env("APP_ENV")
      .flatMap(x => ZIO.fromOption(x))
      .orElseFail("The environment variable APP_ENV cannot be found.")
    config <- ZIO.serviceAt[AppConfig](env)
      .flatMap(x => ZIO.fromOption(x))
      .orElseFail(s"The $env config cannot be found in the ZIO environment")
    _ <- ZIO.logInfo(s"Application started with: $config")
  } yield ()

  def run =
    myApp.provide(AppConfig.layer)

}
```

```scala mdoc:invisible:reset

```

### Multiple Database Example

Here is an example of providing multiple instances of the `Database` service to the ZIO environment:

```scala mdoc:compile-only
import zio._

import java.nio.charset.StandardCharsets

trait Database {
  def add(key: String, value: Array[Byte]): ZIO[Any, Throwable, Unit]
}

object Database {
  val layer: ULayer[Map[String, Database]] = {
    ZLayer.succeedEnvironment(
      ZEnvironment(
        Map(
          "persistent" -> PersistentDatabase.apply(),
          "inmemory" -> InmemoryDatabase.apply()
        )
      )
    )
  }
}

case class InmemoryDatabase() extends Database {
  override def add(key: String, value: Array[Byte]): ZIO[Any, Throwable, Unit] =
    ZIO.unit <* ZIO.logInfo(s"new $key added to the inmemory database")
}

case class PersistentDatabase() extends Database {
  override def add(key: String, value: Array[Byte]): ZIO[Any, Throwable, Unit] =
    ZIO.unit <* ZIO.logInfo(s"new $key added to the persistent database")
}

object MultipleDatabaseExample extends ZIOAppDefault {
  val myApp = for {
    inmemory <- ZIO.serviceAt[Database]("inmemory")
      .flatMap(x => ZIO.fromOption[Database](x))
      .orElseFail("failed to find an in-memory database in the ZIO environment")
    persistent <- ZIO.serviceAt[Database]("persistent")
      .flatMap(x => ZIO.fromOption[Database](x))
      .orElseFail("failed to find a persistent database in the ZIO environment")
    _ <- inmemory.add("key1", "value1".getBytes(StandardCharsets.UTF_8))
    _ <- persistent.add("key2", "value2".getBytes(StandardCharsets.UTF_8))
  } yield ()

  def run = myApp.provideLayer(Database.layer)
}
```
