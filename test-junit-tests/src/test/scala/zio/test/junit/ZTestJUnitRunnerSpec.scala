package zio.test.junit

import org.junit.runner.Description
import org.junit.runner.manipulation.{Filter, NoTestsRemainException}
import org.junit.runner.notification.{RunListener, RunNotifier}
import zio.{Chunk, ZIO}
import zio.test._

import scala.collection.mutable.ListBuffer

object ZTestJUnitRunnerSpec extends ZIOSpecDefault {

  def spec = suite("ZTestJUnitRunnerSpec")(
    test("runs every test without a filter") {
      assertZIO(run(new ZTestJUnitRunner(classOf[TwoTests])))(Assertion.equalTo(List("a", "b")))
    },
    test("runs only the tests that the filter accepts") {
      val runner = new ZTestJUnitRunner(classOf[TwoTests])
      runner.filter(byName("a"))
      assertZIO(run(runner))(Assertion.equalTo(List("a")))
    },
    test("a filter made from the description of a test accepts that test") {
      val all    = new ZTestJUnitRunner(classOf[TwoTests]).getDescription
      val b      = tests(all).filter(_.getMethodName == "b").head
      val runner = new ZTestJUnitRunner(classOf[TwoTests])
      runner.filter(Filter.matchMethodDescription(b))
      assertZIO(run(runner))(Assertion.equalTo(List("b")))
    },
    test("throws NoTestsRemainException when the filter accepts no test") {
      val runner = new ZTestJUnitRunner(classOf[TwoTests])
      assertZIO(ZIO.attempt(runner.filter(byName("missing"))).exit)(
        Assertion.fails(Assertion.isSubtype[NoTestsRemainException](Assertion.anything))
      )
    },
    test("filters the tests of a suite that is built by an effect") {
      val runner = new ZTestJUnitRunner(classOf[EffectfulTests])
      runner.filter(byName("a"))
      assertZIO(run(runner))(Assertion.equalTo(List("a")))
    },
    test("filters the tests of a sequential suite") {
      val runner = new ZTestJUnitRunner(classOf[EffectfulTests])
      runner.filter(byName("c"))
      assertZIO(run(runner))(Assertion.equalTo(List("c")))
    },
    test("runs no test when the filter accepts no test of a suite that is built by an effect") {
      val runner = new ZTestJUnitRunner(classOf[EffectfulTests])
      runner.filter(byName("missing"))
      assertZIO(run(runner))(Assertion.isEmpty)
    }
  )

  private def byName(name: String): Filter = new Filter {
    def shouldRun(description: Description): Boolean = description.getMethodName == name
    def describe: String                             = name
  }

  private def tests(description: Description): List[Description] =
    if (description.isTest) List(description)
    else description.getChildren.toArray(Array.empty[Description]).toList.flatMap(tests)

  private def run(runner: ZTestJUnitRunner): ZIO[Any, Throwable, List[String]] =
    ZIO.attemptBlocking {
      val finished = ListBuffer.empty[String]
      val notifier = new RunNotifier
      notifier.addListener(new RunListener {
        override def testFinished(description: Description): Unit =
          finished.synchronized { val _ = finished += description.getMethodName }
      })
      runner.run(notifier)
      finished.toList.sorted
    }
}

class TwoTests extends ZIOSpecDefault {
  def spec = suite("suite")(
    test("a")(assertCompletes),
    test("b")(assertCompletes)
  )
}

class EffectfulTests extends ZIOSpecDefault {
  def spec = suite("suite")(
    suite("effect")(ZIO.succeed(Chunk(test("a")(assertCompletes), test("b")(assertCompletes)))),
    suite("sequential")(test("c")(assertCompletes)) @@ TestAspect.sequential
  )
}
