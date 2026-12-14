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

  private val count = 1000

  @Benchmark
  def failureOrCauseFail(): Either[String, Cause[Nothing]] =
    fail.failureOrCause

  @Benchmark
  def failureOrCauseFailThenDie(): Either[String, Cause[Nothing]] =
    failThenDie.failureOrCause

  @Benchmark
  def isInterruptedOnlyInterrupt(): Boolean =
    interrupt.isInterruptedOnly

  @Benchmark
  def isInterruptedOnlyComposite(): Boolean =
    interrupts.isInterruptedOnly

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
  def failOrElse(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to count)(_ => ZIO.fail(error).orElse(ZIO.unit)))

  @Benchmark
  def failEither(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to count)(_ => ZIO.fail(error).either))
}
