---
id: "scope"
title: "Scope"
description: "The Scope data type in ZIO represents resource lifetimes with guaranteed cleanup through finalizers, enabling safe and composable resource management."
keywords:
  - "Scope"
  - "Finalizer"
  - "acquireRelease"
  - "Resource management"
---

The `Scope` data type is the foundation of safe and composable resources handling in ZIO.

Conceptually, a scope represents the lifetime of one or more resources. The resources can be used in the scope and are guaranteed to be released when the scope is closed.

The `Scope` data type takes this idea and represents it as a first class value.

```scala
// simplified: the implicit `Trace` parameters are left out
sealed trait Scope {
  def addFinalizerExit(finalizer: Exit[Any, Any] => UIO[Any]): UIO[Unit]
  def addFinalizer(finalizer: => UIO[Any]): UIO[Unit]
  def extend[R]: Scope.ExtendPartiallyApplied[R] // called as scope.extend(zio)
  def fork: UIO[Scope.Closeable]
}

object Scope {
  sealed trait Closeable extends Scope {
    def close(exit: => Exit[Any, Any]): UIO[Unit]
    def use[R]: Scope.UsePartiallyApplied[R] // called as scope.use(zio)
  }

  def make: UIO[Scope.Closeable] = ???
}
```

The `addFinalizerExit` operator lets us add a finalizer to the `Scope`. Every finalizer runs when the scope is closed and receives the [`Exit`](../core/exit.md) value the scope was closed with, so it can act differently on success and failure. Only a `Scope.Closeable`, which `Scope.make` returns, can be closed: its `close` operator runs all the finalizers that have been added to the scope.

A few rules apply when a scope is closed:

- Closing a scope that is already closed does nothing.
- A finalizer added after the scope has been closed runs at once, with the `Exit` value the scope was closed with.
- When a finalizer dies, the other finalizers still run, and `close` dies with the defects of the finalizers that died.

In the following example, we create a `Scope`, add a finalizer to it, and then close the scope:

```scala mdoc:compile-only
import zio._

for {
  scope <- Scope.make
  _ <- ZIO.debug("Scope is created!")
  _ <- scope.addFinalizer(
    for {
      _ <- ZIO.debug("The finalizer is started!")
      _ <- ZIO.sleep(5.seconds)
      _ <- ZIO.debug("The finalizer is done!")
    } yield ()
  )
  _ <- ZIO.debug("Leaving scope!")
  _ <- scope.close(Exit.succeed(()))
  _ <- ZIO.debug("Scope is closed!")
} yield ()
```

The output of this program will be:

```
Scope is created!
Leaving scope!
The finalizer is started!
The finalizer is done!
Scope is closed!
```

We can see that the finalizer is run after we called `close` on the scope. So the finalizer is guaranteed to be run when the scope is closed.

The `Scope#extend` operator, takes a `ZIO` effect that requires a `Scope` and provides it with a `Scope` without closing it afterwards. This allows us to extend the lifetime of a scoped resource to the lifetime of a scope.

## Scopes and The ZIO Environment

In combination with the ZIO environment, `Scope` gives us an extremely powerful way to manage resources.

We can define a resource using operators such as `ZIO.acquireRelease`, which lets us construct a scoped value from an `acquire` and `release` workflow. For example, here is how we might define a simple resource:

```scala mdoc
import zio._

import java.io.IOException
import scala.io._

def acquire(name: => String): ZIO[Any, IOException, Source] =
  ZIO.attemptBlockingIO(Source.fromFile(name))

def release(source: => Source): ZIO[Any, Nothing, Unit] =
  ZIO.succeedBlocking(source.close())

def source(name: => String): ZIO[Scope, IOException, Source] =
  ZIO.acquireRelease(acquire(name))(release(_))
```

Notice that the `acquireRelease` operator added a `Scope` to the environment required by the workflow. This indicates that this workflow needs a `Scope` to be run and will add a finalizer that will close the resource when the scope is closed.

We can continue working with the resource as long as we want by using `flatMap` or other `ZIO` operators. For example, here is how we might read the contents of a file:

```scala mdoc
source("cool.txt").flatMap { source =>
  ZIO.attemptBlockingIO(source.getLines())
}
```

Once we are finished working with the file, we can close the scope using the `ZIO.scoped` operator. This function creates a new `Scope`, provides it to the workflow, and closes the `Scope` once the workflow is complete:

```scala
// simplified: scoped[R] is partially applied, so we write ZIO.scoped(zio)
object ZIO {
  def scoped[R, E, A](zio: => ZIO[Scope with R, E, A]): ZIO[R, E, A] = ???
}
```

The `scoped` operator removes the `Scope` from the environment, indicating that there are no longer any resources used by this workflow that require a scope. We now have a workflow that is ready to run:

```scala mdoc
def contents(name: => String): ZIO[Any, IOException, Chunk[String]] =
  ZIO.scoped {
    source(name).flatMap { source =>
      ZIO.attemptBlockingIO(Chunk.fromIterator(source.getLines()))
    }
  }
```

In some cases ZIO applications may provide a `Scope` for us for resources that we don't specify a scope for. For example [`ZIOApp`](../core/zioapp.md) provides a `Scope` for our entire application and ZIO Test provides a `Scope` for each test.

:::note
Please note that like any other services that we can obtain from the ZIO environment, we can do the same with `Scope`. By calling `ZIO.service[Scope]` we can obtain the `Scope` service and then use it to manage resources by adding finalizers to it:

```scala mdoc:silent
import zio._

val resourcefulApp: ZIO[Scope, Nothing, Unit] =
  for {
    scope <- ZIO.service[Scope]
    _     <- ZIO.debug("Entering the scope!")
    _ <- scope.addFinalizer(
      for {
        _ <- ZIO.debug("The finalizer is started!")
        _ <- ZIO.sleep(5.seconds)
        _ <- ZIO.debug("The finalizer is done!")
      } yield ()
    )
    _ <- ZIO.debug("Leaving scope!")
  } yield ()
```

Then we can run the `resourcefulApp` workflow by providing the `Scope` service to it:

```scala mdoc:compile-only
val finalApp: ZIO[Any, Nothing, Unit] =
  Scope.make.flatMap(scope => resourcefulApp.provide(ZLayer.succeed(scope)).onExit(scope.close(_)))
```

Here is the output of the program:

```
Entering the scope!
Leaving scope!
The finalizer is started!
The finalizer is done!
```

So we can think of `Scope` as a service that helps us manage resources effectfully. However, the way we utilized it in the previous example is not as per the best practices, and it was only for educational purposes.

In real-world applications, we can easily manage resources by utilizing high-level operators such as `ZIO.acquireRelease` and `ZIO.scoped`.
:::

## Scopes are Dynamic

One important thing to note about scopes is that they are dynamic. Every resource acquired anywhere in a `flatMap` chain inside `ZIO.scoped` stays open until that `ZIO.scoped` completes, so we can keep working with the resources for as long as the chain runs, and all of them are released together at the end:

```scala mdoc:invisible
def getLines(source: Source): ZIO[Any, Throwable, Iterator[String]] =
  ZIO.attempt(source.getLines())

def processLines(lines: Iterator[String]): ZIO[Any, Nothing, Unit] =
  ZIO.succeed(lines.foreach(println))
```

```scala mdoc:compile-only
ZIO.scoped {
  source("path/to/file.txt").flatMap(getLines).flatMap(processLines)
}
```

Here the `Source` opened by `source` is closed when `ZIO.scoped` completes, after `processLines` has read all the lines.

## Defining Resources

We have already seen the `acquireRelease` operator, which is one of the most fundamental operators for creating scoped resources.

```scala mdoc:compile-only
object ZIO {
  def acquireRelease[R, R1, E, A](acquire: => ZIO[R, E, A])(release: A => ZIO[R1, Nothing, Any]): ZIO[R with R1 with Scope, E, A] =
    ???
}
```

The `acquireRelease` operator performs the `acquire` workflow uninterruptibly. This is important because if we allowed interruption during resource acquisition we could be interrupted when the resource was partially acquired.

The guarantee of the `acquireRelease` operator is that if the `acquire` workflow successfully completes execution then the `release` workflow is guaranteed to be run when the `Scope` is closed.

In addition to the `acquireRelease` operator, there is a more powerful variant called `acquireReleaseExit` that lets the finalizer depend on the `Exit` value that the `Scope` is closed with. This can be useful if we want to run a different finalizer depending on whether the `Scope` was closed with a success or a failure.

```scala mdoc:compile-only
object ZIO {
  def acquireReleaseExit[R, R1, E, A](acquire: => ZIO[R, E, A])(release: (A, Exit[Any, Any]) => ZIO[R1, Nothing, Any]): ZIO[R with R1 with Scope, E, A] =
    ???
}
```

There is also another family of operators to be aware of that allow the `acquire` workflow to be interrupted.

```scala mdoc:compile-only
object ZIO {
  def acquireReleaseInterruptible[R, R1, E, A](acquire: => ZIO[R, E, A])(release: ZIO[R1, Nothing, Any]): ZIO[R with R1 with Scope, E, A] =
    ???
  def acquireReleaseInterruptibleExit[R, R1, E, A](acquire: => ZIO[R, E, A])(release: Exit[Any, Any] => ZIO[R1, Nothing, Any]): ZIO[R with R1 with Scope, E, A] =
    ???
}
```

In this case the `release` workflow is not allowed to depend on the resource, since the `acquire` workflow might be interrupted after partially acquiring the resource. The `release` workflow is responsible for independently determining what finalization is required, for example by inspecting in-memory state. It is added to the scope even when `acquire` fails or is interrupted, so it runs on every outcome.

This is a more advanced variant so we should generally use the standard `acquireRelease` operator. However, the `acquireReleaseInterruptible` operator can be very useful to describe more advanced resource acquisition scenarios where part of the acquisition can be interruptible.

## Converting Resources Into Other ZIO Data Types

We will commonly want to convert scoped resources into other ZIO data types, particularly [`ZLayer`](../contextual/zlayer.md) for dependency injection and `ZStream`, `ZSink`, and `ZChannel` for streaming.

We can do this with `ZLayer.scoped`, `ZStream.scoped` and `ZChannel.scoped`, or with `ZSink.unwrapScoped` for a sink built from a scoped resource. For example, here is how we might convert the `source` resource above into a `ZStream` of the contents:

```scala mdoc
import zio.stream._

def lines(name: => String): ZStream[Any, IOException, String] =
  ZStream.scoped(source(name)).flatMap { source =>
    ZStream.fromIteratorSucceed(source.getLines())
  }
```

Just like the `scoped` operator on `ZIO`, the `scoped` operator on `ZStream` removes the `Scope` from the environment, indicating that there are no longer any resources used by this workflow which require a scope.

The lifetime of these resources will now be governed by the lifetime of the stream, which generally means that the resources will be released as soon as we are done pulling from the stream. This lets the lifetime of these resources be managed by various stream operators to release those resources as efficiently as possible, for example releasing resources associated with each stream as soon as we are done with that stream when we merge two streams.

Similarly, we can convert a scoped resource into a `ZLayer` by using the `scoped` constructor on `ZLayer`:

```scala mdoc
def sourceLayer(name: => String): ZLayer[Any, IOException, Source] =
  ZLayer.scoped(source(name))
```

Again, the `Scope` has been removed from the environment, indicating that the lifetime of this resource will no longer be governed by the `Scope` but by the lifetime of the layer. In this case, that means the resource will be released as soon as the workflow that the layer is provided to completes execution, whether by success, failure, or interruption.

We should generally use the `scoped` operators on other ZIO data types to convert a scoped resource into a value of that data type. Having the lifetime of resources governed by the lifetime of those data types makes our code simpler and easier to reason about.

## Controlling Finalizer Ordering

A scope made with `Scope.make`, which `ZIO.scoped` uses, runs its finalizers one after another in the reverse of the order in which they were added.

Releasing resources in the reverse order in which they were acquired makes sense because a resource that was acquired first may be necessary for a later acquired resource to be closed.

For example, if we open a network connection and then open a file on a remote server we need to close the file before closing the network connection. Otherwise we would no longer be able to interact with the remote server to close the file!

Therefore, in most cases we don't have to do anything with regard to order of finalizers. However, in some cases we may want to run finalizers in parallel instead of sequentially, for example when the resources were also acquired in parallel.

For this we can use the `ZIO.parallelFinalizers` operator to indicate that finalizers should be run in parallel instead of sequentially when a scope is closed. Here is how we could use it to implement an operator that acquires and releases two resources in parallel.

```scala mdoc
def zipScoped[R <: Scope, E, A, B](
  left: ZIO[R, E, A],
  right: ZIO[R, E, B]
): ZIO[R, E, (A, B)] =
  ZIO.parallelFinalizers(left.zipPar(right))
```

The `zipPar` operator on `ZIO` takes care of acquiring the resources in parallel and the `parallelFinalizers` operator handles releasing them in parallel. This makes it easy for us to do parallel resource acquisition by leveraging the powerful concurrency operators that already exist on `ZIO`.

`ZIO.parallelFinalizers` runs the effect in a child scope whose finalizers run in parallel; the child scope is closed with the enclosing scope, at its place among the enclosing scope's finalizers. Without a `Scope` in the environment, it runs the effect unchanged. `ZIO.sequentialFinalizers` does the opposite inside a parallel scope, and `ZIO.parallelFinalizersMask` passes a restorer that runs part of the effect with the finalizer order of the enclosing scope. The first two also exist as methods: `zio.parallelFinalizers` and `zio.sequentialFinalizers`.

## Advanced Scope Operators

So far we have seen that while `Scope` is the foundation of safe and composable resource handling in ZIO, we don't actually need to work with the `Scope` data type directly other than being able to inspect the type signature to see if a workflow is scoped.

In most cases we just use the `acquireRelease` constructor or one of its variants to construct our resource and either work with the resource and close its scope using `ZIO.scoped` or convert the resource into another ZIO data type using an operator such as `ZStream.scoped` or `ZLayer.scoped`. However, for more advanced use cases we may need to work with scopes directly and `Scope` has several useful operators for helping us do so.

### Using a Scope

First, we can `use` a `Scope.Closeable` by providing it to a workflow that needs a `Scope` and closing the scope as soon as the workflow completes, whether by success, failure or interruption. This is analogous to the `ZIO.scoped` operator, which makes a new scope and uses it:

```scala
// simplified: use[R] and scoped[R] are partially applied, so we write scope.use(zio) and ZIO.scoped(zio)
trait Closeable extends Scope {
  def use[R, E, A](zio: => ZIO[R with Scope, E, A]): ZIO[R, E, A]
}

object ZIO {
  def scoped[R, E, A](zio: => ZIO[R with Scope, E, A]): ZIO[R, E, A] = ???
}
```

In the following example, we create a scope, add a finalizer to it, and then `use` it to run a workflow that acquires two resources. The scope is closed, and all three finalizers run, as soon as the workflow completes:

```scala mdoc:compile-only
import zio._

object UsingScopeExample extends ZIOAppDefault {
  val resource1: ZIO[Scope, Nothing, Unit] =
    ZIO.acquireRelease(ZIO.debug("Acquiring the resource 1"))(_ => ZIO.debug("Releasing the resource 1"))
  val resource2: ZIO[Scope, Nothing, Unit] =
    ZIO.acquireRelease(ZIO.debug("Acquiring the resource 2"))(_ => ZIO.debug("Releasing the resource 2"))

  def run =
    for {
      scope <- Scope.make
      _     <- scope.addFinalizer(ZIO.debug("Releasing the main resource!"))
      _     <- scope.use(resource1 *> resource2 *> ZIO.debug("Leaving scope!"))
      _     <- ZIO.debug("The scope is closed!")
    } yield ()
}
```

output:

```
Acquiring the resource 1
Acquiring the resource 2
Leaving scope!
Releasing the resource 2
Releasing the resource 1
Releasing the main resource!
The scope is closed!
```

### Extending a Scope

Second, we can use the `extend` operator on `Scope` to provide a workflow with a scope without closing it afterwards. The resources the workflow acquires get the lifetime of that scope, so they stay open after the workflow completes:

```scala
// simplified: extend[R] is partially applied, so we write scope.extend(zio)
trait Scope {
  def extend[R, E, A](zio: => ZIO[Scope with R, E, A]): ZIO[R, E, A]
}
```

In the following example, the connection stays open after `extend` returns, until we close the outer scope:

```scala mdoc:compile-only
import zio._

object ExtendingScopeExample extends ZIOAppDefault {
  val connection: ZIO[Scope, Nothing, String] =
    ZIO.acquireRelease(ZIO.debug("Opening the connection").as("connection"))(_ =>
      ZIO.debug("Closing the connection")
    )

  def run =
    for {
      outer <- Scope.make
      conn  <- outer.extend(connection)
      _     <- ZIO.debug(s"Still using the $conn after extend returned")
      _     <- outer.close(Exit.unit)
      _     <- ZIO.debug("The outer scope is closed")
    } yield ()
}
```

output:

```
Opening the connection
Still using the connection after extend returned
Closing the connection
The outer scope is closed
```

### Closing a Scope

Third, we can `close` a `Scope.Closeable`. Only the code that created a scope, which holds a `Scope.Closeable`, can close it; a plain `Scope` has no `close` operator:

```scala
trait Closeable extends Scope {
  def close(exit: => Exit[Any, Any]): UIO[Unit]
}
```

`Scope.make`, `Scope.makeWith`, `Scope.parallel` and `Scope#fork` return a `Scope.Closeable`. Code that receives a scope, for example from the environment, only gets a `Scope`.

This way the creator of a `Scope` can be sure that someone else will not "pull the rug out from under them" by closing the scope prematurely.

## More Scope Operations

| Member | What it does |
|---|---|
| `Scope.make` | Makes a `Scope.Closeable` whose finalizers run one after another, in the reverse of the order in which they were added. |
| `Scope.parallel` | Makes a `Scope.Closeable` whose finalizers run in parallel. |
| `Scope.makeWith(strategy)` | Makes a `Scope.Closeable` whose finalizers run with the given `ExecutionStrategy`. |
| `Scope.default` | A `ZLayer[Any, Nothing, Scope]` that makes a scope and closes it when the workflow the layer is provided to completes. |
| `Scope.global` | A scope that is never closed: finalizers added to it are discarded, and closing it does nothing. |
| `Scope.addFinalizer` / `Scope.addFinalizerExit` | Add a finalizer to the `Scope` in the environment; both return `ZIO[Scope, Nothing, Unit]`. |
| `scope.fork` / `scope.forkWith(strategy)` | Make a child `Scope.Closeable`. It is closed when the parent closes, at its place among the parent's finalizers; closing the child first removes it from the parent. `fork` uses the parent's strategy. |
| `closeable.size` | The number of finalizers added to the scope and not yet run. |
| `Scope.unsafe.make` / `Scope.unsafe.makeWith` | Make a scope at once, outside of a `ZIO` effect; they need an `Unsafe` value. |

A child scope lets part of a program release its resources early while still being covered by the parent. In this example the child's finalizer runs before the parent's, because the child was added to the parent after the parent's own finalizer:

```scala mdoc:compile-only
import zio._

val closingOrder: UIO[List[String]] =
  for {
    log    <- Ref.make(List.empty[String])
    parent <- Scope.make
    _      <- parent.addFinalizer(log.update(_ :+ "parent: close pool"))
    child  <- parent.fork
    _      <- child.addFinalizer(log.update(_ :+ "child: close connection"))
    _      <- parent.close(Exit.unit)
    result <- log.get
  } yield result
// List(child: close connection, parent: close pool)
```

## Scope Operators on ZIO

Besides `acquireRelease` and `ZIO.scoped`, `ZIO` has several operators that work with the `Scope` in the environment:

| Operator | What it does |
|---|---|
| `ZIO.addFinalizer(finalizer)` / `ZIO.addFinalizerExit(f)` | Add a finalizer to the current scope; the `Exit` variant receives the `Exit` value the scope is closed with. |
| `ZIO.scope` / `ZIO.scopeWith(f)` | Return the current scope, or pass it to `f`. |
| `ZIO.scopedWith(f)` | Makes a new scope, passes it to `f`, and closes it when the effect `f` returns completes. |
| `ZIO.using(resource)(use)` | Acquires `resource` in a new scope, runs `use` with it, and closes that scope when `use` completes; resources acquired by `use` itself are not affected. |
| `zio.withFinalizer(f)` / `zio.withFinalizerExit(f)` | Treat `zio` as the acquisition of a resource: run it uninterruptibly and add `f(a)` as a finalizer, like `ZIO.acquireRelease(zio)(f)`. |
| `zio.withEarlyRelease` | Runs `zio` in a child scope and returns the result together with an effect that closes that child scope early. |
| `ZIO.fromAutoCloseable(effect)` | Acquires an `AutoCloseable` and calls its `close` method when the scope closes; `zio.withFinalizerAuto` does the same as a method. |
| `zio.acquireReleaseWithAuto(use)` | `acquireReleaseWith` for an effect that produces an `AutoCloseable`, closing it after `use`. |
| `ZIO.acquireReleaseExitWith(acquire)(release)(use)` | `acquireReleaseWith` whose `release` also receives the `Exit` value of `use`. |
| `zio.forkScoped` / `zio.forkIn(scope)` | Fork a fiber that is interrupted when the scope closes; see [Fork in Local Scope](../fiber/forking.md#fork-in-local-scope). |
| `ZIO.withClockScoped`, `ZIO.logAnnotateScoped`, `ZIO.withRuntimeFlagsScoped`, … | Change a setting for the rest of the scope and restore it when the scope closes. |
| `HasNoScope[R]` | Evidence that the environment `R` does not contain `Scope`; a context bound for methods that must not receive scoped effects. |

Here is how `ZIO.addFinalizer` and `withEarlyRelease` look in use. `addFinalizer` adds a finalizer to the scope of `ZIO.scoped`; `withEarlyRelease` lets us close the connection before the rest of the work runs:

```scala mdoc:compile-only
import zio._

val connection: ZIO[Scope, Nothing, String] =
  ZIO.acquireRelease(ZIO.debug("Opening the connection").as("connection"))(_ =>
    ZIO.debug("Closing the connection")
  )

val program: UIO[Unit] =
  ZIO.scoped {
    ZIO.addFinalizer(ZIO.debug("Leaving the scope")) *>
      connection.withEarlyRelease.flatMap { case (release, conn) =>
        ZIO.debug(s"Using the $conn") *>
          release *>
          ZIO.debug("Doing more work without the connection")
      }
  }
```

Its output:

```
Opening the connection
Using the connection
Closing the connection
Doing more work without the connection
Leaving the scope
```

`ZIO.fromAutoCloseable` turns any `java.lang.AutoCloseable` into a scoped resource:

```scala mdoc:compile-only
import zio._
import java.io.{BufferedReader, FileReader}

def reader(path: String): ZIO[Scope, Throwable, BufferedReader] =
  ZIO.fromAutoCloseable(ZIO.attempt(new BufferedReader(new FileReader(path))))
```

## Rejecting Scoped Effects at Compile Time

Some methods run an effect in a way that would close its scope at the wrong time, for example a method that caches an effect's result and runs it later. Such a method can refuse effects that need a `Scope` by asking for `HasNoScope` evidence for their environment. The compiler derives `HasNoScope[R]` for a concrete type or an intersection such as `A with B` that does not contain `Scope`. It does not derive it when `R` contains `Scope`, and not when `R` is an abstract type parameter, so a generic method passes the requirement on with a context bound:

```scala mdoc:compile-only
import zio._

def runLater[R: HasNoScope, A](effect: ZIO[R, Nothing, A]): ZIO[R, Nothing, A] =
  effect.delay(1.second)

val fine: UIO[Int] = runLater(ZIO.succeed(1))

// runLater(ZIO.scope.as(1)) does not compile: its environment is Scope
```

When the evidence is missing, the compiler reports `Can not prove that ... does not contain Scope`.

## See Also

- [ZStream](../stream/zstream/index.md) — for converting scoped resources into streaming data
- [Handling Resources](../../overview/handling-resources.md) — foundational overview of resource management patterns
- [Migrate from Cats Effect to ZIO](../../guides/migrate/from-cats-effect.md) — shows how `Resource.make(acq)(rel)` maps to `ZIO.acquireRelease` inside `ZIO.scoped`, and how stacking resources in one `for`-comprehension replaces nested `.use` calls.