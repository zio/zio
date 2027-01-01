package zio.test

import zio._
import zio.internal.stacktracer.SourceLocation
import zio.test.render.LogLine.{Line, Message}
import zio.test.render.{ConsoleRenderer, IntelliJRenderer}

/**
 * Pins the exact text, ANSI codes included, that the renderers produce for each
 * kind of event, so that a change to the rendering code can't change it
 * unnoticed.
 */
object RenderedOutputSpec extends ZIOBaseSpec {
  import zio.test.render.{detail, dim, error, fr, info, primary, warn}

  private implicit val location: SourceLocation = SourceLocation("RenderedOutputSpec.scala", 7)

  private val failedAssertion: TestResult = Assertion.equalTo(2).run(1)

  private val annotations: TestAnnotationMap =
    TestAnnotationMap.empty.annotate(TestAnnotation.tagged, Set("slow")).annotate(TestAnnotation.repeated, 2)

  private def testEvent(labelsReversed: List[String], result: Either[TestFailure[Any], TestSuccess]) =
    ExecutionEvent.Test(labelsReversed, result, annotations, Nil, 5L, SuiteId(1), "zio.test.RenderedOutputSpec")

  private val events: List[(String, ExecutionEvent)] = List(
    "suite start"       -> ExecutionEvent.SectionStart(List("inner", "outer"), SuiteId(2), List(SuiteId(1))),
    "suite end"         -> ExecutionEvent.SectionEnd(List("inner", "outer"), SuiteId(2), List(SuiteId(1))),
    "passed test"       -> testEvent(List("passes", "inner", "outer"), Right(TestSuccess.Succeeded())),
    "ignored test"      -> testEvent(List("ignored", "outer"), Right(TestSuccess.Ignored())),
    "failed assertion"  -> testEvent(List("fails", "inner", "outer"), Left(TestFailure.Assertion(failedAssertion))),
    "failed with error" -> testEvent(List("errs", "outer"), Left(TestFailure.Runtime(Cause.fail("boom")))),
    "runtime failure with assertion" ->
      ExecutionEvent.RuntimeFailure(SuiteId(1), List("outer"), TestFailure.Assertion(failedAssertion), Nil),
    "runtime failure without labels" ->
      ExecutionEvent.RuntimeFailure(SuiteId(-1), Nil, TestFailure.Runtime(Cause.fail("boom")), Nil),
    "label with special characters" ->
      testEvent(List("it's [a] |test|\r\n", "outer"), Right(TestSuccess.Succeeded()))
  )

  private val styledMessage: Message = Message(
    Vector(
      Line(Vector(fr("plain"), fr(" and plain"), error("red"), error(" red"), fr(" "), info("green")), 1),
      Line(Vector(primary("blue").bold, fr("x").underlined, warn("y").ansi("\u001b[35m").bold, detail("z")), 2),
      Line(Vector(dim("dim"), dim(" dim"), detail("cyan")), -1),
      Line.empty,
      Line.fromString("\n"),
      Line(Vector(fr("a").bold, fr("b").bold, fr(""), error("")), 3)
    )
  )

  private def actual(implicit trace: Trace): List[(String, String)] =
    events.flatMap { case (name, event) =>
      List(
        s"console: $name"  -> ConsoleRenderer.render(event, includeCause = true).mkString("\n"),
        s"intellij: $name" -> IntelliJRenderer.render(event, includeCause = true).mkString("\n"),
        s"summary: $name" -> ConsoleRenderer
          .renderForSummary(ConsoleRenderer.renderEvent(event, includeCause = true), TestAnnotationRenderer.silent)
          .mkString("\n")
      )
    } ++ List(
      "renderToStringLines"                     -> ConsoleRenderer.renderToStringLines(styledMessage).mkString("<EOL>"),
      "renderToStringLines of an empty message" -> ConsoleRenderer.renderToStringLines(Message.empty).mkString("<EOL>"),
      "renderRuntimeCause with cause" -> ConsoleRenderer
        .renderToStringLines(
          Message(ConsoleRenderer.renderRuntimeCause(Cause.fail("boom"), List("a", "b"), 1, true).summaryLines)
        )
        .mkString("<EOL>"),
      "renderRuntimeCause without cause" -> ConsoleRenderer
        .renderToStringLines(
          Message(ConsoleRenderer.renderRuntimeCause(Cause.fail("boom"), List("a", "b"), 1, false).streamingLines)
        )
        .mkString("<EOL>"),
      "escape"                            -> IntelliJRenderer.escape("|'\n\r][ plain ||'' ]] [[ \r\n it's"),
      "escape without special characters" -> IntelliJRenderer.escape("plain label")
    )

  private val expected: Map[String, String] = Map(
    "console: suite start"  -> "  \u001b[32m+\u001b[0m inner",
    "intellij: suite start" -> "##teamcity[testSuiteStarted name='inner']",
    "summary: suite start"  -> "  \u001b[32m+\u001b[0m inner",
    "console: suite end"    -> "",
    "intellij: suite end"   -> "##teamcity[testSuiteFinished name='inner']",
    "summary: suite end"    -> "",
    "console: passed test"  -> "    \u001b[32m+\u001b[0m passes - repeated: 2, tagged: \"slow\"",
    "intellij: passed test" -> (
      "##teamcity[testStarted name='passes' locationHint='' captureStandardOutput='true" +
        "']\n##teamcity[testFinished name='passes' duration='5']"
    ),
    "summary: passed test"   -> "    \u001b[32m+\u001b[0m passes - repeated: 2, tagged: \"slow\"",
    "console: ignored test"  -> "  \u001b[33m-\u001b[0m \u001b[33mignored\u001b[0m - repeated: 2, tagged: \"slow\"",
    "intellij: ignored test" -> "##teamcity[testIgnored name='ignored']",
    "summary: ignored test"  -> "  \u001b[33m-\u001b[0m \u001b[33mignored\u001b[0m - repeated: 2, tagged: \"slow\"",
    "console: failed assertion" -> (
      "    \u001b[31m- fails\u001b[0m - repeated: 2, tagged: \"slow\"\n      \u001b[31m" +
        "\u2717 \u001b[0m\u001b[1m\u001b[34m1\u001b[0m\u001b[0m \u001b[31mwas not equal t" +
        "o\u001b[0m \u001b[1m\u001b[34m2\u001b[0m\u001b[0m\n      <CODE>\n      \u001b[2m" +
        "input = \u001b[0m1\n      \u001b[36mat RenderedOutputSpec.scala:7 \u001b[0m\n"
    ),
    "intellij: failed assertion" -> (
      "##teamcity[testStarted name='fails' locationHint='' captureStandardOutput='true'" +
        "]\n##teamcity[testFailed name='fails' message='Assertion failed:' details='  " +
        "\u001b|[31m\u2717 \u001b|[0m\u001b|[1m\u001b|[34m1\u001b|[0m\u001b|[0m \u001b|[3" +
        "1mwas not equal to\u001b|[0m \u001b|[1m\u001b|[34m2\u001b|[0m\u001b|[0m|n  <CODE" +
        ">|n  \u001b|[2minput = \u001b|[0m1|n  \u001b|[36mat RenderedOutputSpec.scala:7 " +
        "\u001b|[0m|n']"
    ),
    "summary: failed assertion" -> (
      "    \u001b[31m- \u001b[31mouter\u001b[0m\u001b[2m\u001b[31m / \u001b[0m\u001b[0m" +
        "\u001b[31minner\u001b[0m\u001b[2m\u001b[31m / \u001b[0m\u001b[0m\u001b[31mfails" +
        "\u001b[0m\u001b[0m - repeated: 2, tagged: \"slow\"\n      \u001b[31m\u2717 " +
        "\u001b[0m\u001b[1m\u001b[34m1\u001b[0m\u001b[0m \u001b[31mwas not equal to\u001b" +
        "[0m \u001b[1m\u001b[34m2\u001b[0m\u001b[0m\n      <CODE>\n      \u001b[2minput =" +
        " \u001b[0m1\n      \u001b[36mat RenderedOutputSpec.scala:7 \u001b[0m\n"
    ),
    "console: failed with error" -> "  \u001b[31m- errs\u001b[0m\n    java.lang.String: boom",
    "intellij: failed with error" -> (
      "##teamcity[testStarted name='errs' locationHint='' captureStandardOutput='true']" +
        "\n##teamcity[testFailed name='errs' message='Assertion failed:' details='  java." +
        "lang.String: boom']"
    ),
    "summary: failed with error" -> "  \u001b[31m- outer - errs\u001b[0m\n    java.lang.String: boom",
    "console: runtime failure with assertion" -> (
      "  \u001b[31m- outer\u001b[0m\n    \u001b[31m\u2717 \u001b[0m\u001b[1m\u001b[34m1" +
        "\u001b[0m\u001b[0m \u001b[31mwas not equal to\u001b[0m \u001b[1m\u001b[34m2" +
        "\u001b[0m\u001b[0m\n    <CODE>\n    \u001b[2minput = \u001b[0m1\n    \u001b[36ma" +
        "t RenderedOutputSpec.scala:7 \u001b[0m\n"
    ),
    "intellij: runtime failure with assertion" -> (
      "##teamcity[testStarted name='outer' locationHint='' captureStandardOutput='true'" +
        "]\n##teamcity[testFailed name='outer' message='Assertion failed:' details='  " +
        "\u001b|[31m\u2717 \u001b|[0m\u001b|[1m\u001b|[34m1\u001b|[0m\u001b|[0m \u001b|[3" +
        "1mwas not equal to\u001b|[0m \u001b|[1m\u001b|[34m2\u001b|[0m\u001b|[0m|n  <CODE" +
        ">|n  \u001b|[2minput = \u001b|[0m1|n  \u001b|[36mat RenderedOutputSpec.scala:7 " +
        "\u001b|[0m|n']"
    ),
    "summary: runtime failure with assertion" -> (
      "  \u001b[31m- outer\u001b[0m\n    \u001b[31m\u2717 \u001b[0m\u001b[1m\u001b[34m1" +
        "\u001b[0m\u001b[0m \u001b[31mwas not equal to\u001b[0m \u001b[1m\u001b[34m2" +
        "\u001b[0m\u001b[0m\n    <CODE>\n    \u001b[2minput = \u001b[0m1\n    \u001b[36ma" +
        "t RenderedOutputSpec.scala:7 \u001b[0m\n"
    ),
    "console: runtime failure without labels" -> (
      "\u001b[31m- Top-level defect prevented test execution\u001b[0m\n  java.lang.Stri" +
        "ng: boom"
    ),
    "intellij: runtime failure without labels" -> (
      "##teamcity[testStarted name='Top-level defect prevented test execution' location" +
        "Hint='' captureStandardOutput='true']\n##teamcity[testFailed name='Top-level def" +
        "ect prevented test execution' message='Assertion failed:' details='  java.lang.S" +
        "tring: boom']"
    ),
    "summary: runtime failure without labels" -> "\u001b[31m- \u001b[0m\n  java.lang.String: boom",
    "console: label with special characters" -> (
      "  \u001b[32m+\u001b[0m it's [a] |test|\r\n - repeated: 2, tagged: \"slow\""
    ),
    "intellij: label with special characters" -> (
      "##teamcity[testStarted name='it|'s |[a|] ||test|||r|n' locationHint='' captureSt" +
        "andardOutput='true']\n##teamcity[testFinished name='it|'s |[a|] ||test|||r|n' du" +
        "ration='5']"
    ),
    "summary: label with special characters" -> (
      "  \u001b[32m+\u001b[0m it's [a] |test|\r\n - repeated: 2, tagged: \"slow\""
    ),
    "renderToStringLines" -> (
      "  plain and plain\u001b[31mred red\u001b[0m \u001b[32mgreen\u001b[0m<EOL>    " +
        "\u001b[1m\u001b[34mblue\u001b[0m\u001b[0m\u001b[4mx\u001b[0m\u001b[1m\u001b[35m" +
        "\u001b[33my\u001b[0m\u001b[0m\u001b[0m\u001b[36mz\u001b[0m<EOL>\u001b[2mdim dim" +
        "\u001b[0m\u001b[36mcyan\u001b[0m<EOL><EOL>\n<EOL>      \u001b[1ma\u001b[0m\u001b" +
        "[1mb\u001b[0m\u001b[31m\u001b[0m"
    ),
    "renderToStringLines of an empty message" -> "",
    "renderRuntimeCause with cause"           -> "  \u001b[31m- a - b\u001b[0m<EOL>    java.lang.String: boom",
    "renderRuntimeCause without cause"        -> "  \u001b[31m- b\u001b[0m",
    "escape"                                  -> "|||'|n|r|]|[ plain |||||'|' |]|] |[|[ |r|n it|'s",
    "escape without special characters"       -> "plain label"
  )

  def spec = suite("RenderedOutputSpec")(
    test("covers every expected rendering") {
      assertTrue(actual.map(_._1).toSet == expected.keySet)
    },
    suite("renders exactly the expected text")(
      actual.map { case (name, rendered) =>
        test(name)(assertTrue(rendered == expected(name)))
      }: _*
    ),
    test("escape escapes a label that has only a pipe") {
      assertTrue(IntelliJRenderer.escape("a|b") == "a||b")
    },
    test("escape escapes a label that has only an apostrophe") {
      assertTrue(IntelliJRenderer.escape("it's") == "it|'s")
    },
    test("escape escapes a label that has only a line feed") {
      assertTrue(IntelliJRenderer.escape("a\nb") == "a|nb")
    },
    test("escape escapes a label that has only a carriage return") {
      assertTrue(IntelliJRenderer.escape("a\rb") == "a|rb")
    },
    test("escape escapes a label that has only an opening bracket") {
      assertTrue(IntelliJRenderer.escape("a[b") == "a|[b")
    },
    test("escape escapes a label that has only a closing bracket") {
      assertTrue(IntelliJRenderer.escape("a]b") == "a|]b")
    },
    test("a runtime failure with an assertion shows its own label, and all the labels in the summary") {
      val event =
        ExecutionEvent.RuntimeFailure(SuiteId(1), List("inner", "outer"), TestFailure.Assertion(failedAssertion), Nil)
      val console = ConsoleRenderer.render(event, includeCause = true).mkString
      val summary = ConsoleRenderer
        .renderForSummary(ConsoleRenderer.renderEvent(event, includeCause = true), TestAnnotationRenderer.silent)
        .mkString
      assertTrue(
        console.startsWith("    \u001b[31m- inner\u001b[0m\n"),
        summary.startsWith("    \u001b[31m- outer - inner\u001b[0m\n")
      )
    },
    test("a console renderer that overrides renderToStringLines changes the output and the summary") {
      val event = testEvent(List("passes"), Right(TestSuccess.Succeeded()))
      object Custom extends ConsoleRenderer {
        override def renderToStringLines(message: Message): Seq[String] = Seq("custom line")
      }
      val console = Custom.render(event, includeCause = true).mkString
      val summary = Custom
        .renderForSummary(Custom.renderEvent(event, includeCause = true), TestAnnotationRenderer.silent)
        .mkString
      assertTrue(console == "custom line", summary == "custom line")
    }
  )
}
