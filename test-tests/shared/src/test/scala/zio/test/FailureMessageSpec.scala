package zio.test

import zio.test.Assertion._
import zio.test.render.ConsoleRenderer

/**
 * Failure messages are built only when a failure is rendered.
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
    override def toString: String = s"Counter($count)"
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
      test("a smart assertion computes its diff only when the failure is rendered") {
        // The diff of two maps names each key with its toString, so diffing these maps throws.
        val key     = new Unprintable
        val negated = !assertTrue(Map(key -> 1) == Map(key -> 2))
        val failing = assertTrue(Map(key -> 1) == Map(key -> 2))
        assertTrue(negated.isSuccess, failing.isFailure, render(failing).contains("toString failed"))
      },
      test("a failure message shows the value as it is when the failure is rendered") {
        val counter = new Counter(1)
        val result  = assert(counter)(equalTo(new Counter(1)))
        val failed  = result.isFailure
        counter.count = 2
        assertTrue(failed, render(result).contains("Counter(2) was not equal to Counter(1)"))
      }
    )

  private def render(result: TestResult): String =
    ConsoleRenderer
      .renderToStringLines(ConsoleRenderer.renderAssertionResult(result.result, 0))
      .mkString("\n")
      .replaceAll("\u001b\\[[0-9;]*m", "")
}
