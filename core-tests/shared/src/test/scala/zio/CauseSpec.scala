package zio

import zio.Cause.{Both, Die, Empty, Fail, Interrupt, Stackless, Then, empty}
import zio.test.Assertion._
import zio.test.TestAspect.samples
import zio.test._

import scala.annotation.tailrec

object CauseSpec extends ZIOBaseSpec {

  def spec = suite("CauseSpec")(
    suite("Cause")(
      test("`Cause#died` and `Cause#stripFailures` are consistent") {
        check(causes)(c => assert(c.keepDefects)(if (c.isDie) isSome(anything) else isNone))
      },
      test("`Cause.equals` is symmetric") {
        check(causes, causes)((a, b) => assert(a == b)(equalTo(b == a)))
      },
      test("`Cause.equals` and `Cause.hashCode` satisfy the contract") {
        check(equalCauses) { case (a, b) =>
          assert(a.hashCode)(equalTo(b.hashCode))
        }
      },
      test("`Cause.equals` discriminates between `Die` and `Fail`") {
        val t     = new RuntimeException
        val left  = Cause.die(t)
        val right = Cause.fail(t)
        assert(left)(not(equalTo(right)))
      },
      test("`Cause#untraced` removes all traces") {
        check(causes) { c =>
          assert(c.untraced.traces.headOption)(isNone || isSome(equalTo(StackTrace.none)))
        }
      },
      test("`Cause.failures is stack safe") {
        val n     = 100000
        val cause = List.fill(n)(Cause.fail("fail")).reduce(_ && _)
        assert(cause.failures.length)(equalTo(n))
      }
    ),
    suite("Then")(
      test("`Then.equals` satisfies associativity") {
        check(causes, causes, causes) { (a, b, c) =>
          assert((a ++ b) ++ c)(equalTo(a ++ (b ++ c))) &&
          assert(a ++ (b ++ c))(equalTo((a ++ b) ++ c))
        }
      },
      test("`Then.equals` satisfies distributivity") {
        check(causes, causes, causes) { (a, b, c) =>
          assert(a ++ (b && c))(equalTo((a ++ b) && (a ++ c))) &&
          assert((a && b) ++ c)(equalTo((a ++ c) && (b ++ c)))
        }
      },
      test("`Then.equals` distributes `Then` over `Both` even in the presence of `Empty`") {
        check(causes, causes) { (a, b) =>
          assert(a ++ (empty && b))(equalTo(a && (a ++ b))) &&
          assert(a ++ (b && empty))(equalTo((a ++ b) && a)) &&
          assert(a ++ (empty && empty))(equalTo(a && a)) &&
          assert((empty && b) ++ a)(equalTo(a && (b ++ a))) &&
          assert((b && empty) ++ a)(equalTo((b ++ a) && a)) &&
          assert((empty && empty) ++ a)(equalTo(a && a))
        }
      }
    ),
    suite("Both")(
      test("`Both.equals` satisfies associativity") {
        check(causes, causes, causes) { (a, b, c) =>
          assert((a && b) && c)(equalTo(a && (b && c))) &&
          assert(a && (b && c))(equalTo((a && b) && c))
        }
      },
      test("`Both.equals` satisfies distributivity") {
        check(causes, causes, causes) { (a, b, c) =>
          assert((a ++ b) && (a ++ c))(equalTo(a ++ (b && c))) &&
          assert((a ++ c) && (b ++ c))(equalTo((a && b) ++ c))
        }
      },
      test("`Both.equals` satisfies commutativity") {
        check(causes, causes)((a, b) => assert(Both(a, b))(equalTo(Both(b, a))))
      },
      test("`Both.equals` distributes `Then` over `Both` even in the presence of `Empty`") {
        check(causes, causes) { (a, b) =>
          assert(a && (a ++ b))(equalTo(a ++ (empty && b))) &&
          assert((a ++ b) && a)(equalTo(a ++ (b && empty))) &&
          assert(a && a)(equalTo(a ++ (empty && empty))) &&
          assert(a && (b ++ a))(equalTo((empty && b) ++ a)) &&
          assert((b ++ a) && a)(equalTo((b && empty) ++ a)) &&
          assert(a && a)(equalTo((empty && empty) ++ a))
        }
      }
    ),
    suite("Stackless")(
      test("`Stackless` is excluded from equals") {
        check(causes) { c =>
          assert(Cause.stackless(c))(equalTo(c)) &&
          assert(c)(equalTo(Cause.stackless(c)))
        }
      },
      test("`Stackless` is excluded from hashCode") {
        check(causes)(c => assert(Cause.stackless(c).hashCode)(equalTo(c.hashCode)))
      }
    ),
    suite("Empty")(
      test("`Empty` is empty element for `Then`") {
        check(causes) { c =>
          assert(c ++ empty)(equalTo(c)) &&
          assert(empty ++ c)(equalTo(c))
        }
      },
      test("`Empty` is empty element for `Both`") {
        check(causes) { c =>
          assert(c && empty)(equalTo(c)) &&
          assert(empty && c)(equalTo(c))
        }
      }
    ),
    suite("Monad Laws:")(
      test("Left identity") {
        check(causes)(c => assert(c.flatMap(Cause.fail(_)))(equalTo(c)))
      },
      test("Right identity") {
        check(errors, errorCauseFunctions)((e, f) => assert(Cause.fail(e).flatMap(f))(equalTo(f(e))))
      },
      test("Associativity") {
        check(causes, errorCauseFunctions, errorCauseFunctions) { (c, f, g) =>
          assert(c.flatMap(f).flatMap(g))(equalTo(c.flatMap(e => f(e).flatMap(g))))
        }
      }
    ),
    suite("squash")(
      test("returns the typed failure of a cause that also has a defect and an interruption") {
        val failure = new RuntimeException("failure")
        val defect  = new RuntimeException("defect")
        val cause   = Cause.interrupt(FiberId.None) && Cause.die(defect) && Cause.fail(failure)
        assertTrue(cause.squash eq failure)
      },
      test("returns the defect of a cause that has an interruption before it") {
        val defect = new RuntimeException("defect")
        val cause  = Cause.interrupt(FiberId.None) && Cause.die(defect)
        assertTrue(cause.squash eq defect)
      },
      test("returns the defect of a cause that has an interruption after it") {
        val defect = new RuntimeException("defect")
        val cause  = Cause.die(defect) ++ Cause.interrupt(FiberId.None)
        assertTrue(cause.squash eq defect)
      },
      test("returns the first of two typed failures") {
        val first  = new RuntimeException("first")
        val second = new RuntimeException("second")
        val cause  = Cause.fail(first) && Cause.fail(second)
        assertTrue(cause.squash eq first)
      },
      test("returns the first of two defects") {
        val first  = new RuntimeException("first")
        val second = new RuntimeException("second")
        val cause  = Cause.die(first) && Cause.die(second)
        assertTrue(cause.squash eq first)
      },
      test("returns an `InterruptedException` with the ids of the fibers for an interruption") {
        val fiber1   = FiberId.Runtime(1, 0L, Trace.empty)
        val fiber2   = FiberId.Runtime(2, 0L, Trace.empty)
        val squashed = (Cause.interrupt(fiber1) && Cause.interrupt(fiber2)).squash
        assertTrue(
          squashed.isInstanceOf[InterruptedException],
          squashed.getMessage == "Interrupted by fibers: #1, #2"
        )
      },
      test("returns an `InterruptedException` without a message for an empty cause") {
        val squashed = Cause.empty.squash
        assertTrue(squashed.isInstanceOf[InterruptedException], squashed.getMessage == null)
      }
    ),
    test("squashWith returns the defect of a cause that also has an interruption") {
      val defect = new RuntimeException("defect")
      val cause  = Cause.interrupt(FiberId.None) && Cause.die(defect)
      assertTrue(cause.squashWith((_: Nothing) => new RuntimeException("failure")) eq defect)
    },
    test("squashTrace returns the defect of a cause that also has an interruption") {
      val defect = new RuntimeException("defect")
      val cause  = Cause.interrupt(FiberId.None) && Cause.die(defect)
      assertTrue(cause.squashTrace eq defect)
    },
    test("squashTraceWith returns the defect of a cause that also has an interruption") {
      val defect = new RuntimeException("defect")
      val cause  = Cause.interrupt(FiberId.None) && Cause.die(defect)
      assertTrue(cause.squashTraceWith((_: Nothing) => new RuntimeException("failure")) eq defect)
    },
    test("Exit#toTry returns the defect of a cause that also has an interruption") {
      val defect = new RuntimeException("defect")
      val exit   = Exit.failCause(Cause.interrupt(FiberId.None) && Cause.die(defect))
      assertTrue(exit.toTry.failed.get eq defect)
    },
    test("Exit#getOrThrow throws the defect of a cause that also has an interruption") {
      val defect = new RuntimeException("defect")
      val exit   = Exit.failCause(Cause.interrupt(FiberId.None) && Cause.die(defect))
      for {
        thrown <- ZIO.attempt(Unsafe.unsafe(implicit unsafe => exit.getOrThrow())).flip
      } yield assertTrue(thrown eq defect)
    },
    suite("squashTraceWith")(
      test("converts Cause to original exception with ZTraces in root cause") {
        val throwable = (Gen.alphaNumericString <*> Gen.alphaNumericString).flatMap { case (msg1, msg2) =>
          Gen
            .elements(
              new IllegalArgumentException(msg2),
              // null cause can't be replaced using Throwable.initCause() on the JVM
              new IllegalArgumentException(msg2, null)
            )
            .map(new Throwable(msg1, _))
        }
        val failOrDie = Gen.elements[Throwable => Cause[Throwable]](Cause.fail(_), Cause.die(_))
        check(throwable, failOrDie) { (e, makeCause) =>
          val rootCause        = makeCause(e)
          val cause            = rootCause
          val causeMessage     = e.getCause.getMessage
          val throwableMessage = e.getMessage
          val renderedCause    = Cause.stackless(cause).prettyPrint
          val squashed         = cause.squashTraceWith(identity)

          assert(squashed)(
            equalTo(e) &&
              hasMessage(equalTo(throwableMessage)) &&
              hasThrowableCause(isSubtype[IllegalArgumentException](hasMessage(equalTo(causeMessage)))) &&
              hasSuppressed(exists(hasMessage(equalTo(renderedCause))))
          )
        }
      } @@ TestAspect.unix
    ),
    suite("unified")(
      test("a stackless cause does not remove the stack trace of the causes after it") {
        def boom(message: String) =
          new RuntimeException(message) {
            setStackTrace(Array(new StackTraceElement("Service", "call", "Service.scala", 1)))
          }
        def traced(cause: Cause[Throwable]) = cause.unified.map(u => (u.message, u.trace.nonEmpty)).toMap
        val a                               = Cause.stackless(Cause.die(boom("a")))
        val b                               = Cause.die(boom("b"))
        val expected                        = Map("a" -> false, "b" -> true)
        assertTrue(
          traced(a ++ b) == expected,
          traced(b ++ a) == expected,
          traced(a && b) == expected,
          traced(Cause.stackless(b ++ b)) == Map("b" -> false),
          traced(Cause.stackless(b && b)) == Map("b" -> false),
          traced(Cause.stackless(Cause.stack(b))) == Map("b" -> true),
          traced(Cause.stackless(Cause.fail(boom("c")))) == Map("c" -> false)
        )
      }
    ),
    suite("stripSomeDefects")(
      test("returns `Some` with remaining causes") {
        val c1       = Cause.die(new NumberFormatException("can't parse to int"))
        val c2       = Cause.die(new ArithmeticException("division by zero"))
        val cause    = Cause.Both(c1, c2)
        val stripped = cause.stripSomeDefects { case _: NumberFormatException => }
        assert(stripped)(isSome(equalTo(c2)))
      },
      test("returns `None` if there are no remaining causes") {
        val cause    = Cause.die(new NumberFormatException("can't parse to int"))
        val stripped = cause.stripSomeDefects { case _: NumberFormatException => }
        assert(stripped)(isNone)
      }
    ),
    suite("toString")(
      test("not fail with StackOverflowError") {
        @tailrec
        def genCause(current: Cause[String], depth: Int): Cause[String] =
          if (depth <= 0) {
            current
          } else {
            genCause(Both(current, Cause.fail(s"Error$depth")), depth - 1)
          }

        val cause = genCause(Cause.fail("Error"), 20000)

        assert(cause.toString)(anything)
      } @@ TestAspect.jvmOnly,
      test("return properly structured string for nested cause") {
        val fiberId    = FiberId(123, 456, Trace.empty)
        val stackTrace = StackTrace(fiberId, Chunk.empty)

        val cause = Both(
          Both(
            Both(
              Stackless(Empty, true),
              Die(new Exception("Ex1"), stackTrace)
            ),
            Empty
          ),
          Both(
            Fail(new Exception("Ex2"), stackTrace),
            Then(
              Empty,
              Interrupt(fiberId, stackTrace)
            )
          )
        )

        val expected =
          """Both(Both(Both(Stackless(Empty,true),Die(java.lang.Exception: Ex1,Stack trace for thread "zio-fiber-123":
            |)),Empty),Both(Fail(java.lang.Exception: Ex2,Stack trace for thread "zio-fiber-123":
            |),Then(Empty,Interrupt(Runtime(123,456000,),Stack trace for thread "zio-fiber-123":
            |))))""".stripMargin

        assert(cause.toString)(equalTo(expected))
      },
      test("return properly structured string for simple causes") {
        val fiberId    = FiberId(123, 456, Trace.empty)
        val stackTrace = StackTrace(fiberId, Chunk.empty)

        val simpleCauseExpectation = Seq(
          (Empty, "Empty"),
          (
            Die(new Exception("Ex1"), stackTrace),
            """Die(java.lang.Exception: Ex1,Stack trace for thread "zio-fiber-123":
              |)""".stripMargin
          ),
          (
            Fail(new Exception("Ex2"), stackTrace),
            """Fail(java.lang.Exception: Ex2,Stack trace for thread "zio-fiber-123":
              |)""".stripMargin
          ),
          (
            Fail("Boom", StackTrace.none),
            "Fail(Boom,StackTrace.none)"
          ),
          (
            Interrupt(fiberId, stackTrace),
            """Interrupt(Runtime(123,456000,),Stack trace for thread "zio-fiber-123":
              |)""".stripMargin
          )
        )

        simpleCauseExpectation.foldLeft(assertTrue(true)) { case (assertion, (cause, expectation)) =>
          assertion && assert(cause.toString)(equalTo(expectation))
        }
      }
    ),
    suite("filter")(
      test("fail.filter(false)") {
        val f1 = Cause.fail(())
        val f2 = f1.filter(_ => false)
        assertTrue(f2.isEmpty)
      },
      test("fail.filter(true)") {
        val f1 = Cause.fail(())
        val f2 = f1.filter(_ => true)
        assert(f2)(Assertion.equalTo(f1))
      },
      test("interrupt.filter(false)") {
        val f1 = Cause.interrupt(FiberId.apply(0, 42, implicitly))
        val f2 = f1.filter(_ => false)
        assertTrue(f2.isEmpty)
      },
      test("interrupt.filter(true)") {
        val f1 = Cause.interrupt(FiberId.apply(0, 42, implicitly))
        val f2 = f1.filter(_ => true)
        assert(f2)(Assertion.equalTo(f1))
      },
      test("die.filter(false)") {
        val f1 = Cause.die(new RuntimeException())
        val f2 = f1.filter(_ => false)
        assertTrue(f2.isEmpty)
      },
      test("die.filter(true)") {
        val f1 = Cause.die(new RuntimeException())
        val f2 = f1.filter(_ => true)
        assert(f2)(Assertion.equalTo(f1))
      },
      test("stackless.filter(false)") {
        val f1 = Cause.Stackless(Cause.fail(()), true)
        val f2 = f1.filter(_ => false)
        assertTrue(f2.isEmpty)
      },
      test("stackless.filter(true)") {
        val f1 = Cause.Stackless(Cause.fail(()), true)
        val f2 = f1.filter(_ => true)
        assert(f2)(Assertion.equalTo(f1))
      }, {
        val f1      = Cause.fail(())
        val f2      = Cause.interrupt(FiberId.apply(0, 42, implicitly))
        val andThen = Cause.Then(f1, f2)
        suite("andThen")(
          test("filter(false)") {
            val filt = andThen.filter(_ => false)
            assertTrue(filt.isEmpty)
          },
          test("filter(true)") {
            val filt = andThen.filter(_ => true)
            assert(filt)(Assertion.equalTo(andThen))
          },
          test("filter(isInterruped)") {
            val filt = andThen.filter(_.isInterrupted)
            assert(filt)(Assertion.equalTo(f2))
          },
          test("filter(isFailure)") {
            val filt = andThen.filter(_.isFailure)
            assert(filt)(Assertion.equalTo(f1))
          }
        )
      }, {
        val f1   = Cause.fail(())
        val f2   = Cause.interrupt(FiberId.apply(0, 42, implicitly))
        val both = Cause.Both(f1, f2)
        suite("both")(
          test("filter(false)") {
            val filt = both.filter(_ => false)
            assertTrue(filt.isEmpty)
          },
          test("filter(true)") {
            val filt = both.filter(_ => true)
            assert(filt)(Assertion.equalTo(both))
          },
          test("filter(isInterruped)") {
            val filt = both.filter(_.isInterrupted)
            assert(filt)(Assertion.equalTo(f2))
          },
          test("filter(isFailure)") {
            val filt = both.filter(_.isFailure)
            assert(filt)(Assertion.equalTo(f1))
          }
        )
      },
      test("traversal") {
        val c1   = Cause.fail("foo")
        val c2   = Cause.fail("bar")
        val c3   = Cause.fail("baz")
        val c23  = Cause.Both(c2, c3)
        val c123 = Cause.Both(c1, c23)

        val bldr = Seq.newBuilder[(Seq[String], Boolean)]
        val c = c123.filter { c =>
          val res = !c.isInstanceOf[Cause.Both[?]]
          bldr += (c.failures -> res)
          res
        }

        zio.test.assert(c)(Assertion.equalTo(c1)) &&
        zio.test.assert(bldr.result()) {
          equalTo {
            Seq(
              Seq("foo")        -> true,
              Seq("bar")        -> true,
              Seq("baz")        -> true,
              Seq("bar", "baz") -> false
            )
          }
        }
      }
    ),
    suite("searches and folds match plain recursive references")(
      test("failureOrCause and failureTraceOrCause match the first Fail") {
        assertTrue(
          tableCauses.forall { c =>
            val expected = c.failureOption match {
              case Some(error) => Left(error)
              case None        => Right(c)
            }
            val expectedTrace = c.failureTraceOption match {
              case Some(errorAndTrace) => Left(errorAndTrace)
              case None                => Right(c)
            }
            sameEither(c.failureOrCause, expected) && sameEither(c.failureTraceOrCause, expectedTrace)
          },
          fail1.failureOrCause == Left("e1"),
          tracedFail.failureTraceOrCause == Left(("e2", traced)),
          Then(die, fail1).failureOrCause == Left("e1"),
          die.failureOrCause.toOption.exists(_ eq die)
        )
      },
      test("isInterruptedOnly matches the IsInterruptedOnly folder") {
        assertTrue(
          tableCauses.forall(c => c.isInterruptedOnly == referenceFold(c)(Cause.Folder.IsInterruptedOnly)),
          Empty.isInterruptedOnly,
          Then(Empty, Empty).isInterruptedOnly,
          Stackless(Both(interrupt, Empty), true).isInterruptedOnly,
          !Both(interrupt, die).isInterruptedOnly,
          !fail1.isInterruptedOnly
        )
      },
      test("keepDefects matches the fold that keeps the Die nodes") {
        assertTrue(
          tableCauses.forall(c => c.keepDefects.map(shape) == referenceKeepDefects(c).map(shape)),
          tracedDie.keepDefects.map(shape) == Some(shape(tracedDie)),
          Stackless(die, true).keepDefects.map(shape) == Some(shape(Stackless(die, true))),
          fail1.keepDefects.isEmpty,
          interrupt.keepDefects.isEmpty,
          Empty.keepDefects.isEmpty
        )
      },
      test("isInterruptedOnly and the first-leaf accessors match the references on generated causes") {
        def first[A](c: Cause[String])(pf: PartialFunction[Cause[Any], A]): Option[A] =
          referenceLeaves(c).collectFirst(pf)
        check(causes) { c =>
          assertTrue(
            c.isInterruptedOnly == referenceFold(c)(Cause.Folder.IsInterruptedOnly),
            c.failureOption == first(c) { case Fail(e, _) => e },
            c.dieOption == first(c) { case Die(t, _) => t },
            c.interruptOption == first(c) { case Interrupt(id, _) => id },
            c.isDie == first(c) { case Die(_, _) => () }.isDefined
          )
        }
      },
      test("isInterruptedOnly and the first-leaf accessors on nested causes") {
        val leftNested  = Then(Then(Then(interrupt, interrupt), interrupt), die)
        val rightNested = Both(interrupt, Then(interrupt, Both(interrupt, fail1)))
        val bothNested  = Both(Then(interrupt, Empty), Then(Stackless(interrupt, true), tracedDie))
        assertTrue(
          !leftNested.isInterruptedOnly,
          !rightNested.isInterruptedOnly,
          !bothNested.isInterruptedOnly,
          Then(Then(interrupt, interrupt), Both(interrupt, interrupt)).isInterruptedOnly,
          leftNested.dieOption.isDefined,
          rightNested.failureOption == Some("e1"),
          bothNested.dieOption.isDefined,
          Then(Then(fail1, tracedFail), Then(tracedFail, fail1)).failureOption == Some("e1"),
          Then(Then(interrupt, interrupt), fail1).failureOption == Some("e1"),
          Then(Then(interrupt, tracedFail), fail1).failureOption == Some("e2"),
          Then(Then(interrupt, Then(die, fail1)), interrupt).failureOption == Some("e1"),
          Both(Then(fail1, interrupt), die).dieOption.isDefined,
          Both(Then(fail1, interrupt), Empty).dieOption.isEmpty
        )
      },
      test("the first-leaf accessors match a left-to-right search of the leaves") {
        def first[A](c: Cause[String])(pf: PartialFunction[Cause[Any], A]): Option[A] =
          referenceLeaves(c).collectFirst(pf)
        assertTrue(
          tableCauses.forall(c => c.failureOption == first(c) { case Fail(e, _) => e }),
          tableCauses.forall(c => c.failureTraceOption == first(c) { case Fail(e, t) => (e, t) }),
          tableCauses.forall(c => c.dieOption == first(c) { case Die(t, _) => t }),
          tableCauses.forall(c => c.interruptOption == first(c) { case Interrupt(id, _) => id }),
          tableCauses.forall(c => c.isFailure == first(c) { case Fail(_, _) => () }.isDefined),
          tableCauses.forall(c => c.isDie == first(c) { case Die(_, _) => () }.isDefined),
          tableCauses.forall(c => c.isInterrupted == first(c) { case Interrupt(_, _) => () }.isDefined),
          Then(tracedFail, fail1).failureOption == Some("e2"),
          Both(interrupt, tracedInterrupt).interruptOption == Some(FiberId.None)
        )
      },
      test("find returns the first match, including a null one, and tests composite nodes first") {
        assertTrue(
          tableCauses.forall { c =>
            c.find { case Die(t, _) => t.getMessage } == referenceLeaves(c).collectFirst { case Die(t, _) =>
              t.getMessage
            }
          },
          fail1.find { case Fail(_, _) => null: String } == Some(null),
          Then(die, fail1).find { case Fail(e, _) => e } == Some("e1"),
          Then(die, fail1).find { case Then(_, _) => "then" } == Some("then"),
          Stackless(fail1, true).find { case Stackless(_, b) => b } == Some(true),
          Empty.find { case _ => 1 } == Some(1),
          Then(die, interrupt).find { case Fail(e, _) => e }.isEmpty
        )
      },
      test("stripSomeDefects matches the fold that removes the matching Die nodes") {
        val pf: PartialFunction[Throwable, Any] = { case _: RuntimeException => () }
        def reference(c: Cause[String]) =
          referenceDrop(c) {
            case Die(_, _) => None
            case leaf      => Some(leaf)
          }
        assertTrue(
          tableCauses.forall(c => c.stripSomeDefects(pf).map(shape) == reference(c).map(shape)),
          tableCauses.forall(c => c.stripSomeDefects { case _: Error => () }.map(shape) == Some(shape(c))),
          Empty.stripSomeDefects(pf).map(shape) == Some("Empty"),
          Both(die, tracedDie).stripSomeDefects(pf).isEmpty
        )
      },
      test("flipCauseOption matches the fold that removes the None failures") {
        val optionCauses: List[Cause[Option[String]]] =
          tableCauses.map(_.map(e => if (e == "e1") None else Some(e)))
        def reference(c: Cause[Option[String]]) =
          referenceDrop(c) {
            case f @ Fail(Some(e), t) => Some(Fail(e, t, f.spans, f.annotations))
            case Fail(None, _)        => None
            case leaf                 => Some(leaf)
          }
        assertTrue(
          optionCauses.forall(c => Cause.flipCauseOption(c).map(shape) == reference(c).map(shape)),
          Cause.flipCauseOption(Cause.fail(None)).isEmpty,
          Cause.flipCauseOption(Cause.fail(Some("e"))).map(shape) == Some(shape(Cause.fail("e"))),
          Cause.flipCauseOption(Cause.empty).map(shape) == Some("Empty")
        )
      },
      test("foldContext and foldLog pass every node to the folder") {
        val logged = (c: Cause[String]) =>
          c.foldLog[String](
            "Empty",
            (e, t, s, a) => s"Fail($e,$t,$s,$a)",
            (d, t, s, a) => s"Die(${d.getMessage},$t,$s,$a)",
            (id, t, s, a) => s"Interrupt($id,$t,$s,$a)"
          )((l, r) => s"Then($l,$r)", (l, r) => s"Both($l,$r)", (c, b) => s"Stackless($c,$b)")
        assertTrue(
          tableCauses.forall(c => c.foldContext(())(ShapeFolder) == referenceFold(c)(ShapeFolder)),
          tableCauses.forall(c => c.foldContext(())(ShapeFolder) == shape(c)),
          tableCauses.forall(c => logged(c) == shape(c)),
          tableCauses.forall(c => c.foldContext(())(Cause.Folder.Size) == referenceFold(c)(Cause.Folder.Size))
        )
      }
    )
  ) @@ samples(10)

  private val traced: StackTrace =
    StackTrace(FiberId(1, 2, Trace.empty), Chunk(Trace.empty))
  private val spans: List[LogSpan]             = List(LogSpan("span", 42L))
  private val annotations: Map[String, String] = Map("key" -> "value")
  private val throwable                        = new RuntimeException("boom")

  private val fail1: Cause[String]      = Fail("e1", StackTrace.none)
  private val tracedFail: Cause[String] = Fail("e2", traced, spans, annotations)
  private val die: Cause[String]        = Die(throwable, StackTrace.none)
  private val tracedDie: Cause[String]  = Die(throwable, traced, spans, annotations)
  private val interrupt: Cause[String]  = Interrupt(FiberId.None, StackTrace.none)
  private val tracedInterrupt: Cause[String] =
    Interrupt(FiberId(3, 4, Trace.empty), traced, spans, annotations)

  private val tableCauses: List[Cause[String]] = {
    val leaves = List(Empty, fail1, tracedFail, die, tracedDie, interrupt, tracedInterrupt)
    val pairs  = for { l <- leaves; r <- leaves } yield (l, r)
    leaves ++
      leaves.flatMap(c => List(Stackless(c, true), Stackless(c, false), Stackless(Stackless(c, false), true))) ++
      pairs.flatMap { case (l, r) => List(Then(l, r), Both(l, r)) } ++
      List(
        Then(Stackless(Both(interrupt, tracedDie), true), tracedFail),
        Both(Then(Empty, Stackless(interrupt, false)), Then(tracedInterrupt, Empty)),
        Stackless(Then(Both(Empty, Empty), Stackless(Empty, true)), true),
        Then(Then(Then(interrupt, interrupt), Both(interrupt, Empty)), Stackless(fail1, false)),
        Both(Both(die, Then(fail1, tracedFail)), Stackless(Then(tracedDie, interrupt), true))
      )
  }

  /** Renders every node with its values, spans, annotations and flags. */
  private def shape(c: Cause[Any]): String =
    c match {
      case f @ Fail(e, t)       => s"Fail($e,$t,${f.spans},${f.annotations})"
      case d @ Die(e, t)        => s"Die(${e.getMessage},$t,${d.spans},${d.annotations})"
      case i @ Interrupt(id, t) => s"Interrupt($id,$t,${i.spans},${i.annotations})"
      case Then(l, r)           => s"Then(${shape(l)},${shape(r)})"
      case Both(l, r)           => s"Both(${shape(l)},${shape(r)})"
      case Stackless(cause, b)  => s"Stackless(${shape(cause)},$b)"
      case _                    => "Empty" // not `case Empty`, which matches any cause equal to `Empty`
    }

  private object ShapeFolder extends Cause.Folder[Unit, Any, String] {
    def empty(context: Unit): String = "Empty"
    def failCase(context: Unit, error: Any, stackTrace: StackTrace): String =
      s"Fail3($error,$stackTrace)"
    def dieCase(context: Unit, t: Throwable, stackTrace: StackTrace): String =
      s"Die3(${t.getMessage},$stackTrace)"
    def interruptCase(context: Unit, fiberId: FiberId, stackTrace: StackTrace): String =
      s"Interrupt3($fiberId,$stackTrace)"
    override def failCase(
      context: Unit,
      error: Any,
      stackTrace: StackTrace,
      spans: List[LogSpan],
      annotations: Map[String, String]
    ): String = s"Fail($error,$stackTrace,$spans,$annotations)"
    override def dieCase(
      context: Unit,
      t: Throwable,
      stackTrace: StackTrace,
      spans: List[LogSpan],
      annotations: Map[String, String]
    ): String = s"Die(${t.getMessage},$stackTrace,$spans,$annotations)"
    override def interruptCase(
      context: Unit,
      fiberId: FiberId,
      stackTrace: StackTrace,
      spans: List[LogSpan],
      annotations: Map[String, String]
    ): String = s"Interrupt($fiberId,$stackTrace,$spans,$annotations)"
    def bothCase(context: Unit, left: String, right: String): String            = s"Both($left,$right)"
    def thenCase(context: Unit, left: String, right: String): String            = s"Then($left,$right)"
    def stacklessCase(context: Unit, value: String, stackless: Boolean): String = s"Stackless($value,$stackless)"
  }

  /** A plain recursive fold, as a reference for `foldContext`. */
  private def referenceFold[Z](c: Cause[Any])(folder: Cause.Folder[Unit, Any, Z]): Z =
    c match {
      case f @ Fail(e, t)       => folder.failCase((), e, t, f.spans, f.annotations)
      case d @ Die(e, t)        => folder.dieCase((), e, t, d.spans, d.annotations)
      case i @ Interrupt(id, t) => folder.interruptCase((), id, t, i.spans, i.annotations)
      case Then(l, r)           => folder.thenCase((), referenceFold(l)(folder), referenceFold(r)(folder))
      case Both(l, r)           => folder.bothCase((), referenceFold(l)(folder), referenceFold(r)(folder))
      case Stackless(cause, b)  => folder.stacklessCase((), referenceFold(cause)(folder), b)
      case _                    => folder.empty(())
    }

  /** `keepDefects` written as a plain recursive function. */
  private def referenceKeepDefects(c: Cause[Any]): Option[Cause[Nothing]] =
    c match {
      case d @ Die(t, trace) => Some(Die(t, trace, d.spans, d.annotations))
      case Then(l, r) =>
        (referenceKeepDefects(l), referenceKeepDefects(r)) match {
          case (Some(l), Some(r)) => Some(Then(l, r))
          case (l, r)             => l.orElse(r)
        }
      case Both(l, r) =>
        (referenceKeepDefects(l), referenceKeepDefects(r)) match {
          case (Some(l), Some(r)) => Some(Both(l, r))
          case (l, r)             => l.orElse(r)
        }
      case Stackless(cause, b) => referenceKeepDefects(cause).map(Stackless(_, b))
      case _                   => None // Empty, Fail and Interrupt
    }

  /** The `Fail`, `Die` and `Interrupt` leaves of `c`, from left to right. */
  private def referenceLeaves(c: Cause[Any]): List[Cause[Any]] =
    c match {
      case Then(l, r)                                        => referenceLeaves(l) ++ referenceLeaves(r)
      case Both(l, r)                                        => referenceLeaves(l) ++ referenceLeaves(r)
      case Stackless(cause, _)                               => referenceLeaves(cause)
      case leaf @ (Fail(_, _) | Die(_, _) | Interrupt(_, _)) => List(leaf)
      case _                                                 => Nil
    }

  /**
   * Rebuilds `c` with `leaf` applied to each `Fail`, `Die` and `Interrupt`
   * leaf, dropping the parts for which it returns `None`, as a plain recursive
   * function. `Empty` is kept.
   */
  private def referenceDrop(c: Cause[Any])(leaf: Cause[Any] => Option[Cause[Any]]): Option[Cause[Any]] =
    c match {
      case Then(l, r) =>
        (referenceDrop(l)(leaf), referenceDrop(r)(leaf)) match {
          case (Some(l), Some(r)) => Some(Then(l, r))
          case (l, r)             => l.orElse(r)
        }
      case Both(l, r) =>
        (referenceDrop(l)(leaf), referenceDrop(r)(leaf)) match {
          case (Some(l), Some(r)) => Some(Both(l, r))
          case (l, r)             => l.orElse(r)
        }
      case Stackless(cause, b)                            => referenceDrop(cause)(leaf).map(Stackless(_, b))
      case l @ (Fail(_, _) | Die(_, _) | Interrupt(_, _)) => leaf(l)
      case _                                              => Some(Cause.empty)
    }

  private def sameEither[A](actual: Either[A, Cause[Nothing]], expected: Either[A, Cause[Any]]): Boolean =
    (actual, expected) match {
      case (Left(a), Left(b))   => a == b
      case (Right(a), Right(b)) => a eq b
      case _                    => false
    }

  val causes: Gen[Any, Cause[String]] =
    Gen.causes(Gen.string, Gen.string.map(s => new RuntimeException(s)))

  val equalCauses: Gen[Any, (Cause[String], Cause[String])] =
    (causes <*> causes <*> causes).flatMap { case (a, b, c) =>
      Gen.elements(
        (a, a),
        (Then(Then(a, b), c), Then(a, Then(b, c))),
        (Then(a, Both(b, c)), Both(Then(a, b), Then(a, c))),
        (Both(Both(a, b), c), Both(a, Both(b, c))),
        (Both(Then(a, c), Then(b, c)), Then(Both(a, b), c)),
        (Both(a, b), Both(b, a)),
        (a, Cause.stackless(a)),
        (a, Then(a, Cause.empty)),
        (a, Both(a, Cause.empty))
      )
    }

  val errorCauseFunctions: Gen[Any, String => Cause[String]] =
    Gen.function(causes)

  val errors: Gen[Any, String] =
    Gen.string

  val fiberIds: Gen[Any, FiberId] =
    Gen.int.zipWith(Gen.int)(FiberId(_, _, Trace.empty))

  val throwables: Gen[Any, Throwable] =
    Gen.throwable
}
