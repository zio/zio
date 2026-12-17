package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class CauseBenchmark {

  private val error  = "error"
  private val defect = new RuntimeException("defect")

  private val fail: Cause[String]         = Cause.fail(error)
  private val failThenDie: Cause[String]  = Cause.fail(error) ++ Cause.die(defect)
  private val interrupt: Cause[Nothing]   = Cause.interrupt(FiberId.None)
  private val interrupts: Cause[Nothing]  = interrupt && (interrupt ++ interrupt)
  private val dieAndInterrupt: Cause[Any] = Cause.die(defect) && interrupt
  private val dieThenFail: Cause[String]  = Cause.die(defect) ++ Cause.fail(error)

  // `++` nests to the left: `((a ++ b) ++ c) ++ d`.
  private val interruptsLeftNested: Cause[Nothing] = interrupt ++ interrupt ++ interrupt ++ interrupt
  private val failDieInterrupt: Cause[String]      = Cause.fail(error) ++ Cause.die(defect) ++ interrupt

  private val failSome: Cause[Option[String]]           = Cause.fail(Some(error))
  private val failNone: Cause[Option[String]]           = Cause.fail(None)
  private val failNoneThenDie: Cause[Option[String]]    = Cause.fail(None) ++ Cause.die(defect)
  private val isDefect: PartialFunction[Throwable, Any] = { case _: RuntimeException => () }

  private val count = 1000

  @Benchmark
  def failureOrCauseFail(): Either[String, Cause[Nothing]] =
    fail.failureOrCause

  @Benchmark
  def failureOrCauseFailThenDie(): Either[String, Cause[Nothing]] =
    failThenDie.failureOrCause

  @Benchmark
  def failureOrCauseLeftNested(): Either[String, Cause[Nothing]] =
    failDieInterrupt.failureOrCause

  @Benchmark
  def isInterruptedOnlyInterrupt(): Boolean =
    interrupt.isInterruptedOnly

  @Benchmark
  def isInterruptedOnlyComposite(): Boolean =
    interrupts.isInterruptedOnly

  @Benchmark
  def isInterruptedOnlyLeftNested(): Boolean =
    interruptsLeftNested.isInterruptedOnly

  @Benchmark
  def keepDefectsFail(): Option[Cause[Nothing]] =
    fail.keepDefects

  @Benchmark
  def keepDefectsDieAndInterrupt(): Option[Cause[Nothing]] =
    dieAndInterrupt.keepDefects

  @Benchmark
  def sizeFail(): Int =
    fail.size

  @Benchmark
  def sizeFailThenDie(): Int =
    failThenDie.size

  @Benchmark
  def failureOrCauseDieAndInterrupt(): Either[Any, Cause[Nothing]] =
    dieAndInterrupt.failureOrCause

  @Benchmark
  def failureOptionDieThenFail(): Option[String] =
    dieThenFail.failureOption

  @Benchmark
  def dieOptionFailThenDie(): Option[Throwable] =
    failThenDie.dieOption

  @Benchmark
  def isFailureDieAndInterrupt(): Boolean =
    dieAndInterrupt.isFailure

  @Benchmark
  def isDieFailThenDie(): Boolean =
    failThenDie.isDie

  @Benchmark
  def isInterruptedFailThenDie(): Boolean =
    failThenDie.isInterrupted

  @Benchmark
  def findFailThenDie(): Option[Throwable] =
    failThenDie.find { case Cause.Die(t, _) => t }

  @Benchmark
  def flipCauseOptionSome(): Option[Cause[String]] =
    Cause.flipCauseOption(failSome)

  @Benchmark
  def flipCauseOptionNone(): Option[Cause[String]] =
    Cause.flipCauseOption(failNone)

  @Benchmark
  def flipCauseOptionNoneThenDie(): Option[Cause[String]] =
    Cause.flipCauseOption(failNoneThenDie)

  @Benchmark
  def stripSomeDefectsFailThenDie(): Option[Cause[String]] =
    failThenDie.stripSomeDefects(isDefect)

  @Benchmark
  def failOrElse(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to count)(_ => ZIO.fail(error).orElse(ZIO.unit)))

  @Benchmark
  def failEither(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to count)(_ => ZIO.fail(error).either))
}
