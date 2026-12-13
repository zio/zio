package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * Measures the lookups of providers built once, so that the cost of building a
 * provider is not part of the results.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 10, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(1)
class ConfigProviderLookupBenchmark {

  @Param(Array("10", "100"))
  var size: Int = _

  var mapProvider: ConfigProvider = _

  var kebabCaseProvider: ConfigProvider = _

  val envProvider: ConfigProvider = ConfigProvider.envProvider

  val propsProvider: ConfigProvider = ConfigProvider.propsProvider

  val delimitedSequenceConfig: Config[Chunk[Int]] =
    Config.chunkOf("ports", Config.int).nested("app")

  val indexedSequenceConfig: Config[Chunk[String]] =
    Config.chunkOf("items", Config.string).nested("app")

  val tableConfig: Config[Map[String, String]] =
    Config.table("table", Config.string).nested("app")

  val zippedConfig: Config[(String, Int, String, Int, Boolean)] =
    (Config.string("host") ++ Config.int("port") ++ Config.string("user") ++ Config.int("timeout") ++
      Config.boolean("ssl")).nested("db")

  val kebabCaseConfig: Config[(Int, String, Int)] =
    (Config.int("httpServerPort") ++ Config.string("httpServerHost") ++ Config.int("maxRequestSize123"))
      .nested("appSettings")

  val missingEnvConfig: Config[String] =
    Config.string("missing-key").nested("zio-benchmark-config")

  val emptyTableConfig: Config[Map[String, String]] =
    Config.table("zio-benchmark-missing-table", Config.string)

  @Setup
  def setup(): Unit = {
    val builder = Map.newBuilder[String, String]
    builder += "app.ports" -> (0 until size).map(i => (8000 + i).toString).mkString(", ")
    (0 until size).foreach(i => builder += s"app.items[$i]" -> s"item$i")
    (0 until size).foreach(i => builder += s"app.table.key$i" -> s"value$i")
    builder += "db.host"    -> "localhost"
    builder += "db.port"    -> "5432"
    builder += "db.user"    -> "admin"
    builder += "db.timeout" -> "30"
    builder += "db.ssl"     -> "true"
    mapProvider = ConfigProvider.fromMap(builder.result())

    kebabCaseProvider = ConfigProvider
      .fromMap(
        Map(
          "app-settings.http-server-port"     -> "8080",
          "app-settings.http-server-host"     -> "localhost",
          "app-settings.max-request-size-123" -> "1024"
        )
      )
      .kebabCase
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

  @Benchmark
  def fromMapZipped(): (String, Int, String, Int, Boolean) =
    unsafeRun(mapProvider.load(zippedConfig))

  @Benchmark
  def kebabCaseLookup(): (Int, String, Int) =
    unsafeRun(kebabCaseProvider.load(kebabCaseConfig))

  @Benchmark
  def envMissingLookup(): Either[Config.Error, String] =
    unsafeRun(envProvider.load(missingEnvConfig).either)

  @Benchmark
  def envEnumerateChildren(): Map[String, String] =
    unsafeRun(envProvider.load(emptyTableConfig))

  @Benchmark
  def propsEnumerateChildren(): Map[String, String] =
    unsafeRun(propsProvider.load(emptyTableConfig))
}
