package zio

import zio.test._
import zio.test.Assertion._

object ConfigProviderSpec extends ZIOBaseSpec {
  def provider(map: Map[String, String]): ConfigProvider = ConfigProvider.fromMap(map)
  def propsProvider(props: Map[String, String]): UIO[ConfigProvider] =
    ZIO
      .foreachDiscard(props) { case (key, value) =>
        TestSystem.putProperty(key, value)
      }
      .as(ConfigProvider.propsProvider)

  final case class HostPort(host: String, port: Int)
  object HostPort {
    val config: Config[HostPort] = (Config.string("host") ++ Config.int("port")).map { case (a, b) => HostPort(a, b) }

    val default: HostPort = HostPort("localhost", 8080)
  }

  final case class ServiceConfig(hostPort: HostPort, timeout: Int)
  object ServiceConfig {
    val config: Config[ServiceConfig] =
      (HostPort.config.nested("hostPort") ++ Config.int("timeout")).map { case (a, b) => ServiceConfig(a, b) }

    val default: ServiceConfig = ServiceConfig(HostPort.default, 1000)
  }

  final case class HostPorts(hostPorts: List[HostPort])
  object HostPorts {
    val config: Config[HostPorts] = Config.listOf("hostPorts", HostPort.config).map(HostPorts(_))

    val default: HostPorts = HostPorts(List(HostPort.default))
  }

  final case class StockDay(
    date: java.time.LocalDate,
    open: BigDecimal,
    close: BigDecimal,
    low: BigDecimal,
    high: BigDecimal,
    volume: BigInt
  )
  object StockDay {
    val config: Config[StockDay] =
      (Config.localDate("date") ++ Config.bigDecimal("open") ++ Config.bigDecimal("close") ++ Config.bigDecimal(
        "low"
      ) ++ Config.bigDecimal("high") ++ Config.bigInt("volume")).map { case (a, b, c, d, e, f) =>
        StockDay(a, b, c, d, e, f)
      }

    val default: StockDay = StockDay(java.time.LocalDate.of(2022, 10, 28), 98.8, 150.0, 98.0, 151.5, 100091990)
  }

  final case class SNP500(stockDays: Map[String, StockDay])
  object SNP500 {
    val config: Config[SNP500] = Config.table(StockDay.config).map(SNP500(_))

    val default: SNP500 = SNP500(Map("ZIO" -> StockDay.default))

    val empty: SNP500 = SNP500(Map.empty)
  }

  final case class WebScrapingTargets(targets: Set[java.net.URI])
  object WebScrapingTargets {
    val config: Config[WebScrapingTargets] = (Config.setOf("targets", Config.uri)).map(WebScrapingTargets(_))

    val default: WebScrapingTargets = WebScrapingTargets(
      Set(new java.net.URI("https://zio.dev"), new java.net.URI("https://github.com/zio"))
    )
  }

  final case class Settings(settings: Map[String, String])
  object Settings {
    val config: Config[Settings] = (Config.table("settings", Config.string)).map(Settings(_))

    val default: Settings = Settings(Map("key1" -> "value1", "key2" -> "value2"))
  }

  def spec = suite("ConfigProviderSpec") {
    suite("map")(
      test("flat atoms") {
        for {
          value <- provider(Map("host" -> "localhost", "port" -> "8080")).load(HostPort.config)
        } yield assertTrue(value == HostPort.default)
      } +
        test("nested atoms") {
          for {
            value <- provider(Map("hostPort.host" -> "localhost", "hostPort.port" -> "8080", "timeout" -> "1000"))
                       .load(ServiceConfig.config)
          } yield assertTrue(value == ServiceConfig.default)
        } +
        test("top-level list with same number of elements per key") {
          for {
            value <-
              provider(Map("hostPorts.host" -> "localhost,localhost,localhost", "hostPorts.port" -> "8080,8080,8080"))
                .load(HostPorts.config)
          } yield assertTrue(value.hostPorts.length == 3)
        } +
        test("top-level missing list") {
          for {
            exit <- provider(Map()).load(HostPorts.config).exit
          } yield assert(exit)(failsWithA[Config.Error])
        } +
        test("simple map") {
          for {
            value <- provider(Map("name" -> "Sherlock Holmes", "address" -> "221B Baker Street"))
                       .load(Config.table(Config.string))
          } yield assertTrue(value == Map("name" -> "Sherlock Holmes", "address" -> "221B Baker Street"))
        } +
        test("top-level lists with multi-character sequence delimiters") {
          for {
            value <-
              ConfigProvider
                .fromMap(
                  Map(
                    "hostPorts.host" -> "localhost///localhost///localhost",
                    "hostPorts.port" -> "8080///8080///8080"
                  ),
                  seqDelim = "///"
                )
                .load(HostPorts.config)
          } yield assertTrue(value.hostPorts.length == 3)
        } +
        test("top-level lists with special regex multi-character sequence delimiter") {
          for {
            value <-
              ConfigProvider
                .fromMap(
                  Map(
                    "hostPorts.host" -> "localhost|||localhost|||localhost",
                    "hostPorts.port" -> "8080|||8080|||8080"
                  ),
                  seqDelim = "|||"
                )
                .load(HostPorts.config)
          } yield assertTrue(value.hostPorts.length == 3)
        } +
        test("top-level lists with special regex character sequence delimiter") {
          for {
            value <-
              ConfigProvider
                .fromMap(
                  Map("hostPorts.host" -> "localhost*localhost*localhost", "hostPorts.port" -> "8080*8080*8080"),
                  seqDelim = "*"
                )
                .load(HostPorts.config)
          } yield assertTrue(value.hostPorts.length == 3)
        } +
        test("top-level list with different number of elements per key fails") {
          for {
            exit <-
              provider(Map("hostPorts.host" -> "localhost", "hostPorts.port" -> "8080,8080,8080"))
                .load(HostPorts.config)
                .exit
          } yield assert(exit)(Assertion.failsWithA[Config.Error])
        } +
        test("flat atoms of different types") {
          for {
            value <- provider(
                       Map(
                         "date"   -> "2022-10-28",
                         "open"   -> "98.8",
                         "close"  -> "150.0",
                         "low"    -> "98.0",
                         "high"   -> "151.5",
                         "volume" -> "100091990"
                       )
                     ).load(StockDay.config)
          } yield assertTrue(value == StockDay.default)
        } +
        test("tables") {
          for {
            value <- provider(
                       Map(
                         "ZIO.date"   -> "2022-10-28",
                         "ZIO.open"   -> "98.8",
                         "ZIO.close"  -> "150.0",
                         "ZIO.low"    -> "98.0",
                         "ZIO.high"   -> "151.5",
                         "ZIO.volume" -> "100091990"
                       )
                     ).load(SNP500.config)
          } yield assertTrue(value == SNP500.default)
        } +
        test("empty tables") {
          for {
            value <- provider(Map()).load(SNP500.config)
          } yield assertTrue(value == SNP500.empty)
        } +
        test("collection of atoms") {
          for {
            value <-
              provider(Map("targets" -> "https://zio.dev,https://github.com/zio")).load(WebScrapingTargets.config)
          } yield assertTrue(value == WebScrapingTargets.default)
        } +
        test("accessing a non-existent key fails") {
          for {
            exit <- provider(Map("k1.k3" -> "v")).load(Config.string("k2").nested("k1")).exit
          } yield assert(exit)(Assertion.failsWithA[Config.Error])
        } +
        test("accessing a constant value succeeds") {
          for {
            value <- provider(Map()).load(Config.succeed("value"))
          } yield assertTrue(value == "value")
        }
    ) +
      suite("props")(
        test("flat atoms") {
          for {
            provider <- propsProvider(Map("host" -> "localhost", "port" -> "8080"))
            result   <- provider.load(HostPort.config)
          } yield assertTrue(result == HostPort.default)
        },
        test("nested atoms") {
          for {
            provider <-
              propsProvider(Map("hostPort.host" -> "localhost", "hostPort.port" -> "8080", "timeout" -> "1000"))
            result <- provider.load(ServiceConfig.config)
          } yield assertTrue(result == ServiceConfig.default)
        },
        test("top-level list") {
          for {
            provider <- propsProvider(
                          Map("hostPorts.host" -> "localhost,localhost,localhost", "hostPorts.port" -> "8080,8080,8080")
                        )
            result <- provider.load(HostPorts.config)
          } yield assertTrue(result.hostPorts.length == 3)
        },
        test("top-level list pairs the elements at the same index") {
          for {
            provider <- propsProvider(
                          Map("hostPorts.host" -> "host1, host2, host3", "hostPorts.port" -> "8081, 8082, 8083")
                        )
            result <- provider.load(HostPorts.config)
          } yield assertTrue(
            result.hostPorts == List(HostPort("host1", 8081), HostPort("host2", 8082), HostPort("host3", 8083))
          )
        },
        test("top-level missing list") {
          for {
            provider <- propsProvider(Map())
            exit     <- provider.load(HostPorts.config).exit
          } yield assert(exit)(failsWithA[Config.Error])
        },
        test("simple map") {
          for {
            provider <- propsProvider(Map("name" -> "Sherlock Holmes", "address" -> "221B Baker Street"))
            result   <- provider.load(Config.table(Config.string))
          } yield assertTrue(result == Map("name" -> "Sherlock Holmes", "address" -> "221B Baker Street"))
        },
        test("empty property name") {
          for {
            provider <- propsProvider(Map("" -> "42.24"))

            result2 <- provider.load(Config.double)
            result1 <- provider.load(Config.double(""))
          } yield assertTrue(result1 == 42.24, result2 == 42.24)
        },
        test("path delimiter property name") {
          for {
            provider <- propsProvider(Map("." -> "42", ".." -> "24"))

            result1 <- provider.load(Config.int("."))
            result2 <- provider.load(Config.int(".."))
          } yield assertTrue(result1 == 42, result2 == 24)
        },
        test("incorrect path property name") {
          for {
            provider <- propsProvider(Map(".a" -> "42"))

            result1 <- provider.load(Config.int(".a"))
            result2 <- provider.load(Config.int("a").nested(""))
          } yield assertTrue(result1 == 42, result2 == 42)
        },
        test("fail for non symmetric top-level list") {
          for {
            provider <- propsProvider(
                          Map("hostPorts.host" -> "localhost", "hostPorts.port" -> "8080,8080")
                        )
            result <- provider.load(HostPorts.config).flip.exit
          } yield assertTrue(
            result.exists(
              _ == (
                Config.Error.MissingData(
                  path = Chunk("hostPorts"),
                  message = "The element at index 1 in a sequence at hostPorts was missing"
                ) && Config.Error.InvalidData(Chunk("hostPorts"), "The data of an element is incomplete")
              )
            )
          )
        },
        test("fail for missing property") {
          for {
            provider <- propsProvider(Map.empty)
            result   <- provider.load(Config.string("key")).flip.exit
          } yield assertTrue(
            result.exists(
              _ == Config.Error.MissingData(
                path = Chunk("key"),
                message = "Expected key to be set in properties"
              )
            )
          )
        },
        test("fail for wrong property type") {
          for {
            provider <- propsProvider(Map("key" -> "value"))
            result   <- provider.load(Config.int("key")).flip.exit
          } yield assertTrue(
            result.exists(
              _ == Config.Error.InvalidData(
                path = Chunk("key"),
                message = "Expected an integer value, but found value"
              )
            )
          )
        },
        test("succeed for constant value") {
          for {
            provider <- propsProvider(Map())
            result   <- provider.load(Config.succeed("value"))
          } yield assertTrue(result == "value")
        }
      ) +
      test("nested") {
        val configProvider1 = ConfigProvider.fromMap(Map("nested.key" -> "value"))
        val config1         = Config.string("key").nested("nested")
        val configProvider2 = ConfigProvider.fromMap(Map("nested.key" -> "value")).nested("nested")
        val config2         = Config.string("key")
        for {
          result1 <- configProvider1.load(config1)
          result2 <- configProvider2.load(config2)
        } yield assertTrue(result1 == "value") && assertTrue(result2 == "value")
      } +
      test("nested with multiple layers of nesting") {
        val configProvider1 = ConfigProvider.fromMap(Map("parent.child.key" -> "value"))
        val config1         = Config.string("key").nested("child").nested("parent")
        val configProvider2 =
          ConfigProvider.fromMap(Map("parent.child.key" -> "value")).nested("child").nested("parent")
        val config2 = Config.string("key")
        for {
          result1 <- configProvider1.load(config1)
          result2 <- configProvider2.load(config2)
        } yield assertTrue(result1 == "value") && assertTrue(result2 == "value")
      } +
      test("nested with table") {
        val configProvider =
          ConfigProvider.fromMap(Map("web.targets" -> "https://zio.dev,https://tak.tak")).nested("web")
        configProvider
          .load(WebScrapingTargets.config)
          .map(r =>
            assertTrue(r.targets == Set(new java.net.URI("https://zio.dev"), new java.net.URI("https://tak.tak")))
          )
      } +
      test("nested with map") {
        val configProvider = ConfigProvider
          .fromMap(Map("example.settings.key1" -> "value1", "example.settings.key2" -> "value2"))
          .nested("example")
        configProvider.load(Settings.config).map(r => assertTrue(r == Settings.default))
      } +
      test("nested with variable arguments") {
        val configProvider = ConfigProvider.fromMap(Map("parent.child.key" -> "value"))
        val config         = Config.string.nested("parent", "child", "key")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("optional") {
        for {
          _      <- TestSystem.putProperty("key", "value")
          result <- ZIO.config(Config.string("key").optional)
        } yield assertTrue(result == Some("value"))
      } +
      suite("console") {
        test("splits sequences at the given delimiter") {
          def load(provider: ConfigProvider, line: String) =
            TestConsole.feedLines(line, line, line) *>
              provider.load(Config.listOf("hosts", Config.string)) <* TestConsole.clearInput

          val provider = ConfigProvider.consoleProvider(seqDelim = "|")
          for {
            bar     <- load(provider, "a | b|c")
            comma   <- load(provider, "a,b")
            default <- load(ConfigProvider.consoleProvider, "a,b")
          } yield assertTrue(bar == List("a", "b", "c"), comma == List("a,b"), default == List("a", "b"))
        } +
          test("names the path of the config when the console can't be read") {
            for {
              error <- ConfigProvider.consoleProvider.load(Config.int("port").nested("server")).flip
            } yield assertTrue(error match {
              case Config.Error.SourceUnavailable(path, _, _) => path == Chunk("server", "port")
              case _                                          => false
            })
          }
      } @@ TestAspect.silent +
      suite("orElse") {
        test("with flat data") {
          val configProvider = ConfigProvider.fromMap(Map("key1" -> "value1", "key4" -> "value41")) orElse
            ConfigProvider.fromMap(Map("key2" -> "value2", "key4" -> "value42"))

          for {
            result1  <- configProvider.load(Config.string("key1"))
            result2  <- configProvider.load(Config.string("key2"))
            result31 <- configProvider.load(Config.string("key3").optional)
            result32 <- configProvider.load(Config.string("key3")).either
            result4  <- configProvider.load(Config.string("key4"))
          } yield assertTrue(
            result1 == "value1",
            result2 == "value2",
            result31.isEmpty,
            result32 == Left(
              Config.Error.MissingData(Chunk("key3"), "Expected key3 to be set in properties") ||
                Config.Error.MissingData(Chunk("key3"), "Expected key3 to be set in properties")
            ),
            result4 == "value41"
          )
        } +
          test("with indexed sequences") {
            val configProvider = ConfigProvider
              .fromMap(
                Map(
                  "parent1.child.employees[0].age" -> "1",
                  "parent1.child.employees[0].id"  -> "2",
                  "parent1.child.employees[1].age" -> "3",
                  "parent1.child.employees[1].id"  -> "4"
                )
              ) orElse
              ConfigProvider.fromMap(
                Map(
                  "parent1.child.employees[2].age" -> "5",
                  "parent1.child.employees[2].id"  -> "6",
                  "parent2.child.employees[0].age" -> "11",
                  "parent2.child.employees[0].id"  -> "21",
                  "parent2.child.employees[1].age" -> "31",
                  "parent2.child.employees[1].id"  -> "41"
                )
              )

            val product    = Config.int("age").zip(Config.int("id"))
            val listConfig = Config.listOf("employees", product)
            val config1    = listConfig.nested("child").nested("parent1")
            val config2    = listConfig.nested("child").nested("parent2")

            for {
              result1 <- configProvider.load(config1)
              result2 <- configProvider.load(config2)
            } yield assertTrue(result1 == List((1, 2), (3, 4)), result2 == List((11, 21), (31, 41)))
          } +
          test("with indexed sequences and each provider unnested") {
            val configProvider = ConfigProvider
              .fromMap(
                Map(
                  "employees[0].age" -> "1",
                  "employees[0].id"  -> "2",
                  "employees[1].age" -> "3",
                  "employees[1].id"  -> "4"
                )
              )
              .unnested("parent1")
              .unnested("child") orElse
              ConfigProvider
                .fromMap(
                  Map(
                    "employees[0].age" -> "11",
                    "employees[0].id"  -> "21",
                    "employees[1].age" -> "31",
                    "employees[1].id"  -> "41"
                  )
                )
                .unnested("parent2")
                .unnested("child")

            val product    = Config.int("age").zip(Config.int("id"))
            val listConfig = Config.listOf("employees", product)
            val config1    = listConfig.nested("child").nested("parent1")
            val config2    = listConfig.nested("child").nested("parent2")
            val config3    = listConfig.nested("child").nested("parent3")

            for {
              result1 <- configProvider.load(config1)
              result2 <- configProvider.load(config2)
              result3 <- configProvider.load(config3).either
            } yield assertTrue(
              result1 == List((1, 2), (3, 4)),
              result2 == List((11, 21), (31, 41)),
              result3 == Left(
                Config.Error.MissingData(
                  Chunk("parent3", "child", "employees"),
                  "Expected parent1 to be in path in ConfigProvider#unnested"
                ) && Config.Error.MissingData(
                  Chunk("parent3", "child", "employees"),
                  "Expected parent2 to be in path in ConfigProvider#unnested"
                )
              )
            )
          } +
          test("with indexed sequences and combined provider unnested") {
            val configProvider = (
              ConfigProvider.fromMap(Map("employees[0].age" -> "1", "employees[0].id" -> "2")) orElse
                ConfigProvider.fromMap(Map("employees[1].age" -> "3", "employees[1].id" -> "4"))
            ).unnested("parent1").unnested("child")

            val product    = Config.int("age").zip(Config.int("id"))
            val listConfig = Config.listOf("employees", product)
            val config1    = listConfig.nested("child").nested("parent1")

            for {
              result1 <- configProvider.load(config1)
            } yield assertTrue(result1 == List((1, 2)))
          }
      } +
      test("values are not split unless a sequence is expected") {
        for {
          _      <- TestSystem.putProperty("greeting", "Hello, World!")
          result <- ZIO.config(Config.string("greeting"))
        } yield assertTrue(result == "Hello, World!")
      } +
      test("logLevel") {
        for {
          _      <- TestSystem.putProperty("level", "ERROR")
          result <- ZIO.config(Config.logLevel.nested("level"))
        } yield assertTrue(result == LogLevel.Error)
      } +
      test("secret") {
        for {
          _      <- TestSystem.putProperty("greeting", "Hello, World!")
          result <- ZIO.config(Config.secret.nested("greeting"))
        } yield assertTrue(result == Config.Secret("Hello, World!"))
      } +
      test("contramapPath") {
        val configProvider = ConfigProvider.fromMap(Map("KEY" -> "VALUE")).contramapPath(_.toUpperCase)
        for {
          result <- configProvider.load(Config.string("key"))
        } yield assertTrue(result == "VALUE")
      } +
      test("unnested") {
        val configProvider1 = ConfigProvider.fromMap(Map("key" -> "value"))
        val config1         = Config.string("key")
        val configProvider2 = ConfigProvider.fromMap(Map("key" -> "value")).unnested("nested")
        val config2         = Config.string("key").nested("nested")
        for {
          result1 <- configProvider1.load(config1)
          result2 <- configProvider2.load(config2)
        } yield assertTrue(result1 == "value") && assertTrue(result2 == "value")
      } +
      test("unnested with multiple layers of nesting") {
        val configProvider1 = ConfigProvider.fromMap(Map("key" -> "value"))
        val config1         = Config.string("key")
        val configProvider2 = ConfigProvider.fromMap(Map("key" -> "value")).unnested("parent").unnested("child")
        val config2         = Config.string("key").nested("child").nested("parent")
        for {
          result1 <- configProvider1.load(config1)
          result2 <- configProvider2.load(config2)
        } yield assertTrue(result1 == "value") && assertTrue(result2 == "value")
      } +
      test("unnested failure") {
        val configProvider = ConfigProvider.fromMap(Map("key" -> "value")).unnested("nested")
        val config         = Config.string("key")
        for {
          result <- configProvider.load(config).exit
        } yield assert(result)(Assertion.failsWithA[Config.Error])
      } +
      test("within") {
        val configProvider =
          ConfigProvider
            .fromMap(Map("nesting1.key1" -> "value1", "nesting2.KEY2" -> "value2"))
            .within(Chunk("nesting2"))(_.contramapPath(_.toUpperCase))
        val config = Config.string("key1").nested("nesting1").zip(Config.string("key2").nested("nesting2"))
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value1" -> "value2")
      } +
      test("within with multiple layers of nesting") {
        val configProvider =
          ConfigProvider
            .fromMap(Map("nesting1.key1" -> "value1", "nesting2.nesting3.KEY2" -> "value2"))
            .within(Chunk("nesting2", "nesting3"))(_.contramapPath(_.toUpperCase))
        val config =
          Config.string("key1").nested("nesting1").zip(Config.string("key2").nested("nesting3").nested("nesting2"))
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value1" -> "value2")
      } +
      test("kebabCase") {
        val configProvider = ConfigProvider.fromMap(Map("kebab-case" -> "value")).kebabCase
        val config         = Config.string("kebabCase")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase with numbers between words") {
        val configProvider = ConfigProvider.fromMap(Map("api-version-25-beta" -> "value")).kebabCase
        val config         = Config.string("apiVersion25Beta")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase with trailing numbers") {
        val configProvider = ConfigProvider.fromMap(Map("version-2" -> "value")).kebabCase
        val config         = Config.string("version2")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase with leading numbers") {
        val configProvider = ConfigProvider.fromMap(Map("2-fast-2-furious" -> "value")).kebabCase
        val config         = Config.string("2Fast2Furious")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase with acronyms") {
        val configProvider = ConfigProvider.fromMap(Map("html-parser" -> "value")).kebabCase
        val config         = Config.string("HTMLParser")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase with mixed acronyms and numbers") {
        val configProvider = ConfigProvider.fromMap(Map("html-2-pdf" -> "value")).kebabCase
        val config         = Config.string("HTML2PDF")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase preserves existing kebab-case") {
        val configProvider = ConfigProvider.fromMap(Map("already-kebab-case" -> "value")).kebabCase
        val config         = Config.string("already-kebab-case")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("lowerCase") {
        val configProvider = ConfigProvider.fromMap(Map("lowercase" -> "value")).lowerCase
        val config         = Config.string("lowerCase")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("kebabCase config keep table names") {
        val configProvider = ConfigProvider.fromMap(Map("kebab-case.camelCase" -> "camelCase")).kebabCase
        val config         = Config.table("kebabCase", Config.string)
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Map("camelCase" -> "camelCase"))
      } +
      test("snakeCase") {
        val configProvider = ConfigProvider.fromMap(Map("snake_case" -> "value")).snakeCase
        val config         = Config.string("snakeCase")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("snakeCase with numbers") {
        val configProvider = ConfigProvider.fromMap(Map("api_version_25_beta" -> "value")).snakeCase
        val config         = Config.string("apiVersion25Beta")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("snakeCase with acronyms and numbers") {
        val configProvider = ConfigProvider.fromMap(Map("html_2_pdf" -> "value")).snakeCase
        val config         = Config.string("HTML2PDF")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("snakeCase preserves existing snake-case") {
        val configProvider = ConfigProvider.fromMap(Map("already_snake_case" -> "value")).snakeCase
        val config         = Config.string("already_snake_case")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("snakeCase config keep table names") {
        val configProvider = ConfigProvider.fromMap(Map("camelCase" -> "camelCase")).snakeCase
        val config         = Config.table(Config.string)
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Map("camelCase" -> "camelCase"))
      } +
      test("kebabCaseLegacy maintains old behavior with numbers") {
        val configProvider =
          ConfigProvider.fromMap(Map("hey-there23cool" -> "value")).kebabCaseLegacy: @annotation.nowarn(
            "msg=method kebabCaseLegacy in trait ConfigProvider is deprecated"
          )
        val config = Config.string("heyThere23Cool")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("snakeCaseLegacy maintains old behavior with numbers") {
        val configProvider =
          ConfigProvider.fromMap(Map("hey_there23cool" -> "value")).snakeCaseLegacy: @annotation.nowarn(
            "msg=method snakeCaseLegacy in trait ConfigProvider is deprecated"
          )
        val config = Config.string("heyThere23Cool")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("upperCase") {
        val configProvider = ConfigProvider.fromMap(Map("UPPERCASE" -> "value")).upperCase
        val config         = Config.string("upperCase")
        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == "value")
      } +
      test("switch") {
        sealed trait Animal
        final case class Cat(name: String) extends Animal
        final case class Dog(name: String) extends Animal
        val configProvider = ConfigProvider.fromMap(Map("animalType" -> "cat", "name" -> "Baxter"))
        val animalType     = Config.string("animalType")
        val cat            = Config.string("name").map(Cat(_))
        val dog            = Config.string("name").map(Dog(_))
        val animal = animalType.switch(
          "cat" -> cat,
          "dog" -> dog
        )
        for {
          result <- configProvider.load(animal)
        } yield assertTrue(result == Cat("Baxter"))
      } +
      test("indexed sequence simple") {
        val configProvider = ConfigProvider.fromMap(Map("id[0]" -> "1", "id[1]" -> "2", "id[2]" -> "3"))
        val config         = Config.listOf("id", Config.int)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List(1, 2, 3))
      } +
      test("indexed sequence simple with list values") {
        val configProvider = ConfigProvider.fromMap(Map("id[0]" -> "1, 2", "id[1]" -> "3, 4", "id[2]" -> "5, 6"))
        val config         = Config.listOf("id", Config.listOf(Config.int))

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List(List(1, 2), List(3, 4), List(5, 6)))
      } +
      test("indexed sequence of one product") {
        val configProvider = ConfigProvider.fromMap(Map("employees[0].age" -> "1", "employees[0].id" -> "1"))
        val product        = Config.int("age").zip(Config.int("id"))
        val config         = Config.listOf("employees", product)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List((1, 1)))
      } +
      test("indexed sequence of one product with missing field") {
        val configProvider = ConfigProvider.fromMap(Map("employees[0].age" -> "1"))
        val product        = Config.int("age").zip(Config.int("id"))
        val config         = Config.listOf("employees", product)

        for {
          exit <- configProvider.load(config).exit
        } yield assert(exit)(failsWithA[Config.Error])
      } +
      test("indexed sequence of multiple products") {
        val configProvider = ConfigProvider.fromMap(
          Map(
            "employees[0].age" -> "1",
            "employees[0].id"  -> "2",
            "employees[1].age" -> "3",
            "employees[1].id"  -> "4"
          )
        )
        val product = Config.int("age").zip(Config.int("id"))
        val config  = Config.listOf("employees", product)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List((1, 2), (3, 4)))
      } +
      test("indexed sequence of multiple products nested") {
        val configProvider = ConfigProvider
          .fromMap(
            Map(
              "parent.child.employees[0].age" -> "1",
              "parent.child.employees[0].id"  -> "2",
              "parent.child.employees[1].age" -> "3",
              "parent.child.employees[1].id"  -> "4"
            )
          )
          .nested("child")
          .nested("parent")

        val product = Config.int("age").zip(Config.int("id"))
        val config  = Config.listOf("employees", product)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List((1, 2), (3, 4)))
      } +
      test("indexed sequence of multiple products unnested") {
        val configProvider = ConfigProvider
          .fromMap(
            Map(
              "employees[0].age" -> "1",
              "employees[0].id"  -> "2",
              "employees[1].age" -> "3",
              "employees[1].id"  -> "4"
            )
          )
          .unnested("parent")
          .unnested("child")

        val product = Config.int("age").zip(Config.int("id"))
        val config  = Config.listOf("employees", product).nested("child").nested("parent")

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List((1, 2), (3, 4)))
      } +
      test("indexed sequence of multiple products with missing fields") {
        val configProvider = ConfigProvider.fromMap(
          Map("employees[0].age" -> "1", "employees[0].id" -> "2", "employees[1].age" -> "3", "employees[1]" -> "4")
        )
        val product = Config.int("age").zip(Config.int("id"))
        val config  = Config.listOf("employees", product)

        for {
          exit <- configProvider.load(config).exit
        } yield assert(exit)(failsWithA[Config.Error])
      } +
      test("indexed sequence of multiple products with optional fields") {
        val configProvider =
          ConfigProvider.fromMap(Map("employees[0].age" -> "1", "employees[0].id" -> "2", "employees[1].id" -> "4"))
        val product = Config.int("age").optional.zip(Config.int("id"))
        val config  = Config.listOf("employees", product)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List((Some(1), 2), (None, 4)))
      } +
      test("indexed sequence of multiple products with sequence fields") {
        val configProvider = ConfigProvider.fromMap(
          Map(
            "employees[0].refunds" -> "1,2,3",
            "employees[0].id"      -> "0",
            "employees[1].id"      -> "1",
            "employees[1].refunds" -> "4, 5, 6"
          )
        )
        val product = Config.listOf("refunds", Config.int).zip(Config.int("id"))
        val config  = Config.listOf("employees", product)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List((List(1, 2, 3), 0), (List(4, 5, 6), 1)))
      } +
      test("product of indexed sequences with reusable config") {
        val configProvider = ConfigProvider.fromMap(
          Map(
            "employees[0].id"  -> "0",
            "employees[1].id"  -> "1",
            "employees[0].age" -> "10",
            "employees[1].age" -> "11",
            "students[0].id"   -> "20",
            "students[1].id"   -> "30",
            "students[0].age"  -> "2",
            "students[1].age"  -> "3"
          )
        )
        val idAndAge = Config.int("id").zip(Config.int("age"))
        val config   = Config.listOf("employees", idAndAge).zip(Config.listOf("students", idAndAge))

        for {
          result           <- configProvider.load(config)
          expectedEmployees = List((0, 10), (1, 11))
          expectedStudents  = List((20, 2), (30, 3))
        } yield assertTrue(result == expectedEmployees -> expectedStudents)
      } +
      test("map of indexed sequence") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments.department1.employees[0].age" -> "10",
              "departments.department1.employees[0].id"  -> "0",
              "departments.department1.employees[1].age" -> "20",
              "departments.department1.employees[1].id"  -> "1",
              "departments.department2.employees[0].age" -> "10",
              "departments.department2.employees[0].id"  -> "0",
              "departments.department2.employees[1].age" -> "20",
              "departments.department2.employees[1].id"  -> "1"
            )
          )

        val employee = Config.int("age").zip(Config.int("id"))

        val config = Config.table("departments", Config.listOf("employees", employee))

        for {
          result           <- configProvider.load(config)
          expectedEmployees = List((10, 0), (20, 1))
        } yield assertTrue(result == Map("department1" -> expectedEmployees, "department2" -> expectedEmployees))
      } +
      test("indexed sequence of map") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "employees[0].details.age" -> "10",
              "employees[0].details.id"  -> "0",
              "employees[1].details.age" -> "20",
              "employees[1].details.id"  -> "1"
            )
          )

        val employee = Config.table("details", Config.int)
        val config   = Config.listOf("employees", employee)

        for {
          result           <- configProvider.load(config)
          expectedEmployees = List(Map("age" -> 10, "id" -> 0), Map("age" -> 20, "id" -> 1))
        } yield assertTrue(result == expectedEmployees)
      } +
      test("indexed sequence of indexed sequence") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments[0].employees[0].age" -> "10",
              "departments[0].employees[0].id"  -> "0",
              "departments[0].employees[1].age" -> "20",
              "departments[0].employees[1].id"  -> "1",
              "departments[1].employees[0].age" -> "10",
              "departments[1].employees[0].id"  -> "0",
              "departments[1].employees[1].age" -> "20",
              "departments[1].employees[1].id"  -> "1"
            )
          )

        val employee = Config.int("age").zip(Config.int("id"))

        val department = Config.listOf("employees", employee)

        val config = Config.listOf("departments", department)

        for {
          result             <- configProvider.load(config)
          expectedEmployees   = List((10, 0), (20, 1))
          expectedDepartments = List(expectedEmployees, expectedEmployees)
        } yield assertTrue(result == expectedDepartments)
      } +
      test("empty list") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments" -> "<nil>"
            )
          )

        val config = Config.listOf("departments", Config.int)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list optional") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments" -> "<nil>"
            )
          )

        val config = Config.listOf("departments", Config.int.optional)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list with description") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments" -> "<nil>"
            )
          )

        val config = Config.listOf("departments", Config.int ?? "Integer")

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list with product") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments" -> "<nil>"
            )
          )

        val member = Config.int("age").zip(Config.string("name"))

        val config = Config.listOf("departments", member)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list with product optional") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments" -> "<nil>"
            )
          )

        val member = Config.int("age").zip(Config.string("name"))

        val config = Config.listOf("departments", member.optional)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list with product with description") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments" -> "<nil>"
            )
          )

        val member = Config.int("age").zip(Config.string("name"))

        val config = Config.listOf("departments", member ?? "Member")

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list with product nested") {
        val configProvider =
          ConfigProvider
            .fromMap(
              Map(
                "parent.child.departments" -> "<nil>"
              )
            )
            .nested("child")
            .nested("parent")

        val member = Config.int("age").zip(Config.string("name"))

        val config = Config.listOf("departments", member)

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      test("empty list with product unnested") {
        val configProvider =
          ConfigProvider
            .fromMap(
              Map(
                "departments" -> "<nil>"
              )
            )
            .unnested("parent")
            .unnested("child")

        val member = Config.int("age").zip(Config.string("name"))

        val config = Config.listOf("departments", member).nested("child").nested("parent")

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == Nil)
      } +
      // FIXME: Failing test
      test("empty list within indexed list") {
        val configProvider =
          ConfigProvider.fromMap(
            Map(
              "departments[0].ids" -> "<nil>",
              "departments[1].ids" -> "1",
              "departments[2].ids" -> "1, 2"
            )
          )

        val config = Config.listOf("departments", Config.listOf("ids", Config.int))

        for {
          result <- configProvider.load(config)
        } yield assertTrue(result == List(Nil, List(1), List(1, 2)))
      } +
      incompleteElementSuite
  }

  private val incompleteElementSuite = {
    type Person = (String, Int)

    val person: Config[Person]       = Config.string("name") ++ Config.int("age")
    val people: Config[List[Person]] = Config.listOf("people", person)
    val default: Person              = ("Default", 0)

    val noAge = Map("people[0].name" -> "John", "people[0].agr" -> "9")

    def load[A](map: Map[String, String], config: Config[A]): UIO[Either[Config.Error, A]] =
      ConfigProvider.fromMap(map).load(config).either

    def isInvalid(result: Either[Config.Error, Any]): Boolean =
      result.left.exists(error => !error.isMissingDataOnly)

    suite("an element that lacks some of its data")(
      test("is reported with the missing field and the element") {
        for {
          result <- load(noAge, people.withDefault(Nil))
        } yield assertTrue(
          result == Left(
            Config.Error
              .MissingData(Chunk("people", "[0]", "age"), "Expected people.[0].age to be set in properties") &&
              Config.Error.InvalidData(Chunk("people", "[0]"), "The data of an element is incomplete")
          )
        )
      },
      test("isn't replaced by the default of an indexed sequence") {
        for {
          list     <- load(noAge, people.withDefault(Nil))
          chunk    <- load(noAge, Config.chunkOf("people", person).withDefault(Chunk.empty))
          nonEmpty <- load(noAge, Config.nonEmptyChunkOf("people", person).withDefault(NonEmptyChunk(default)))
          set      <- load(noAge, Config.setOf("people", person).withDefault(Set.empty[Person]))
          vector   <- load(noAge, Config.vectorOf("people", person).withDefault(Vector.empty))
          second   <- load(Map("ids[0]" -> "1", "ids[1].id" -> "2"), Config.listOf("ids", Config.int).withDefault(Nil))
        } yield assertTrue(
          isInvalid(list),
          isInvalid(chunk),
          isInvalid(nonEmpty),
          isInvalid(set),
          isInvalid(vector),
          isInvalid(second)
        )
      },
      test("isn't read as None by the optional version of an indexed sequence") {
        for {
          result <- load(noAge, people.optional)
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default of a config around the sequence") {
        val config = (Config.string("team") ++ people).withDefault(("", Nil))
        for {
          result <- load(noAge + ("team" -> "blue"), config)
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default of a table") {
        val table = Config.table("people", person)
        val map   = Map("people.john.age" -> "9", "people.anna.age" -> "8", "people.anna.name" -> "Anna")
        for {
          withDefault <- load(map, table.withDefault(Map.empty[String, Person]))
          optional    <- load(map, table.optional)
        } yield assertTrue(
          withDefault == Left(
            Config.Error
              .MissingData(Chunk("people", "john", "name"), "Expected people.john.name to be set in properties") &&
              Config.Error.InvalidData(Chunk("people", "john"), "The data of an element is incomplete")
          ),
          isInvalid(optional)
        )
      },
      test("isn't replaced by the default of a delimited sequence") {
        val names     = Map("people.name" -> "John, Anna")
        val agesOfOne = names + ("people.age" -> "9")
        val tagged    = Config.listOf("people", person ++ Config.listOf("tags", Config.string)).withDefault(Nil)
        val tables    = Config.listOf("people", person ++ Config.table("tags", Config.int)).withDefault(Nil)
        val tagOnly   = Map("people.tags[0]" -> "a")
        for {
          noAges          <- load(names, people.withDefault(Nil))
          optionalNoAges  <- load(names, people.optional)
          oneAge          <- load(agesOfOne, people.withDefault(Nil))
          optionalOneAge  <- load(agesOfOne, people.optional)
          onlyInSequence  <- load(tagOnly, tagged)
          onlyInTable     <- load(Map("people.tags.a" -> "1"), tables)
          optionalElement <- load(names, Config.listOf("people", person.optional))
        } yield assertTrue(
          noAges == Left(
            Config.Error.MissingData(Chunk("people", "age"), "Expected people.age to be set in properties") &&
              Config.Error.InvalidData(Chunk("people"), "The data of an element is incomplete")
          ),
          isInvalid(optionalNoAges),
          isInvalid(oneAge),
          isInvalid(optionalOneAge),
          isInvalid(onlyInSequence),
          isInvalid(onlyInTable),
          optionalElement == Right(List(None))
        )
      },
      test("isn't replaced by the default when only the first alternative of a field exists") {
        val withNickname = (Config.string("name") orElse Config.string("nickname")) ++ Config.int("age")
        for {
          result <- load(Map("people.name" -> "John"), Config.listOf("people", withNickname).withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default when only the second alternative of a field exists") {
        val withNickname = (Config.string("name") orElse Config.string("nickname")) ++ Config.int("age")
        for {
          result <- load(Map("people.nickname" -> "Jo"), Config.listOf("people", withNickname).withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default when the field that exists has a description") {
        val described = (Config.string("name") ?? "The name") ++ Config.int("age")
        for {
          result <- load(Map("people.name" -> "John"), Config.listOf("people", described).withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default when only the discriminator of a switch exists") {
        val switch = Config.string("type").switch("person" -> person)
        for {
          result <- load(Map("people.type" -> "person"), Config.listOf("people", switch).withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default when the discriminator of a switch uses its own default") {
        val switch = Config.string("type").withDefault("person").switch("person" -> person)
        for {
          incomplete <- load(Map("people.name" -> "John"), Config.listOf("people", switch).withDefault(Nil))
          absent     <- load(Map.empty, Config.listOf("people", switch).withDefault(Nil))
        } yield assertTrue(isInvalid(incomplete), absent == Right(Nil))
      },
      test("isn't replaced by the default when the data that exists is invalid, but recovered from") {
        val tags = Config.listOf("tags", Config.int).orElse(Config.succeed(Nil))
        for {
          result <- load(Map("people.tags" -> "x"), Config.listOf("people", tags ++ Config.int("age")).withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default when the table that exists is invalid, but recovered from") {
        val tags = Config.table("tags", Config.int).orElse(Config.succeed(Map.empty[String, Int]))
        for {
          result <-
            load(Map("people.tags.a" -> "x"), Config.listOf("people", tags ++ Config.int("age")).withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("isn't replaced by the default of an outer sequence") {
        val teams = Config.listOf("teams", people)
        for {
          result <- load(Map("teams[0].people[0].name" -> "John"), teams.withDefault(Nil))
        } yield assertTrue(isInvalid(result))
      },
      test("is recovered from by orElse, but not by the default of the alternative") {
        val others = Config.listOf("others", person)
        for {
          recovered <- load(noAge ++ Map("others[0].name" -> "Anna", "others[0].age" -> "8"), people.orElse(others))
          noOthers  <- load(noAge, people.orElse(others).withDefault(Nil))
          orElseIf  <- load(noAge, people.orElseIf(_.isMissingDataOnly)(Config.succeed(Nil)))
        } yield assertTrue(recovered == Right(List(("Anna", 8))), isInvalid(noOthers), isInvalid(orElseIf))
      },
      test("doesn't prevent the defaults inside the element") {
        val nestedDefault = Config.listOf("teams", people.withDefault(List(default)))
        for {
          field    <- load(noAge, Config.listOf("people", Config.string("name") ++ Config.int("age").withDefault(1)))
          element  <- load(noAge, Config.listOf("people", person.withDefault(default)).withDefault(Nil))
          optional <- load(noAge, Config.listOf("people", person.optional).withDefault(Nil))
          entry    <- load(Map("people.john.age" -> "9"), Config.table("people", person.optional))
          nested   <- load(Map("teams[0].name" -> "blue"), nestedDefault.withDefault(Nil))
        } yield assertTrue(
          field == Right(List(("John", 1))),
          element == Right(List(default)),
          optional == Right(List(None)),
          entry == Right(Map("john" -> None)),
          nested == Right(List(List(default)))
        )
      },
      test("differs from an absent sequence, whose default is used") {
        val ids       = Config.listOf("people", Config.int).withDefault(List(1))
        val constant  = Config.listOf("people", person ++ Config.succeed(1)).withDefault(Nil)
        val withTable = Config.listOf("people", person ++ Config.table("tags", Config.int)).withDefault(Nil)
        for {
          list      <- load(Map.empty, people.withDefault(List(default)))
          optional  <- load(Map.empty, people.optional)
          outer     <- load(Map.empty, Config.listOf("teams", people).withDefault(Nil))
          constant  <- load(Map.empty, constant)
          withTable <- load(Map.empty, withTable)
          unrelated <- load(Map("people.count" -> "2"), people.withDefault(List(default)))
          ids       <- load(Map("people.count" -> "2"), ids)
          empty     <- load(Map("people" -> "<nil>"), people.withDefault(List(default)))
        } yield assertTrue(
          list == Right(List(default)),
          optional == Right(None),
          outer == Right(Nil),
          constant == Right(Nil),
          withTable == Right(Nil),
          unrelated == Right(List(default)),
          ids == Right(List(1)),
          empty == Right(Nil)
        )
      }
    )
  }
}
