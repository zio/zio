package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * 100 sequential `raceAll`s of `racers` effects: one succeeds at once and the
 * others never end, so each race forks every racer and interrupts the losers.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
class RaceAllBenchmark {

  @Param(Array("2", "16"))
  var racers: Int = _

  private val races: Int = 100

  private var losers: List[UIO[Int]] = _

  @Setup(Level.Trial)
  def setup(): Unit =
    losers = List.fill(racers - 1)(ZIO.never)

  @Benchmark
  def raceAll(): Int =
    unsafeRun(ZIO.foreachDiscard(1 to races)(i => ZIO.succeed(i).raceAll(losers)).as(races))
}
