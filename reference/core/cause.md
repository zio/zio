# Cause

> Cause[E] losslessly encodes the full story of a fiber failure, including expected errors, defects, interruptions, and their sequential or parallel composition.

The `ZIO[R, E, A]` effect is polymorphic in values of type `E` and we can work with any error type that we want, but there is a lot of information that is not inside an arbitrary `E` value. So as a result ZIO needs somewhere to store things like **unexpected errors or defects**, **stack and execution traces**, **cause of fiber interruptions**, and so forth.

ZIO is very strict about preserving the full information related to a failure. It captures all type of errors into the `Cause` data type. ZIO uses `Cause[E]` to store the full story of failure, so its error model is **lossless**. It doesn't throw away information related to the failure result. So we can figure out exactly what happened during the operation of our effects.

It is important to note that `Cause` is the underlying data type for the ZIO data type, and we don't usually deal with it directly. Even though we do not deal with it very often, anytime we want, we can access the `Cause` data structure, which gives us total access to all parallel and sequential errors in our codebase.

## Cause Internals

ZIO uses a data structure from functional programming called a _semiring_ for the `Cause` data type. **It allows us to take a base type `E` that represents the error type and then capture the sequential and parallel composition of errors in a fully lossless fashion**.

The following snippet shows how `Cause` is designed as a semiring data structure:

```scala
sealed abstract class Cause[+E] extends Product with Serializable { self =>
  import Cause._
  def trace: StackTrace = ???

  final def ++[E1 >: E](that: Cause[E1]): Cause[E1] = Then(self, that)
  final def &&[E1 >: E](that: Cause[E1]): Cause[E1] = Both(self, that)
}

object Cause extends Serializable {
  case object Empty extends Cause[Nothing]
  final case class Fail[+E](value: E, override val trace: StackTrace) extends Cause[E]
  final case class Die(value: Throwable, override val trace: StackTrace) extends Cause[Nothing]
  final case class Interrupt(fiberId: FiberId, override val trace: StackTrace) extends Cause[Nothing]
  final case class Stackless[+E](cause: Cause[E], stackless: Boolean) extends Cause[E]
  final case class Then[+E](left: Cause[E], right: Cause[E]) extends Cause[E]
  final case class Both[+E](left: Cause[E], right: Cause[E]) extends Cause[E]
}
```

Using the `Cause` data structure described above, ZIO can capture all errors inside the application.

## Cause Variations

There are several causes for various errors. In this section, we will describe each of these causes. We will see how they can be created manually or how they will be automatically generated as the underlying error management data type of a ZIO application.

### Empty

The `Empty` cause indicates the lack of errors. We use `Cause.empty` constructor to create an `Empty` cause. Using `ZIO.failCause` we can create a ZIO effect that has an empty cause:

```scala
import zio._

ZIO.failCause(Cause.empty).cause.debug
// Empty
```

Also, we can use `ZIO#cause` to uncover the underlying cause of an effect. For example, we know that `ZIO.succeed(5)` has no errors. So, let's check that:

```
ZIO.succeed(5).cause.debug
// Empty

ZIO.attempt(5).cause.debug
// Empty
```

### Fail

The `Fail` cause indicates the cause of an _expected error_ of type `E`. We can create one using the `Cause.fail` constructor:

```scala
import zio._

ZIO.failCause(Cause.fail("Oh uh!")).cause.debug
// Fail(Oh uh!,Stack trace for thread "zio-fiber-1531091476":
// 	at <empty>.MainApp.run(MainApp.scala:4))
```

Let's uncover the cause of some ZIO effects especially when we combine them:

```scala
import zio._

ZIO.fail("Oh uh!").cause.debug
// Fail(Oh uh!,Stack trace for thread "zio-fiber-698715231":
// 	at <empty>.MainApp.run(MainApp.scala:13)
// 	at <empty>.MainApp.run(MainApp.scala:14)
// 	at <empty>.MainApp.run(MainApp.scala:15))

(ZIO.fail("Oh uh!") *> ZIO.dieMessage("Boom!") *> ZIO.interrupt).cause.debug
// Fail(Oh uh!,Stack trace for thread "zio-fiber-698715231":
// 	at <empty>.MainApp.run(MainApp.scala:14)
// 	at <empty>.MainApp.run(MainApp.scala:15))

(ZIO.fail("Oh uh!") <*> ZIO.fail("Oh Error!")).cause.debug
// Fail(Oh uh!,Stack trace for thread "zio-fiber-698715231":
// 	at <empty>.MainApp.run(MainApp.scala:15))

val myApp: ZIO[Any, String, Int] =
  for {
    i <- ZIO.succeed(5)
    _ <- ZIO.fail("Oh uh!")
    _ <- ZIO.dieMessage("Boom!")
    _ <- ZIO.interrupt
  } yield i
myApp.cause.debug
// Fail(Oh uh!,Stack trace for thread "zio-fiber-698715231":
// 	at <empty>.MainApp.myApp(MainApp.scala:7)
// 	at <empty>.MainApp.run(MainApp.scala:16))
```

### Die

The `Die` cause indicates a defect, an _unexpected failure_ of type `Throwable`. It contains the stack trace of the defect that occurred; [Read a ZIO Stack Trace](../../guides/how-to/read-a-zio-stack-trace.md) explains how to read it. We can use `Cause.die` to create one:

```scala
import zio._

ZIO.failCause(Cause.die(new Throwable("Boom!"))).cause.debug
// Die(java.lang.Throwable: Boom!,Stack trace for thread "zio-fiber-1023562655":
// 	at <empty>.MainApp.run(MainApp.scala:4))
```

If we have a bug in our code and something throws an unexpected exception, that information would be described inside a `Die`. Let's try to investigate some ZIO code that will die:

```scala
import zio._

ZIO.succeed(5 / 0).cause.debug
// Die(java.lang.ArithmeticException: / by zero,Stack trace for thread "zio-fiber-823502090":
// 	at <empty>.MainApp.run(MainApp.scala:5))

ZIO.dieMessage("Boom!").cause.debug
// Stackless(Die(java.lang.RuntimeException: Boom!,Stack trace for thread "zio-fiber-823502090":
// 	at <empty>.MainApp.run(MainApp.scala:6)),true)
```

It is worth noting that the latest example is wrapped by the `Stackless` cause in the previous example. We will discuss `Stackless` further, but for now, it is enough to know that `Stackless` includes fewer stack traces than the `Die` cause.

### Interrupt

The `Interrupt` cause indicates a fiber interruption which contains information of the _fiber id_ of the interrupted fiber, and also the corresponding stack trace. Let's try an example of:

```scala
import zio._

ZIO.interrupt.cause.debug
// Interrupt(Runtime(744260102,1796149593456,),Stack trace for thread "zio-fiber-744260102":
// 	at <empty>.MainApp.run(MainApp.scala:5))

ZIO.never.fork
  .flatMap(f => f.interrupt *> f.join)
  .cause
  .debug
// Interrupt(Runtime(744260102,1796149593456,),Stack trace for thread "zio-fiber-834839257":
// 	at <empty>.MainApp.run(MainApp.scala:7))
```

### Stackless

The `Stackless` cause stores stack traces and execution traces. It has a boolean `stackless` flag which denotes whether the ZIO runtime should print the full stack trace of the inner cause or just print a few lines of it.

For example, `ZIO.dieMessage` uses `Stackless`:

```scala
import zio._

ZIO.dieMessage("Boom!").cause.debug
// Stackless(Die(java.lang.RuntimeException: Boom!,Stack trace for thread "zio-fiber-1484374156":
// 	at <empty>.MainApp.run(MainApp.scala:4)),true)
```

So when we run it the following stack traces will be printed:

```scala
timestamp=2026-12-01T18:26:53.706316262Z level=ERROR thread=#zio-fiber-1150183083 message="" cause="java.lang.RuntimeException: Boom!
	at <empty>.MainApp.run(MainApp.scala:4)
"
```

While `ZIO.die` doesn't use `Stackless` cause:

```scala
import zio._

ZIO.die(new Throwable("Boom!")).cause.debug
// Die(java.lang.Throwable: Boom!,Stack trace for thread "zio-fiber-1992608660":
// 	at <empty>.MainApp.run(MainApp.scala:4))
```

So it prints the full stack trace:

```scala
timestamp=2026-12-01T18:27:27.543626183Z level=ERROR thread=#zio-fiber-182841700 message="" cause="java.lang.Throwable: Boom!
	at MainApp$.$anonfun$run$1(MainApp.scala:4)
	...
	at <empty>.MainApp.run(MainApp.scala:4)
"
```

### Both

When we are doing parallel computation, the effect can fail for more than one reason. If we are doing two things at once and both of them fail then we actually have two errors. So, the `Both` cause stores the composition of two parallel causes.

For example, if we run two parallel fibers with `zipPar` and all of them fail, their causes will be encoded with `Both`:

```scala
import zio._

val myApp: ZIO[Any, String, Unit] =
  for {
    f1 <- ZIO.fail("Oh uh!").fork
    f2 <- ZIO.dieMessage("Boom!").fork
    _ <- (f1 <*> f2).join
  } yield ()
myApp.cause.debug
// Both(Fail(Oh uh!,Stack trace for thread "zio-fiber-747408311":
// 	at <empty>.MainApp.myApp(MainApp.scala:6)),Stackless(Die(java.lang.RuntimeException: Boom!,Stack trace for thread "zio-fiber-1032102359":
// 	at <empty>.MainApp.myApp(MainApp.scala:7)),true))
```

If we run the `myApp` effect, the logged cause holds both errors, the failure and the defect, each with the trace of the fiber that produced it:

```scala
timestamp=2026-12-01T18:27:50.809228459Z level=ERROR thread=#zio-fiber-1193779289 message="" cause="java.lang.RuntimeException: Boom!
	at <empty>.MainApp.myApp(MainApp.scala:7)
java.lang.String: Oh uh!
	at <empty>.MainApp.myApp(MainApp.scala:6)
"
```

Other parallel operators are also the same, for example, ZIO encodes the underlying cause of `(ZIO.fail("Oh uh!") <&> ZIO.dieMessage("Boom!"))` with the `Both` cause.

### Then

ZIO uses `Then` cause to encode sequential errors. For example, if we perform ZIO's analog of `try-finally` (e.g. `ZIO#ensuring`), and both `try` and `finally` blocks fail, their causes are encoded with `Then`:

```scala
import zio._

val myApp =
  ZIO.fail("first")
    .ensuring(ZIO.die(throw new Exception("second")))

myApp.cause.debug
// Then(Fail(first,Stack trace for thread "zio-fiber-1879044621":
// 	at <empty>.MainApp.myApp(MainApp.scala:5)
// 	at <empty>.MainApp.myApp(MainApp.scala:6)
// 	at <empty>.MainApp.run(MainApp.scala:8)),Die(java.lang.Exception: second,Stack trace for thread "zio-fiber-1879044621":
// 	at <empty>.MainApp.myApp(MainApp.scala:6)
// 	at <empty>.MainApp.run(MainApp.scala:8)))
```

If we run the `myApp` effect, we can see the following stack trace:

```scala
timestamp=2026-12-01T18:20:13.650930603Z level=ERROR thread=#zio-fiber-43572816 message="" cause="java.lang.String: first
	at <empty>.MainApp.myApp(MainApp.scala:5)
	at <empty>.MainApp.myApp(MainApp.scala:6)
	Suppressed: java.lang.Exception: second
		at MainApp$.$anonfun$myApp$3(MainApp.scala:6)
		...
		at <empty>.MainApp.myApp(MainApp.scala:6)
"
```

As we can see in the above stack trace, the first failure is reported first, and the second defect is listed after it as `Suppressed`.

## Inspecting and Transforming a Cause

When we do get hold of a `Cause`, for example with `ZIO#sandbox`, `ZIO#cause` or `Exit.Failure`, its methods answer questions about it and rebuild it. The examples below use a cause with a typed failure that happened in parallel with a defect:

```scala
import zio._

val boom  = new IllegalStateException("boom")
val cause: Cause[String] = Cause.fail("declined") && Cause.die(boom)
```

### Querying the Parts

The query methods return the parts of a cause without changing it. `Cause#failureOption`, `Cause#dieOption` and `Cause#interruptOption` return the first part of each kind, `Cause#failures` and `Cause#defects` return all of them, and `Cause#failureOrCause` returns the first typed failure on the `Left`, or the rest of the cause when there is none:

```scala
cause.failureOption
// res10: Option[String] = Some(value = "declined")
cause.dieOption.map(_.getMessage)
// res11: Option[String] = Some(value = "boom")
cause.failureOrCause
// res12: Either[String, Cause[Nothing]] = Left(value = "declined")
cause.isFailure
// res13: Boolean = true
cause.isDie
// res14: Boolean = true
```

`Cause#failureTraceOption` returns the first failure together with its `StackTrace`, and `Cause#isTraced` tells whether the cause has any trace at all.

### Removing Parts

These methods drop the parts we do not want to handle. `Cause#stripFailures` discards the typed failures, `Cause#keepDefects` keeps only the defects (`None` when there are none), `Cause#stripSomeDefects` removes the defects that a partial function matches, and `Cause#filter` keeps the nodes that satisfy a predicate:

```scala
cause.stripFailures.isFailure
// res15: Boolean = false
cause.keepDefects.map(_.defects.map(_.getMessage))
// res16: Option[List[String]] = Some(value = List("boom"))
cause.stripSomeDefects { case _: IllegalStateException => () }.map(_.isDie)
// res17: Option[Boolean] = Some(value = false)
```

`Cause#linearize` splits a cause into the set of its parallel branches, each one a sequential chain of failures:

```scala
cause.linearize.size
// res18: Int = 2
```

`Cause.flipCauseOption` turns a `Cause[Option[E]]` into an `Option[Cause[E]]` by removing the failures whose error is `None`.

### Converting to a Throwable

Code outside ZIO usually wants a single `Throwable`. `Cause#squash`, available when the error type is a `Throwable`, picks one: the first typed failure, otherwise an `InterruptedException` when the cause has an interruption, otherwise the first defect. `Cause#squashWith` takes a function that turns a typed failure into a `Throwable`. `Cause#squashTrace` and `Cause#squashTraceWith` do the same and also add the whole pretty-printed cause to the `Throwable` as a suppressed exception, so that nothing is lost when it is logged:

```scala
cause.squashWith(new RuntimeException(_)).getMessage
// res19: String = "declined"
```

ZIO also has a `Throwable` that carries a whole cause: `FiberFailure`. `Exit#getOrThrowFiberFailure` and the `unsafe.run(...).getOrThrowFiberFailure()` call of a `Runtime` throw one, so it is what Java or Scala code catches when a ZIO effect run from it fails. Its message is the message of the first failure, defect or interruption, its `Throwable#getCause` is the first defect (or the first typed failure when that is a `Throwable`), and its `toString` and `printStackTrace` render the whole cause:

```scala
val fiberFailure = FiberFailure(cause)
// fiberFailure: FiberFailure = FiberFailure(
//   cause = Both(
//     left = Fail(
//       value = "declined",
//       trace = StackTrace(fiberId = None, stackTrace = IndexedSeq())
//     ),
//     right = Die(
//       value = java.lang.IllegalStateException: boom,
//       trace = StackTrace(fiberId = None, stackTrace = IndexedSeq())
//     )
//   )
// )

fiberFailure.getMessage
// res20: String = "declined"
fiberFailure.getCause.getMessage
// res21: String = "boom"
fiberFailure.cause == cause
// res22: Boolean = true
```

To catch it from an unsafe run:

```scala
Unsafe.unsafe { implicit unsafe =>
  try Runtime.default.unsafe.run(ZIO.fail("declined")).getOrThrowFiberFailure()
  catch { case FiberFailure(failed) => failed.failureOption }
}
// res23: Option[Any] = Some(value = "declined")
```

### Traces and Log Context

Each `Fail`, `Die` and `Interrupt` node carries a `StackTrace`, and the log spans and annotations that were active when it happened. `Cause#mapTrace`, `Cause#spanned`, `Cause#mapSpans` and `Cause#mapAnnotations` change them, and `Cause#foldLog` folds a cause like `Cause#fold` while also passing each node's spans and annotations. A custom `ZLogger` uses these to render a cause with its log context. `Cause#foldContext` is the general fold behind the others: it takes a `Cause.Folder`, which has one method per kind of node.

## See Also

- [Error Management](../error-management/index.md) — How ZIO's operators create, combine, inspect, and recover from the failures, defects, and interruptions that a `Cause` records.
- [Exit](exit.md) — The result of a finished fiber, which carries a `Cause` when the fiber fails.
