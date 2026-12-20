package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * Measures the lookups of providers built once, so that the cost of building a
 * provider is not part of the results. The sizes of sequences and tables are in
 * `ConfigProviderSequenceBenchmark`.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 4, time = 2)
@Fork(3)
class ConfigProviderLookupBenchmark {

  val mapProvider: ConfigProvider =
    ConfigProvider.fromMap(
      Map(
        "db.host"    -> "localhost",
        "db.port"    -> "5432",
        "db.user"    -> "admin",
        "db.timeout" -> "30",
        "db.ssl"     -> "true"
      )
    )

  val kebabCaseProvider: ConfigProvider =
    ConfigProvider
      .fromMap(
        Map(
          "app-settings.http-server-port"     -> "8080",
          "app-settings.http-server-host"     -> "localhost",
          "app-settings.max-request-size-123" -> "1024"
        )
      )
      .kebabCase

  val envProvider: ConfigProvider = ConfigProvider.envProvider

  val propsProvider: ConfigProvider = ConfigProvider.propsProvider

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
