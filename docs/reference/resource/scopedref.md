---
id: scopedref
title: "ScopedRef: Mutable Reference For Resources"
sidebar_label: ScopedRef
description: "ScopedRef provides a resourceful mutable reference that automatically manages acquisition and release of scoped resources when values change."
keywords:
  - ScopedRef
  - "Resource Management"
  - "Automatic Resource Release"
  - "Resource Lifecycle"
  - "Mutable References"
  - "Scoped Resources"
  - "Resourceful Effects"
---

`ScopedRef` is a resourceful version of [`Ref`](../concurrency/primitives/ref.md) data type. So it is a `Ref` for resourceful effects.

## Operations

There are two basic operations, `get` and `set`, plus an asynchronous variant of `set`:

- `ScopedRef#get` returns the current value of the scoped ref.

- `ScopedRef#set` sets the scoped ref to a new value. It first releases the resources of the current value, then acquires the new one. When the acquisition fails, `set` fails with its error and the reference holds no value, because the old one is already released: `get` dies with an `IllegalStateException`, whose cause is that failure, until a later `set` succeeds.

- `ScopedRef#setAsync` runs `set` in a daemon fiber and returns at once, without waiting for it; failures of that `set` are ignored.

A few rules apply when several fibers use the same `ScopedRef`:

- Concurrent calls to `set` run one after another.
- `get` does not wait for a `set` in progress: it returns the value from before that `set`.

## Construction

The `ScopedRef` has two constructors:

```scala
object ScopedRef {
  def make[A](a: => A): ZIO[Scope, Nothing, ScopedRef[A]] = ???
  def fromAcquire[R, E, A](acquire: ZIO[R, E, A]): ZIO[R with Scope, E, ScopedRef[A]] = ???
}
```

So we have two options to create a `ScopedRef`:

- `ScopedRef.make` creates a scoped ref from an ordinary value, evaluated when the effect runs. We can use this constructor when we don't need to acquire a resource to create a value of the scoped ref, for example, when we have a constant value.

- `ScopedRef.fromAcquire` creates a scoped ref from an effect that resourcefully produces a value. When that acquisition fails, the resources it acquired are released and `fromAcquire` fails with the error.

:::note
`ScopedRef` is resourceful, so its lifetime is tied to the enclosing [`Scope`](./scope.md): when that scope closes, for example at the end of `ZIO.scoped`, the resources of the current value are released.

Don't use a `ScopedRef` after its scope has closed: a `set` that ends after that succeeds, but the resources of its value are released at once, so `get` returns a value that has already been released.
:::

## Example

Let's see how changing the value of a `ScopedRef` automatically releases the old resource:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run = for {
    _ <- ZIO.unit
    r1 = ZIO.acquireRelease(
           ZIO
             .debug("acquiring the first resource")
             .as(5)
         )(_ => ZIO.debug("releasing the first resource"))
    r2 = ZIO.acquireRelease(
           ZIO
             .debug("acquiring the second resource")
             .as(10)
         )(_ => ZIO.debug("releasing the second resource"))
    sref <- ScopedRef.fromAcquire(r1)
    _    <- sref.get.debug
    _    <- sref.set(r2)
    _    <- sref.get.debug
  } yield ()
}
```

The output:

```
acquiring the first resource
5
releasing the first resource
acquiring the second resource
10
releasing the second resource
```

## Interruption

`ScopedRef.fromAcquire` and `ScopedRef#set` run their acquisition uninterruptibly. Interrupting `set` takes effect after the acquisition finishes; the reference then holds the new value.

Because the acquisition is uninterruptible, a `Fiber` that we manage with a `ScopedRef` by using `forkScoped` must be made interruptible explicitly, for example with `ZIO.interruptible(job).forkScoped`; otherwise releasing it waits for the fiber to finish.

## See Also

- [Reloadable Services](../service-pattern/reloadable-services.md) — `Reloadable` keeps a service in a `ScopedRef` and reloads it with `set`.
- [Cached](cached.md) — a value refreshed manually or on a schedule.
