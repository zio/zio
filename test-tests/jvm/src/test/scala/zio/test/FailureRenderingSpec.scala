package zio.test

import zio._
import zio.test.Assertion._
import zio.test.render.ConsoleRenderer

/**
 * Checks the exact rendering of assertion failures, so that changes to how
 * assertion traces and failure messages are built keep the output unchanged.
 * The expected renderings differ between Scala 2.12, 2.13 and 3 and are kept in
 * a separate `FailureRenderingExpected` per version, so that editing them does
 * not move the source locations that the renderings contain.
 */
object FailureRenderingSpec extends ZIOBaseSpec {

  final case class Address(street: String, number: Int)
  final case class Person(name: String, age: Int, address: Address, tags: List[String])

  val alice: Person = Person("Alice", 42, Address("Elm Street", 13), List("a", "b"))
  val bob: Person   = Person("Bob", 42, Address("Oak Street", 13), List("a", "c"))

  val cases: List[(String, URIO[TestEnvironment, TestResult])] = List(
    "labelled conjunction"   -> ZIO.succeed((assert(1)(equalTo(2)) && assert(1)(equalTo(3))) ?? "lbl"),
    "labelled disjunction"   -> ZIO.succeed(((assert(1)(equalTo(2)) ?? "a") || (assert(2)(equalTo(3)) ?? "b")) ?? "c"),
    "negation"               -> ZIO.succeed(!assert(1)(equalTo(1)) ?? "neg"),
    "labelled assertions"    -> ZIO.succeed(assert(Option(1))(isSome(equalTo(2).label("inner")).label("outer")) ?? "x"),
    "combined assertions"    -> ZIO.succeed(assert(List(1, 2, 3))(contains(4) && hasSize(equalTo(2))) ?? "combined"),
    "classic case class"     -> ZIO.succeed(assert(alice)(equalTo(bob))),
    "classic list"           -> ZIO.succeed(assert(List(1, 2, 3))(equalTo(List(1, 2, 4)))),
    "classic nested"         -> ZIO.succeed(assert(Map("k" -> List(alice)))(equalTo(Map("k" -> List(bob))))),
    "classic primitive"      -> ZIO.succeed(assert("abc")(equalTo("abd"))),
    "classic not equal"      -> ZIO.succeed(assert(alice)(not(equalTo(alice)))),
    "smart case class"       -> ZIO.succeed(assertTrue(alice == bob)),
    "smart field"            -> ZIO.succeed(assertTrue(alice.address.street == "Main Street")),
    "smart list"             -> ZIO.succeed(assertTrue(List(1, 2, 3) == List(1, 2, 4))),
    "smart nested"           -> ZIO.succeed(assertTrue(Map("k" -> List(alice)) == Map("k" -> List(bob)))),
    "smart several"          -> ZIO.succeed(assertTrue(alice.age == 41, alice.tags.contains("z"), bob.name == "Bob")),
    "smart labelled"         -> ZIO.succeed(assertTrue(alice.name == "Bob") ?? "names"),
    "smart and classic"      -> ZIO.succeed(assertTrue(alice.age > 50) && assert(bob.tags)(hasSize(equalTo(3)))),
    "smart option"           -> ZIO.succeed(assertTrue(Option(alice).map(_.age).contains(1))),
    "smart comparison"       -> ZIO.succeed(assertTrue(alice.age < 10)),
    "property test"          -> check(Gen.int(1, 10))(n => assertTrue(n > 100)),
    "labelled property test" -> check(Gen.int(1, 10))(n => assertTrue(n > 100) ?? "big"),
    "passing and failing"    -> ZIO.succeed(assert(alice)(equalTo(alice)) && assertTrue(alice.age == 1)),
    "negated and failing"    -> ZIO.succeed(!assert(alice)(equalTo(bob)) && assertTrue(bob.tags.isEmpty))
  )

  def spec =
    suite("FailureRenderingSpec")(
      suite("renders failures as before")(
        cases.map { case (label, result) =>
          test(label) {
            result.map { result =>
              val rendered = render(result)
              val expected = FailureRenderingExpected.renderings(label)
              assertTrue(rendered == expected.replace("§", "\u001b"))
            }
          }
        }: _*
      ),
      test("withGenFailureDetails(None) changes nothing and withCompleteCode(None) clears only a set code") {
        val leaf: TestTrace[Boolean] = TestTrace.boolean(false)(ErrorMessage.text("leaf"))
        val coded                    = leaf.withCompleteCode(Some("code"))
        val details                  = GenFailureDetails(1, 1, 1L)
        val parent: TestTrace[Boolean] =
          TestTrace.Node(Result.succeed(true), children = Some(!(leaf && coded)))
        val uncoded =
          List[TestTrace[Boolean]](
            leaf,
            leaf && !leaf,
            leaf || leaf,
            TestTrace.Node(Result.succeed(true), children = Some(leaf)),
            TestTrace.succeed(1) >>> leaf
          )
        val all = uncoded ++ List(coded, parent, coded.withGenFailureDetails(Some(details)))
        assertTrue(
          all.forall(trace => trace.withGenFailureDetails(None) == trace),
          uncoded.forall(trace => trace.withCompleteCode(None) == trace),
          coded.withCompleteCode(None) == leaf,
          parent.withCompleteCode(None) == TestTrace.Node(Result.succeed(true), children = Some(!(leaf && leaf))),
          (TestTrace.succeed(1) >>> coded).withCompleteCode(None) == TestTrace.succeed(1) >>> leaf
        )
      }
    )

  private def render(result: TestResult): String =
    ConsoleRenderer
      .renderToStringLines(ConsoleRenderer.renderAssertionResult(result.result, 0))
      .mkString("\n")
      .replaceAll("at \\S*/([^/\\s]+\\.scala:\\d+)", "at $1")
      .replaceAll("\\$@[0-9a-f]+", "\\$@<hash>")

}
