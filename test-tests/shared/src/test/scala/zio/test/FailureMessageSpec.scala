package zio.test

import zio.test.Assertion._
import zio.test.diff.{Diff, DiffResult}
import zio.test.render.ConsoleRenderer

/**
 * A failure message is built as soon as a comparison is false, and a passing
 * assertion that holds no false comparison builds none.
 */
object FailureMessageSpec extends ZIOBaseSpec {

  /**
   * A value that is not a `Product`, compared by reference, that cannot be
   * turned into a string.
   */
  final class Unprintable {
    override def toString: String = throw new IllegalStateException("toString failed")
  }

  final class Counter(var count: Int) {
    def increment(): Int = {
      count += 1
      count
    }

    override def toString: String = s"Counter($count)"
  }

  /**
   * A value that counts the calls to its `toString`.
   */
  final class Printed {
    var printed: Int = 0

    override def toString: String = {
      printed += 1
      "Printed"
    }
  }

  /**
   * A value that can be compared, but whose fields can't be listed, which the
   * search for differences needs.
   */
  final case class Unlistable(value: Int) {
    override def productIterator: Iterator[Any] = throw new IllegalStateException("productIterator failed")
  }

  /**
   * A value that can be printed, but whose `Diff` throws.
   */
  final case class Undiffable(value: Int)

  object Undiffable {
    implicit val diff: Diff[Undiffable] = new Diff[Undiffable] {
      override def diff(x: Undiffable, y: Undiffable): DiffResult = throw new IllegalStateException("diff failed")
    }
  }

  def spec =
    suite("FailureMessageSpec")(
      test("a passing assertion on a value that cannot be printed passes") {
        val value = new Unprintable
        assertTrue(
          assertTrue(value == value).isSuccess,
          assert(value)(equalTo(value)).isSuccess,
          assert(value)(not(equalTo(new Unprintable))).isSuccess,
          assertTrue(List(value).nonEmpty).isSuccess,
          assertTrue(Option(value).isDefined).isSuccess
        )
      },
      test("a failing assertion on a value that cannot be printed lets || pass when the other side holds") {
        assertTrue(
          (assertTrue(new Unprintable == new Unprintable) || assertCompletes).isSuccess,
          (assert(new Unprintable)(equalTo(new Unprintable)) || assertCompletes).isSuccess
        )
      },
      test("a failing assertion on a value that cannot be printed is rendered as a defect") {
        val smart   = assertTrue(new Unprintable == new Unprintable)
        val classic = assert(new Unprintable)(equalTo(new Unprintable))
        assertTrue(
          smart.isFailure,
          classic.isFailure,
          render(smart).contains("toString failed"),
          render(classic).contains("toString failed")
        )
      },
      test("a smart assertion whose diff throws passes under a !, and is reported as a failure otherwise") {
        // The diff of two maps names each key with its toString, so diffing these maps throws.
        val key     = new Unprintable
        val negated = !assertTrue(Map(key -> 1) == Map(key -> 2))
        val failing = assertTrue(Map(key -> 1) == Map(key -> 2))
        assertTrue(negated.isSuccess, failing.isFailure, render(failing).contains("toString failed"))
      },
      test("a failure message shows the value as it was when the assertion failed") {
        val counter = new Counter(1)
        val result  = assert(counter)(equalTo(new Counter(1)))
        val failed  = result.isFailure
        counter.count = 2
        assertTrue(failed, render(result).contains("Counter(1) was not equal to Counter(1)"))
      },
      test("a negated passing assertion builds its message when it fails") {
        val counter = new Counter(1)
        val result  = !assert(counter)(equalTo(counter))
        val failed  = result.isFailure
        counter.count = 2
        assertTrue(failed, render(result).contains("Counter(1) was equal to Counter(1)"))
      },
      test("a failing assertion builds its message when it fails, and a passing one builds none") {
        val value      = new Printed
        val passed     = assert(value)(equalTo(value)).isSuccess
        val whenPassed = value.printed
        val failed     = assert(value)(equalTo(new Printed)).isFailure
        assertTrue(passed, whenPassed == 0, failed, value.printed == 1)
      },
      test("a passing equalTo on a case class doesn't look for differences") {
        val passing = assert(Unlistable(1))(equalTo(Unlistable(1)))
        val failing = assert(Unlistable(1))(equalTo(Unlistable(2)))
        assertTrue(passing.isSuccess, failing.isFailure, render(failing).contains("productIterator failed"))
      },
      test("a smart assertion shows the value as it was when it was compared, even if the same assertion changes it") {
        val counter = new Counter(1)
        val result  = assertTrue(counter == new Counter(1), counter.increment() == 2)
        assertTrue(result.isFailure, render(result).contains("Counter(1) was not equal to Counter(1)"))
      },
      test("a classic assertion shows the value as it was when it was compared, even if a later one changes it") {
        val counter = new Counter(1)
        val result  = assert(counter)(equalTo(new Counter(1))) && assert { counter.count = 2; 2 }(equalTo(2))
        assertTrue(result.isFailure, render(result).contains("Counter(1) was not equal to Counter(1)"))
      },
      test("TestTrace.fail builds its message at once") {
        val counter = new Counter(1)
        val trace   = TestTrace.fail(ErrorMessage.pretty(counter))
        counter.count = 2
        assertTrue(renderTrace(trace).contains("Counter(1)"))
      },
      test("TestTrace.option builds its message at once when there is no value") {
        val counter = new Counter(1)
        val trace   = TestTrace.option[Boolean](None)(ErrorMessage.pretty(counter))
        counter.count = 2
        assertTrue(renderTrace(trace).contains("Counter(1)"))
      },
      test("a diff that throws is shown next to the other failures") {
        val one    = 1
        val result = assertTrue(Undiffable(1) == Undiffable(2), one == 3)
        assertTrue(
          result.isFailure,
          render(result).contains("diff failed"),
          render(result).contains("1 was not equal to 3")
        )
      },
      test("a negated && builds the messages of both sides when it fails") {
        val left   = new Counter(1)
        val right  = new Counter(5)
        val result = !(assert(left)(equalTo(left)) && assert(right)(equalTo(right)))
        val failed = result.isFailure
        left.count = 2
        right.count = 6
        assertTrue(
          failed,
          render(result).contains("Counter(1) was equal to Counter(1)"),
          render(result).contains("Counter(5) was equal to Counter(5)")
        )
      },
      test("|| on two negated assertions builds the messages of both sides when it fails") {
        val left   = new Counter(1)
        val right  = new Counter(5)
        val result = !assert(left)(equalTo(left)) || !assert(right)(equalTo(right))
        val failed = result.isFailure
        left.count = 2
        right.count = 6
        assertTrue(
          failed,
          render(result).contains("Counter(1) was equal to Counter(1)"),
          render(result).contains("Counter(5) was equal to Counter(5)")
        )
      },
      test("a negated exists builds the message of the element it found when it fails") {
        val counter = new Counter(1)
        val result  = !assert(List(counter))(exists(equalTo(counter)))
        val failed  = result.isFailure
        counter.count = 2
        assertTrue(failed, render(result).contains("Counter(1) was equal to Counter(1)"))
      }
    )

  private def render(result: TestResult): String =
    renderTrace(result.result)

  private def renderTrace(trace: TestTrace[Boolean]): String =
    ConsoleRenderer
      .renderToStringLines(ConsoleRenderer.renderAssertionResult(trace, 0))
      .mkString("\n")
      .replaceAll("\u001b\\[[0-9;]*m", "")
}
