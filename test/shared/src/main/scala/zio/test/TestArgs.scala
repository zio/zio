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

import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.test.ReporterEventRenderer.{ConsoleEventRenderer, IntelliJEventRenderer}
import zio.test.render.{ConsoleRenderer, IntelliJRenderer, TestRenderer}

import scala.annotation.tailrec

private[test] final case class TestArgs(
  testSearchTerms: List[String],
  tagSearchTerms: List[String],
  tagIgnoreTerms: List[String],
  testTaskPolicy: Option[String],
  testRenderer: TestRenderer,
  printSummary: Boolean,
  reportsParent: String
) {
  val testEventRenderer: ReporterEventRenderer =
    testRenderer match {
      case _: ConsoleRenderer  => ConsoleEventRenderer
      case _: IntelliJRenderer => IntelliJEventRenderer
    }

  def ignoreFailures: Boolean =
    // When calling from IntelliJ, we want to ignore emitting a non-0 exit code.
    // Test running and termination is entirely handled by IntelliJ.
    testRenderer match {
      case _: IntelliJRenderer => true
      case _                   => false
    }
}

/**
 * Parses the command-line arguments of a ZIO Test run.
 */
object TestArgs {

  /**
   * The directory under which test reports are written when `-reports` is not
   * given: `target`.
   */
  val reportsParentDefault: String = "target"

  /**
   * The path of the JSON results file, relative to the reports directory.
   */
  val jsonResultPath: String = "test-reports-zio/output.json"

  /**
   * The arguments of a run with no command-line arguments: no filters, the
   * console renderer, the summary printed and reports under `target`.
   */
  def empty: TestArgs =
    TestArgs(
      List.empty[String],
      List.empty[String],
      List.empty[String],
      None,
      ConsoleRenderer,
      printSummary = true,
      reportsParentDefault
    )

  /**
   * Parses the flags `-t`, `-tags`, `-ignore-tags`, `-policy`, `-renderer`,
   * `-summary` and `-reports`, each followed by its value. Other arguments are
   * ignored.
   */
  def parse(args: Array[String]): TestArgs = {
    // TODO: Add a proper command-line parser
    @tailrec
    def loop(remaining: List[String], parsed: List[(String, String)]): List[(String, String)] =
      remaining match {
        case "-t" :: term :: tail            => loop(tail, ("testSearchTerm", term) :: parsed)
        case "-tags" :: term :: tail         => loop(tail, ("tagSearchTerm", term) :: parsed)
        case "-ignore-tags" :: term :: tail  => loop(tail, ("tagIgnoreTerm", term) :: parsed)
        case "-policy" :: name :: tail       => loop(tail, ("policy", name) :: parsed)
        case "-renderer" :: name :: tail     => loop(tail, ("renderer", name) :: parsed)
        case "-summary" :: flag :: tail      => loop(tail, ("summary", flag) :: parsed)
        case "-reports" :: directory :: tail => loop(tail, ("reportsParent", directory) :: parsed)
        case _ :: tail                       => loop(tail, parsed)
        case Nil                             => parsed.reverse
      }

    val parsedArgs = loop(args.toList, Nil)
      .groupBy(_._1)
      .map { case (k, v) =>
        (k, v.map(_._2))
      }

    val terms          = parsedArgs.getOrElse("testSearchTerm", Nil)
    val tags           = parsedArgs.getOrElse("tagSearchTerm", Nil)
    val ignoreTags     = parsedArgs.getOrElse("tagIgnoreTerm", Nil)
    val testTaskPolicy = parsedArgs.getOrElse("policy", Nil).headOption
    val testRenderer   = parsedArgs.getOrElse("renderer", Nil).headOption.map(_.toLowerCase)
    val printSummary   = parsedArgs.getOrElse("summary", Nil).headOption.forall(_.toBoolean)
    val reportsParent  = parsedArgs.getOrElse("reportsParent", Nil).headOption.getOrElse(reportsParentDefault)
    val typedTestRenderer =
      testRenderer match {
        case Some(value) if value == "intellij" => IntelliJRenderer
        case _                                  => ConsoleRenderer
      }
    TestArgs(terms, tags, ignoreTags, testTaskPolicy, typedTestRenderer, printSummary, reportsParent)
  }
}
