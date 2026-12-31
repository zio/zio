# How to Test Config

> A config description is a value, so tests can load it from a map instead of the real environment. This guide shows how to write tests that check the settings a program reads and how it reports bad values.

## Goal

Check, without touching the machine's environment or files, that:

1. a complete map loads into the expected value,
2. a missing key falls back to the default,
3. a wrong value fails with a `Config.Error`.

## Step 1: Use a Map as the Source

`ConfigProvider.fromMap` reads a `Map[String, String]`. It is the same type a real provider produces, so the code under test does not change:

```scala
import zio._
import zio.config._
import zio.config.magnolia.deriveConfig

final case class Service(host: String, port: Int, timeoutSeconds: Int)

val serviceDescription: Config[Service] =
  (Config.string("HOST") zip Config.int("PORT") zip Config.int("TIMEOUT").withDefault(30)).to[Service]
```

## Step 2: Check the Happy Path

Load a complete map and compare the result with the expected value:

```scala
val complete: ConfigProvider =
  ConfigProvider.fromMap(Map("HOST" -> "localhost", "PORT" -> "8080", "TIMEOUT" -> "5"))

val loadedComplete: IO[Config.Error, Service] = complete.load(serviceDescription)
// Expected: Service("localhost", 8080, 5)
```

## Step 3: Check the Default

Leave `TIMEOUT` out, and the description falls back to its default:

```scala
val withoutTimeout: ConfigProvider =
  ConfigProvider.fromMap(Map("HOST" -> "localhost", "PORT" -> "8080"))

val loadedDefault: IO[Config.Error, Service] = withoutTimeout.load(serviceDescription)
// Expected: Service("localhost", 8080, 30)
```

## Step 4: Check the Failure

Give `PORT` a value that is not a number, and the load fails:

```scala
val badPort: ConfigProvider =
  ConfigProvider.fromMap(Map("HOST" -> "localhost", "PORT" -> "not-a-number"))

val failed: IO[Config.Error, Service] = badPort.load(serviceDescription)
// Expected: a Config.Error that names PORT
```

In a ZIO Test spec, use `assertZIO(provider.load(desc))(...)` or `.exit` with an `assertTrue` on the result.

## Notes

- Do not use `ConfigProvider.envProvider` in unit tests. A test that depends on the developer's environment is not repeatable.
- Code that reads its settings with `ZIO.config` takes the provider from the runtime. In a test, run it inside `ZIO.withConfigProvider(ConfigProvider.fromMap(...))`, or provide `Runtime.setConfigProvider(...)` as a layer, to swap in a map. See [ZIO core providers](./zio-core-providers.md).
- For a test that reads a real HOCON file, use `ConfigProvider.fromHoconString` with the file's content as a string.

## Related

See [Config providers](./read-from-various-sources.md) for the providers you can build from a map or a string, and [Errors](./errors.md) for the error values to match on.
