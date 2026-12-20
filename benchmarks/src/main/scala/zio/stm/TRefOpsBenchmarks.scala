package zio.stm

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 15, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 15, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(1)
class TRefOpsBenchmarks {
  import BenchmarkUtil.unsafeRun

  private var ref: TRef[Int] = _

  // used to amortize the relative cost of unsafeRun
  // compared to benchmarked operations
  private val calls = List.fill(500)(false)

  private val increment: PartialFunction[Int, Int]                    = { case n => n + 1 }
  private val incrementReturningOld: PartialFunction[Int, (Int, Int)] = { case n => (n, n + 1) }
  private val undefined: PartialFunction[Int, (Int, Int)]             = PartialFunction.empty

  @Setup(Level.Trial)
  def setup(): Unit =
    ref = unsafeRun(TRef.makeCommit(0))

  @Benchmark
  def updateSome(): Unit =
    unsafeRun(ZIO.foreachDiscard(calls)(_ => ref.updateSome(increment).commit))

  @Benchmark
  def modifySome(): Unit =
    unsafeRun(ZIO.foreachDiscard(calls)(_ => ref.modifySome(-1)(incrementReturningOld).commit))

  @Benchmark
  def modifySomeDefault(): Unit =
    unsafeRun(ZIO.foreachDiscard(calls)(_ => ref.modifySome(-1)(undefined).commit))
}
