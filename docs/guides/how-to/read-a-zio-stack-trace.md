---
id: read-a-zio-stack-trace
title: "Read a ZIO Stack Trace"
sidebar_label: "Read a Stack Trace"
description: "How to read the trace that ZIO prints when an effect fails: what each line means, how forked fibers and defects appear, and how to keep library code out of the trace."
keywords:
  - "Stack Trace"
  - "Trace"
  - "Cause"
  - "Failure"
  - "Debugging"
  - "Fiber"
---

When a ZIO effect fails and nobody handles the failure, ZIO prints the error and a list of `at` lines. The list looks like a Java stack trace, but ZIO builds it differently, and it answers a different question: not "which methods are on the thread's call stack" but "which effects in my code led to this failure". This page shows how to read it, what changes for forked fibers and defects, and how to keep a library from cluttering the trace of its users. It is not about distributed tracing across services, which [Tracing](../../reference/observability/tracing.md) covers.

## What a ZIO Stack Trace Contains

Every call to a ZIO operator, such as `ZIO.fail`, `ZIO#flatMap` or `ZIO.attempt`, takes an implicit `Trace` parameter. The compiler fills it in at compile time with the location of the call: the enclosing package, object and method, the file name and the line number. The location is fixed at compile time.

When a fiber fails, the runtime assembles the trace of the failure from three kinds of locations, most recent first:

1. The effect that was running when the failure happened.
2. The effects that were waiting for its result, which are the remaining steps of the enclosing `for` comprehensions and `ZIO#flatMap` chains.
3. The place where the fiber was forked.

Because the locations come from the fiber and not from the thread, the trace follows the logical flow of the program, including steps after an asynchronous wait such as `ZIO.sleep`.

## Reading a Failure Trace

In the following program, `StartServer.readConfig` waits for a short time and then fails, and `StartServer.startServer` calls it from a `for` comprehension:

```scala mdoc:compile-only
import zio._

object StartServer extends ZIOAppDefault {
  def readConfig: ZIO[Any, String, Int] =
    ZIO.sleep(10.millis) *> ZIO.fail("config missing")

  def startServer: ZIO[Any, String, Unit] =
    for {
      _ <- ZIO.debug("starting")
      _ <- readConfig
    } yield ()

  def run = startServer
}
```

`ZIOAppDefault` logs the failure that the program does not handle. The output is:

```text
starting
timestamp=2026-12-10T19:00:14.091764043Z level=ERROR thread=#zio-fiber-1571225737 message="" cause="java.lang.String: config missing
	at <empty>.StartServer.readConfig(StartServer.scala:5)
	at <empty>.StartServer.startServer(StartServer.scala:10)
"
```

The first line of the cause names the type of the error and its message. Because we failed with a `String`, the type is `java.lang.String`. The first `at` line is the location of the effect that failed: `ZIO.fail` on line 5 of `StartServer.readConfig`. The second line is the effect that is waiting for it: the call to `StartServer.readConfig` on line 10 of `StartServer.startServer`. The `ZIO.sleep` before the failure does not break the chain. `<empty>` is the name Scala gives the default package; code in a package shows the package name in its place.

## Follow a Forked Fiber

A forked fiber has its own trace, and the last line of that trace is the place where the fiber is forked. In the following program, the main fiber forks a worker that fails, waits, and then joins it:

```scala mdoc:compile-only
import zio._

object ForkedWorker extends ZIOAppDefault {
  def worker: ZIO[Any, String, Int] =
    ZIO.sleep(10.millis) *> ZIO.fail("worker failed")

  def run =
    for {
      fiber <- worker.fork
      _     <- ZIO.sleep(50.millis)
      _     <- fiber.join
    } yield ()
}
```

The program prints the following cause:

```text
timestamp=2026-12-10T19:00:16.218195088Z level=ERROR thread=#zio-fiber-1795576352 message="" cause="java.lang.String: worker failed
	at <empty>.ForkedWorker.worker(ForkedWorker.scala:5)
	at <empty>.ForkedWorker.run(ForkedWorker.scala:9)
"
```

The first line points to the failure inside `ForkedWorker.worker`. The second line is line 9 of `ForkedWorker.run`, the call to `ZIO#fork`, not the line of `Fiber#join`. To find which part of the program started the failing fiber, we look at the last line of the trace.

## Read a Defect

A defect is an exception that a ZIO effect did not expect, such as the `NumberFormatException` that `String#toInt` throws below:

```scala mdoc:compile-only
import zio._

object ParseNumber extends ZIOAppDefault {
  def parse(s: String): Task[Int] = ZIO.attempt(s.toInt)

  def run = parse("abc")
}
```

The cause of a defect shows the stack trace of the exception first, followed by the ZIO trace:

```text
timestamp=2026-12-10T19:00:18.048784268Z level=ERROR thread=#zio-fiber-757734291 message="" cause="java.lang.NumberFormatException: For input string: "abc"
	at java.base/java.lang.NumberFormatException.forInputString(NumberFormatException.java:67)
	at java.base/java.lang.Integer.parseInt(Integer.java:662)
	at java.base/java.lang.Integer.parseInt(Integer.java:778)
	at scala.collection.StringOps$.toInt$extension(StringOps.scala:907)
	at ParseNumber$.$anonfun$parse$1(ParseNumber.scala:4)
	at scala.runtime.java8.JFunction0$mcI$sp.apply(JFunction0$mcI$sp.scala:17)
	at zio.ZIOCompanionVersionSpecific.$anonfun$attempt$1(ZIOCompanionVersionSpecific.scala:98)
	at zio.ZIO$.$anonfun$suspendSucceed$1(ZIO.scala:4936)
	at <empty>.ParseNumber.parse(ParseNumber.scala:4)
"
```

The lines down to the `zio.ZIO$` frame are the frames of the exception itself: the JVM code that throws it, and the Scala and ZIO code that calls it. The last line has the same shape as the lines in the failure traces above: it is the location of the `ZIO.attempt` call that is running. The runtime cuts the exception's own frames where they reach the fiber runtime, so the runtime's internals do not appear.

## Keep Library Code Out of the Trace

A library that wraps ZIO operators adds its own locations to the trace of every failure that passes through it. In the following program, `Retry.twice` runs an effect twice and has no `Trace` parameter of its own:

```scala mdoc:compile-only
import zio._

object Retry {
  def twice[R, E, A](zio: ZIO[R, E, A]): ZIO[R, E, A] =
    zio.flatMap(_ => zio)
}

object NoTraceApp extends ZIOAppDefault {
  def run = Retry.twice(ZIO.fail("boom"))
}
```

The trace of the failure has a line inside the library, which says nothing about the code that is wrong:

```text
timestamp=2026-12-10T19:00:19.857688253Z level=ERROR thread=#zio-fiber-1486672283 message="" cause="java.lang.String: boom
	at <empty>.NoTraceApp.run(NoTrace.scala:9)
	at <empty>.Retry.twice(NoTrace.scala:5)
"
```

When the method takes an implicit `Trace` and the calls inside it use that value, the library lines disappear:

```scala mdoc:compile-only
import zio._

object Retry {
  def twice[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
    zio.flatMap(_ => zio)
}

object WithTraceApp extends ZIOAppDefault {
  def run = Retry.twice(ZIO.fail("boom"))
}
```

The trace now contains only the location of the caller:

```text
timestamp=2026-12-10T19:00:21.615219832Z level=ERROR thread=#zio-fiber-2040701953 message="" cause="java.lang.String: boom
	at <empty>.WithTraceApp.run(WithTrace.scala:9)
"
```

To make the compiler enforce this rule inside a library, import `zio.stacktracer.TracingImplicits.disableAutoTrace`. [Passing Traces Through Library Code](../../reference/observability/tracing.md#passing-traces-through-library-code) explains how.

## Print a Trace Yourself

To print the trace of the point where we are, call `ZIO.stackTrace` and render the `StackTrace` with `StackTrace#prettyPrint`:

```scala mdoc:compile-only
import zio._

object CurrentTrace extends ZIOAppDefault {
  def run =
    ZIO.stackTrace.flatMap(trace => Console.printLine(trace.prettyPrint("Current trace:")))
}
```

The program prints the location of the effect that asked for the trace:

```text
Current trace:
	at <empty>.CurrentTrace.run(Current.scala:5)
```

To print the trace of a failure that we recover from, we use `ZIO#catchAllCause` and render the `Cause` with `Cause#prettyPrint`, which stops after about a thousand lines:

```scala mdoc:compile-only
import zio._

val recovered: UIO[Unit] =
  ZIO.fail("config missing").catchAllCause(cause => ZIO.debug(cause.prettyPrint))
```

[Cause](../../reference/core/cause.md) describes every kind of failure that a cause can hold, and [Logging Errors](../../reference/error-management/best-practices/logging-errors.md) shows how to log one.

## Turning Traces Off

ZIO 2 has no switch that turns tracing off. The runtime flags do not include one, and the [migration guide](../migrate/migration-guide.md) explains why: tracing information is captured at compile time, and most of it is allocated once at startup, so it costs far less than in ZIO 1.

## Next Steps

To record where a request spends its time across services, see [Tracing](../../reference/observability/tracing.md). To handle failures instead of reading them, see [Error Management](../../reference/error-management/index.md).
