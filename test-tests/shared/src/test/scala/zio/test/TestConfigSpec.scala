package zio.test

import zio._

object TestConfigSpec extends ZIOBaseSpec {

  private val fails: TestAspect.CheckAspect =
    new ZIOAspect[Nothing, Any, Nothing, Any, TestResult, TestResult] {
      def apply[R, E, A >: TestResult <: TestResult](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
        zio.as(assertNever("the check aspect was applied"))
    }

  private def checkSamples(config: ULayer[TestConfig]): UIO[(Int, TestResult)] =
    for {
      samples <- Ref.make(0)
      result  <- check(Gen.int)(_ => samples.update(_ + 1).as(assertCompletes)).provideLayer(config)
      count   <- samples.get
    } yield (count, result)

  def spec = suite("TestConfigSpec")(
    suite(".live")(
      test("uses the given settings, and leaves samples alone by default") {
        for {
          settings <- (TestConfig.repeats <*> TestConfig.retries <*> TestConfig.samples <*> TestConfig.shrinks)
                        .provideLayer(TestConfig.live(1, 2, 3, 4))
          checked        <- checkSamples(TestConfig.live(1, 2, 3, 4))
          (count, result) = checked
        } yield assertTrue(settings == ((1, 2, 3, 4)), count == 3, result.isSuccess)
      },
      test("applies the given `checkAspect` to the samples") {
        for {
          checked    <- checkSamples(TestConfig.live(1, 2, 3, 0, checkAspect = fails))
          (_, result) = checked
        } yield assertTrue(result.isFailure)
      }
    )
  )
}
