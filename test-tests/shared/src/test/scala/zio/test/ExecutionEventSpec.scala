package zio.test

import zio.Cause

object ExecutionEventSpec extends ZIOBaseSpec {

  private val labelsReversed = List("test", "inner", "outer")
  private val expected       = List("outer", "inner", "test")
  private val id             = SuiteId(1)
  private val fqn            = "zio.test.ExecutionEventSpec"

  def spec = suite("ExecutionEventSpec")(
    suite("labels")(
      test("are the reverse of labelsReversed for every event that has labels") {
        val events: List[ExecutionEvent] = List(
          ExecutionEvent.TestStarted(labelsReversed, TestAnnotationMap.empty, Nil, id, fqn),
          ExecutionEvent
            .Test(labelsReversed, Right(TestSuccess.Succeeded()), TestAnnotationMap.empty, Nil, 1L, id, fqn),
          ExecutionEvent.SectionStart(labelsReversed, id, Nil),
          ExecutionEvent.SectionEnd(labelsReversed, id, Nil),
          ExecutionEvent.RuntimeFailure(id, labelsReversed, TestFailure.Runtime(Cause.fail("boom")), Nil)
        )
        assertTrue(events.forall(_.labels == expected))
      },
      test("are empty for TopLevelFlush") {
        assertTrue(ExecutionEvent.TopLevelFlush(id).labels.isEmpty)
      }
    )
  )
}
