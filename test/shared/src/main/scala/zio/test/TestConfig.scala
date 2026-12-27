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

import zio.{EnvironmentTag, Exit, Tag, Trace, URIO, ZIO, ZIOAspect, ZLayer}
import zio.stacktracer.TracingImplicits.disableAutoTrace

/**
 * The `TestConfig` service provides access to default configuration settings
 * used by ZIO Test, including the number of times to repeat tests to ensure
 * they are stable, the number of times to retry flaky tests, the sufficient
 * number of samples to check from a random variable, and the maximum number of
 * shrinkings to minimize large failures.
 *
 * @see
 *   [[https://zio.dev/reference/test/services/config/ TestConfig]]
 */
trait TestConfig extends Serializable {

  /**
   * The number of times to repeat tests to ensure they are stable.
   */
  def repeats: Int

  /**
   * The number of times to retry flaky tests.
   */
  def retries: Int

  /**
   * The number of sufficient samples to check for a random variable.
   */
  def samples: Int

  /**
   * The maximum number of shrinkings to minimize large failures
   */
  def shrinks: Int

  /**
   * Aspect that should be applied to each check sample.
   */
  def checkAspect: TestAspect.CheckAspect
}

/**
 * Constructors and accessors for the [[TestConfig]] service.
 */
object TestConfig {

  /**
   * The `Tag` of the `TestConfig` service.
   */
  implicit val tag: Tag[TestConfig] = Tag(EnvironmentTag.tagFromTagMacro[TestConfig])

  /**
   * A `TestConfig` with the given settings, including the aspect applied to
   * each `check` sample.
   */
  final case class Test(
    repeats: Int,
    retries: Int,
    samples: Int,
    shrinks: Int,
    checkAspect: TestAspect.CheckAspect
  ) extends TestConfig

  /**
   * Constructs a new `TestConfig` with the default settings: 100 repeats, 100
   * retries, 200 samples, 1000 shrinks and an identity `checkAspect`.
   */
  val default: ZLayer[Any, Nothing, TestConfig] =
    live(100, 100, 200, 1000, ZIOAspect.identity)(Trace.empty)

  /**
   * Constructs a new `TestConfig` service with the specified settings.
   */
  def live(
    repeats: Int,
    retries: Int,
    samples: Int,
    shrinks: Int,
    checkAspect: TestAspect.CheckAspect = ZIOAspect.identity
  )(implicit
    trace: Trace
  ): ZLayer[Any, Nothing, TestConfig] =
    ZLayer.scoped {
      val testConfig = Test(repeats, retries, samples, shrinks, checkAspect)
      withTestConfigScoped(testConfig).as(testConfig)
    }

  /**
   * The number of times to repeat tests to ensure they are stable.
   */
  def repeats(implicit trace: Trace): URIO[Any, Int] =
    testConfigWith(testConfig => Exit.succeed(testConfig.repeats))

  /**
   * The number of times to retry flaky tests.
   */
  def retries(implicit trace: Trace): URIO[Any, Int] =
    testConfigWith(testConfig => Exit.succeed(testConfig.retries))

  /**
   * The number of sufficient samples to check for a random variable.
   */
  def samples(implicit trace: Trace): URIO[Any, Int] =
    testConfigWith(testConfig => Exit.succeed(testConfig.samples))

  /**
   * The maximum number of shrinkings to minimize large failures
   */
  def shrinks(implicit trace: Trace): URIO[Any, Int] =
    testConfigWith(testConfig => Exit.succeed(testConfig.shrinks))

  /**
   * The aspect that `check` and its variants apply to each sample.
   */
  def checkAspect(implicit trace: Trace): URIO[Any, TestAspect.CheckAspect] =
    testConfigWith(testConfig => Exit.succeed(testConfig.checkAspect))
}
