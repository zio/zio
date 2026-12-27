import com.typesafe.tools.mima.core.*
import com.typesafe.tools.mima.core.ProblemFilters.*
import com.typesafe.tools.mima.plugin.MimaKeys.*
import sbt.*
import sbt.Keys.{name, organization}
import sbtdynver.DynVerPlugin.autoImport.*

object MimaSettings {
  def mimaSettings(failOnProblem: Boolean) =
    Seq(
      mimaPreviousArtifacts ++= previousStableVersion.value.map(organization.value %% name.value % _).toSet,
      mimaBinaryIssueFilters ++= Seq(
        exclude[Problem]("zio.internal.*"),
        exclude[Problem]("zio.stm.ZSTM#internal*"),
        exclude[Problem]("zio.stm.ZSTM$internal*"),
        exclude[Problem]("zio.stream.internal*"),
        exclude[IncompatibleResultTypeProblem]("zio.stm.TRef.todo"),
        exclude[DirectMissingMethodProblem]("zio.stm.TRef.versioned_="),
        exclude[IncompatibleResultTypeProblem]("zio.stm.TRef.versioned"),
        exclude[ReversedMissingMethodProblem]("zio.Fiber#Runtime#UnsafeAPI.zio$Fiber$Runtime$UnsafeAPI$$$outer"),
        exclude[FinalClassProblem]("zio.ZPool$DefaultPool"),
        exclude[DirectMissingMethodProblem]("zio.ZPool#DefaultPool.invalidated"),
        exclude[ReversedMissingMethodProblem]("zio.Scope#Closeable.size"),
        exclude[Problem]("zio.Scope#ReleaseMap*"),
        exclude[Problem]("zio.Scope$ReleaseMap*"),
        exclude[MissingClassProblem]("zio.Scope$Running*"),
        exclude[MissingClassProblem]("zio.Scope$Exited*"),
        exclude[Problem]("zio.Scope$State$Exited*"),
        exclude[Problem]("zio.Scope#State#Exited*"),
        exclude[NewMixinForwarderProblem]("zio.Exit.as"),
        exclude[NewMixinForwarderProblem]("zio.Exit.fold"),
        exclude[NewMixinForwarderProblem]("zio.Exit.foldCause"),
        exclude[NewMixinForwarderProblem]("zio.Exit.map"),
        exclude[NewMixinForwarderProblem]("zio.Exit.mapBoth"),
        exclude[NewMixinForwarderProblem]("zio.Exit.mapError"),
        exclude[NewMixinForwarderProblem]("zio.Exit.mapErrorCause"),
        exclude[NewMixinForwarderProblem]("zio.Exit.unit"),
        exclude[Problem]("zio.Promise#internal*"),
        exclude[Problem]("zio.Promise$internal*"),
        exclude[Problem]("zio.Queue#Strategy*.shutdown"),
        exclude[Problem]("zio.ZLayer$MemoMap*"),
        exclude[DirectMissingMethodProblem]("zio.ZLayer#MemoMap*"),
        exclude[Problem]("zio.Queue#Strategy*.shutdown"),
        exclude[Problem]("zio.test.TestClock#SuspendedWarningData*"),
        exclude[Problem]("zio.test.TestClock#WarningData*"),
        exclude[Problem]("zio.test.TestClock.SuspendedWarningData"),
        exclude[Problem]("zio.test.TestClock.WarningData"),
        exclude[DirectMissingMethodProblem]("zio.test.package.testFiberRefGen"),
        exclude[IncompatibleMethTypeProblem]("zio.test.package.warningEmptyGen"),
        // 2.2.0: the assertions that compare two types need an implicit `Eql`
        exclude[DirectMissingMethodProblem]("zio.test.Assertion.contains(java.lang.Object)zio.test.Assertion"),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.endsWith(scala.collection.immutable.Seq)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem]("zio.test.Assertion.isOneOf(scala.collection.Iterable)zio.test.Assertion"),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasSameElementsDistinct(scala.collection.Iterable)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasIntersection(scala.collection.Iterable,zio.test.Assertion)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasAtLeastOneOf(scala.collection.Iterable)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasAtMostOneOf(scala.collection.Iterable)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasNoneOf(scala.collection.Iterable)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem]("zio.test.Assertion.hasOneOf(scala.collection.Iterable)zio.test.Assertion"),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasSameElements(scala.collection.Iterable)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.hasSubset(scala.collection.Iterable)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.test.Assertion.startsWith(scala.collection.immutable.Seq)zio.test.Assertion"
        ),
        exclude[DirectMissingMethodProblem]("zio.test.AssertionVariants.equalTo(java.lang.Object)zio.test.Assertion"),
        // `Seq` is `scala.collection.Seq` on Scala 2.12
        exclude[DirectMissingMethodProblem]("zio.test.Assertion.endsWith(scala.collection.Seq)zio.test.Assertion"),
        exclude[DirectMissingMethodProblem]("zio.test.Assertion.startsWith(scala.collection.Seq)zio.test.Assertion")
      ),
      mimaFailOnProblem := failOnProblem
    )
}
