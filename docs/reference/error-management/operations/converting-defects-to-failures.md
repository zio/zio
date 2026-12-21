---
id: converting-defects-to-failures
title: "Converting Defects to Failures"
description: "Convert ZIO defects back to typed failures using absorb and resurrect operators to recover from unexpected errors in your error handling flow."
keywords:
  - "absorb Operator"
  - "resurrect Operator"
  - "Defect to Failure Conversion"
  - "Error Recovery"
  - "Cause Handling"
  - "Die Causes"
  - "Interruption Handling"
---

Both `ZIO#resurrect` and `ZIO#absorb` are symmetrical opposite of the `ZIO#orDie` operator. The `ZIO#orDie` takes failures from the error channel and converts them into defects, whereas the `ZIO#absorb` and `ZIO#resurrect` take defects and convert them into failures:

```scala
trait ZIO[-R, +E, +A] {
  def absorb(implicit ev: E IsSubtypeOfError Throwable): ZIO[R, Throwable, A]
  def absorbWith(f: E => Throwable): ZIO[R, Throwable, A]
  def resurrect(implicit ev1: E IsSubtypeOfError Throwable): ZIO[R, Throwable, A]
}
```

## When to Use

Use `ZIO#absorb` or `ZIO#resurrect` when you need to treat all defects uniformly as `Throwable` failures — for example, to pipe a defect-prone effect into code that handles `Throwable` through the typed error channel. Use [`ZIO#unrefine` or `ZIO#unrefineWith`](error-refinement.md) instead when you want to promote only specific defects to typed domain errors while leaving all other defects untyped. Prefer `resurrect` over `absorb` when fiber interruption should remain an interruption rather than being collapsed into a typed `Throwable` failure.

Below are examples of the `ZIO#absorb` and `ZIO#resurrect` operators:

```scala mdoc:compile-only
import zio._

val effect1 =
  ZIO.fail(new IllegalArgumentException("wrong argument"))  // ZIO[Any, IllegalArgumentException, Nothing]
    .orDie                                                  // ZIO[Any, Nothing, Nothing]
    .absorb                                                 // ZIO[Any, Throwable, Nothing]
    .refineToOrDie[IllegalArgumentException]                // ZIO[Any, IllegalArgumentException, Nothing]

val effect2 =
  ZIO.fail(new IllegalArgumentException("wrong argument"))  // ZIO[Any, IllegalArgumentException , Nothing]
    .orDie                                                  // ZIO[Any, Nothing, Nothing]
    .resurrect                                              // ZIO[Any, Throwable, Nothing]
    .refineToOrDie[IllegalArgumentException]                // ZIO[Any, IllegalArgumentException, Nothing]
```

So what is the difference between `ZIO#absorb` and `ZIO#resurrect` operators?

The `ZIO#absorb` can recover from both `Die` and `Interrupt` causes, as long as the interruption comes from the effect itself (for example `ZIO.interrupt`); when the fiber is interrupted from outside, there is nothing to absorb and the fiber ends with the interruption. Using this operator we can absorb failures, defects and interruptions using `ZIO#absorb` operation. It attempts to convert all causes into a failure, throwing away all information about the cause of the error:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val effect1 =
    ZIO.dieMessage("Boom!") // ZIO[Any, Nothing, Nothing]
      .absorb               // ZIO[Any, Throwable, Nothing]
      .ignore
  val effect2 =
    ZIO.interrupt           // ZIO[Any, Nothing, Nothing]
      .absorb               // ZIO[Any, Throwable, Nothing]
      .ignore

  def run =
    (effect1 <*> effect2)
      .debug("application exited successfully")
}
```

The output would be as below:

```scala
application exited successfully: ()
```

Whereas, the `ZIO#resurrect` will only recover from `Die` causes:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val effect1 =
    ZIO
      .dieMessage("Boom!") // ZIO[Any, Nothing, Nothing]
      .resurrect           // ZIO[Any, Throwable, Nothing]
      .ignore
  val effect2 =
    ZIO.interrupt          // ZIO[Any, Nothing, Nothing]
      .resurrect           // ZIO[Any, Throwable, Nothing]
      .ignore

  def run =
    (effect1 <*> effect2)
      .debug("couldn't recover from fiber interruption")
}
```

And, here is the output:

```scala
<FAIL> couldn't recover from fiber interruption: Interrupt(Runtime(158410124,1796146976128,),Stack trace for thread "zio-fiber-158410124":
	at <empty>.MainApp.effect2(MainApp.scala:10)
	at <empty>.MainApp.effect2(MainApp.scala:11)
	at <empty>.MainApp.effect2(MainApp.scala:12)
	at <empty>.MainApp.run(MainApp.scala:15)
	at <empty>.MainApp.run(MainApp.scala:16))
timestamp=2026-12-01T17:42:56.212833650Z level=ERROR thread=#zio-fiber-501539086 message="" cause="java.lang.InterruptedException: Interrupted by thread "zio-fiber-158410124"
	at <empty>.MainApp.effect2(MainApp.scala:10)
	at <empty>.MainApp.effect2(MainApp.scala:11)
	at <empty>.MainApp.effect2(MainApp.scala:12)
	at <empty>.MainApp.run(MainApp.scala:15)
	at <empty>.MainApp.run(MainApp.scala:16)
"
```
