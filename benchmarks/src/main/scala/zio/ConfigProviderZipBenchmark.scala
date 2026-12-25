package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * Measures loading configs built with `++` from a provider built once: five
 * zipped scalars, and two zipped sequences of the same length.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 4, time = 2)
@Fork(3)
class ConfigProviderZipBenchmark {

  val sequenceLength = 100

  val provider: ConfigProvider =
    ConfigProvider.fromMap(
      Map(
        "db.host"      -> "localhost",
        "db.port"      -> "5432",
        "db.user"      -> "admin",
        "db.timeout"   -> "30",
        "db.ssl"       -> "true",
        "servers.host" -> (0 until sequenceLength).map(i => s"host$i").mkString(","),
        "servers.port" -> (0 until sequenceLength).map(i => (8000 + i).toString).mkString(",")
      )
    )

  val zippedScalarsConfig: Config[(String, Int, String, Int, Boolean)] =
    (Config.string("host") ++ Config.int("port") ++ Config.string("user") ++ Config.int("timeout") ++
      Config.boolean("ssl")).nested("db")

  val zippedSequencesConfig: Config[Chunk[(String, Int)]] =
    Config.chunkOf("servers", Config.string("host") ++ Config.int("port"))

  @Benchmark
  def zippedScalars(): (String, Int, String, Int, Boolean) =
    unsafeRun(provider.load(zippedScalarsConfig))

  @Benchmark
  def zippedSequences(): Chunk[(String, Int)] =
    unsafeRun(provider.load(zippedSequencesConfig))
}
