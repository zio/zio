---
id: fatals
title: "Fatal Errors"
description: "Learn about fatal errors in ZIO — VirtualMachineError and its subtypes on the JVM — that bypass all error handling operators and immediately terminate the application."
keywords:
  - "fatal errors"
  - "VirtualMachineError"
  - "StackOverflowError"
  - "OutOfMemoryError"
  - "reportFatal"
  - "catastrophic errors"
  - "JVM errors"
---

In ZIO on the JVM platform, the `VirtualMachineError` and all its subtypes, such as `StackOverflowError` and `OutOfMemoryError`, are the only errors considered fatal by the ZIO runtime. A fatal error never becomes a defect and never reaches a `Cause`, so no error handling operator can catch it: not `ZIO#catchAll`, not `ZIO#catchAllDefect`, and not `ZIO#sandbox`. Instead, the runtime passes the error to its report-fatal function. By default, this function prints the stack trace and, on the JVM, ends the process with `System.exit(-1)`; on Scala Native and Scala.js, it prints the stack trace and rethrows the error. The fiber does not run its finalizers, so `ensuring` finalizers and the `release` actions of `acquireRelease` are skipped, and resources may leak.

:::note[Scala.js]
On Scala.js, the JavaScript engine never throws `VirtualMachineError` instances at runtime, so in practice no error is ever classified as fatal by the ZIO runtime on Scala.js. The fatal-error category exists in ZIO's shared code (the fatal check runs on every platform), but it is never triggered by the JS engine.
:::

:::note
Which errors count as fatal is not configurable. `Runtime.addFatal` has been deprecated since ZIO 2.1.22: it leaves the runtime unchanged and only prints a deprecation message. `ZIO.isFatal` and `ZIO.isFatalWith` have been deprecated since ZIO 2.1.21. To change what happens when a fatal error occurs, use the `Runtime.setReportFatal` layer.
:::

Here is an example of manually creating a fatal error. Although we are ignoring all expected and unexpected errors, the fatal error ends the whole application:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    ZIO
      .attempt(
        throw new StackOverflowError(
          "The call stack pointer exceeds the stack bound."
        )
      )
      .catchAll(_ => ZIO.unit)       // ignoring all expected errors
      .catchAllDefect(_ => ZIO.unit) // ignoring all unexpected errors
}
```

The output will be something like this:

```scala
java.lang.StackOverflowError: The call stack pointer exceeds the stack bound.
at zio.examples.MainApp$.$anonfun$run$1(MainApp.scala:10)
at zio.ZIO$.liftedTree1$1(ZIO.scala:2603)
at zio.ZIO$.$anonfun$attempt$1(ZIO.scala:2603)
at zio.ZIO$.$anonfun$isFatalWith$1(ZIO.scala:3571)
at zio.internal.FiberContext.runUntil(FiberContext.scala:410)
at zio.internal.FiberContext.run(FiberContext.scala:111)
at zio.Runtime.unsafeRunWithRefs(Runtime.scala:400)
  ...
**** WARNING ****
Catastrophic error encountered. Application not safely interrupted. Resources may be leaked. Check the logs for more details and consider providing `Runtime.setReportFatal` to capture context.
```

On the JVM and Scala Native, the `**** WARNING ****` block is printed by the shutdown hook of `ZIOApp` after a fatal error. The report-fatal function it refers to is set with the `Runtime.setReportFatal` layer, which replaces the default way to report fatal errors.
