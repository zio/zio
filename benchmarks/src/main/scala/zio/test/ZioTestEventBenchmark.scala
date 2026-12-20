package zio.test

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

/**
 * Measures the bookkeeping zio-test does for every test event: updating the run
 * summary, and looking annotations up in a test's annotation map.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class ZioTestEventBenchmark {
  implicit val trace: Trace = Trace.empty

  @Param(Array("1000"))
  var tests: Int = _

  var events: Array[ExecutionEvent]  = _
  var annotations: TestAnnotationMap = _

  @Setup
  def setup(): Unit = {
    val id    = SuiteId(1)
    val fqn   = "zio.test.ZioTestEventBenchmark"
    val label = List("a test", "a suite")
    val failed: ExecutionEvent =
      ExecutionEvent.Test(
        label,
        Left(TestFailure.Runtime(Cause.fail("boom"))),
        TestAnnotationMap.empty,
        Nil,
        1L,
        id,
        fqn
      )
    val passing = (1 to tests).flatMap { _ =>
      List(
        ExecutionEvent.TestStarted(label, TestAnnotationMap.empty, Nil, id, fqn),
        ExecutionEvent.Test(label, Right(TestSuccess.Succeeded()), TestAnnotationMap.empty, Nil, 1L, id, fqn)
      )
    }
    // One failure first, so every later event is added to a summary that already has failure details.
    events = (failed +: passing).toArray
    annotations = TestAnnotationMap.empty
      .annotate(TestAnnotation.repeated, 1)
      .annotate(TestAnnotation.tagged, Set("tag"))
  }

  @Benchmark
  def summaryOfEvents(): Summary = {
    var summary = Summary.empty
    var i       = 0
    while (i < events.length) {
      summary = summary.add(events(i))
      i += 1
    }
    summary
  }

  @Benchmark
  def annotationLookups(): Int =
    // Lookups that miss, as most of TestAnnotationRenderer.default's do.
    annotations.get(TestAnnotation.ignored) + annotations.get(TestAnnotation.retried) +
      annotations.get(TestAnnotation.output).size + annotations.get(TestAnnotation.timing).hashCode

  @Benchmark
  def annotationHits(): Int =
    // Lookups that find their key, as for the annotations a test sets.
    annotations.get(TestAnnotation.repeated) + annotations.get(TestAnnotation.tagged).size
}
