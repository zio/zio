package zio

import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.io.{ByteArrayOutputStream, PrintStream}
import scala.collection.AbstractIterator

object StackTracesSpec extends ZIOBaseSpec {

  def spec = suite("StackTracesSpec")(
    suite("captureSimpleCause")(
      test("captures a simple failure") {
        for {
          _     <- ZIO.succeed(25)
          value  = ZIO.fail("Oh no!")
          cause <- value.cause
        } yield assert(cause)(causeHasTrace {
          """java.lang.String: Oh no!
            |	at zio.StackTracesSpec.spec.value
            |	at zio.StackTracesSpec.spec
            |""".stripMargin
        })
      }
    ),
    suite("captureMultiMethod")(
      test("captures a deep embedded failure") {
        val deepUnderlyingFailure =
          for {
            _ <- ZIO.succeed(5)
            f <- ZIO.fail("Oh no!").ensuring(ZIO.dieMessage("deep failure"))
          } yield f

        val underlyingFailure =
          for {
            _ <- ZIO.succeed(15)
            f <- deepUnderlyingFailure.ensuring(ZIO.dieMessage("other failure"))
          } yield f

        for {
          _     <- ZIO.succeed(25)
          value  = underlyingFailure
          cause <- value.cause
        } yield assert(cause)(causeHasTrace {
          """java.lang.String: Oh no!
            |	at zio.StackTracesSpec.spec.deepUnderlyingFailure
            |	at zio.StackTracesSpec.spec.underlyingFailure
            |	at zio.StackTracesSpec.spec
            |	Suppressed: java.lang.RuntimeException: deep failure
            |		at zio.StackTracesSpec.spec.deepUnderlyingFailure
            |		at zio.StackTracesSpec.spec.underlyingFailure
            |		at zio.StackTracesSpec.spec
            |		Suppressed: java.lang.RuntimeException: other failure
            |			at zio.StackTracesSpec.spec.underlyingFailure
            |			at zio.StackTracesSpec.spec
            |""".stripMargin
        })
      },
      test("captures a deep embedded failure without suppressing the underlying cause") {
        val deepUnderlyingFailure =
          for {
            _ <- ZIO.succeed(5)
            f <- ZIO.fail("Oh no!").ensuring(ZIO.dieMessage("deep failure"))
          } yield f

        val underlyingFailure =
          for {
            _ <- ZIO.succeed(15)
            // `unit` is a step after the failing effect, which puts `underlyingFailure` in the trace. The final `map` of
            // the `for` can't be used for that: since Scala 3.8, the compiler drops it when it changes nothing.
            f <- deepUnderlyingFailure.unit
          } yield f

        for {
          _     <- ZIO.succeed(25)
          value  = underlyingFailure
          cause <- value.cause
        } yield assert(cause)(causeHasTrace {
          """java.lang.String: Oh no!
            |	at zio.StackTracesSpec.spec.deepUnderlyingFailure
            |	at zio.StackTracesSpec.spec.underlyingFailure
            |	at zio.StackTracesSpec.spec
            |	Suppressed: java.lang.RuntimeException: deep failure
            |		at zio.StackTracesSpec.spec.deepUnderlyingFailure
            |		at zio.StackTracesSpec.spec.underlyingFailure
            |		at zio.StackTracesSpec.spec
            |""".stripMargin
        })
      },
      test("captures the embedded failure") {
        val underlyingFailure =
          for {
            _ <- ZIO.succeed(15)
            f <- ZIO.fail("Oh no!").ensuring(ZIO.dieMessage("other failure"))
          } yield f

        for {
          _     <- ZIO.succeed(25)
          value  = underlyingFailure
          cause <- value.cause
        } yield assert(cause)(causeHasTrace {
          """java.lang.String: Oh no!
            |	at zio.StackTracesSpec.spec.underlyingFailure
            |	at zio.StackTracesSpec.spec
            |	Suppressed: java.lang.RuntimeException: other failure
            |		at zio.StackTracesSpec.spec.underlyingFailure
            |		at zio.StackTracesSpec.spec
            |""".stripMargin
        })
      },
      test("captures a die failure") {
        val underlyingFailure =
          ZIO
            .succeed("ITEM")
            .map(_ => List.empty.head)

        for (cause <- underlyingFailure.cause)
          yield assert(cause)(causeHasTrace {
            if (TestVersion.isScala213 && BuildInfo.optimizationsEnabled)
              """java.util.NoSuchElementException: head of empty list
                |	at zio.StackTracesSpec$.$anonfun$spec
                |	at zio.StackTracesSpec.spec.underlyingFailure
                |	at zio.StackTracesSpec.spec
                |""".stripMargin
            else if (TestVersion.isScala2)
              """java.util.NoSuchElementException: head of empty list
                |	at scala.collection.immutable.Nil$.head
                |	at zio.StackTracesSpec$.$anonfun$spec
                |	at zio.StackTracesSpec.spec.underlyingFailure
                |	at zio.StackTracesSpec.spec
                |""".stripMargin
            else
              """java.util.NoSuchElementException: head of empty list
                |	at scala.collection.immutable.Nil$.head
                |	at zio.StackTracesSpec$.$anonfun
                |	at zio.StackTracesSpec.spec.underlyingFailure
                |	at zio.StackTracesSpec.spec
                |""".stripMargin
          })
      } @@ jvmOnly
    ),
    suite("getOrThrowFiberFailure")(
      test("fills in the external stack trace") {
        def call(): Unit = subcall()
        def subcall2()   = ZIO.fail("boom")
        def subcall(): Unit = Unsafe.unsafe { implicit unsafe =>
          Runtime.default.unsafe
            .run(subcall2())
            .getOrThrowFiberFailure()
        }

        assertThrows(call())(exceptionHasTrace {
          if (TestVersion.isScala2)
            """java.lang.String: boom
              |	at zio.StackTracesSpec.spec.subcall2
              |	at zio.StackTracesSpec.spec.subcall
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at zio.Unsafe$.unsafe
              |	at zio.StackTracesSpec$.subcall
              |	at zio.StackTracesSpec$.call
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at scala.runtime.java8.JFunction0$mcV$sp.apply
              |	at zio.StackTracesSpec$.assertThrows
              |	at zio.StackTracesSpec$.$anonfun$spec
              |""".stripMargin
          else
            """java.lang.String: boom
              |	at zio.StackTracesSpec.spec.subcall2
              |	at zio.StackTracesSpec.spec.subcall
              |	at zio.StackTracesSpec$.subcall$1$$anonfun
              |	at zio.Unsafe$.unsafe
              |	at zio.StackTracesSpec$.subcall
              |	at zio.StackTracesSpec$.call
              |	at zio.StackTracesSpec$.spec$$anonfun$6$$anonfun
              |	at zio.StackTracesSpec$.spec$$anonfun$6$$anonfun$adapted
              |	at zio.StackTracesSpec$.assertThrows
              |	at zio.StackTracesSpec$.spec$$anonfun
              |	at zio.test.TestConstructor$.apply$$anonfun$1$$anonfun
              |""".stripMargin
        })
      }
    ) @@ jvmOnly,
    suite("getOrThrow")(
      test("fills in the external stack trace (as suppressed)") {
        def call(): Unit = subcall()
        def subcall2()   = ZIO.die(new RuntimeException("boom"))
        def subcall(): Unit = Unsafe.unsafe { implicit unsafe =>
          Runtime.default.unsafe
            .run(subcall2())
            .getOrThrow()
        }

        assertThrows(call())(exceptionHasTrace {
          if (TestVersion.isScala2)
            """java.lang.RuntimeException: boom
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at zio.ZIO$.$anonfun$die
              |	at zio.ZIO$.$anonfun$failCause
              |	at zio.internal.FiberRuntime.runLoop
              |	at zio.internal.FiberRuntime.evaluateEffect
              |	at zio.internal.FiberRuntime.start
              |	at zio.Runtime$UnsafeAPIV1.runOrFork
              |	at zio.Runtime$UnsafeAPIV1.run
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at zio.Unsafe$.unsafe
              |	at zio.StackTracesSpec$.subcall
              |	at zio.StackTracesSpec$.call
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at scala.runtime.java8.JFunction0$mcV$sp.apply
              |	at zio.StackTracesSpec$.assertThrows
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at zio.internal.FiberRuntime.runLoop
              |	at zio.internal.FiberRuntime.evaluateEffect
              |	at zio.internal.FiberRuntime.evaluateMessageWhileSuspended
              |	at zio.internal.FiberRuntime.drainQueueOnCurrentThread
              |	at zio.internal.FiberRuntime.run
              |	at zio.internal.ZScheduler$$anon$3.run
              |	Suppressed: zio.Cause$FiberTrace: java.lang.RuntimeException: boom
              |	at zio.StackTracesSpec.spec.subcall2
              |	at zio.StackTracesSpec.spec.subcall
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at zio.Unsafe$.unsafe
              |	at zio.StackTracesSpec$.subcall
              |	at zio.StackTracesSpec$.call
              |	at zio.StackTracesSpec$.$anonfun$spec
              |	at scala.runtime.java8.JFunction0$mcV$sp.apply
              |	at zio.StackTracesSpec$.assertThrows
              |	at zio.StackTracesSpec$.$anonfun$spec
              |""".stripMargin
          else
            """java.lang.RuntimeException: boom
              |	at zio.StackTracesSpec$.subcall2$2$$anonfun
              |	at zio.ZIO$.die$$anonfun
              |	at zio.ZIO$.failCause$$anonfun
              |	at zio.internal.FiberRuntime.runLoop
              |	at zio.internal.FiberRuntime.evaluateEffect
              |	at zio.internal.FiberRuntime.start
              |	at zio.Runtime$UnsafeAPIV1.runOrFork
              |	at zio.Runtime$UnsafeAPIV1.run
              |	at zio.StackTracesSpec$.subcall$2$$anonfun
              |	at zio.Unsafe$.unsafe
              |	at zio.StackTracesSpec$.subcall
              |	at zio.StackTracesSpec$.call
              |	at zio.StackTracesSpec$.spec$$anonfun$7$$anonfun
              |	at zio.StackTracesSpec$.spec$$anonfun$7$$anonfun$adapted
              |	at zio.StackTracesSpec$.assertThrows
              |	at zio.StackTracesSpec$.spec$$anonfun
              |	at zio.test.TestConstructor$.apply$$anonfun$1$$anonfun
              |	at zio.internal.FiberRuntime.runLoop
              |	at zio.internal.FiberRuntime.evaluateEffect
              |	at zio.internal.FiberRuntime.evaluateMessageWhileSuspended
              |	at zio.internal.FiberRuntime.drainQueueOnCurrentThread
              |	at zio.internal.FiberRuntime.run
              |	at zio.internal.ZScheduler$$anon$3.run
              |	Suppressed: zio.Cause$FiberTrace: java.lang.RuntimeException: boom
              |	at zio.StackTracesSpec.spec.subcall2
              |	at zio.StackTracesSpec.spec.subcall
              |	at zio.StackTracesSpec$.subcall$2$$anonfun
              |	at zio.Unsafe$.unsafe
              |	at zio.StackTracesSpec$.subcall
              |	at zio.StackTracesSpec$.call
              |	at zio.StackTracesSpec$.spec$$anonfun$7$$anonfun
              |	at zio.StackTracesSpec$.spec$$anonfun$7$$anonfun$adapted
              |	at zio.StackTracesSpec$.assertThrows
              |	at zio.StackTracesSpec$.spec$$anonfun
              |	at zio.test.TestConstructor$.apply$$anonfun$1$$anonfun
              |""".stripMargin
        })
      }
    ) @@ jvmOnly,
    // Last, because the tests above expect lambda names that Scala 3 numbers in the order of the tests
    suite("foldZIO")(
      test("operators that map the error keep the trace of the original failure") {
        val failure                                = new RuntimeException("Oh no!")
        val underlyingFailure: Task[Nothing]       = ZIO.fail(failure)
        val either: Task[Either[Int, Int]]         = underlyingFailure
        val option: Task[Option[Int]]              = underlyingFailure
        val left: IO[Either[Throwable, Int], Int]  = either.left
        val right: IO[Either[Int, Throwable], Int] = either.right

        val operators = Chunk[(String, IO[Any, Any])](
          "mapError"       -> underlyingFailure.mapError(_.getMessage),
          "mapBoth"        -> underlyingFailure.mapBoth(_.getMessage, (a: Any) => a),
          "mapAttempt"     -> either.mapAttempt(_.toString),
          "left"           -> left,
          "unleft"         -> left.unleft,
          "right"          -> right,
          "unright"        -> right.unright,
          "some"           -> option.some,
          "unsome"         -> option.some.unsome,
          "orElseOptional" -> option.some.orElseOptional(ZIO.succeed(1)),
          "none"           -> option.none,
          "head"           -> underlyingFailure.map((_: Any) => List(1)).head
        )

        val origin = "\tat zio.StackTracesSpec.spec.underlyingFailure\n"

        for {
          traces <- ZIO.foreach(operators) { case (name, effect) =>
                      effect.cause.map(cause => name -> strip(cause.trace.prettyPrint))
                    }
        } yield assertTrue(traces.filterNot { case (_, trace) => trace.startsWith(origin) }.isEmpty)
      },
      test("keeps the log spans and annotations of the original failure once") {
        val effect = ZIO.logSpan("span")(ZIO.logAnnotate("key", "value")(ZIO.fail("Oh no!")))

        for {
          cause <- effect.mapBoth(_.length, (a: Any) => a).cause
        } yield assertTrue(
          cause.spans.map(_.label) == List("span"),
          cause.annotations == Map("key" -> "value")
        )
      },
      test("takes the trace of the typed failure only, when there are several causes") {
        val typed  = ZIO.fail("Oh no!")
        val defect = ZIO.dieMessage("defect")

        for {
          cause <- typed.ensuring(defect).mapBoth(_.length, (a: Any) => a).cause
          trace  = cause.trace.prettyPrint
        } yield assertTrue(trace.contains("spec.typed"), !trace.contains("spec.defect"))
      },
      test("does not add the trace of the original failure to a failure that has a trace") {
        val first  = ZIO.fail("first")
        val second = ZIO.fail("second")

        for {
          expected <- second.exit
          effect   <- first.catchAll(_ => second).cause
          exit     <- first.catchAll(_ => expected).cause
        } yield assertTrue(
          effect.trace.prettyPrint.contains("spec.second"),
          !effect.trace.prettyPrint.contains("spec.first"),
          expected.causeOption.map(_.trace) == Some(exit.trace)
        )
      },
      test("does not change a failure that has annotations but no trace") {
        val first  = ZIO.logAnnotate("step", "first")(ZIO.fail("first"))
        val second = ZIO.logAnnotate("step", "second")(ZIO.fail("second"))

        for {
          untraced <- second.exit.map(_.untraced)
          cause    <- first.catchAll(_ => untraced).cause
        } yield assertTrue(cause.annotations == Map("step" -> "second"), cause.trace.isEmpty)
      },
      test("a defect without a trace gets the trace of the original failure") {
        val first = ZIO.fail("first")

        for {
          cause <- first.catchAll(_ => Exit.die(new RuntimeException("defect"))).cause
        } yield assertTrue(cause.isDie, cause.trace.prettyPrint.contains("spec.first"))
      },
      test("an error handler that loops does not grow the stack") {
        // Two call sites, because `ZIO.stackTrace` merges adjacent frames that have the same location
        def ping(n: Int): UIO[Int] =
          if (n <= 0) ZIO.stackTrace.map(_.size)
          else ZIO.fail("ping").catchAll(_ => pong(n - 1))
        def pong(n: Int): UIO[Int] =
          ZIO.fail("pong").catchAll(_ => ping(n - 1))

        for {
          few  <- ping(10)
          many <- ping(10000)
        } yield assertTrue(many == few)
      }
    )
  ) @@ sequential

  // set to true to print traces
  private val debug = false

  private val locationRegex =
    """(\$\d+)?\((\w|\$)+\.(scala|java):\d+\)$""".r

  private def assertThrows[T](task: => T)(expected: Assertion[Throwable]) =
    try {
      val value = task
      assert(value)(assertion("expected an exception")(_ => false))
    } catch {
      case exception: Throwable =>
        assert(exception)(expected)
    }

  def strip(trace: String) = {
    if (debug) println(trace)
    val stripped = trace.linesIterator.map(locationRegex.replaceAllIn(_, ""))
    dedupe(stripped.filterNot(_.isEmpty)).mkString("", "\n", "\n")
  }

  def causeHasTrace(expected: String): Assertion[Cause[Any]] =
    hasField("stackTrace", strippedStackTrace, equalTo(expected))

  def exceptionHasTrace(expected: String): Assertion[Throwable] =
    hasField("stackTrace", strippedStackTrace, equalTo(expected))

  def strippedStackTrace(cause: Cause[Any]): String =
    strip(cause.prettyPrint)

  def strippedStackTrace(exception: Throwable): String = {
    val buffer = new ByteArrayOutputStream
    exception.printStackTrace(new PrintStream(buffer))
    strip(buffer.toString)
  }

  def dedupe[A](it: Iterator[A]): Iterator[A] = new AbstractIterator[A] {
    private var current =
      if (it.hasNext) Some(it.next()) else None

    override def hasNext =
      current.isDefined

    override def next(): A = {
      while (it.hasNext) {
        val next = it.next()
        if (!current.contains(next)) {
          try return current.get
          finally current = Some(next)
        }
      }

      try current.get
      finally current = None
    }
  }
}
