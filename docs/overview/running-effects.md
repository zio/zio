---
id: "running-effects"
title: "Running Effects"
description: "Guide to executing ZIO effects using ZIOAppDefault, Runtime, and custom environments with error logging integration."
keywords:
  - "Effect Execution"
  - "ZIOAppDefault"
  - "Runtime Management"
  - "Custom Environment"
  - "Error Logging"
  - "Legacy Code Integration"
---

ZIO effects are precise plans that _describe_ a computation or interaction. Ultimately, every effect must be _executed_ by the ZIO runtime.

In this section, you will learn about the several ways that ZIO provides for you to execute effects in your application.

## App

If you construct a single effect for your whole program, the most natural way to run the effect is to extend `ZIOAppDefault`. 

This class provides Scala with a JVM-compatible main function, so it can be called from IDEs and launched from the command-line. All you have to do is implement the `run` method by returning the effect to run.

```scala mdoc:invisible
import zio._
```

```scala mdoc:silent
import zio.Console._

object MyApp extends ZIOAppDefault {

  def run =
    for {
      _    <- printLine("Hello! What is your name?")
      name <- readLine
      _    <- printLine(s"Hello, ${name}, welcome to ZIO!")
    } yield ()
}
```

If the effect returned by `run` fails, the runtime logs the cause and the process exits with code 1; [Getting Started](index.md#how-the-program-runs) lists the exit codes. Inside `run`, `ZIOAppDefault#getArgs` returns the command-line arguments.

If your program needs services, such as a database or a configuration, you supply them to the effect with `ZIO#provide` before you return it from `run`. [Services and Layers](services-and-layers.md) shows how.

For full details on `ZIOApp` and `ZIOAppDefault`, see the [reference page](../reference/core/zioapp.md).

## Default Runtime

Most applications are not greenfield, meaning they must integrate with legacy code and procedural libraries and frameworks that have their own entry point.

In these cases, a better solution for running effects is to use a [`Runtime`](../reference/core/runtime.md), which can be passed around and used to run effects wherever required. A `Runtime` holds what effects need to run: the environment, the settings of the fibers (such as the executors and loggers), and the runtime flags.

ZIO contains a default runtime called `Runtime.default`. It has an empty environment and ZIO's default executors and loggers. The default executors are shared, so the program does not get new thread pools each time it uses `Runtime.default`.

To access it, merely use:

```scala mdoc:silent
val runtime = Runtime.default
```

Once you have a runtime, you can use it to execute effects. The methods that run effects are side-effecting, so they live under `Runtime#unsafe` and need an implicit [`Unsafe`](../reference/core/unsafe.md) value, which `Unsafe.unsafe` provides:

```scala mdoc:silent
Unsafe.unsafe { implicit unsafe =>
    runtime.unsafe.run(ZIO.attempt(println("Hello World!"))).getOrThrowFiberFailure()
}
```

`Runtime#unsafe` has three methods that run an effect; only the first one blocks:

| Method                        | Returns                                                                      |
| ----------------------------- | ---------------------------------------------------------------------------- |
| `Runtime#unsafe.run`          | the `Exit` of the effect, after blocking the calling thread until it ends    |
| `Runtime#unsafe.fork`         | a running `Fiber`, which can be awaited or interrupted                       |
| `Runtime#unsafe.runToFuture`  | a `CancelableFuture` that completes with the result of the effect            |

On Scala.js, which cannot block a thread, use `Runtime#unsafe.fork` or `Runtime#unsafe.runToFuture`.

## Custom Runtime

If you are using a custom environment for your application, you may find it useful to create a `Runtime` specifically tailored for that environment.

The usual way is `Runtime.unsafe.fromLayer`, which builds the services of a [`ZLayer`](../reference/contextual/zlayer.md) once and returns a runtime whose environment holds them. The services stay open until we call `shutdown()` on the runtime; on the JVM, they are also released when the JVM exits:

```scala mdoc:compile-only
import zio._

object LegacyIntegration {
  trait Greeter {
    def greet(name: String): UIO[String]
  }

  val greeterLayer: ULayer[Greeter] =
    ZLayer.succeed(new Greeter {
      def greet(name: String): UIO[String] = ZIO.succeed(s"Hello, $name!")
    })

  Unsafe.unsafe { implicit unsafe =>
    val greeterRuntime = Runtime.unsafe.fromLayer(greeterLayer)

    val greeting: String =
      greeterRuntime.unsafe
        .run(ZIO.serviceWithZIO[Greeter](_.greet("legacy code")))
        .getOrThrowFiberFailure()

    println(greeting)
    greeterRuntime.unsafe.shutdown()
  }
}
```

A custom `Runtime[R]` can also be created directly from a `ZEnvironment[R]` (which holds the context required in order to execute your effects), as well as fiber refs and runtime flags (which can generally be set to default values).

For example, the following creates a `Runtime` that can provide an `Int` to effects:

```scala mdoc:silent
val myRuntime: Runtime[Int] = 
  Runtime(ZEnvironment[Int](42), FiberRefs.empty, RuntimeFlags.default)
```

## Error Reporting

When the `run` effect of a `ZIOAppDefault` fails, the runtime logs the full cause at the `Error` level before the process exits.

A forked fiber that ends with an error that nothing handles, for example a fiber that nobody joins, logs the message "Fiber ... did not handle an error" with the cause at the `Debug` level. The default loggers print only `Info` and higher levels, so this message does not appear by default. To see it, set a higher level with `Runtime.setUnhandledErrorLogLevel` in the `bootstrap` layer of the application:

```scala mdoc:compile-only
import zio._

object VisibleFiberErrors extends ZIOAppDefault {
  override val bootstrap = Runtime.setUnhandledErrorLogLevel(LogLevel.Warning)

  def run =
    ZIO.fail("background task failed").fork *> ZIO.sleep(1.second)
}
```

To send these logs to a logging backend such as SLF4J, see [Logging](../reference/observability/logging/index.md).

## Next Steps

If you are comfortable with running effects, the next step is to learn how to supply the services in the `R` type parameter, in [Services and Layers](services-and-layers.md).
