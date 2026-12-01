---
id: automatic-zlayer-derivation
title: "Automatic ZLayer Derivation"
description: "Derive a ZLayer from a class constructor with ZLayer.derive, with default values and scoped resources."
keywords:
  - "ZLayer.derive"
  - "Layer Derivation"
  - "Default Values"
  - "Scoped Resources"
---

ZIO's `ZLayer` is a powerful tool for building modular, testable, and composable applications. With the `ZLayer.derive`
utility, you can automatically derive simple `ZLayer` instances for your services, reducing boilerplate and simplifying
your codebase.

## Basic Use Cases

```scala mdoc:compile-only
import zio._

class Database(connection: String)
object Database {
  val layer: ZLayer[String, Nothing, Database] = ZLayer.derive[Database]
}

class UserService(db: Database)
object UserService {
  val layer: ZLayer[Database, Nothing, UserService] = ZLayer.derive[UserService]
}
```

## How Constructor Parameters Become Requirements

`ZLayer.derive[A]` reads the primary constructor of `A`. Every parameter, in every parameter list including implicit ones, becomes a service that the layer requires, unless a `ZLayer.Derive.Default` exists for its type. Scala default arguments are not used, so a parameter with a default argument is still required:

```scala mdoc:compile-only
import zio._

class Mailer(retries: Int = 3)(implicit sender: String)

val mailerLayer: ZLayer[Int & String, Nothing, Mailer] = ZLayer.derive[Mailer]
```

To give a parameter a value instead of requiring it, define a `ZLayer.Derive.Default` for its type, as the next section shows.

## Default Values

For services that might have default values or configurations, `ZLayer.derive` can use implicit
 `ZLayer.Derive.Default[A]` values:

### Pre-defined Default Values

There are some pre-defined `ZLayer.Derive.Default[A]` instances for the following types:

#### `Config[A]`

When a service `A` has a constructor parameter `B` and there's an implicit `Config[B]` instance, `ZLayer.derive`
automatically loads `B` using `ZIO.config`.

```scala mdoc:compile-only
import zio._

case class APIClientConfig(appKey: String, secretKey: Config.Secret)
object APIClientConfig {
  // Because we have an implicit `Config[APIClientConfig]` in scope...
  implicit val config: Config[APIClientConfig] =
    (Config.string("appKey") ++ Config.secret("secretKey")).map {
      case (uri, key) => APIClientConfig(uri, key)
    }
}

class APIClient(config: APIClientConfig) { /* ... */ }
object APIClient {

  // `APIClientConfig` is automatically loaded using `ZIO.config` by `ZLayer.derive`,
  // instead of being required as a layer input.
  val layer: ZLayer[Any, Config.Error, APIClient] = ZLayer.derive[APIClient]
}

```

Refer to [Configuration](../configuration/index.md) for more about `Config`.

#### Some Concurrency Primitives

- `Promise[E, A]`
- `Queue[A]` (using `Queue.unbounded`)
- `Hub[A]` (using `Hub.unbounded`)
- `Ref[A]` (when `A` has a default instance)

Each derived layer gets its own new `Promise`, `Queue`, `Hub` or `Ref`: two services that both take a `Queue[Event]` receive two different queues. Each derived layer also loads its own `Config` value. To share one value between services, provide it as a layer and discard the default with `ZLayer.Derive.Default.service`, as shown in [Overriding Predefined Default Values](#overriding-predefined-default-values).

### Creating New Default Value

There are four main ways to create a `ZLayer.Derive.Default`:

1. `ZLayer.Derive.Default.succeed` for creating default values from simple values.
2. `ZLayer.Derive.Default.fromZIO` for creating default values from effects.
3. `ZLayer.Derive.Default.fromLayer` for creating default values from layers.
4. `ZLayer.Derive.Default.service` for a default that requires the service from the environment instead.

`ZLayer.Derive.Default[A]` summons the default for `A`, and `map` and `mapZIO` on a `Default.WithContext` build a new default from an existing one.

### Overriding Predefined Default Values

At times, you may want to override a default value in specific scenarios. To achieve this, you can define your own
implicit value in a scope with a higher implicit priority, like a closer lexical scope.

A common scenario for this is when you want to discard a pre-defined default value and instead treat it as a dependency.
Use `ZLayer.Derive.Default.service` for this purpose:

```scala mdoc:compile-only
import zio._
import ZLayer.Derive.Default

class Wheels(number: Int)
object Wheels {
  implicit val defaultWheels: Default.WithContext[Any, Nothing, Wheels] =
    Default.succeed(new Wheels(4))
}
class Car(wheels: Wheels)

val carLayer1: ZLayer[Any, Nothing, Car] = ZLayer.derive[Car] // wheels.number == 4
val carLayer2: ZLayer[Wheels, Nothing, Car] = locally {
  // The default instance is discarded
  implicit val newWheels: Default.WithContext[Wheels, Nothing, Wheels] =
     Default.service[Wheels]

  ZLayer.derive[Car]
}
```

### Caveat: Use `Default.WithContext[R, E, A]` instead of `Default[A]` for type annotation

When providing type annotations for `ZLayer.derive`, you must use `ZLayer.Derive.Default.WithContext[R, E, A]` instead
of the more general `ZLayer.Derive.Default[A]`. Using the latter will result in a compilation error due to missing type
details.

If you're uncertain about the exact type signature, a practical approach is to omit the type annotation initially. Then,
use your IDE's autocomplete feature to insert the inferred type.

## Attaching Scoped Resources

For services requiring resource management, `ZLayer.derive` offers built-in support for scoped values. When a service `A` implements the `ZLayer.Derive.Scoped[-R, +E]` trait, `ZLayer.derive[A]` automatically recognizes it. The derived layer runs `scoped` once, right after it constructs the service, and the finalizers that `scoped` adds run when the layer is released. The `R` and `E` of `Scoped[R, E]` become part of the derived layer's input and error types.

The resource might be a background task or a lock file, anything that can be managed by [`Scope`](../resource/scope.md).

```scala mdoc:compile-only
import zio._

trait Connection {
  def healthCheck: ZIO[Any, Throwable, Unit]
  // ...
}

class ThirdPartyService(connection: Connection) extends ZLayer.Derive.Scoped[Any, Nothing] {

  // Repeats health check every 10 seconds in background during the layer's lifetime
  override def scoped(implicit trace: Trace): ZIO[Scope, Nothing, Any] =
    connection.healthCheck
      .ignoreLogged
      .repeat(Schedule.spaced(10.seconds))
      .forkScoped
}

object ThirdPartyService {
  // `ZLayer.Derive.Scoped` should be used with `ZLayer.derive`
  val layer: ZLayer[Connection, Nothing, ThirdPartyService] = ZLayer.derive[ThirdPartyService]
}
```

If `scoped` fails during resource acquisition, the entire `ZLayer` initialization process fails.

### Lifecycle Hooks

Additionally, there's the `ZLayer.Derive.AcquireRelease[R, E, A]` trait. This is a specialized version of
`ZLayer.Derive.Scoped` designed for added convenience, allowing users to define initialization and finalization hooks
distinctly.

```scala mdoc:compile-only
import zio._
import java.io.File

def acquireLockFile(path: String): ZIO[Any, Throwable, File] = ???
def deleteFile(file: File): ZIO[Any, Throwable, Unit] = ???

class ASingletonService(lockFilePath: String) extends ZLayer.Derive.AcquireRelease[Any, Throwable, File] {

  override def acquire: ZIO[Any, Throwable, File] =
     acquireLockFile(lockFilePath)

  override def release(lockFile: File): ZIO[Any, Nothing, Any] =
     deleteFile(lockFile).ignore
}

object ASingletonService {
  // Note: it's for illustrative example. In a real-world application, you will probably want to
  //       put the `String` in a config.
  val layer: ZLayer[String, Throwable, ASingletonService] = ZLayer.derive[ASingletonService]
}
```

If `acquire` fails, building the layer fails and `release` does not run.

### Caveat: Manual layers do not respect `ZLayer.Derive.Scoped` and `ZLayer.Derive.AcquireRelease`

When manually creating `ZLayer` instances without using `ZLayer.derive`, the lifecycle hooks won't be automatically
invoked. Refer to [Resource Management in ZIO](../resource/index.md) for more details about general resource management
in ZIO.

## Limitations

`ZLayer.derive` works on concrete classes. Deriving a layer for a trait or an abstract class fails to compile with "Failed to derive a ZLayer: type `A` is not a concrete class.", and deriving one for a Java class fails to compile as well. A generic class works when we name its type arguments, as in `ZLayer.derive[Box[Int]]`.
