package zio.chunks

import org.openjdk.jmh.annotations._
import zio.Chunk

import java.util.concurrent.TimeUnit

@State(Scope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(3)
class ChunkDedupeBenchmarks {

  // 10,000 elements in runs of 4
  val chunk: Chunk[Int] = Chunk.fromIterable((0 until 10000).map(_ / 4))

  @Benchmark
  def dedupe(): Chunk[Int] =
    chunk.dedupe
}
