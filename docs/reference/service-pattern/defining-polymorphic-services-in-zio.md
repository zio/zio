---
id: defining-polymorphic-services-in-zio
title: "Defining Polymorphic Services in ZIO"
sidebar_label: "Polymorphic Services"
---

As we discussed [here](../contextual/zenvironment.md), the `ZEnvironment`, which is the underlying data type used by `ZLayer`, is backed by a type-level mapping from types of services to implementations of those services. This functionality is backed by `izumi.reflect.Tag`, which captures a type as a value.

We just need to know what is the type of service when we put it in the `ZEnvironment` because `ZEnvironment` is essentially a map from _service types (interfaces)_ to _implementation of those interfaces_. To implement the map, the `ZEnvironment` needs a type tag for the new service, and also needs a way to remove the old service from the type level map. So we should have service type information at the runtime.

We can think of `Tag[A]` as like a `TypeTag[A]` or `ClassTag[A]` from the Scala standard library but available on a cross-version and cross-platform basis. Basically, it carries information about a certain type into runtime that was available at compile time. Methods that construct `ZEnvironment` values generally require a tag for the value being included in the “bundle of services”.

As a user, we should not normally interact with `Tag` except where we define polymorphic services. In general, a `Tag` should always be available whenever we have a concrete type. The only time we should have to use it is when we have a _polymorphic service_. If we are using polymorphic code, we need to provide implicit evidence that a tag exists for that type (`implicit tag: Tag[A]`) or as a context-bound for that type parameter: (`A: Tag`).

Let's try to write a polymorphic service. Assume we have the following service interface:

```scala mdoc:silent
trait KeyValueStore[K, V, E, F[_, _]] {
  def get(key: K): F[E, V]

  def set(key: K, value: V): F[E, V]

  def remove(key: K): F[E, Unit]
}
```

The simplest way to use a polymorphic service is to name its full type when we read it from the environment. A concrete type such as `KeyValueStore[String, Int, String, IO]` always has a `Tag`, so no extra evidence is needed:

```scala mdoc:compile-only
import zio._

val program: ZIO[KeyValueStore[String, Int, String, IO], String, Int] =
  ZIO.serviceWithZIO[KeyValueStore[String, Int, String, IO]](_.set("key", 1))
```

Code that is itself polymorphic needs a `Tag` for each type parameter. For example, a layer constructor that works for any key and value type takes `Tag` evidence for both, because `ZLayer` needs the `Tag` of the service it builds:

```scala mdoc:compile-only
import zio._

final case class MapStore[K, V](ref: Ref[Map[K, V]]) extends KeyValueStore[K, V, String, IO] {
  def get(key: K): IO[String, V]           = ref.get.map(_.get(key)).someOrFail(s"$key not found")
  def set(key: K, value: V): IO[String, V] = ref.update(_.updated(key, value)).as(value)
  def remove(key: K): IO[String, Unit]     = ref.update(_ - key)
}

object MapStore {
  def layer[K: Tag, V: Tag]: ULayer[KeyValueStore[K, V, String, IO]] =
    ZLayer(Ref.make(Map.empty[K, V]).map(MapStore(_)))
}
```

The `zio` package exports the tag types of izumi-reflect: `Tag` for proper types, `TagK`, `TagKK` and `TagK3` for type constructors with one, two and three type parameters, and `EnvironmentTag`. On Scala 3, `Tag` accepts types of any kind, and `TagKK[F]` is another name for `Tag[F]`; see [Scala 2 vs Scala 3](https://zio.dev/izumi-reflect/reference/scala-2-vs-scala-3/) in the izumi-reflect documentation.

If you still write accessor methods, they need `Tag` evidence too. In the next step, we are going to write its accessors (note: [accessor methods](accessor-methods.md) are no longer recommended). We might end up with the following snippet code:

```scala mdoc:fail:silent
import zio._

object KeyValueStore {
  def get[K, V, E](key: K): ZIO[KeyValueStore[K, V, E, IO], E, V] =
    ZIO.serviceWithZIO[KeyValueStore[K, V, E, IO]](_.get(key))

  def set[K, V, E](key: K, value: V): ZIO[KeyValueStore[K, V, E, IO], E, V] =
    ZIO.serviceWithZIO[KeyValueStore[K, V, E, IO]](_.set(key, value))

  def remove[K, V, E](key: K): ZIO[KeyValueStore[K, V, E, IO], E, Unit] =
    ZIO.serviceWithZIO(_.remove(key))
}
```

On Scala 2, the compiler reports an error like this one for each accessor:

```
could not find implicit value for izumi.reflect.Tag[K]. Did you forget to put on a Tag, TagK or TagKK context bound on one of the parameters in K? e.g. def x[T: Tag, F[_]: TagK] = ...
```

As the compiler says, we should put `Tag` as a context-bound for `K`, `V`, and `E` type parameters:

```scala mdoc:silent
import zio._

object KeyValueStore {
  def get[K: Tag, V: Tag, E: Tag](key: K): ZIO[KeyValueStore[K, V, E, IO], E, V] =
    ZIO.serviceWithZIO[KeyValueStore[K, V, E, IO]](_.get(key))

  def set[K: Tag, V: Tag, E: Tag](key: K, value: V): ZIO[KeyValueStore[K, V, E, IO], E, V] =
    ZIO.serviceWithZIO[KeyValueStore[K, V, E, IO]](_.set(key, value))

  def remove[K: Tag, V: Tag, E: Tag](key: K): ZIO[KeyValueStore[K, V, E, IO], E, Unit] =
    ZIO.serviceWithZIO(_.remove(key))
}
```

Now, we can continue and implement the in-memory version of this key-value store:

```scala mdoc:silent
case class InmemoryKeyValueStore(map: Ref[Map[String, Int]])
  extends KeyValueStore[String, Int, String, IO] {

  override def get(key: String): IO[String, Int] =
    map.get.map(_.get(key)).someOrFail(s"$key not found")

  override def set(key: String, value: Int): IO[String, Int] =
    map.update(_.updated(key, value)).map(_ => value)

  override def remove(key: String): IO[String, Unit] =
    map.update(_ - key)
}

object InmemoryKeyValueStore {
  def layer: ULayer[KeyValueStore[String, Int, String, IO]] =
    ZLayer {
      Ref.make(Map[String, Int]()).map(InmemoryKeyValueStore.apply)
    }
}
```

The last step is to use the service in a ZIO application:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  val myApp: ZIO[KeyValueStore[String, Int, String, IO], String, Unit] =
    for {
      _ <- KeyValueStore.set[String, Int, String]("key1", 3).debug
      _ <- KeyValueStore.get[String, Int, String]("key1").debug
      _ <- KeyValueStore.remove[String, Int, String]("key1")
      _ <- KeyValueStore.get[String, Int, String]("key1").either.debug
    } yield ()

  def run = myApp.provide(InmemoryKeyValueStore.layer)
  
}

// Output:
// 3
// 3
// Left(key1 not found)
```

Note that in the above example, one might want to write accessors more polymorphic. So in this case we should add `TagKK` as a context-bound of the `F` type parameter:

```scala mdoc:compile-only
object KeyValueStore {
  def get[K: Tag, V: Tag, E: Tag, F[_, _] : TagKK](key: K): ZIO[KeyValueStore[K, V, E, F], Nothing, F[E, V]] =
    ZIO.serviceWith[KeyValueStore[K, V, E, F]](_.get(key))

  def set[K: Tag, V: Tag, E: Tag, F[_, _] : TagKK](key: K, value: V): ZIO[KeyValueStore[K, V, E, F], Nothing, F[E, V]] =
    ZIO.serviceWith[KeyValueStore[K, V, E, F]](_.set(key, value))

  def remove[K: Tag, V: Tag, E: Tag, F[_, _] : TagKK](key: K): ZIO[KeyValueStore[K, V, E, F], Nothing, F[E, Unit]] =
    ZIO.serviceWith[KeyValueStore[K, V, E, F]](_.remove(key))
}
```

Because `F` is abstract, these accessors cannot run the `F[E, V]` value that the service returns: they return it as the result of the `ZIO`, and the caller runs it. When `F` is `IO`, `flatten` runs it: `KeyValueStore.get[String, Int, String, IO]("key").flatten` has type `ZIO[KeyValueStore[String, Int, String, IO], String, Int]`.
