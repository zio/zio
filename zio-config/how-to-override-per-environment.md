# How to Override Settings per Environment

> Most services run in several environments, such as development, staging and production. This guide shows how to keep one set of defaults, one file per environment, and environment variables that win over both.

## Goal

Select the settings for an environment with one variable, `APP_ENV`, and let any single value be overridden from the process environment.

## Step 1: Keep One File per Environment

Store each environment's settings as a HOCON string or file. In a project, these would be `config/dev.conf` and `config/prod.conf`. This guide uses strings:

```scala
import zio._
import zio.config._
import zio.config.magnolia.deriveConfig
import zio.config.typesafe._

final case class Service(host: String, port: Int, databaseUrl: String)

val devSettings: String =
  """
  HOST = "localhost"
  PORT = 8080
  DATABASE_URL = "postgres://localhost:5432/dev"
  """

val prodSettings: String =
  """
  HOST = "0.0.0.0"
  PORT = 80
  DATABASE_URL = "postgres://db.internal:5432/prod"
  """
```

## Step 2: Choose the File from `APP_ENV`

Read `APP_ENV` from the environment and pick the matching settings. Fail with a clear message for an unknown name:

```scala
def settingsFor(env: String): Either[String, String] =
  env match {
    case "dev"  => Right(devSettings)
    case "prod" => Right(prodSettings)
    case other  => Left(s"unknown APP_ENV: $other")
  }
```

## Step 3: Layer the Environment Over the File

Put the process environment first, so a single variable can override the file. The file is the second source:

```scala
def providerFor(env: String): IO[String, ConfigProvider] =
  ZIO.fromEither(settingsFor(env)).map { hocon =>
    ConfigProvider.envProvider.orElse(ConfigProvider.fromHoconString(hocon))
  }

val serviceDescription: Config[Service] =
  deriveConfig[Service].mapKey(key => toSnakeCase(key).toUpperCase)
```

`Config#mapKey` turns the field names into the keys used in the files and the environment: `databaseUrl` becomes `DATABASE_URL`. To check that the description matches a file, load the file on its own:

```scala
Unsafe.unsafe { implicit unsafe =>
  Runtime.default.unsafe.run(ConfigProvider.fromHoconString(prodSettings).load(serviceDescription)).getOrThrow()
}
// res0: Service = Service(
//   host = "0.0.0.0",
//   port = 80,
//   databaseUrl = "postgres://db.internal:5432/prod"
// )
```

Load the service with the provider for the selected environment:

```scala
val load: IO[Any, Service] =
  for {
    env      <- ZIO.succeed(sys.env.getOrElse("APP_ENV", "dev"))
    provider <- providerFor(env)
    service  <- provider.load(serviceDescription).mapError(_.toString)
  } yield service
```

## Step 4: Override One Value

Run the program with the file's values, then with one value changed:

```text
APP_ENV=prod sbt run          # PORT is 80 from the prod file
APP_ENV=prod PORT=8443 sbt run # PORT is 8443 from the environment
```

The environment variable wins because it is the first source. Other keys still come from the file.

## Notes

- The environment provider joins the segments of a key with `_` and upper-cases the result, so the key `PORT` matches the variable `PORT`, and a description with `Config#nested("db")` reads `DB_URL`. See [ZIO core providers](./zio-core-providers.md#environment-variables).
- Keep the files free of secrets. See [How to read secrets](./how-to-read-secrets.md).
- For the layering rules, see [Config providers](./read-from-various-sources.md).
