---
id: error-accumulation
title: "Error Accumulation"
description: "Collect all errors from a set of effects instead of short-circuiting on the first failure, using ZIO.validate, ZIO.validatePar, ZIO.validateFirst, and related combinators."
keywords:
  - "error accumulation"
  - "validate"
  - "validatePar"
  - "validateFirst"
  - "validateFirstPar"
  - "validateWithPar"
  - "partitionPar"
  - "fail-fast"
  - "NonEmptyList"
  - "parallel validation"
---

Sequential combinators such as `ZIO#zip` and `ZIO.foreach` stop when they reach the first error and return immediately. So their policy on error management is to fail fast.

In the following example, we can see that the `ZIO#zip` operator will fail as soon as it reaches the first failure. As a result, we only see the first error in the stack trace:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val f1: ZIO[Any, Nothing, Int] = ZIO.succeed(1)
  val f2: ZIO[Any, String, Int]  = ZIO.fail("Oh uh!").as(2)
  val f3: ZIO[Any, Nothing, Int] = ZIO.succeed(3)
  val f4: ZIO[Any, String, Int]  = ZIO.fail("Oh no!").as(4)

  val myApp: ZIO[Any, String, (Int, Int, Int, Int)] =
    f1 zip f2 zip f3 zip f4

  def run = myApp.debug
}

// Output:
// <FAIL> Fail(Oh uh!,Stack trace for thread "zio-fiber-1661474628":
// 	at <empty>.MainApp.f2(MainApp.scala:5)
// 	at <empty>.MainApp.myApp(MainApp.scala:10)
// 	at <empty>.MainApp.run(MainApp.scala:12))
// timestamp=2026-12-01T17:43:57.657137409Z level=ERROR thread=#zio-fiber-1789472445 message="" cause="java.lang.String: Oh uh!
// 	at <empty>.MainApp.f2(MainApp.scala:5)
// 	at <empty>.MainApp.myApp(MainApp.scala:10)
// 	at <empty>.MainApp.run(MainApp.scala:12)
// "
```

There is also the [`ZIO.foreach`](../control-flow/index.md) operator that takes a collection and an effectful operation, then tries to apply the transformation to all elements of the collection. This operator also has the same error management behavior. It fails when it encounters the first error:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val myApp: ZIO[Any, String, List[Int]] =
    ZIO.foreach(List(1, 2, 3, 4, 5)) { n =>
      if (n < 4)
        ZIO.succeed(n)
      else
        ZIO.fail(s"$n is not less than 4")
    }

  def run = myApp.debug
}

// Output:
// <FAIL> Fail(4 is not less than 4,Stack trace for thread "zio-fiber-638500817":
// 	at <empty>.MainApp.myApp(MainApp.scala:9)
// 	at <empty>.MainApp.myApp(MainApp.scala:5)
// 	at <empty>.MainApp.run(MainApp.scala:12))
// timestamp=2026-12-01T17:44:09.904653222Z level=ERROR thread=#zio-fiber-1893511316 message="" cause="java.lang.String: 4 is not less than 4
// 	at <empty>.MainApp.myApp(MainApp.scala:9)
// 	at <empty>.MainApp.myApp(MainApp.scala:5)
// 	at <empty>.MainApp.run(MainApp.scala:12)
// "
```

There are some situations when we need to collect all potential errors in a computation rather than failing fast. In this section, we will discuss operators that accumulate errors as well as successes.

## When to Use

Use `ZIO.validate` when processing a collection and you want to accumulate all errors, accepting that successes are discarded if any error occurs — the effect fails with the complete error list or succeeds with all results. Use `ZIO.validateFirst` instead when you need only the first success and want errors accumulated solely to report why every element failed. Use `ZIO.partition` when a mix of errors and successes is always a valid combined outcome — `partition` always succeeds, placing errors and successes in separate lists in the success channel rather than failing the overall effect.

## `ZIO#validate`

It is similar to the `ZIO#zip` operator, it sequentially zips two ZIO effects together, if both effects fail, it combines their causes with `Cause.Then`:

```scala
trait ZIO[-R, +E, +A] {
  def validate[R1 <: R, E1 >: E, B](that: => ZIO[R1, E1, B])(implicit
    zippable: Zippable[A, B]
  ): ZIO[R1, E1, zippable.Out]
}
```

Like `zip`, it uses `Zippable` to flatten the result, so `a validate b validate c` on three `Int` effects gives `(Int, Int, Int)` rather than `((Int, Int), Int)`. `ZIO#validatePar` does not flatten: it returns `(A, B)`, so chained calls give nested tuples.

If none of the effectful operations fails, it results like the `zip` operator. Otherwise, when it reaches the first error it won't stop, instead, it will continue the zip operation until it reaches the final effect while combining:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val f1 = ZIO.succeed(1).debug
  val f2 = ZIO.succeed(2) *> ZIO.fail("Oh uh!")
  val f3 = ZIO.succeed(3).debug
  val f4 = ZIO.succeed(4) *> ZIO.fail("Oh error!")
  val f5 = ZIO.succeed(5).debug

  val myApp: ZIO[Any, String, (Int, Int, Int)] =
    f1 validate f2 validate f3 validate f4 validate f5

  def run = myApp.cause.debug.uncause
}

// Output:
// 1
// 3
// 5
// Then(Fail(Oh uh!,Stack trace for thread "zio-fiber-210610357":
// 	at <empty>.MainApp.f2(MainApp.scala:5)
// 	at <empty>.MainApp.myApp(MainApp.scala:11)
// 	at <empty>.MainApp.run(MainApp.scala:13)),Fail(Oh error!,Stack trace for thread "zio-fiber-210610357":
// 	at <empty>.MainApp.f4(MainApp.scala:7)
// 	at <empty>.MainApp.myApp(MainApp.scala:11)
// 	at <empty>.MainApp.run(MainApp.scala:13)))
// timestamp=2026-12-01T17:44:24.110107380Z level=ERROR thread=#zio-fiber-169428200 message="" cause="java.lang.String: Oh uh!
// 	at <empty>.MainApp.f2(MainApp.scala:5)
// 	at <empty>.MainApp.myApp(MainApp.scala:11)
// 	at <empty>.MainApp.run(MainApp.scala:13)
// 	Suppressed: java.lang.String: Oh error!
// 		at <empty>.MainApp.f4(MainApp.scala:7)
// 		at <empty>.MainApp.myApp(MainApp.scala:11)
// 		at <empty>.MainApp.run(MainApp.scala:13)
// "
```

The `ZIO#validatePar` operator is similar to the `ZIO#validate` operator zips two effects but in parallel. As this operator doesn't fail fast, unlike the `ZIO#zipPar` if it reaches a failure, it won't interrupt another running effect. If both effects fail, it will combine their causes with `Cause.Both`:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val f1 = ZIO.succeed(1).debug
  val f2 = ZIO.succeed(2) *> ZIO.fail("Oh uh!")
  val f3 = ZIO.succeed(3).debug
  val f4 = ZIO.succeed(4) *> ZIO.fail("Oh error!")
  val f5 = ZIO.succeed(5).debug

  val myApp: ZIO[Any, String, ((((Int, Int), Int), Int), Int)] =
    f1 validatePar f2 validatePar f3 validatePar f4 validatePar f5

  def run = myApp.cause.map(_.untraced).debug.uncause
}

// One possible output:
// 3
// 5
// 1
// Both(Fail(Oh uh!,StackTrace.none),Fail(Oh error!,StackTrace.none))
// timestamp=2026-12-01T17:44:37.974141791Z level=ERROR thread=#zio-fiber-125516509 message="" cause="java.lang.String: Oh uh!
// java.lang.String: Oh error!
// "
```

In addition, it has a `ZIO#validateWith` variant, which is useful for providing combiner function (`f: (A, B) => C`) to combine pair values. `ZIO#validateWithPar` is its parallel version; when both effects fail, it combines their causes with `Cause.Both`:

```scala
trait ZIO[-R, +E, +A] {
  def validateWith[R1 <: R, E1 >: E, B, C](that: => ZIO[R1, E1, B])(f: (A, B) => C): ZIO[R1, E1, C]
  def validateWithPar[R1 <: R, E1 >: E, B, C](that: => ZIO[R1, E1, B])(f: (A, B) => C): ZIO[R1, E1, C]
}
```

## `ZIO.validate`

This operator is very similar to the `ZIO.foreach` operator. It transforms all elements of a collection using the provided effectful operation, but it collects all errors in the error channel, as well as the success values in the success channel.

It is similar to the `ZIO.partition` but it is an exceptional operator which means it collects errors in the error channel and success in the success channel:

```scala
object ZIO {
  def validate[R, E, A, B](in: Collection[A])(
    f: A => ZIO[R, E, B]
  ): ZIO[R, ::[E], Collection[B]]

  def validate[R, E, A, B](in: NonEmptyChunk[A])(
    f: A => ZIO[R, E, B]
  ): ZIO[R, ::[E], NonEmptyChunk[B]]
}
```

Another difference is that this operator is lossy, which means if there are errors all successes will be lost.

In the lossy scenario, it will collect all errors in the error channel, which cause the failure:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val res: ZIO[Any, ::[String], List[Int]] =
    ZIO.validate(List.range(1, 7)){ n =>
      if (n < 5)
        ZIO.succeed(n)
      else
        ZIO.fail(s"$n is not less than 5")
    }
  def run = res.debug
}

// Output:
// <FAIL> Fail(List(5 is not less than 5, 6 is not less than 5),Stack trace for thread "zio-fiber-1136458208":
// 	at <empty>.MainApp.res(MainApp.scala:5)
// 	at <empty>.MainApp.run(MainApp.scala:11))
// timestamp=2026-12-01T17:44:48.929165318Z level=ERROR thread=#zio-fiber-425203494 message="" cause="scala.collection.immutable.$colon$colon: List(5 is not less than 5, 6 is not less than 5)
// 	at <empty>.MainApp.res(MainApp.scala:5)
// 	at <empty>.MainApp.run(MainApp.scala:11)
// "
```

In the success scenario when we have no errors at all, all the successes will be collected in the success channel:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val res: ZIO[Any, ::[String], List[Int]] =
    ZIO.validate(List.range(1, 4)){ n =>
      if (n < 5)
        ZIO.succeed(n)
      else
        ZIO.fail(s"$n is not less than 5")
    }
  def run = res.debug
}

// Output:
// List(1, 2, 3)
```

Two more notes:

1. The `ZIO.validate` operator is sequential, so we can use the `ZIO.validatePar` version to do the computation in parallel. It has the same signature and also fails with all the errors:

   ```scala
   object ZIO {
     def validatePar[R, E, A, B](in: Collection[A])(
       f: A => ZIO[R, E, B]
     ): ZIO[R, ::[E], Collection[B]]
   }
   ```

2. The `ZIO.validateDiscard` and `ZIO.validateParDiscard` operators are mostly similar to their non-discard versions, except they discard the successes. So the type of the success channel will be `Unit`.

## `ZIO.validateFirst`

It runs `f` on each element in order and stops at the first success, which it returns. When every element fails, it fails with all the errors:

```scala
object ZIO {
  def validateFirst[R, E, A, B](in: Collection[A])(
    f: A => ZIO[R, E, B]
  ): ZIO[R, Collection[E], B]
}
```

In the failure scenario, it will collect all errors in the failure channel, and it causes the failure:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val res: ZIO[Any, List[String], Int] =
    ZIO.validateFirst(List.range(5, 10)) { n =>
      if (n < 5)
        ZIO.succeed(n)
      else
        ZIO.fail(s"$n is not less than 5")
    }
  def run = res.debug
}
// Output:
// <FAIL> Fail(List(5 is not less than 5, 6 is not less than 5, 7 is not less than 5, 8 is not less than 5, 9 is not less than 5),StackTrace.none)
// timestamp=2026-12-01T17:45:18.577504727Z level=ERROR thread=#zio-fiber-1304047863 message="" cause="scala.collection.immutable.$colon$colon: List(5 is not less than 5, 6 is not less than 5, 7 is not less than 5, 8 is not less than 5, 9 is not less than 5)
// "
```

In the success scenario it will return the first success value:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val res: ZIO[Any, List[String], Int] =
    ZIO.validateFirst(List.range(1, 4)) { n =>
      if (n < 5)
        ZIO.succeed(n)
      else
        ZIO.fail(s"$n is not less than 5")
    }
  def run = res.debug
}

// Output:
// 1
```

`ZIO.validateFirstPar` runs `f` on all elements in parallel. It succeeds with the first success to complete and interrupts the other fibers; when every element fails, it fails with all the errors:

```scala
object ZIO {
  def validateFirstPar[R, E, A, B](in: Collection[A])(
    f: A => ZIO[R, E, B]
  ): ZIO[R, Collection[E], B]
}
```

## `ZIO.partition`

The partition operator takes an iterable and effectful function that transforms each value of the iterable and finally creates a tuple of both failures and successes in the success channel.

```scala
object ZIO {
  def partition[R, E, A, B](in: => Iterable[A])(
    f: A => ZIO[R, E, B]
  ): ZIO[R, Nothing, (Iterable[E], Iterable[B])]
}
```

Note that this operator is an unexceptional effect, which means the type of the error channel is `Nothing`. So using this operator, if we reach a failure case, the whole effect doesn't fail. This is similar to the `List#partition` in the standard library:

Let's try an example of collecting even numbers from the range of 0 to 7:

```scala mdoc:compile-only
import zio._

val res: ZIO[Any, Nothing, (Iterable[String], Iterable[Int])] =
  ZIO.partition(List.range(0, 7)){ n =>
    if (n % 2 == 0)
      ZIO.succeed(n)
    else
      ZIO.fail(s"$n is not even")
  }
res.debug

// Output:
// (List(1 is not even, 3 is not even, 5 is not even),List(0, 2, 4, 6))
```

`ZIO.partitionPar` has the same signature and runs `f` on the elements in parallel:

```scala
object ZIO {
  def partitionPar[R, E, A, B](in: => Iterable[A])(
    f: A => ZIO[R, E, B]
  ): ZIO[R, Nothing, (Iterable[E], Iterable[B])]
}
```
