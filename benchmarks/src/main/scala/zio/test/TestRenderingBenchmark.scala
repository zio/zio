package zio.test

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._
import zio.test.render.{ConsoleRenderer, IntelliJRenderer}

import java.util.concurrent.TimeUnit

/**
 * Measures how fast zio-test turns test events into text: the console output
 * streamed while the tests run, the summary of the failures and the messages
 * for IntelliJ IDEA.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class TestRenderingBenchmark {
  implicit val trace: Trace = Trace.empty

  @Param(Array("100"))
  var tests: Int = _

  var suites: Array[ExecutionEvent]           = _
  var passed: Array[ExecutionEvent]           = _
  var failedAssertions: Array[ExecutionEvent] = _
  var failedWithErrors: Array[ExecutionEvent] = _

  @Setup
  def setup(): Unit = {
    val id             = SuiteId(1)
    val fqn            = "zio.test.TestRenderingBenchmark"
    val annotations    = TestAnnotationMap.empty.annotate(TestAnnotation.tagged, Set("tag"))
    val failure        = Assertion.equalTo(List(1, 2, 3)).run(List(1, 2, 4))
    def labels(i: Int) = List(s"test $i", "inner suite", "outer suite")
    def test(i: Int, result: Either[TestFailure[Any], TestSuccess]): ExecutionEvent =
      ExecutionEvent.Test(labels(i), result, annotations, Nil, 1L, id, fqn)

    suites = Array.tabulate(tests)(i => ExecutionEvent.SectionStart(labels(i).tail, id, Nil))
    passed = Array.tabulate(tests)(i => test(i, Right(TestSuccess.Succeeded())))
    failedAssertions = Array.tabulate(tests)(i => test(i, Left(TestFailure.Assertion(failure))))
    failedWithErrors = Array.tabulate(tests)(i => test(i, Left(TestFailure.Runtime(Cause.fail(s"boom $i")))))
  }

  private def renderAll(events: Array[ExecutionEvent], render: ExecutionEvent => Seq[String]): Int = {
    var length = 0
    var i      = 0
    while (i < events.length) {
      val rendered = render(events(i)).iterator
      while (rendered.hasNext) length += rendered.next().length
      i += 1
    }
    length
  }

  @Benchmark
  def consoleSuites(): Int =
    renderAll(suites, ConsoleRenderer.render(_, includeCause = true))

  @Benchmark
  def consolePassedTests(): Int =
    renderAll(passed, ConsoleRenderer.render(_, includeCause = true))

  @Benchmark
  def consoleFailedAssertions(): Int =
    renderAll(failedAssertions, ConsoleRenderer.render(_, includeCause = true))

  @Benchmark
  def consoleFailedWithErrors(): Int =
    renderAll(failedWithErrors, ConsoleRenderer.render(_, includeCause = true))

  @Benchmark
  def summaryOfFailedAssertions(): Int =
    renderAll(
      failedAssertions,
      event => ConsoleRenderer.renderForSummary(ConsoleRenderer.renderEvent(event, true), TestAnnotationRenderer.silent)
    )

  @Benchmark
  def intelliJPassedTests(): Int =
    renderAll(passed, IntelliJRenderer.render(_, includeCause = true))

  @Benchmark
  def intelliJFailedAssertions(): Int =
    renderAll(failedAssertions, IntelliJRenderer.render(_, includeCause = true))
}
