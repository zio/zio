/*
 * Copyright 2019-2024 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package zio.test

import zio.Trace
import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.test.ExecutionEvent.{RuntimeFailure, SectionEnd, SectionStart, Test, TestStarted, TopLevelFlush}
import zio.test.render.ConsoleRenderer

/**
 * Updates a [[Summary]] with execution events.
 */
object SummaryBuilder {

  private val OneSuccess: Summary = Summary(1, 0, 0, "")
  private val OneIgnored: Summary = Summary(0, 0, 1, "")

  /**
   * Returns `oldSummary` updated with `reporterEvent`. A `Test` event adds one
   * to the success, fail or ignore count, and a `RuntimeFailure` event adds one
   * to the fail count; a failed `Test` event and a `RuntimeFailure` event also
   * add their failure to the failure details; other events leave the counts and
   * failure details unchanged.
   */
  def buildSummary(reporterEvent: ExecutionEvent, oldSummary: Summary)(implicit trace: Trace): Summary =
    reporterEvent match {
      case Test(_, Right(TestSuccess.Succeeded(_)), _, _, _, _, _) => oldSummary.add(OneSuccess)
      case Test(_, Right(TestSuccess.Ignored(_)), _, _, _, _, _)   => oldSummary.add(OneIgnored)
      case Test(_, Left(_), _, _, _, _, _)                         => oldSummary.add(Summary(0, 1, 0, render(reporterEvent)))
      case RuntimeFailure(_, _, _, _)                              => oldSummary.add(Summary(0, 1, 0, render(reporterEvent)))
      // These events change neither the counts nor the failure details.
      case _: TestStarted | _: SectionStart | _: SectionEnd | _: TopLevelFlush => oldSummary
    }

  private def render(failure: ExecutionEvent)(implicit trace: Trace): String =
    ConsoleRenderer
      .renderForSummary(ConsoleRenderer.renderEvent(failure, true), TestAnnotationRenderer.silent)
      .mkString("\n")
}
