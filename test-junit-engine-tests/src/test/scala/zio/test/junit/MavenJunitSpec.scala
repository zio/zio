package zio.test.junit

import org.apache.maven.cli.MavenCli
import zio.test.Assertion._
import zio.test.{ZIOSpecDefault, _}
import zio.{System => _, Schedule, Task, ZIO, durationInt}

import java.io.File
import scala.collection.immutable
import scala.xml.XML

/**
 * when running from IDE run `sbt publishM2`, copy the snapshot version the
 * artifacts were published under (something like:
 * `1.0.2+0-37ee0765+20201006-1859-SNAPSHOT`) and put this into `VM Parameters`:
 * `-Dproject.dir=\$PROJECT_DIR\$/test-junit-engine-tests
 * -Dproject.version=\$snapshotVersion`
 */
object MavenJunitSpec extends ZIOSpecDefault {

  def spec = suite("MavenJunitSpec")(
    test("Spec results are properly reported") {
      for {
        mvn          <- makeMaven
        mvnResult    <- mvn.cleanTest()
        report       <- mvn.parseSurefireReport("zio.test.junit.maven.FailingSpec")
        reportDefect <- mvn.parseSurefireReport("zio.test.junit.maven.DefectSpec")
        reportSuite  <- mvn.parseSurefireReport("zio.test.junit.maven.FailingSuiteSpec")
        reportFirst  <- mvn.parseSurefireReport("zio.test.junit.maven.FailingSuiteFirstSpec")
        reportBefore <- mvn.parseSurefireReport("zio.test.junit.maven.FailingBeforeAllSpec")
      } yield {
        assert(mvnResult)(not(equalTo(0))) &&
        assert(report)(
          containsFailure(
            "should fail",
            "11 was not equal to 12"
          ) &&
            containsFailure(
              "should fail - isSome",
              "11 was not equal to 12"
            ) &&
            containsSuccess("should succeed")
        ) &&
        assertTrue(reportDefect.length == 1) && // spec with defect is reported
        assert(reportSuite)(containsSuccess("should succeed")) &&
        assertTrue(reportSuite.flatMap(_.errorAndFailure).exists(_.message.contains("no database"))) &&
        // the tests after a failing suite are reported too
        assert(reportFirst)(containsSuccess("should succeed")) &&
        assertTrue(
          reportFirst.exists(test => test.name.contains("needs a database") && test.errorAndFailure.nonEmpty)
        ) &&
        assertTrue(reportBefore.flatMap(_.errorAndFailure).exists(_.message.contains("no migration")))
      }
    },
    test("Spec tags are exposed to junit") {
      ZIO
        .foreach(Seq(Set("a") -> 2, Set("b") -> 2, Set("tagged") -> 5, Set("a", "b") -> 3)) {
          case (tags, expectedTests) =>
            for {
              mvn       <- makeMaven
              mvnResult <- mvn.cleanTest(tags)
              report    <- mvn.parseSurefireReport("zio.test.junit.maven.TaggedSpec")
            } yield {
              assert(mvnResult)(equalTo(0)) &&
              assert(report.length)(equalTo(expectedTests))
            }
        }
        .map(TestResult.allSuccesses)
    }
  ) @@ TestAspect.sequential

  def makeMaven: ZIO[Any, AssertionError, MavenDriver] = for {
    projectDir <-
      ZIO
        .fromOption(sys.props.get("project.dir"))
        .orElseFail(
          new AssertionError(
            "Missing project.dir system property\n" +
              "when running from IDE put this into `VM Parameters`: `-Dproject.dir=$PROJECT_DIR$/test-junit-engine-tests`"
          )
        )
    projectVer <-
      ZIO
        .fromOption(sys.props.get("project.version"))
        .orElseFail(
          new AssertionError(
            "Missing project.version system property\n" +
              "when running from IDE put this into `VM Parameters`: `-Dproject.version=<current zio version>`"
          )
        )
    scalaVersion       = sys.props.get("scala.version").getOrElse("2.12.10")
    scalaCompatVersion = sys.props.get("scala.compat.version").getOrElse("2.12")
  } yield new MavenDriver(projectDir, projectVer, scalaVersion, scalaCompatVersion)

  class MavenDriver(projectDir: String, projectVersion: String, scalaVersion: String, scalaCompatVersion: String) {
    val mvnRoot: String = new File(s"$projectDir/maven").getCanonicalPath
    private val cli     = new MavenCli
    java.lang.System.setProperty("maven.multiModuleProjectDirectory", mvnRoot)

    def clean(): Task[Int] = run("clean")

    def test(tags: Set[String] = Set.empty): Task[Int] = run(
      "test",
      if (tags.isEmpty) {
        // only run tests without tags
        "-Dgroups=none()"
      } else {
        s"-Dgroups=${tags.mkString(",")}"
      },
      s"-Dzio.version=$projectVersion",
      s"-Dscala.version=$scalaVersion",
      s"-Dscala.compat.version=$scalaCompatVersion",
      s"-Pscala${scalaVersion(0)}"
    )

    /**
     * Runs `mvn clean` then `mvn test`, again while Maven writes no test
     * report. In CI, Maven sometimes cannot download its plugins and
     * dependencies, mostly when Maven Central rate-limits it (HTTP 429), and
     * then runs no test. Maven Central asks to wait about a minute, so the
     * attempts are spaced out, in real time.
     */
    def cleanTest(tags: Set[String] = Set.empty): ZIO[Any, Throwable, Int] = {
      val reports = new File(s"$mvnRoot/target/surefire-reports")
      val attempt =
        for {
          cleaned <- clean()
          _       <- ZIO.fail(new AssertionError(s"mvn clean failed with exit code $cleaned")).when(cleaned != 0)
          tested  <- test(tags)
          _       <- ZIO.fail(new AssertionError(s"mvn test wrote no report in $reports")).unless(reports.isDirectory)
        } yield tested
      Live.live(attempt.retry(Schedule.exponential(20.seconds) && Schedule.recurs(3)))
    }

    /**
     * Runs Maven with `-U`. Maven records an artifact that Maven Central
     * reported as not found, and by default does not ask for it again for a
     * day: without `-U`, the attempts of `cleanTest` after the first would fail
     * at once.
     */
    def run(command: String*): Task[Int] = ZIO.attemptBlocking(
      cli.doMain(("-U" +: command).toArray, mvnRoot, System.out, System.err)
    )

    def parseSurefireReport(testFQN: String): Task[immutable.Seq[TestCase]] =
      ZIO
        .attemptBlocking(
          XML.load(scala.xml.Source.fromFile(new File(s"$mvnRoot/target/surefire-reports/TEST-$testFQN.xml")))
        )
        .map { report =>
          (report \ "testcase").map { tcNode =>
            TestCase(
              tcNode \@ "name",
              (tcNode \ "error").headOption
                .map(error => TestError(error.text.linesIterator.map(_.trim).mkString("\n"), error \@ "type")),
              (tcNode \ "failure").headOption
                .map(error => TestError(error.text.linesIterator.map(_.trim).mkString("\n"), error \@ "type"))
            )
          }
        }
  }

  def containsSuccess(label: String): Assertion[Iterable[TestCase]]                = containsResult(label, error = None)
  def containsFailure(label: String, error: String): Assertion[Iterable[TestCase]] = containsResult(label, Some(error))
  def containsResult(label: String, error: Option[String]): Assertion[Iterable[TestCase]] =
    exists(assertion(s"check $label") { testCase =>
      testCase.name == label &&
      error
        .map(err => testCase.errorAndFailure.exists(_.message.contains(err)))
        .getOrElse(testCase.errorAndFailure.isEmpty)
    })

  case class TestCase(name: String, error: Option[TestError], failure: Option[TestError]) {
    lazy val errorAndFailure: Seq[TestError] = (error ++ failure).toSeq
  }
  case class TestError(message: String, `type`: String)
}
