package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * Measures loading sequences and tables of `size` elements from a provider
 * built once, so that the cost of building the provider is not part of the
 * results.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 4, time = 2)
@Fork(3)
class ConfigProviderSequenceBenchmark {

  @Param(Array("10", "100"))
  var size: Int = _

  var mapProvider: ConfigProvider = _

  val delimitedSequenceConfig: Config[Chunk[Int]] =
    Config.chunkOf("ports", Config.int).nested("app")

  val indexedSequenceConfig: Config[Chunk[String]] =
    Config.chunkOf("items", Config.string).nested("app")

  val tableConfig: Config[Map[String, String]] =
    Config.table("table", Config.string).nested("app")

  @Setup
  def setup(): Unit = {
    val builder = Map.newBuilder[String, String]
    builder += "app.ports" -> (0 until size).map(i => (8000 + i).toString).mkString(", ")
    (0 until size).foreach(i => builder += s"app.items[$i]" -> s"item$i")
    (0 until size).foreach(i => builder += s"app.table.key$i" -> s"value$i")
    mapProvider = ConfigProvider.fromMap(builder.result())
  }

  @Benchmark
  def fromMapDelimitedSequence(): Chunk[Int] =
    unsafeRun(mapProvider.load(delimitedSequenceConfig))

  @Benchmark
  def fromMapIndexedSequence(): Chunk[String] =
    unsafeRun(mapProvider.load(indexedSequenceConfig))

  @Benchmark
  def fromMapTable(): Map[String, String] =
    unsafeRun(mapProvider.load(tableConfig))
}
