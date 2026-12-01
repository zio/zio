---
id: sequential-and-parallel-errors
title: "Sequential and Parallel Errors"
description: "Understand how ZIO handles multiple errors from sequential and parallel compositions using Cause.Then, Cause.Both, and the parallelErrors combinator."
keywords:
  - "sequential errors"
  - "parallel errors"
  - "Cause.Then"
  - "Cause.Both"
  - "parallelErrors"
  - "error composition"
---

A simple and regular ZIO application usually fails with one error, which is the first error encountered by the ZIO runtime:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val fail = ZIO.fail("Oh uh!")
  val die = ZIO.dieMessage("Boom!")
  val interruption = ZIO.interrupt

  def run = (fail <*> die) *> interruption
}
```

This application will fail with the first error which is "Oh uh!":

```scala
timestamp=2026-12-01T17:41:47.506447895Z level=ERROR thread=#zio-fiber-1768863075 message="" cause="java.lang.String: Oh uh!
	at <empty>.MainApp.fail(MainApp.scala:4)
	at <empty>.MainApp.run(MainApp.scala:8)
"
```

In some cases, we may run into multiple errors. When we perform parallel computations, the application may fail due to multiple errors:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run = ZIO.fail("Oh!") <&> ZIO.fail("Uh!")
}
```

If we run this application, the logged cause holds both failures, `Oh!` and `Uh!`, one from each of the two fibers that run in parallel:

```scala
timestamp=2026-12-01T17:41:55.044497011Z level=ERROR thread=#zio-fiber-1418190242 message="" cause="java.lang.String: Oh!
	at <empty>.MainApp.run(MainApp.scala:4)
java.lang.String: Uh!
	at <empty>.MainApp.run(MainApp.scala:4)
"
```

ZIO has a combinator called `ZIO#parallelErrors` that exposes all parallel failure errors in the error channel:

```scala mdoc:compile-only
import zio._

val result: ZIO[Any, ::[String], Nothing] =
  (ZIO.fail("Oh uh!") <&> ZIO.fail("Oh Error!")).parallelErrors
```

Note that this operator is only for failures, not defects or interruptions. When the cause contains at least one typed failure, `parallelErrors` keeps the failures and drops any defects and interruptions in the cause. When the cause contains no typed failure, it passes through unchanged.

Resource-safety operators like `ZIO#ensuring` can also produce multiple sequential errors. Regardless of whether the original effect succeeds or fails, the finalizer always runs and is uninterruptible. The finalizer is an unexceptional effect (`URIO`), so it cannot fail with a typed error, but it can die. If it dies, both the original error and the finalizer's defect are recorded — creating multiple sequential errors:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run = ZIO.fail("Oh uh!").ensuring(ZIO.dieMessage("Boom!"))
}
```

When we run this application, we can see that the original failure (`Oh uh!`) is reported first, and the finalizer's defect (`Boom!`) is listed after it as `Suppressed`:

```scala
timestamp=2026-12-01T17:42:02.294745910Z level=ERROR thread=#zio-fiber-189292242 message="" cause="java.lang.String: Oh uh!
	at <empty>.MainApp.run(MainApp.scala:4)
	Suppressed: java.lang.RuntimeException: Boom!
		at <empty>.MainApp.run(MainApp.scala:4)
"
```
