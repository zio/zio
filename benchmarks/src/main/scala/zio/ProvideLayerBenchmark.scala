package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.unsafeRun

import java.util.concurrent.TimeUnit

/**
 * Provides three services with layers each time an effect runs.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class ProvideLayerBenchmark {

  private final val Size = 100

  private val use = ZIO.environment[Int with String with Boolean]

  private val values  = ZLayer.succeed(1) ++ ZLayer.succeed("b") ++ ZLayer.succeed(true)
  private val effects = ZLayer(ZIO.succeed(1)) ++ ZLayer(ZIO.succeed("b")) ++ ZLayer(ZIO.succeed(true))

  private val provideValues  = use.provideLayer(values).repeatN(Size - 1)
  private val provideEffects = use.provideLayer(effects).repeatN(Size - 1)

  @Benchmark
  def layersOfValues(): Unit = { unsafeRun(provideValues); () }

  @Benchmark
  def layersOfEffects(): Unit = { unsafeRun(provideEffects); () }
}
