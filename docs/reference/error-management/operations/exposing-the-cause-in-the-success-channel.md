---
id: exposing-the-cause-in-the-success-channel
title: "Exposing the Cause in The Success Channel"
description: "Expose the full Cause[E] graph in the success channel using ZIO#cause, or the whole Exit using ZIO#exit, then submerge it back with ZIO#uncause or ZIO#unexit."
keywords:
  - "cause"
  - "uncause"
  - "exit"
  - "exitWith"
  - "unexit"
  - "Cause"
  - "success channel"
  - "error inspection"
---

Using the `ZIO#cause` operation we can expose the [cause](../../core/cause.md), and then by using `ZIO#uncause` we can reverse this operation:

```scala
trait ZIO[-R, +E, +A] {
  def cause: URIO[R, Cause[E]]
  def uncause[E1 >: E](implicit ev: A IsSubtypeOfOutput Cause[E1]): ZIO[R, E1, Unit]
}
```

In the following example, we expose and then untrace the underlying cause:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val f1: ZIO[Any, String, Int] =
    ZIO.fail("Oh uh!").as(1)

  val f2: ZIO[Any, String, Int] =
    ZIO.fail("Oh error!").as(2)

  val myApp: ZIO[Any, String, (Int, Int)] = f1 zipPar f2

  def run = myApp.cause.map(_.untraced).debug
}
```

Sometimes the [`ZIO#mapErrorCause`](map-operations.md#ziomaperrorziomaperrorcause) operator is a better choice when we just want to map the underlying cause without exposing the cause.

## Exposing the `Exit`

`ZIO#exit` goes one step further than `ZIO#cause`: the effect succeeds with an [`Exit`](../../core/exit.md), which is `Exit.Success` with the value or `Exit.Failure` with the full `Cause`. Unlike `ZIO#either`, which exposes typed failures only, the `Exit` also holds defects. `ZIO#unexit` reverses the operation, and `ZIO#exitWith` passes the `Exit` to a function that returns the next effect:

```scala
trait ZIO[-R, +E, +A] {
  def exit: URIO[R, Exit[E, A]]
  def exitWith[R1 <: R, E1, B](f: Exit[E, A] => ZIO[R1, E1, B]): ZIO[R1, E1, B]
  def unexit[E1 >: E, A2](implicit ev: A <:< Exit[E1, A2]): ZIO[R, E1, A2]
}
```

In the following example, a failed payment is turned into an `Exit`, restored to a failure, and described as a message:

```scala mdoc:compile-only
import zio._

val payment: ZIO[Any, String, Int] = ZIO.fail("card declined")

val exposed: ZIO[Any, Nothing, Exit[String, Int]] = payment.exit

val restored: ZIO[Any, String, Int] = exposed.unexit

val described: ZIO[Any, Nothing, String] =
  payment.exitWith {
    case Exit.Success(amount) => ZIO.succeed(s"charged $amount")
    case Exit.Failure(cause)  => ZIO.succeed(s"payment failed: ${cause.failureOption}")
  }
```

`ZIO#exitWith` succeeds with `"payment failed: Some(card declined)"` here.
