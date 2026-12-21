# Introduction to Configuration in ZIO

> Guide to ZIO's unified configuration system: describe configs declaratively and load them via ConfigProvider.

Configuration is a core concern for any cloud-native application. So ZIO ships with built-in support for configuration by providing a front-end for configuration providers as well as metrics and logging.

So, ZIO provides a unified way to configure our applications, while still enabling customizability, flexibility, and significant integrations with configuration backends via ecosystem projects, most notably [ZIO Config](https://zio.dev/zio-config).

This configuration front-end allows ecosystem libraries and applications to declaratively describe their configuration needs and delegates the heavy lifting to a ConfigProvider, which may be supplied by third-party libraries such as ZIO Config.

The ZIO Core ships with a simple default config provider, which reads configuration data from environment variables and if not found, from system properties. This can be used for development purposes or to bootstrap applications toward more sophisticated config providers.

## Getting Started

To make our application configurable, we should know about three essential elements:

1. **Config Description**— To describe configuration data of type `A`, we should create an instance of `Config[A]`. If the configuration data is simple (such as `string`, `string`, `boolean`), we can use built-in configs inside companion object of `Config` data type. By combining primitive configs, we can model custom data types such as `HostPort`.

2. **Config Front-end**— By using `ZIO.config` we can load configuration data described by `Config`. It takes a `Config[A]` instance or expect implicit `Config[A]` and loads the config using the current `ConfigProvider`.

3. **Config Backend**— `ConfigProvider` is the underlying engine that `ZIO.config` uses to load configs. ZIO has a default config provider inside its default services. The default config provider reads configuration data from environment variables and if not found, from system properties. To change the default config provider, we can use `Runtime.setConfigProvider` layer to configure the ZIO runtime to use a custom config provider.

:::note
By introducing built-in config front-end in ZIO Core, the old way of reading configuration data using [`ZLayer`](../contextual/zlayer.md) is deprecated, and we don't recommend using layers for configuration anymore.
:::

## Primitive Configs

ZIO provides a set of primitive configs for the most common types like `int`, `long`, `string`, `boolean`, `double`, etc. All of these configs are available inside the `Config` object.

Let's start with a simple example of how to read configuration from environment variables and system properties:

```scala
import zio._

object MainApp extends ZIOAppDefault {
  def run = {
    for {
      host <- ZIO.config(Config.string("host"))
      port <- ZIO.config(Config.int("port"))
      _    <- Console.printLine(s"Application started: $host:$port")
    } yield ()
  }
}
```

:::note
Use `ZIO.config(config: A)` overload for primitive data types instead of `ZIO.config[A]` to avoid potential implicit conflicts.
:::

If we run this application we will get the following output:

```bash
timestamp=2023-02-14T09:45:27.074151Z level=ERROR thread=#zio-fiber-0 message="" cause="Exception in thread "zio-fiber-4" zio.Config$Error$Or: ((Missing data at host: Expected HOST to be set in the environment) or (Missing data at host: Expected host to be set in properties))
```

This is because we have not provided any configuration. Let's try to run it with the following environment variables:

```bash
HOST=localhost PORT=8080 sbt "runMain MainApp"
```

Now we get the following output:

```bash
Application started: localhost:8080
```

We can also run it by setting system properties:

```bash
sbt -Dhost=localhost -Dport=8080 "runMain MainApp"
```

## Custom Configs

Other than primitive types, we can also define a configuration for custom types. To do so, we need to use primitive configs and combine them together using `Config` operators (`++`, `||`, `map`, etc) and constructors (`listOf`, `chunkOf`, `setOf`, `vectorOf`, `table`, etc).

### Example 1

Let's say we have the `HostPort` data type, which consists of two fields: `host` and `port`:

```scala
case class HostPort(host: String, port: Int)
```

We can define implicit config for this data type by combining primitive `string` and `int` configs:

```scala
import zio._

object HostPort {
  implicit val config: Config[HostPort] =
    (Config.string("host") ++ Config.int("port")).map { case (host, port) =>
      HostPort(host, port)
    }
}
```

:::note
The best practice is to put the implicit `Config` value in the companion object of the configuration data type and call it `config`.
:::

If we use this customized config in our application, it tries to read corresponding values from environment variables (`HOST` and `PORT`) and system properties (`host` and `port`):

```scala
for {
  config <- ZIO.config[HostPort]
  _      <- Console.printLine(s"Application started: $config")
} yield ()
```

### Example 2

Now let's assume we want to have multiple `HostPort` configurations. We can define a config for a list of `HostPort` like bellow using the `listOf` constructor:

```scala
case class HostPorts(hostPorts: List[HostPort])

object HostPorts {
  implicit val config: Config[HostPorts] =
    Config.listOf(HostPort.config).map(HostPorts(_))
}
```

Then we can use this config in our application:

```scala
for {
  config <- ZIO.config[HostPorts]
  _      <- Console.printLine(s"Application started with:")
  _      <- ZIO.foreachDiscard(config.hostPorts)(e => Console.printLine(s"  - http://${e.host}:${e.port}"))
} yield ()
```

With the default config provider, we can run the application with the following environment variables:

```bash
HOST=host1,host2,host3 PORT=8080,8081,8082 sbt "runMain MainApp"
```

The output will be:

```bash
Application started with:
  - http://host1:8081
  - http://host2:8082
  - http://host3:8083
```

## Top-level and Nested Configs

So far we have seen how to define configuration in a top-level manner, whether it is a primitive or a custom type. But we can also define a nested configuration.

Assume we have a `SerivceConfig` data type that consists of two fields: `hostPort` and `timeout`:

```scala
case class ServiceConfig(hostPort: HostPort, timeout: Int)
```

Let's define a config for this type in its companion object:

```scala
import zio._

object ServiceConfig {
  implicit val config: Config[ServiceConfig] =
    (HostPort.config ++ Config.int("timeout")).map {
      case (a, b) => ServiceConfig(a, b)
    }
}
```

If we use this customized config in our application, it tries to read corresponding values from environment variables (`HOST`, `PORT`, and `TIMEOUT`) and, if not found from system properties (`host`, `port`, and `timeout`).

But in most circumstances, we don't want to read all the configurations from the top-level namespace. Instead, we want to nest them under a common namespace. In this case, we want to read both `HOST` and `PORT` from the `HOSTPORT` namespace, and `TIMEOUT` from the root namespace. In order to do that, we can use the `nested` combinator:

```diff
object ServiceConfig {
  implicit val config: Config[ServiceConfig] =
-    (HostPort.config ++ Config.int("timeout")).map {
+    (HostPort.config.nested("hostport") ++ Config.int("timeout")).map {
      case (a, b) => ServiceConfig(a, b)
    }
}
```

Now, if we run our application, it tries to read corresponding values from environment variables (`HOSTPORT_HOST`, `HOSTPORT_PORT` and `TIMEOUT`) and, if not found it tries to read from system properties (`hostport.host`, `hostport.port` and `timeout`).

## Secrets

Passwords, tokens and API keys should not end up in logs. `Config.secret` reads a value as a `Config.Secret`, whose `toString` hides the characters. We read the value with `Secret#stringValue` (a `String`) or `Secret#value` (a `Chunk[Char]`) only where it is needed.

To keep the examples short, the rest of this page loads configs with `ConfigProvider#load` from a `ConfigProvider.fromMap` provider and runs the effect with a small helper:

```scala
import zio._

def run[E, A](effect: IO[E, A]): Either[E, A] =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(effect.either).getOrThrowFiberFailure()
  }
```

Reading an API key as a secret and printing it shows no characters:

```scala
val apiKey: Either[Config.Error, Config.Secret] =
  run(ConfigProvider.fromMap(Map("apiKey" -> "sk-test-4417")).load(Config.secret("apiKey")))
// apiKey: Either[Config.Error, Config.Secret] = Right(
//   value = Secret(<redacted>)
// )

apiKey.map(_.toString)
// res4: Either[Config.Error, String] = Right(value = "Secret(<redacted>)")

apiKey.map(_.stringValue)
// res5: Either[Config.Error, String] = Right(value = "sk-test-4417")
```

Two secrets are equal when they hold the same characters, and the comparison takes the same time wherever the first difference is. When a secret is no longer needed, `Secret#unsafe.wipe` overwrites its characters in place:

```scala
val token = Config.Secret("sk-test-4417")
// token: Config.Secret = Secret(<redacted>)

token == Config.Secret("sk-test-4417")
// res6: Boolean = true

Unsafe.unsafe { implicit unsafe =>
  token.unsafe.wipe
}

token == Config.Secret("sk-test-4417")
// res8: Boolean = false
```

## Defaults, Fallbacks and Validation

A config can describe what to do when a value is missing or wrong, so the code that loads it does not have to.

### Default Values

`Config#withDefault` uses a default value when the data is missing. It does not hide data that is present but invalid:

```scala
val timeout: Config[Int] = Config.int("timeout").withDefault(30)
```

Loading it from data with no `timeout`, a valid one, and an invalid one:

```scala
run(ConfigProvider.fromMap(Map.empty).load(timeout))
// res9: Either[Config.Error, Int] = Right(value = 30)

run(ConfigProvider.fromMap(Map("timeout" -> "60")).load(timeout))
// res10: Either[Config.Error, Int] = Right(value = 60)

run(ConfigProvider.fromMap(Map("timeout" -> "soon")).load(timeout))
// res11: Either[Config.Error, Int] = Left(
//   value = InvalidData(
//     path = IndexedSeq("timeout"),
//     message = "Expected an integer value, but found soon"
//   )
// )
```

`Config#optional` is the other way to treat a missing value: it reads `None` instead of a default.

### Fallbacks

`Config#orElse` (also written `||`) reads another config when the first one fails for any reason. `Config#orElseIf` falls back only when the error matches a predicate on `Config.Error`. `Config#withDefault` is built this way, with the predicate `Config.Error#isMissingDataOnly`:

```scala
val port: Config[Int] =
  Config.int("port").orElseIf(_.isMissingDataOnly)(Config.int("legacyPort"))
```

With only the legacy key, and with an invalid `port` next to it:

```scala
run(ConfigProvider.fromMap(Map("legacyPort" -> "8080")).load(port))
// res12: Either[Config.Error, Int] = Right(value = 8080)

run(ConfigProvider.fromMap(Map("port" -> "http", "legacyPort" -> "8080")).load(port))
// res13: Either[Config.Error, Int] = Left(
//   value = InvalidData(
//     path = IndexedSeq("port"),
//     message = "Expected an integer value, but found http"
//   )
// )
```

The second load fails: `port` is present but is not a number, so the predicate is `false` and `legacyPort` is not read.

### Validation and Conversion

`Config#map` changes the value; the next operators can also reject it. `Config#validate` checks a predicate, `Config#validateWith` keeps the values a partial function accepts, `Config#mapAttempt` turns an exception into an `InvalidData` error, and `Config#mapOrFail` takes a function that returns `Either[Config.Error, B]`:

```scala
final case class Port(value: Int)

val serverPort: Config[Port] =
  Config.int("port").mapOrFail { n =>
    if (n > 0 && n < 65536) Right(Port(n))
    else Left(Config.Error.InvalidData(message = s"$n is not a TCP port"))
  }
```

Loading a valid port and one that is out of range:

```scala
run(ConfigProvider.fromMap(Map("port" -> "8080")).load(serverPort))
// res14: Either[Config.Error, Port] = Right(value = Port(value = 8080))

run(ConfigProvider.fromMap(Map("port" -> "70000")).load(serverPort))
// res15: Either[Config.Error, Port] = Left(
//   value = InvalidData(path = IndexedSeq(), message = "70000 is not a TCP port")
// )
```

### Non-Empty Sequences

`Config.nonEmptyChunkOf` reads a sequence like `Config.chunkOf`, as a `NonEmptyChunk`, and fails when the sequence is empty:

```scala
val hosts: Config[NonEmptyChunk[String]] = Config.nonEmptyChunkOf("hosts", Config.string)
```

Loading two hosts, and loading an empty sequence, which `ConfigProvider.fromMap` reads from the text `<nil>`:

```scala
run(ConfigProvider.fromMap(Map("hosts" -> "a.example.com,b.example.com")).load(hosts))
// res16: Either[Config.Error, NonEmptyChunk[String]] = Right(
//   value = NonEmptyChunk(a.example.com, b.example.com)
// )

run(ConfigProvider.fromMap(Map("hosts" -> "<nil>")).load(hosts))
// res17: Either[Config.Error, NonEmptyChunk[String]] = Left(
//   value = InvalidData(
//     path = IndexedSeq("hosts"),
//     message = "Expected a NonEmptyChunk, but found Chunk.Empty"
//   )
// )
```

## Built-in Config Providers

ZIO has some built-in config providers:

- `ConfigProvider.defaultProvider` - reads configuration from environment variables and if not found, from system properties
- `ConfigProvider.envProvider` - reads configuration from environment variables
- `ConfigProvider.propsProvider` - reads configuration from system properties
- `ConfigProvider.consoleProvider` - reads configuration from interactive console prompts

Other than these built-in providers, we can also use third-party providers in ZIO ecosystem libraries, such as ZIO Config which provides a rich set of backends for reading configuration from different sources such as HOCON, JSON, YAML, etc.

### Choosing Delimiters

`ConfigProvider.envProvider` and `ConfigProvider.propsProvider` use fixed delimiters. To change them, build the provider with its constructor. Each one takes `pathDelim`, which joins the names of a nested path, and `seqDelim`, which splits a value into the elements of a sequence:

| Constructor                  | Reads                                    | Default `pathDelim` | Default `seqDelim` |
| ---------------------------- | ---------------------------------------- | ------------------- | ------------------ |
| `ConfigProvider.fromEnv`     | Environment variables, names upper-cased | `_`                 | `,`                |
| `ConfigProvider.fromProps`   | System properties                        | `.`                 | `,`                |
| `ConfigProvider.fromMap`     | A `Map[String, String]`                  | `.`                 | `,`                |
| `ConfigProvider.fromAppArgs` | Command-line arguments (`ZIOAppArgs`)    | `.`                 | `,`                |

`ConfigProvider.fromEnv` also replaces `-` with `_` in each name, so `Config.int("port").nested("http-server")` reads `HTTP_SERVER_PORT`. A map that uses `/` between names and `;` between elements needs both delimiters:

```scala
val servers: Config[List[String]] = Config.listOf("hosts", Config.string).nested("cluster")
```

Loading it from a map with those delimiters:

```scala
run(ConfigProvider.fromMap(Map("cluster/hosts" -> "a;b;c"), pathDelim = "/", seqDelim = ";").load(servers))
// res18: Either[Config.Error, List[String]] = Right(
//   value = List("a", "b", "c")
// )
```

### Reading Command-Line Arguments

`ConfigProvider.fromAppArgs` reads `--key value` and `--key=value` pairs from the arguments of a `ZIOApp`, which it gets as `ZIOAppArgs`. Leading dashes are removed from a key, and a key with no value reads as `true`. Arguments before the first key are ignored:

```scala
val args = ZIOAppArgs(Chunk("serve", "--host", "0.0.0.0", "--port=9000", "--verbose"))
// args: ZIOAppArgs = ZIOAppArgs(
//   getArgs = IndexedSeq("serve", "--host", "0.0.0.0", "--port=9000", "--verbose")
// )

run(
  ConfigProvider
    .fromAppArgs(args)
    .load(Config.string("host") ++ Config.int("port") ++ Config.boolean("verbose"))
)
// res19: Either[Config.Error, (String, Int, Boolean)] = Right(
//   value = ("0.0.0.0", 9000, true)
// )
```

An argument that starts with `-` is always read as a key, so a negative number must be written as `--offset=-5`, not `--offset -5`.

In an application, the `run` effect has `ZIOAppArgs` in its environment. We can use the provider for one effect with `ZIO.withConfigProvider`:

```scala
object Server extends ZIOAppDefault {
  def run =
    for {
      args <- ZIO.service[ZIOAppArgs]
      port <- ZIO.withConfigProvider(ConfigProvider.fromAppArgs(args))(ZIO.config(Config.int("port")))
      _    <- Console.printLine(s"Listening on $port")
    } yield ()
}
```

## Adapting Key Names

Config names usually follow Scala's camel case (`maxConnections`), while a source may use another style (`max-connections`, `MAX_CONNECTIONS`). Instead of renaming every config, we change the provider. Each method below returns a new provider that renames each name of a path before it looks the path up:

| Method                         | `maxConnections2` is read as |
| ------------------------------ | ---------------------------- |
| `ConfigProvider#kebabCase`     | `max-connections-2`          |
| `ConfigProvider#snakeCase`     | `max_connections_2`          |
| `ConfigProvider#upperCase`     | `MAXCONNECTIONS2`            |
| `ConfigProvider#lowerCase`     | `maxconnections2`            |
| `ConfigProvider#contramapPath` | the result of your function  |

A provider whose data is written in kebab case reads camel-case configs after `ConfigProvider#kebabCase`:

```scala
val pool: Config[(Int, Int)] = Config.int("maxConnections") ++ Config.int("idleTimeout")
```

Loading it from kebab-case keys:

```scala
run(ConfigProvider.fromMap(Map("max-connections" -> "16", "idle-timeout" -> "30")).kebabCase.load(pool))
// res21: Either[Config.Error, (Int, Int)] = Right(value = (16, 30))
```

`ConfigProvider#contramapPath` takes any `String => String` function. `kebabCaseLegacy` and `snakeCaseLegacy` keep the ZIO 2.0 behaviour, which does not put a separator before digits (`max-connections2`); both are deprecated.

The provider can also move the whole tree. `ConfigProvider#nested` puts a name in front of every path it looks up, so a provider whose keys all start with `app.` can serve configs that do not mention `app`. `ConfigProvider#unnested` does the reverse: it removes a leading name from each path, and a path that does not start with that name is missing:

```scala
run(ConfigProvider.fromMap(Map("app.port" -> "8080")).nested("app").load(Config.int("port")))
// res22: Either[Config.Error, Int] = Right(value = 8080)

run(ConfigProvider.fromMap(Map("port" -> "8080")).unnested("app").load(Config.int("port").nested("app")))
// res23: Either[Config.Error, Int] = Right(value = 8080)

run(ConfigProvider.fromMap(Map("port" -> "8080")).unnested("app").load(Config.int("port")))
// res24: Either[Config.Error, Int] = Left(
//   value = MissingData(
//     path = IndexedSeq("port"),
//     message = "Expected app to be in path in ConfigProvider#unnested"
//   )
// )
```

`ConfigProvider#within` applies one of these changes to a sub-path only.

## Custom Config Provider

We can also define our own custom config providers.

The default config provider is used by default, but we can also override it by using `Runtime#setConfigProvider`.

In the following example, we set the default config provider to `consoleProvider` which reads configuration from the console:

```scala
import zio._

object MainAppScoped extends ZIOAppDefault {
  override val bootstrap: ZLayer[Any, Nothing, Unit] =
    Runtime.setConfigProvider(ConfigProvider.consoleProvider)

  def run =
    for {
      host <- ZIO.config(Config.string("host"))
      port <- ZIO.config(Config.int("port"))
      _ <- Console.printLine(s"Application started: http://$host:$port")
    } yield ()
}
```

:::note
The console provider is stored inside a [`FiberRef`](../fiber/fiber-local-state/fiberref.md), so we can override it in a scoped manner. This is useful for changing the config provider for a specific part of the application.
:::

## Testing Services

When testing services, we sometimes need to provide some configuration to them. So we should be able to mock any backend that we use for reading configuration data.

In order to do that, we can use the `ConfigProvider.fromMap` constructor, which takes a map of configuration data and returns a config provider that reads configuration from that map. Then we can pass that to the `Runtime.setConfigProvider`, which returns a `ZLayer` that we can use to override the default config provider for our test specs using `Spec#provideLayer` operator:

```scala
import zio._
import zio.test._

object MyServiceTest extends ZIOSpecDefault {

  val mockConfigProvider: ZLayer[Any, Nothing, Unit] =
    Runtime.setConfigProvider(ConfigProvider.fromMap(Map("timeout" -> "5s")))

  // This service reads configuration data (host and port) inside its implementation
  def myService: ZIO[Any, Config.Error, Double] = ???

  override def spec = {
    val expected: Double = ??? // expected value
    test("test myService") {
      for {
        result <- myService
      } yield assertTrue(result == expected)
    }
  }.provideLayer(mockConfigProvider)
  
}
```
