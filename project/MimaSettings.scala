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
        // https://github.com/zio/zio/issues/11886: zio-streams
        exclude[DirectMissingMethodProblem]("zio.stream.Take.done$extension(zio.Exit,java.lang.Object)zio.ZIO"),
        exclude[IncompatibleMethTypeProblem]("zio.stream.Take.done(java.lang.Object)zio.ZIO"),
        exclude[DirectMissingMethodProblem](
          "zio.stream.ZChannel.mergeAllWith(zio.stream.ZChannel,scala.Function0,scala.Function0,zio.stream.ZChannel#MergeStrategy#BackPressure#,scala.Function2,java.lang.Object)zio.stream.ZChannel"
        ),
        exclude[DirectMissingMethodProblem]("zio.stream.ZChannel.never"),
        exclude[VirtualStaticMemberProblem]("zio.stream.ZChannel#Fold.never"),
        exclude[DirectMissingMethodProblem]("zio.stream.ZStream.done"),
        exclude[DirectMissingMethodProblem]("zio.stream.ZStream.zipWithLatest"),
        // https://github.com/zio/zio/issues/11886: zio-test
        exclude[DirectMissingMethodProblem]("zio.test.Spec.provideCustomLayer"),
        exclude[DirectMissingMethodProblem]("zio.test.Spec.provideCustomLayerShared"),
        exclude[DirectMissingMethodProblem]("zio.test.SpecLayerMacros.provideCustomSharedImpl"),
        exclude[DirectMissingMethodProblem]("zio.test.TestAspect.sized"),
        exclude[DirectMissingMethodProblem]("zio.test.TestResult.all"),
        exclude[DirectMissingMethodProblem]("zio.test.TestResult.any"),
        exclude[MethodNoLongerCheckedProblem]("zio.test.TestAspect.fibers"),
        // https://github.com/zio/zio/issues/11886: ConfigProvider
        exclude[DirectMissingMethodProblem]("zio.ConfigProvider.kebabCaseLegacy"),
        exclude[DirectMissingMethodProblem]("zio.ConfigProvider.snakeCaseLegacy"),
        // https://github.com/zio/zio/issues/11886: JVM metrics
        exclude[DirectMissingMethodProblem]("zio.metrics.jvm.DefaultJvmMetrics.app"),
        exclude[DirectMissingMethodProblem]("zio.metrics.jvm.DefaultJvmMetrics.live"),
        exclude[DirectMissingMethodProblem]("zio.metrics.jvm.MemoryPools.live")
      ),
      mimaFailOnProblem := failOnProblem
    )
}
