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

import zio.Clock.ClockLive
import zio.Console.ConsoleLive
import zio.Random.RandomLive
import zio.System.SystemLive
import zio._
import zio.stacktracer.TracingImplicits.disableAutoTrace

import java.util.concurrent.atomic.AtomicReference
import scala.collection.immutable.SortedSet
import scala.collection.mutable

/**
 * A `TestAspect` changes how the tests of a spec run without changing the tests
 * themselves: it can time out tests, repeat or retry them, ignore them, run
 * them only on some platforms, set the execution strategy of suites, or run
 * effects before and after them. Apply one to a spec with `@@`. When several
 * aspects are chained with `@@`, the leftmost one is applied first and each
 * later one is applied to the result.
 *
 * An aspect accepts specs whose environment `R` satisfies `LowerR <: R <:
 * UpperR` and whose error type `E` satisfies `LowerE <: E <: UpperE`.
 *
 * {{{
 * import zio.durationInt
 *
 * val spec: Spec[Any, Nothing] =
 *   suite("aspects")(
 *     test("adds numbers") {
 *       assertTrue(List(1, 2, 3).sum == 6)
 *     } @@ TestAspect.timeout(5.seconds) @@ TestAspect.nonFlaky(10),
 *     test("not ready yet") {
 *       assertTrue(false)
 *     } @@ TestAspect.ignore
 *   ) @@ TestAspect.sequential
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/test/aspects/ Test Aspects]]
 */
abstract class TestAspect[+LowerR, -UpperR, +LowerE, -UpperE] { self =>

  /**
   * Applies the aspect to `spec` and returns the transformed spec. This is the
   * method that an aspect implements; `apply` and `all` call it.
   */
  def some[R >: LowerR <: UpperR, E >: LowerE <: UpperE](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E]

  /**
   * An alias for [[all]].
   */
  final def apply[R >: LowerR <: UpperR, E >: LowerE <: UpperE](spec: Spec[R, E])(implicit
    trace: Trace
  ): Spec[R, E] =
    all(spec)

  /**
   * Applies the aspect to `spec`, the same as `some`. A per-test aspect changes
   * each test of the spec, and an aspect such as `aroundAll` wraps the spec as
   * a whole.
   */
  final def all[R >: LowerR <: UpperR, E >: LowerE <: UpperE](spec: Spec[R, E])(implicit
    trace: Trace
  ): Spec[R, E] =
    some[R, E](spec)

  /**
   * Composes this aspect with `that`: the new aspect applies this aspect to a
   * spec and then `that` to the result.
   */
  final def >>>[LowerR1 >: LowerR, UpperR1 <: UpperR, LowerE1 >: LowerE, UpperE1 <: UpperE](
    that: TestAspect[LowerR1, UpperR1, LowerE1, UpperE1]
  ): TestAspect[LowerR1, UpperR1, LowerE1, UpperE1] =
    new TestAspect[LowerR1, UpperR1, LowerE1, UpperE1] {
      def some[R >: LowerR1 <: UpperR1, E >: LowerE1 <: UpperE1](
        spec: Spec[R, E]
      )(implicit trace: Trace): Spec[R, E] =
        that.some(self.some(spec))
    }

  /**
   * Composes this aspect with `that`, the same as `>>>`: the new aspect applies
   * this aspect to a spec and then `that` to the result.
   */
  final def @@[LowerR1 >: LowerR, UpperR1 <: UpperR, LowerE1 >: LowerE, UpperE1 <: UpperE](
    that: TestAspect[LowerR1, UpperR1, LowerE1, UpperE1]
  ): TestAspect[LowerR1, UpperR1, LowerE1, UpperE1] =
    self >>> that

  /**
   * Composes this aspect with `that`, the same as `>>>`: the new aspect applies
   * this aspect to a spec and then `that` to the result.
   */
  final def andThen[LowerR1 >: LowerR, UpperR1 <: UpperR, LowerE1 >: LowerE, UpperE1 <: UpperE](
    that: TestAspect[LowerR1, UpperR1, LowerE1, UpperE1]
  ): TestAspect[LowerR1, UpperR1, LowerE1, UpperE1] =
    self >>> that
}

/**
 * The predefined test aspects.
 *
 * @see
 *   [[https://zio.dev/reference/test/aspects/ Test Aspects]]
 */
object TestAspect extends TimeoutVariants {

  /**
   * A `ZIOAspect` that `check` applies to the effect it runs for each generated
   * sample, as given to `checks` and `checksZIO`.
   */
  type CheckAspect = ZIOAspect[Nothing, Any, Nothing, Any, TestResult, TestResult]

  /**
   * An aspect that returns the tests unchanged.
   */
  val identity: TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec
    }

  /**
   * An aspect that marks tests as ignored: they do not run and are reported as
   * ignored. A scoped part of the spec (one that acquires resources, as
   * `provideLayerShared` and `aroundAll` create) is dropped without acquiring
   * its resources, and the tests inside it are not reported at all.
   *
   * @see
   *   [[https://zio.dev/reference/test/aspects/ Test Aspects]]
   */
  val ignore: TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.whenZIO(Exit.`false`)
    }

  /**
   * An aspect that restores the [[zio.test.TestClock TestClock]]'s state to its
   * starting state after the test is run. Note that this is only useful when
   * repeating tests.
   */
  val restoreTestClock: TestAspectPoly =
    restore(testClock(Trace.empty))

  /**
   * An aspect that restores the [[zio.test.TestConsole TestConsole]]'s state to
   * its starting state after the test is run. Note that this is only useful
   * when repeating tests.
   */
  val restoreTestConsole: TestAspectPoly =
    restore(testConsole(Trace.empty))

  /**
   * An aspect that restores the [[zio.test.TestRandom TestRandom]]'s state to
   * its starting state after the test is run. Note that this is only useful
   * when repeating tests.
   */
  val restoreTestRandom: TestAspectPoly =
    restore(testRandom(Trace.empty))

  /**
   * An aspect that restores the [[zio.test.TestSystem TestSystem]]'s state to
   * its starting state after the test is run. Note that this is only useful
   * when repeating tests.
   */
  val restoreTestSystem: TestAspectPoly =
    restore(testSystem(Trace.empty))

  /**
   * An aspect that restores all state in the standard provided test
   * environments ([[zio.test.TestClock TestClock]],
   * [[zio.test.TestConsole TestConsole]], [[zio.test.TestRandom TestRandom]],
   * and [[zio.test.TestSystem TestSystem]]) to their starting state after the
   * test is run. Note that this is only useful when repeating tests.
   */
  val restoreTestEnvironment: TestAspectPoly =
    restoreTestClock >>> restoreTestConsole >>> restoreTestRandom >>> restoreTestSystem

  /**
   * Constructs an aspect that runs the specified effect after every test,
   * whether the test passes or fails. When `effect` fails, the test fails.
   */
  def after[R0, E0](effect: ZIO[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        test.exit
          .zipWith(effect.catchAllCause(cause => Exit.fail(TestFailure.Runtime(cause))).exit)(_ <* _)
          .unexit
    }

  /**
   * Constructs an aspect that runs the specified effect after all tests.
   */
  def afterAll[R0](effect: ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, Nothing, Any] =
    aroundAll(ZIO.unit, effect)

  /**
   * Constructs an aspect that runs the specified effect after all tests if
   * there is at least one failure.
   */
  def afterAllFailure[R0](f: ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, Nothing, Any] =
    new TestAspect[Nothing, R0, Nothing, Any] {
      def some[R <: R0, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        Spec.scoped[R](
          Ref.make(false).flatMap { failure =>
            ZIO.acquireRelease(ZIO.unit)(_ => f.whenZIO(failure.get)).as(afterFailure(failure.set(true))(spec))
          }
        )
    }

  /**
   * Constructs an aspect that runs the specified effect after all tests if
   * there are no failures.
   */
  def afterAllSuccess[R0](f: ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, Nothing, Any] =
    new TestAspect[Nothing, R0, Nothing, Any] {
      def some[R <: R0, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        Spec.scoped[R](
          Ref.make(true).flatMap { success =>
            ZIO.acquireRelease(ZIO.unit)(_ => f.whenZIO(success.get)).as(afterFailure(success.set(false))(spec))
          }
        )
    }

  /**
   * Constructs an aspect that runs the specified effect after every failed
   * test. When `effect` fails, the test fails with that error instead.
   */
  def afterFailure[R0, E0](effect: ZIO[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        test.tapErrorCause(_ => effect.catchAllCause(cause => Exit.fail(TestFailure.Runtime(cause))))
    }

  /**
   * Constructs an aspect that runs the specified effect after every successful
   * test. When `effect` fails, the test fails.
   */
  def afterSuccess[R0, E0](effect: ZIO[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        test.tap(_ => effect.catchAllCause(cause => Exit.fail(TestFailure.Runtime(cause))))
    }

  /**
   * An aspect that adds `value` to the annotation `key` of each test.
   *
   * @see
   *   [[https://zio.dev/reference/test/aspects/annotating-tests/ Annotating Tests]]
   */
  def annotate[V](key: TestAnnotation[V], value: V): TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.annotate(key, value)
    }

  /**
   * Constructs an aspect that evaluates every test between two effects,
   * `before` and `after`, where the result of `before` can be used in `after`.
   * `after` runs whether the test passes or fails; when `before` fails, the
   * test fails without running.
   */
  def aroundWith[R0, E0, A0](
    before: ZIO[R0, E0, A0]
  )(after: A0 => ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        ZIO.acquireReleaseWith(before.catchAllCause(c => Exit.fail(TestFailure.Runtime(c))))(after)(_ => test)
    }

  /**
   * A variant of `aroundWith` for an `after` effect that does not need the
   * result of `before`.
   */
  def around[R0, E0](before: ZIO[R0, E0, Any], after: ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, E0, Any] =
    aroundWith(before)(_ => after)

  /**
   * Constructs an aspect that evaluates all tests between two effects, `before`
   * and `after`, where the result of `before` can be used in `after`. `before`
   * runs once before the first test and `after` once after the last. When
   * `before` fails, none of the tests run, and its error is reported as a
   * runtime failure of the spec rather than as a failure of each test.
   */
  def aroundAllWith[R0, E0, A0](
    before: ZIO[R0, E0, A0]
  )(after: A0 => ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect[Nothing, R0, E0, Any] {
      def some[R <: R0, E >: E0](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        Spec.scoped[R](
          ZIO.acquireRelease(before)(after).mapError(TestFailure.fail).as(spec)
        )
    }

  /**
   * A variant of `aroundAllWith` for an `after` effect that does not need the
   * result of `before`.
   */
  def aroundAll[R0, E0](before: ZIO[R0, E0, Any], after: ZIO[R0, Nothing, Any]): TestAspect[Nothing, R0, E0, Any] =
    aroundAllWith(before)(_ => after)

  /**
   * Constructs an aspect that runs each test inside a scope. For each test,
   * `scoped` runs first and returns a function; the test runs, and the function
   * is applied to its success, giving the final result. Resources that `scoped`
   * acquires are released after the test and the function have run.
   */
  def aroundTest[R0, E0](
    scoped: ZIO[Scope with R0, TestFailure[E0], TestSuccess => ZIO[R0, TestFailure[E0], TestSuccess]]
  ): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        ZIO.scoped[R](scoped.flatMap(f => test.flatMap(f)))
    }

  /**
   * Constructs a simple monomorphic aspect that only works with the specified
   * environment and error type.
   */
  def aspect[R0, E0](
    f: ZIO[R0, TestFailure[E0], TestSuccess] => ZIO[R0, TestFailure[E0], TestSuccess]
  ): TestAspect[R0, R0, E0, E0] =
    new TestAspect.PerTest[R0, R0, E0, E0] {
      def perTest[R >: R0 <: R0, E >: E0 <: E0](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        f(test)
    }

  /**
   * Constructs an aspect that runs the specified effect before every test. When
   * `effect` fails, the test fails without running.
   */
  def before[R0, E0](effect: ZIO[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        effect.catchAllCause(cause => Exit.fail(TestFailure.failCause(cause))) *> test
    }

  /**
   * Constructs an aspect that runs the specified effect a single time before
   * all tests.
   */
  def beforeAll[R0, E0](effect: ZIO[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    aroundAll(effect, ZIO.unit)

  /**
   * An aspect that runs each test on the blocking threadpool. Useful for tests
   * that contain blocking code.
   */
  val blocking: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        ZIO.blocking(test)
    }

  /**
   * An aspect that applies the provided zio aspect to each sample of all checks
   * in the test.
   *
   * i.e.
   * {{{
   * import zio.{ZIO, ZIOAspect}
   *
   * test("example") {
   *   check(Gen.int) { i =>
   *     ZIO.succeed(assert(i)(Assertion.anything))
   *   }
   * } @@ TestAspect.checks(ZIOAspect.debug)
   * }}}
   *
   * is equivalent to
   *
   * {{{
   * import zio.{ZIO, ZIOAspect}
   *
   * test("example") {
   *   check(Gen.int) { i =>
   *     ZIO.succeed(assert(i)(Assertion.anything)) @@ ZIOAspect.debug
   *   }
   * }
   * }}}
   */
  def checks(aspect: CheckAspect): TestAspectPoly = checksZIO(
    ZIO.succeed(aspect)(Trace.empty)
  )

  /**
   * An aspect that applies the provided zio aspect to each sample of all checks
   * in the test. The aspect will be constructed from the provided effect before
   * each test is run, and composed with the check aspect already in effect.
   */
  def checksZIO[R, E](
    makeAspect: ZIO[R, E, CheckAspect]
  ): TestAspect[Nothing, R, E, Any] =
    new TestAspect[Nothing, R, E, Any] {
      def some[R1 <: R, E1 >: E](spec: Spec[R1, E1])(implicit trace: Trace): Spec[R1, E1] =
        spec.transform[R1, E1] {
          case Spec.TestCase(oldTest, annotations) =>
            val newTest = makeAspect.mapError(TestFailure.fail).flatMap { aspect =>
              testConfigWith { oldConfig =>
                val newConfig = TestConfig.TestV2(
                  repeats = oldConfig.repeats,
                  retries = oldConfig.retries,
                  samples = oldConfig.samples,
                  shrinks = oldConfig.shrinks,
                  checkAspect = oldConfig.checkAspect >>> aspect
                )
                withTestConfig(newConfig)(oldTest)
              }
            }
            Spec.TestCase(newTest, annotations)
          case c => c
        }
    }

  /**
   * An aspect that runs each test on a separate fiber and prints a fiber dump
   * if the test fails or has not terminated within the specified duration.
   */
  def diagnose(duration: Duration): TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](
        spec: Spec[R, E]
      )(implicit trace: Trace): Spec[R, E] = {
        def diagnose[R, E](
          label: String,
          test: ZIO[R, TestFailure[E], TestSuccess]
        ): ZIO[R, TestFailure[E], TestSuccess] =
          test.fork.flatMap { fiber =>
            fiber.join.raceWith[R, TestFailure[E], TestFailure[E], Unit, TestSuccess](Live.live(ZIO.sleep(duration)))(
              (exit, sleepFiber) => dump(label).when(!exit.isSuccess) *> sleepFiber.interrupt *> exit,
              (_, _) => dump(label) *> fiber.join
            )
          }

        def dump[E, A](label: String): UIO[Unit] =
          Annotations.supervisedFibers.flatMap { fibers =>
            Live.live(ZIO.foreachDiscard(fibers) { fiber =>
              for {
                dump <- fiber.dump
                str  <- dump.prettyPrint
                _    <- Console.printLine(str).orDie
              } yield ()
            })
          }

        spec.transform[R, E] {
          case Spec.TestCase(test, annotations) => Spec.TestCase(diagnose("", test), annotations)
          case c                                => c
        }
      }
    }

  /**
   * An aspect that runs each test with the `TestConsole` instance in the
   * environment set to debug mode so that console output is rendered to
   * standard output in addition to being written to the output buffer.
   */
  val debug: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        TestConsole.debug(test)
    }

  /**
   * An aspect that retries a test until success, without limit. Any failure (a
   * failed assertion, an error or a defect) causes a retry. The state of the
   * test services (`TestClock`, `TestConsole`, `TestRandom` and `TestSystem`)
   * is restored after each attempt.
   */
  val eventually: TestAspectPoly = {
    val eventually = new PerTest.Poly {
      def perTest[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        test.eventually
    }
    restoreTestEnvironment >>> eventually
  }

  /**
   * An aspect that runs tests on all platforms except ScalaJS.
   */
  val exceptJS: TestAspectPoly =
    if (TestPlatform.isJS) ignore else identity

  /**
   * An aspect that applies an aspect on all platforms except ScalaJS.
   */
  def exceptJS[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestPlatform.isJS) identity else that

  /**
   * An aspect that runs tests on all platforms except the JVM.
   */
  val exceptJVM: TestAspectPoly =
    if (TestPlatform.isJVM) ignore else identity

  /**
   * An aspect that applies an aspect on all platforms except the JVM.
   */
  def exceptJVM[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestPlatform.isJVM) identity else that

  /**
   * An aspect that runs tests on all platforms except ScalaNative.
   */
  val exceptNative: TestAspectPoly =
    if (TestPlatform.isNative) ignore else identity

  /**
   * An aspect that applies an aspect on all platforms except ScalaNative.
   */
  def exceptNative[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestPlatform.isNative) identity else that

  /**
   * An aspect that runs tests on all versions except Scala 2.
   */
  val exceptScala2: TestAspectPoly =
    if (TestVersion.isScala2) ignore else identity

  /**
   * An aspect that runs tests on all versions except Scala 2.12.
   */
  val exceptScala212: TestAspectPoly =
    if (TestVersion.isScala212) ignore else identity

  /**
   * An aspect that runs tests on all versions except Scala 2.13.
   */
  val exceptScala213: TestAspectPoly =
    if (TestVersion.isScala213) ignore else identity

  /**
   * An aspect that runs tests on all versions except Scala 3.
   */
  val exceptScala3: TestAspectPoly =
    if (TestVersion.isScala3) ignore else identity

  /**
   * An aspect that sets suites to the specified execution strategy, but only if
   * their current strategy is inherited (undefined). When several of these
   * aspects are applied, the one applied first wins: in `spec @@ sequential @@
   * parallel` the suites run sequentially.
   */
  def executionStrategy(exec: ExecutionStrategy): TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        Spec.exec(exec, spec)
    }

  /**
   * An aspect that makes a test that failed for any reason pass. Note that if
   * the test passes, this aspect will make it fail instead.
   */
  val failing: TestAspectPoly =
    failing(_ => true)

  /**
   * An aspect that makes a test that failed for the specified failure pass.
   *
   * Note that the test will:
   *   1. Die with a `RuntimeException` if the test passes.
   *   1. Re-raise failures that don't satisfy the provided assertion.
   */
  def failing[E0](assertion: TestFailure[E0] => Boolean): TestAspect[Nothing, Any, Nothing, E0] =
    new TestAspect.PerTest[Nothing, Any, Nothing, E0] {
      def perTest[R, E <: E0](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        test.foldZIO(
          failure =>
            if (assertion(failure)) TestSuccess.succeedEmptyExit
            else Exit.fail(failure),
          _ => Exit.fail(TestFailure.die(new RuntimeException("did not fail as expected")))
        )
    }

  /**
   * An aspect that records the state of fibers spawned by the current test in
   * [[TestAnnotation.fibers]].
   *
   * '''NOTE''': Since this aspect is required for the proper functioning of
   * `TestClock.adjust`, it is applied to all tests that a spec object
   * (`ZIOSpecDefault` or `ZIOSpec`) runs. There is no need to apply this aspect
   * manually to tests.
   */
  @deprecated(
    "This aspect is applied automatically to all tests and no longer needs to be provided explicitly",
    "2.1.20"
  )
  val fibers: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] = {
        val acquire = ZIO.suspendSucceed {
          val ref = new AtomicReference(SortedSet.empty[Fiber.Runtime[Any, Any]])
          Annotations.annotate(TestAnnotation.fibers, Right(Chunk.single(ref))).as(ref)
        }

        val release = Annotations.get(TestAnnotation.fibers).flatMap {
          case Right(refs) =>
            val n =
              if (refs.size == 1) {
                refs.head.get().size
              } else {
                val it      = refs.iterator
                val builder = new mutable.HashSet[Fiber.Runtime[?, ?]]()
                while (it.hasNext) {
                  builder ++= it.next().get()
                }
                builder.result().size
              }
            Annotations.annotate(TestAnnotation.fibers, Left(n))
          case _ => Exit.unit
        }
        ZIO.acquireReleaseWith(acquire)(_ => release) { ref =>
          test.supervised(Supervisor.unsafe.fibersIn(ref))
        }
      }
    }

  /**
   * An aspect that retries a test until success, with a default limit, for use
   * with flaky tests. The limit is `TestConfig.retries` (100 by default, set
   * with `retries`): a test that keeps failing runs that many times plus one.
   * The state of the test services is restored after each attempt.
   *
   * @see
   *   [[https://zio.dev/reference/test/aspects/ Test Aspects]]
   */
  val flaky: TestAspectPoly = {
    val flaky = new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        TestConfig.retries.flatMap(flakyImpl(test))
    }
    restoreTestEnvironment >>> flaky
  }

  /**
   * An aspect that retries a test until success, with the specified limit, for
   * use with flaky tests. A test that keeps failing runs `n + 1` times, or
   * twice when `n` is 0 or less. The state of the test services is restored
   * after each attempt.
   */
  def flaky(n: Int): TestAspectPoly = {
    val flaky = new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        flakyImpl(test)(n)
    }
    restoreTestEnvironment >>> flaky
  }

  /**
   * Counts the runs that a schedule adds. The step that ends the schedule adds
   * none.
   */
  private def annotateContinue(annotation: TestAnnotation[Int])(implicit
    trace: Trace
  ): (Any, Any, Schedule.Decision) => UIO[Any] = {
    case (_, _, _: Schedule.Decision.Continue) => Annotations.annotate(annotation, 1)
    case _                                     => ZIO.unit
  }

  private def flakyImpl[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(n: Int)(implicit trace: Trace) =
    test.catchAll(_ => ZIO.yieldNow *> (Annotations.annotate(TestAnnotation.retried, 1) *> test).retryN(n - 1))

  /**
   * An aspect that runs each test on its own separate fiber.
   */
  val forked: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        test.fork.flatMap(_.join)
    }

  /**
   * An aspect that provides each test with the specified layer that does not
   * produce any services. The layer is built once for each test, and once more
   * for each scoped part of the spec (such as one that `provideLayerShared`
   * creates).
   */
  def fromLayer[R0, E0](layer: ZLayer[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect[Nothing, R0, E0, Any] {
      def some[R <: R0, E >: E0](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayer[R](layer)
    }

  /**
   * An aspect that provides all tests with a shared version of the specified
   * layer that does not produce any services. The layer is built once and
   * shared by the tests.
   */
  def fromLayerShared[R0, E0](layer: ZLayer[R0, E0, Any]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect[Nothing, R0, E0, Any] {
      def some[R <: R0, E >: E0](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayerShared[R](layer)
    }

  /**
   * An aspect that runs each test with the specified `ZIOAspect`.
   */
  def fromZIOAspect[LowerR, UpperR, LowerE, UpperE](
    zioAspect: ZIOAspect[LowerR, UpperR, TestFailure[LowerE], TestFailure[UpperE], TestSuccess, TestSuccess]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    new TestAspect.PerTest[LowerR, UpperR, LowerE, UpperE] {
      def perTest[R >: LowerR <: UpperR, E >: LowerE <: UpperE](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        zioAspect(test)
    }

  /**
   * An aspect that only runs a test if the specified environment variable
   * satisfies the specified assertion. The variable is read from the live
   * `System`, not from `TestSystem`. When the variable is not set or the
   * assertion does not hold, the aspect acts as `ignore`.
   */
  def ifEnv(env: String)(assertion: String => Boolean): TestAspectPoly =
    ifEnvOption(env)(_.fold(false)(assertion))

  /**
   * An aspect that only runs a test if the specified environment variable is
   * not set in the live `System`.
   */
  def ifEnvNotSet(env: String): TestAspectPoly =
    ifEnvOption(env)(_.isEmpty)

  /**
   * An aspect that only runs a test if the specified optional environment
   * variable satisfies the specified assertion. The variable is read from the
   * live `System`, not from `TestSystem`. When the assertion does not hold, the
   * aspect acts as `ignore`: tests are reported as ignored, and a scoped part
   * of the spec (such as one that `provideLayerShared` creates) is dropped
   * without reporting its tests.
   */
  def ifEnvOption(env: String)(assertion: Option[String] => Boolean): TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.whenZIO(Live.live(System.env(env)).orDie.map(assertion))
    }

  /**
   * An aspect that only runs a test if the specified environment variable is
   * set in the live `System`.
   */
  def ifEnvSet(env: String): TestAspectPoly =
    ifEnvOption(env)(_.nonEmpty)

  /**
   * An aspect that only runs a test if the specified Java property satisfies
   * the specified assertion. The property is read from the live `System`, not
   * from `TestSystem`. When the property is not set or the assertion does not
   * hold, the aspect acts as `ignore`.
   */
  def ifProp(prop: String)(assertion: String => Boolean): TestAspectPoly =
    ifPropOption(prop)(_.fold(false)(assertion))

  /**
   * An aspect that only runs a test if the specified Java property is not set
   * in the live `System`.
   */
  def ifPropNotSet(env: String): TestAspectPoly =
    ifPropOption(env)(_.isEmpty)

  /**
   * An aspect that only runs a test if the specified optional Java property
   * satisfies the specified assertion. The property is read from the live
   * `System`, not from `TestSystem`. When the assertion does not hold, the
   * aspect acts as `ignore`: tests are reported as ignored, and a scoped part
   * of the spec (such as one that `provideLayerShared` creates) is dropped
   * without reporting its tests.
   */
  def ifPropOption(prop: String)(assertion: Option[String] => Boolean): TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.whenZIO(Live.live(System.property(prop)).orDie.map(assertion))
    }

  /**
   * An aspect that only runs a test if the specified Java property is set in
   * the live `System`.
   */
  def ifPropSet(prop: String): TestAspectPoly =
    ifPropOption(prop)(_.nonEmpty)

  /**
   * An aspect that applies the specified aspect on ScalaJS.
   */
  def js[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestPlatform.isJS) that else identity

  /**
   * An aspect that only runs tests on ScalaJS.
   */
  val jsOnly: TestAspectPoly =
    if (TestPlatform.isJS) identity else ignore

  /**
   * An aspect that applies the specified aspect on the JVM.
   */
  def jvm[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestPlatform.isJVM) that else identity

  /**
   * An aspect that only runs tests on the JVM.
   */
  val jvmOnly: TestAspectPoly =
    if (TestPlatform.isJVM) identity else ignore

  /**
   * An aspect that runs only on operating systems accepted by the specified
   * predicate, given `System.os`. On other systems, it acts as `ignore`.
   */
  def os(f: System.OS => Boolean): TestAspectPoly =
    if (f(System.os)) identity else ignore

  /**
   * An aspect that runs tests only on Mac operating systems (`System.OS.Mac`).
   * On other systems, and on Scala.js, where `System.os` is `OS.Unknown`, it
   * acts as `ignore`.
   */
  val mac: TestAspectPoly = os(_.isMac)

  /**
   * An aspect that applies the specified aspect on ScalaNative.
   */
  def native[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestPlatform.isNative) that else identity

  /**
   * An aspect that only runs tests on ScalaNative.
   */
  val nativeOnly: TestAspectPoly =
    if (TestPlatform.isNative) identity else ignore

  private lazy val isGraalVMNativeImage: Boolean =
    java.lang.System.getProperty("org.graalvm.nativeimage.imagecode") != null

  /**
   * An aspect that runs tests on all platforms except GraalVM native-image, and
   * ignores them there. It detects native-image by the system property
   * `org.graalvm.nativeimage.imagecode` being set.
   */
  def exceptGraalVMNativeImage: TestAspectPoly =
    if (isGraalVMNativeImage) ignore else identity

  /**
   * An aspect that applies the specified aspect on all platforms except GraalVM
   * native-image, detected by the system property
   * `org.graalvm.nativeimage.imagecode` being set.
   */
  def exceptGraalVMNativeImage[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (isGraalVMNativeImage) identity else that

  /**
   * An aspect that applies the specified aspect on GraalVM native-image only,
   * detected by the system property `org.graalvm.nativeimage.imagecode` being
   * set.
   */
  def graalVMNativeImage[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (isGraalVMNativeImage) that else identity

  /**
   * An aspect that only runs tests on GraalVM native-image, and ignores them
   * elsewhere. It detects native-image by the system property
   * `org.graalvm.nativeimage.imagecode` being set.
   */
  def graalVMNativeImageOnly: TestAspectPoly =
    if (isGraalVMNativeImage) identity else ignore

  /**
   * An aspect that repeats the test a default number of times, ensuring it is
   * stable ("non-flaky"). Stops at the first failure. The number of repeats is
   * `TestConfig.repeats` (100 by default, set with `repeats`), so a passing
   * test runs that many times plus one. The state of the test services is
   * restored after each run.
   *
   * @see
   *   [[https://zio.dev/reference/test/aspects/ Test Aspects]]
   */
  val nonFlaky: TestAspectPoly = {
    val nonFlaky = new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        TestConfig.repeats.flatMap(nonFlakyImpl(test))
    }
    restoreTestEnvironment >>> nonFlaky
  }

  /**
   * An aspect that repeats the test a specified number of times, ensuring it is
   * stable ("non-flaky"). Stops at the first failure. A passing test runs `n +
   * 1` times, or twice when `n` is 0 or less. The state of the test services is
   * restored after each run.
   */
  def nonFlaky(n: Int): TestAspectPoly = {
    val nonFlaky = new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        nonFlakyImpl(test)(n)
    }
    restoreTestEnvironment >>> nonFlaky
  }

  private def nonFlakyImpl[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(n: Int)(implicit trace: Trace) =
    test *> (ZIO.yieldNow *> test).tap(_ => Annotations.annotate(TestAnnotation.repeated, 1)).repeatN(n - 1)

  /**
   * Constructs an aspect that requires a test to not terminate within the
   * specified time: the test passes when `timeout(duration)` stops it, and
   * fails when it succeeds or fails earlier.
   */
  def nonTermination(duration: Duration): TestAspectPoly =
    timeout(duration) >>>
      failing {
        case TestFailure.Assertion(_, _) => false
        case TestFailure.Runtime(cause, _) =>
          cause.dieOption match {
            case Some(t) => t.getMessage == s"Timeout of ${duration.render} exceeded."
            case None    => false
          }
      }

  /**
   * Sets the seed of the `TestRandom` instance in the environment to a random
   * value before each test.
   */
  val nondeterministic: TestAspectPoly =
    before(
      Live
        .live(Random.nextLong(Trace.empty))(Trace.empty)
        .flatMap(TestRandom.setSeed(_)(Trace.empty))(Trace.empty)
    )

  /**
   * An aspect that executes the members of a suite in parallel, unless an
   * aspect applied before it set another execution strategy.
   */
  val parallel: TestAspectPoly =
    executionStrategy(ExecutionStrategy.Parallel)

  /**
   * An aspect that executes the members of a suite in parallel, up to the
   * specified number of concurrent fibers, unless an aspect applied before it
   * set another execution strategy.
   */
  def parallelN(n: Int): TestAspectPoly =
    executionStrategy(ExecutionStrategy.ParallelN(n))

  /**
   * An aspect that repeats successful tests according to a schedule, stopping
   * at the first failure. The schedule runs on the live clock. The state of the
   * test services is restored after each run.
   */
  def repeat[R0](
    schedule: Schedule[R0, TestSuccess, Any]
  ): TestAspectAtLeastR[R0] = {
    val repeat = new PerTest.AtLeastR[R0] {
      def perTest[R <: R0, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] = {
        val repeatSchedule: Schedule[R0, TestSuccess, TestSuccess] =
          schedule
            .zipRight(Schedule.identity[TestSuccess])
            .onDecision(annotateContinue(TestAnnotation.repeated))
        Live.withLive(test)(_.repeat(repeatSchedule))
      }
    }
    restoreTestEnvironment >>> repeat
  }

  /**
   * An aspect that runs each test with the number of times to repeat tests to
   * ensure they are stable set to the specified value. It sets
   * `TestConfig.repeats`, which `nonFlaky` reads; on its own it does not repeat
   * anything. Apply it after `nonFlaky`: `test @@ nonFlaky @@ repeats(5)`.
   */
  def repeats(n: Int): TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        testConfigWith { old =>
          val testConfig = TestConfig.TestV2(
            repeats = n,
            retries = old.retries,
            samples = old.samples,
            shrinks = old.shrinks,
            checkAspect = old.checkAspect
          )
          withTestConfig(testConfig)(test)
        }
    }

  /**
   * An aspect that restores a given [[zio.test.Restorable Restorable]]'s state
   * to its starting state after the test is run. Note that this is only useful
   * when repeating tests.
   */
  def restore(restorable: UIO[Restorable]): TestAspectPoly =
    aroundWith(restorable.flatMap(_.save(Trace.empty))(Trace.empty))(restore => restore)

  /**
   * An aspect that runs each test with the number of times to retry flaky tests
   * set to the specified value. It sets `TestConfig.retries`, which `flaky`
   * reads; on its own it does not retry anything. Apply it after `flaky` (to
   * the right of it in an `@@` chain) so that `flaky` reads the new value;
   * applied before `flaky`, it does not change how often `flaky` retries.
   */
  def retries(n: Int): TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        testConfigWith { old =>
          val testConfig = TestConfig.TestV2(
            repeats = old.repeats,
            retries = n,
            samples = old.samples,
            shrinks = old.shrinks,
            checkAspect = old.checkAspect
          )
          withTestConfig(testConfig)(test)
        }
    }

  /**
   * An aspect that retries failed tests according to a schedule, stopping at
   * the first success. The schedule runs on the live clock. The state of the
   * test services is restored after each attempt.
   */
  def retry[R0, E0](
    schedule: Schedule[R0, TestFailure[E0], Any]
  ): TestAspect[Nothing, R0, Nothing, E0] = {
    val retry = new TestAspect.PerTest[Nothing, R0, Nothing, E0] {
      def perTest[R <: R0, E <: E0](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] = {
        val retrySchedule: Schedule[R0, TestFailure[E0], Any] =
          schedule.onDecision(annotateContinue(TestAnnotation.retried))
        Live.withLive(test)(_.retry(retrySchedule))
      }
    }
    restoreTestEnvironment >>> retry
  }

  /**
   * An aspect that sets the number of samples that `check` and `checkPar` draw
   * from a generator to `n`. Each such check in the test runs its assertion on
   * up to `n` samples, and `check` stops at the first failure. `checkN` and
   * `checkAll` do not read this setting.
   */
  def samples(n: Int): TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        testConfigWith { old =>
          val testConfig = TestConfig.TestV2(
            repeats = old.repeats,
            retries = old.retries,
            samples = n,
            shrinks = old.shrinks,
            checkAspect = old.checkAspect
          )
          withTestConfig(testConfig)(test)
        }
    }

  /**
   * An aspect that executes the members of a suite sequentially, unless an
   * aspect applied before it set another execution strategy.
   */
  val sequential: TestAspectPoly =
    executionStrategy(ExecutionStrategy.Sequential)

  /**
   * An aspect that applies the specified aspect on Scala 2.
   */
  def scala2[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestVersion.isScala2) that else identity

  /**
   * An aspect that applies the specified aspect on Scala 2.12.
   */
  def scala212[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestVersion.isScala212) that else identity

  /**
   * An aspect that applies the specified aspect on Scala 2.13.
   */
  def scala213[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestVersion.isScala213) that else identity

  /**
   * An aspect that applies the specified aspect on Scala 3.
   */
  def scala3[LowerR, UpperR, LowerE, UpperE](
    that: TestAspect[LowerR, UpperR, LowerE, UpperE]
  ): TestAspect[LowerR, UpperR, LowerE, UpperE] =
    if (TestVersion.isScala3) that else identity

  /**
   * An aspect that only runs tests on Scala 2.
   */
  val scala2Only: TestAspectPoly =
    if (TestVersion.isScala2) identity else ignore

  /**
   * An aspect that only runs tests on Scala 2.12.
   */
  val scala212Only: TestAspectPoly =
    if (TestVersion.isScala212) identity else ignore

  /**
   * An aspect that only runs tests on Scala 2.13.
   */
  val scala213Only: TestAspectPoly =
    if (TestVersion.isScala213) identity else ignore

  /**
   * An aspect that only runs tests on Scala 3.
   */
  val scala3Only: TestAspectPoly =
    if (TestVersion.isScala3) identity else ignore

  /**
   * Sets the seed of the `TestRandom` instance in the environment to the
   * specified value before each test.
   */
  def setSeed(seed: => Long): TestAspectPoly =
    before(TestRandom.setSeed(seed)(Trace.empty))

  /**
   * An aspect that runs each test with the maximum number of shrinkings to
   * minimize large failures set to the specified value. With `0`, a failing
   * `check` reports the first failing sample.
   */
  def shrinks(n: Int): TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        testConfigWith { old =>
          val testConfig = TestConfig.TestV2(
            repeats = old.repeats,
            retries = old.retries,
            samples = old.samples,
            shrinks = n,
            checkAspect = old.checkAspect
          )
          withTestConfig(testConfig)(test)
        }
    }

  /**
   * An aspect that runs each test with the [[zio.test.TestConsole TestConsole]]
   * instance in the environment set to silent mode so that console output is
   * only written to the output buffer and not rendered to standard output.
   */
  val silent: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        TestConsole.silent(test)
    }

  /**
   * An aspect that runs each test with the default ZIO loggers removed, so that
   * logs are not rendered to standard output. The test logger still receives
   * them, and `ZTestLogger.logOutput` returns them.
   */
  val silentLogging: TestAspectPoly =
    TestAspect.fromLayer(Runtime.removeDefaultLoggers)

  /**
   * An aspect that runs each test with the size set to the specified value.
   */
  def size(n: Int): TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        Sized.withSize(n)(test)
    }

  /**
   * An aspect that runs each test with the size set to the specified value.
   */
  @deprecated("use size", "2.0.2")
  def sized(n: Int): TestAspectPoly =
    size(n)

  /**
   * An aspect that converts ignored tests into test failures. It converts only
   * the tests that aspects applied before it have ignored, so `success` must
   * come after `ignore` or a conditional aspect in the chain.
   */
  val success: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        test.flatMap {
          case TestSuccess.Ignored(_) =>
            Exit.fail(TestFailure.Runtime(Cause.die(new RuntimeException("Test was ignored."))))
          case x => Exit.succeed(x)
        }
    }

  /**
   * Annotates tests with string tags, which `Spec#filterTags`,
   * `Spec#filterNotTags` and the test runner's tag arguments select by.
   *
   * @see
   *   [[https://zio.dev/reference/test/aspects/annotating-tests/ Annotating Tests]]
   */
  def tag(tag: String, tags: String*): TestAspectPoly =
    annotate(TestAnnotation.tagged, Set(tag) union tags.toSet)

  /**
   * Annotates tests with their execution times, measured on the live clock.
   */
  val timed: TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] =
        Live.withLive(test)(_.either.summarized(Clock.instant)(TestDuration.fromInterval)).flatMap {
          case (duration, result) =>
            ZIO.fromEither(result).ensuring(Annotations.annotate(TestAnnotation.timing, duration))
        }
    }

  /**
   * An aspect that times out tests using the specified duration. The duration
   * is measured on the live clock, so `TestClock` does not affect it. A test
   * that runs longer is interrupted and dies with a `TestTimeoutException`
   * whose message names the duration. The aspect does not wait for the
   * interruption to complete, so the test result arrives on time even when the
   * test cannot be interrupted at once.
   *
   * {{{
   * import zio.{ZIO, durationInt}
   *
   * test("finishes in time") {
   *   ZIO.succeed(assertTrue(1 + 1 == 2))
   * } @@ TestAspect.timeout(10.seconds)
   * }}}
   *
   * @param duration
   *   maximum test duration
   *
   * @see
   *   [[https://zio.dev/reference/test/aspects/timing-out-tests/ Timing-out Tests]]
   */
  def timeout(
    duration: Duration
  ): TestAspectPoly =
    new PerTest.Poly {
      def perTest[R, E](
        test: ZIO[R, TestFailure[E], TestSuccess]
      )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess] = {
        def timeoutFailure =
          TestTimeoutException(s"Timeout of ${duration.render} exceeded.")
        Live
          .withLive(test)(_.either.disconnect.timeout(duration).flatMap {
            case Some(result) => Exit.fromEither(result)
            case _            => Exit.fail(TestFailure.Runtime(Cause.die(timeoutFailure)))
          })
      }
    }

  /**
   * Verifies the specified post-condition after each test is run. The condition
   * is checked only after a test passes, and the test fails when the condition
   * does not hold.
   */
  def verify[R0, E0](condition: => ZIO[R0, E0, TestResult]): TestAspect[Nothing, R0, E0, Any] =
    new TestAspect.PerTest[Nothing, R0, E0, Any] {
      def perTest[R <: R0, E >: E0](test: ZIO[R, TestFailure[E], TestSuccess])(implicit
        trace: Trace
      ): ZIO[R, TestFailure[E], TestSuccess] =
        test <* ZTest("verify", condition)
    }

  /**
   * Runs only on operating systems that `System.os` reports as `OS.Unix`: those
   * whose `os.name`, in lower case, contains "nix", "nux" or "aix" and neither
   * "win" nor "mac", such as Linux. On other systems, including macOS, and on
   * Scala.js, where `System.os` is `OS.Unknown`, it acts as `ignore`.
   */
  val unix: TestAspectPoly = os(_.isUnix)

  /**
   * Runs only on Windows operating systems. On other systems, and on Scala.js,
   * where `System.os` is `OS.Unknown`, it acts as `ignore`.
   */
  val windows: TestAspectPoly = os(_.isWindows)

  /**
   * An aspect that runs tests with the specified config provider.
   */
  def withConfigProvider(configProvider: ConfigProvider): TestAspectPoly =
    new TestAspectPoly {
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayer[R](Runtime.setConfigProvider(configProvider))
    }

  /**
   * An aspect that runs tests with the live clock service.
   */
  val withLiveClock: TestAspectPoly =
    new TestAspectPoly {
      implicit private val trace: Trace = Trace.empty
      private val layer                 = ZLayer.scoped(ZIO.withClockScoped(ClockLive))
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayer[R](layer)
    }

  /**
   * An aspect that runs tests with the live console service.
   */
  val withLiveConsole: TestAspectPoly =
    new TestAspectPoly {
      implicit private val trace: Trace = Trace.empty
      private val layer                 = ZLayer.scoped(ZIO.withConsoleScoped(ConsoleLive))
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayer[R](layer)
    }

  /**
   * An aspect that runs tests with the live random service.
   */
  val withLiveRandom: TestAspectPoly =
    new TestAspectPoly {
      implicit private val trace: Trace = Trace.empty
      private val layer                 = ZLayer.scoped(ZIO.withRandomScoped(RandomLive))
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayer[R](layer)
    }

  /**
   * An aspect that runs tests with the live system service.
   */
  val withLiveSystem: TestAspectPoly =
    new TestAspectPoly {
      implicit private val trace: Trace = Trace.empty
      private val layer                 = ZLayer.scoped(ZIO.withSystemScoped(SystemLive))
      def some[R, E](spec: Spec[R, E])(implicit trace: Trace): Spec[R, E] =
        spec.provideSomeLayer[R](layer)
    }

  /**
   * An aspect that runs tests with the live default ZIO services.
   */
  val withLiveEnvironment: TestAspectPoly =
    withLiveClock >>>
      withLiveConsole >>>
      withLiveRandom >>>
      withLiveSystem

  /**
   * A test aspect that transforms each test of a spec on its own, through
   * `perTest`, and leaves the rest of the spec unchanged. Extend it to write an
   * aspect that wraps each test's effect.
   */
  abstract class PerTest[+LowerR, -UpperR, +LowerE, -UpperE] extends TestAspect[LowerR, UpperR, LowerE, UpperE] {

    /**
     * Transforms the effect of one test.
     */
    def perTest[R >: LowerR <: UpperR, E >: LowerE <: UpperE](
      test: ZIO[R, TestFailure[E], TestSuccess]
    )(implicit trace: Trace): ZIO[R, TestFailure[E], TestSuccess]

    /**
     * Applies `perTest` to each test of `spec`.
     */
    final def some[R >: LowerR <: UpperR, E >: LowerE <: UpperE](
      spec: Spec[R, E]
    )(implicit trace: Trace): Spec[R, E] =
      spec.transform[R, E] {
        case Spec.TestCase(test, annotations) => Spec.TestCase(perTest(test), annotations)
        case c                                => c
      }
  }

  /**
   * Type aliases for common kinds of [[TestAspect.PerTest]].
   */
  object PerTest {

    /**
     * A `PerTest.AtLeastR[R]` is a `TestAspect.PerTest` that requires at least
     * an `R` in its environment.
     */
    type AtLeastR[R] = TestAspect.PerTest[Nothing, R, Nothing, Any]

    /**
     * A `PerTest.Poly` is a `TestAspect.PerTest` that is completely
     * polymorphic, having no requirements on the error or environment.
     */
    type Poly = TestAspect.PerTest[Nothing, Any, Nothing, Any]
  }
}
