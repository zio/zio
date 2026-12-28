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
        exclude[DirectMissingMethodProblem]("zio.metrics.jvm.MemoryPools.live"),
        // https://github.com/zio/zio/issues/11886: ZIO and Runtime
        exclude[DirectMissingMethodProblem]("zio.ZIO.catchNonFatalOrDie"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Failure.catchNonFatalOrDie"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Success.catchNonFatalOrDie"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.exitCode"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Failure.exitCode"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Success.exitCode"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.raceAwait"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Failure.raceAwait"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Success.raceAwait"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.raceFirstAwait"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Failure.raceFirstAwait"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Success.raceFirstAwait"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.unary_!"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Failure.unary_!"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Success.unary_!"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.Parallelism"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.done"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.infinity"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.isFatal"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.isFatalWith"),
        exclude[DirectMissingMethodProblem]("zio.Differ.isFatal"),
        exclude[DirectMissingMethodProblem]("zio.Runtime.addFatal"),
        exclude[DirectMissingMethodProblem]("zio.Runtime.defaultFatal"),
        exclude[DirectMissingMethodProblem]("zio.Runtime.enableWorkStealing"),
        exclude[DirectMissingMethodProblem]("zio.RuntimePlatformSpecific.defaultFatal"),
        exclude[MissingClassProblem]("zio.RuntimeFlag$WorkStealing$"),
        exclude[DirectMissingMethodProblem]("zio.RuntimeFlags.workStealing"),
        exclude[DirectMissingMethodProblem]("zio.Unsafe.unsafeCompat"),
        // https://github.com/zio/zio/issues/11886: internal members kept for binary compatibility
        exclude[DirectMissingMethodProblem]("zio.CanFail.canFail(scala.util.NotGiven)zio.CanFail"),
        exclude[DirectAbstractMethodProblem]("zio.Chunk#Arr.classTag"),
        exclude[DirectMissingMethodProblem]("zio.ChunkLike.$init$"),
        exclude[DirectMissingMethodProblem]("zio.ZEnvironment.<init>$default$3"),
        exclude[DirectMissingMethodProblem](
          "zio.ZIOCompanionVersionSpecific.succeed(scala.Function1,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.ZIOCompanionVersionSpecific.succeedBlocking(scala.Function1,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.ZIO.someOrElse(scala.Function0,zio.IsSubtypeOfOutput,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.Exit#Failure.someOrElse(scala.Function0,zio.IsSubtypeOfOutput,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.Exit#Success.someOrElse(scala.Function0,zio.IsSubtypeOfOutput,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.ZIO.someOrElseZIO(scala.Function0,zio.IsSubtypeOfOutput,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.Exit#Failure.someOrElseZIO(scala.Function0,zio.IsSubtypeOfOutput,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.Exit#Success.someOrElseZIO(scala.Function0,zio.IsSubtypeOfOutput,java.lang.Object)zio.ZIO"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.stm.TRef.this(zio.stm.ZSTM#internal#Versioned,java.util.concurrent.atomic.AtomicReference)Unit"
        ),
        exclude[DirectMissingMethodProblem]("zio.stm.ZSTM.someOrElse(scala.Function0,scala.<:<)zio.stm.ZSTM"),
        exclude[DirectMissingMethodProblem]("zio.stm.ZSTM.someOrElse(scala.Function0,scala.Predef#<:<)zio.stm.ZSTM"),
        exclude[DirectMissingMethodProblem]("zio.stm.ZSTM.someOrElseSTM(zio.stm.ZSTM,scala.<:<)zio.stm.ZSTM"),
        exclude[DirectMissingMethodProblem]("zio.stm.ZSTM.someOrElseSTM(zio.stm.ZSTM,scala.Predef#<:<)zio.stm.ZSTM"),
        exclude[DirectMissingMethodProblem]("zio.stm.ZSTM.tag"),
        exclude[DirectMissingMethodProblem](
          "zio.stream.ZStream.someOrElse(scala.Function0,scala.<:<,java.lang.Object)zio.stream.ZStream"
        ),
        exclude[DirectMissingMethodProblem](
          "zio.stream.ZStream.someOrElse(scala.Function0,scala.Predef#<:<,java.lang.Object)zio.stream.ZStream"
        ),
        // 2.2.0: `ZIO#validatePar` takes an implicit `Zippable`
        exclude[DirectMissingMethodProblem]("zio.Exit#Failure.validatePar(scala.Function0,java.lang.Object)zio.ZIO"),
        exclude[DirectMissingMethodProblem]("zio.Exit#Success.validatePar(scala.Function0,java.lang.Object)zio.ZIO"),
        exclude[DirectMissingMethodProblem]("zio.ZIO.validatePar(scala.Function0,java.lang.Object)zio.ZIO"),
        // 2.2.0: `TPromise.ref` and `TSemaphore.permits` are private
        exclude[DirectMissingMethodProblem]("zio.stm.TPromise.ref()zio.stm.TRef"),
        exclude[DirectMissingMethodProblem]("zio.stm.TSemaphore.permits()zio.stm.TRef"),
        // 2.2.0: `STM.done` and `ZSTM.done` are removed
        exclude[DirectMissingMethodProblem]("zio.stm.STM.done"),
        exclude[DirectMissingMethodProblem]("zio.stm.ZSTM.done"),
        // 2.2.0: `ConfigProvider#flatten` is abstract
        exclude[DirectMissingMethodProblem]("zio.ConfigProvider.flatten()zio.ConfigProvider#Flat"),
        // 2.2.0: `Metric#tagged(Set)` is abstract, so that each metric adds the tags to its key
        exclude[DirectMissingMethodProblem](
          "zio.metrics.Metric.tagged(scala.collection.immutable.Set)zio.metrics.Metric"
        ),
        // https://github.com/zio/zio/issues/11887: one `TestConfig.live`, abstract `checkAspect`, `TestV2` is now `Test`
        exclude[DirectMissingMethodProblem]("zio.test.TestConfig.checkAspect()zio.ZIOAspect"),
        exclude[DirectMissingMethodProblem]("zio.test.TestConfig.$init$(zio.test.TestConfig)Unit"),
        exclude[DirectMissingMethodProblem]("zio.test.TestConfig.live(Int,Int,Int,Int,java.lang.Object)zio.ZLayer"),
        exclude[DirectMissingMethodProblem](
          "zio.test.TestConfig#Test.copy(Int,Int,Int,Int)zio.test.TestConfig#Test"
        ),
        exclude[DirectMissingMethodProblem]("zio.test.TestConfig#Test.this(Int,Int,Int,Int)Unit"),
        exclude[MissingTypesProblem]("zio.test.TestConfig$Test$"),
        exclude[DirectMissingMethodProblem](
          "zio.test.TestConfig#Test.apply(Int,Int,Int,Int)zio.test.TestConfig#Test"
        ),
        exclude[MissingClassProblem]("zio.test.TestConfig$TestV2"),
        exclude[MissingClassProblem]("zio.test.TestConfig$TestV2$"),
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
        exclude[DirectMissingMethodProblem]("zio.test.AssertionVariants.equalTo(java.lang.Object)zio.test.Assertion")
      ),
      mimaFailOnProblem := failOnProblem
    )
}
