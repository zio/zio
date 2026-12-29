---
id: "zioapp"
title: "ZIOApp"
description: "Entry point trait for ZIO applications supporting custom environments, composable layers, and graceful shutdown handling."
keywords:
  - "Application Entry Point"
  - "Custom Runtime"
  - "ZIOAppDefault"
  - "Graceful Shutdown"
  - "Layer Composition"
  - "Command-line Arguments"
---

The `ZIOApp` trait is an entry point for a ZIO application that allows sharing layers between applications. It also
provides us the ability to compose multiple ZIO applications.

There is another simpler version of `ZIOApp` called `ZIOAppDefault`. We usually use `ZIOAppDefault`, which requires no environment (`Environment = Any`) beyond the built-in default services ZIO always provides (Clock, Console, Random, System).

## Running a ZIO effect

The `ZIOAppDefault` has a `run` function, which is the main entry point for running a ZIO application on the JVM:

```scala mdoc:compile-only
import zio._

object MyApp extends ZIOAppDefault {
  def run = for {
    _ <- Console.printLine("Hello! What is your name?")
    n <- Console.readLine
    _ <- Console.printLine("Hello, " + n + ", good to meet you!")
  } yield ()
}
```

## Accessing Command-line Arguments

ZIO has a service that contains command-line arguments of an application called `ZIOAppArgs`. We can access command-line arguments using the built-in `getArgs` method:

```scala mdoc:compile-only
import zio._

object HelloApp extends ZIOAppDefault {
  def run = for {
    args <- getArgs
    _ <-
      if (args.isEmpty)
        Console.printLine("Please provide your name as an argument")
      else
        Console.printLine(s"Hello, ${args.head}!")
  } yield ()
}
```

## Customized Runtime

In the ZIO app, by overriding its `bootstrap` value, we can map the current runtime to a customized one. Let's customize it by introducing our own executor:

```scala mdoc:invisible
import zio._
val myAppLogic = ZIO.succeed(???)
```

```scala mdoc:compile-only
import zio._
import zio.Executor
import java.util.concurrent.{LinkedBlockingQueue, ThreadPoolExecutor, TimeUnit}

object CustomizedRuntimeZIOApp extends ZIOAppDefault {
  override val bootstrap = Runtime.setExecutor(
    Executor.fromThreadPoolExecutor(
      new ThreadPoolExecutor(
        5,
        10,
        5000,
        TimeUnit.MILLISECONDS,
        new LinkedBlockingQueue[Runnable]()
      )
    )
  )

  def run = myAppLogic
}
```

A detailed explanation of the ZIO runtime system can be found on the [runtime](runtime.md) page.

## Installing Low-level Functionalities

We can hook into the ZIO runtime to install low-level functionalities into the ZIO application, such as _logging_, _profiling_, and other similar foundational pieces of infrastructure.

A detailed explanation can be found on the [runtime](runtime.md) page.

## Composing ZIO Applications

To compose ZIO applications, we can use `<>` operator:

```scala mdoc:invisible
import zio._
val asyncProfiler, slf4j, loggly, newRelic = ZLayer.empty
```

```scala mdoc:compile-only
import zio._

object MyApp1 extends ZIOAppDefault {    
  def run = ZIO.succeed(???)
}

object MyApp2 extends ZIOAppDefault {
  override val bootstrap: ZLayer[Any, Any, Any] =
    asyncProfiler ++ slf4j ++ loggly ++ newRelic

  def run = ZIO.succeed(???)
}

object Main extends ZIOApp.Proxy(MyApp1 <> MyApp2)
```

The `<>` operator combines the layers of the two applications and then runs the two applications in parallel.

## Exit Codes and Signals

The way a ZIO application ends decides the exit code of its process. A signal is a request that comes from outside the process, such as **SIGINT** when we press Ctrl+C, or **SIGTERM**, which `kill`, `docker stop` and Kubernetes send by default. On the JVM, `ZIOApp` treats both the same way: it interrupts `run` and waits for its finalizers (cleanup logic). The following table shows the exit codes on the JVM, with the signals on Linux or macOS:

| How the application ends       | Finalizers of `run` | Exit code |
| ------------------------------ | ------------------- | --------- |
| `run` succeeds with any value  | Run                 | 0         |
| `run` fails or dies            | Run                 | 1         |
| `ZIOApp#exit(code)` is called  | Skipped             | `code`    |
| SIGINT (Ctrl+C)                | Run                 | 130       |
| SIGTERM                        | Run                 | 143       |
| SIGKILL (`kill -9`)            | Skipped             | 137       |

After SIGINT or SIGTERM the exit code is not 0, even when every finalizer completes. It is 128 plus the number of the signal, as for any JVM process.

A `ZIOApp` also prints a dump of its fibers when it receives the SIGUSR1 signal, see [Dumping Fibers](../fiber/observing.md#dumping-fibers).

## Graceful Shutdown Timeout

When SIGINT or SIGTERM stops a ZIO application, `gracefulShutdownTimeout` limits how long the process waits for the finalizers. The default is `Duration.Infinity`, so ZIO waits until they finish unless we override it. A zero or negative duration does not wait at all.

A container platform has a time limit of its own: it sends SIGKILL when the process is still running some time after SIGTERM, by default 10 seconds for `docker stop` and 30 seconds for Kubernetes. If finalizers can take that long, we can raise the limit of the platform, or set `gracefulShutdownTimeout` below it so that the application prints a warning before it exits.

Below are two examples: one where cleanup finishes within the timeout and one where cleanup deliberately exceeds it.

### Example 1: Finalizer completes within the timeout

```scala mdoc:compile-only
import zio._

object MyApp extends ZIOAppDefault {
  // Wait at most 30 seconds for all finalizers to complete on SIGINT
  override def gracefulShutdownTimeout: Duration = 30.seconds

  val run: ZIO[ZIOAppArgs with Scope, Any, Any] =
    ZIO.acquireReleaseWith(
      acquire = ZIO.logInfo("Acquiring resource...").as("MyResource")
    )(release =
      _ =>
        ZIO.logInfo("Releasing resource (3s) ...") *> ZIO.sleep(3.seconds) *>
          ZIO.logInfo("Cleanup done")
    ) { resource =>
      ZIO.logInfo(s"Running with $resource, press Ctrl+C to interrupt") *> ZIO.never
    }
}
```

In this example, `MyApp` starts and logs `Acquiring resource...`. When you press Ctrl+C (sending SIGINT), ZIO interrupts the main fiber and immediately runs the finalizer which logs `Releasing resource (3s) ...` and then sleeps for three seconds. Because the finalizer completes its work well within the 30s timeout, the runtime finishes cleanup and the process exits normally.

### Example 2: Finalizer exceeds the timeout
```scala mdoc:compile-only
import zio._

object MyAppTimeout extends ZIOAppDefault {
  // Wait at most 5 seconds for finalizers to complete on SIGINT
  override def gracefulShutdownTimeout: Duration = 5.seconds

  val run: ZIO[ZIOAppArgs with Scope, Any, Any] =
    ZIO.acquireReleaseWith(
      acquire = ZIO.logInfo("Acquiring resource...").as("MyResource")
    )(release =
      _ =>
        ZIO.logInfo("Releasing resource (20s) ...") *> ZIO.sleep(20.seconds) *>
          ZIO.logInfo("Cleanup done")
    ) { resource =>
      ZIO.logInfo(s"Running with $resource, press Ctrl+C to interrupt") *> ZIO.never
    }
}
```
Here, `MyAppTimeout` starts and logs `Acquiring resource...`. If you press Ctrl+C after a few seconds, ZIO interrupts the main fiber and starts running the finalizer, logging `Releasing resource (20s) ...` before sleeping for twenty seconds. However, `gracefulShutdownTimeout` is set to just five seconds, ZIO waits those five seconds and then prints the following warning, which refers to `gracefulShutdownTimeout` as `shutdownTimeout`:

```bash
**** WARNING ****
Timed out waiting for ZIO application to shut down after 5 s. You can adjust your application's shutdown timeout by overriding the `shutdownTimeout` method
```

At that point, the JVM process exits immediately even though the 20-second finalizer has not yet finished.

:::note
`gracefulShutdownTimeout` works on the **JVM** only. On Scala.js and Scala Native, `ZIOApp` installs no shutdown hook, so the value has no effect and a signal does not run the finalizers.
:::

**See also:** [How to Build and Run a ZIO Application on Scala Native](../../guides/scala-native.md) — a step-by-step guide to cross-compiling a `ZIOApp` as a Scala Native binary.
