---
id: "system"
title: "System"
description: "Service providing access to environment variables, system properties, and platform-level information for application configuration."
keywords:
  - "System Service"
  - "Environment Variables"
  - "System Properties"
  - "Application Configuration"
  - "Platform Information"
  - "Configuration Access"
---

System service contains several useful functions related to system environments and properties. Both of **system environments** and **system properties** are key/value pairs. They are used to pass user-defined information to our application. It follows the shared [service pattern](./anatomy.md) common to all of ZIO's built-in services: a `System` trait, a `Live` implementation, and a synchronous `UnsafeAPI` for interop. To use a different `System` for part of a program, install it with `ZIO.withSystem`, as [Replacing a Built-in Service](anatomy.md#replacing-a-built-in-service) shows.

Environment variables are key/value pairs that a process receives from its parent when it starts (on Scala.js, Node's `process.env`), while system properties are set inside the JVM, for example with `-Dkey=value`. The two kinds of access fail differently: environment variable methods fail with `SecurityException` if a security manager denies access, and any other error becomes a defect, while system property methods fail with the broader, unrefined `Throwable`. `lineSeparator` cannot fail at all (`UIO`).

## System Environment
The `env` function retrieves the value of an environment variable:

```scala mdoc:compile-only
import zio._

for {
  user <- System.env("USER")
  _    <- user match {
            case Some(value) => 
              Console.printLine(s"The USER env is: $value")
            case None        => 
              Console.printLine("Oops! The USER env is not set")
          }
} yield ()
```

`envOrElse` returns the value or a `String` fallback, `envOrOption` returns the value or an `Option` fallback, and `envs` reads every environment variable as a `Map`:

```scala mdoc:compile-only
import zio._

for {
  logLevel   <- System.envOrElse("LOG_LEVEL", "INFO")
  logLevelOp <- System.envOrOption("LOG_LEVEL", Some("INFO"))
  all        <- System.envs
} yield ()
```

## System Property
Also, the System service has a `property` function to retrieve the value of a system property:

```scala mdoc:compile-only
import zio._

for {
  logLevel <- System.property("log.level")
  _        <- logLevel match {
                case Some(value) =>
                  Console.printLine(s"The log.level property is: $value")
                case None =>
                  Console.printLine("Oops! The log.level property is not set")
              }
} yield ()
```

`propertyOrElse` returns the value or a `String` fallback, `propertyOrOption` returns the value or an `Option` fallback, and `properties` reads every system property as a `Map`:

```scala mdoc:compile-only
import zio._

for {
  logLevel   <- System.propertyOrElse("log.level", "INFO")
  logLevelOp <- System.propertyOrOption("log.level", Some("INFO"))
  all        <- System.properties
} yield ()
```

## Operating System Detection

`System.os` reports the operating system as an `OS` value. It is a plain value, not an effect, and it does not go through the `System` service: it reads the `os.name` system property once, when the `System` object loads, so `TestSystem` and `ZIO.withSystem` do not change it. A name containing `win` maps to `OS.Windows`, `mac` to `OS.Mac`, `nix`, `nux`, or `aix` to `OS.Unix`, `sunos` to `OS.Solaris`, and anything else to `OS.Unknown`. Simplified, `OS` looks like this:

```scala
sealed trait OS { self =>
  def isWindows: Boolean = self == OS.Windows
  def isMac: Boolean     = self == OS.Mac
  def isUnix: Boolean    = self == OS.Unix
  def isSolaris: Boolean = self == OS.Solaris
  def isUnknown: Boolean = self == OS.Unknown
}
```

`OS` is a sealed trait with cases `OS.Windows`, `OS.Mac`, `OS.Unix`, `OS.Solaris`, and `OS.Unknown`, and each `is*` predicate checks equality against the corresponding case:

```scala mdoc:compile-only
import zio._

val describeOS: UIO[String] =
  ZIO.succeed(System.os).map {
    case os if os.isWindows => "Windows"
    case os if os.isMac     => "Mac"
    case os if os.isUnix    => "Unix"
    case os if os.isSolaris => "Solaris"
    case _                  => "Unknown"
  }
```

## Miscellaneous

With `System.lineSeparator`, we can read the line separator of the underlying platform:

```scala mdoc:compile-only
import zio._

val separator: UIO[String] = System.lineSeparator
```

## Synchronous Access (`unsafe`)

`System` also exposes a synchronous `UnsafeAPI`, following the pattern described in [Anatomy of a Built-in Service](./anatomy.md#synchronous-access-the-unsafeapi). `SystemLive`'s `unsafe` implementation delegates directly to `java.lang.System.getenv`/`getenv()` for `env`/`envs`, `java.lang.System.getProperty`/`getProperties()` for `property`/`properties`, and `java.lang.System.lineSeparator` for `lineSeparator`, without running an effect:

```scala mdoc:compile-only
import zio._

Unsafe.unsafe { implicit unsafe =>
  val user: Option[String] = System.SystemLive.unsafe.env("USER")
}
```

Prefer the ordinary `System.env`/`System.property`-style accessors everywhere else.

## Testing Environment/System Access

`TestSystem` lets tests set and clear in-memory environment variables and properties instead of touching the real process environment. See [Testing System](../test/services/system.md#operations) for its `putEnv`/`putProperty`/`clearEnv`/`clearProperty`/`setLineSeparator` API. To use the real system environment inside a test, apply `TestAspect.withLiveSystem` (see [Live](../test/services/live.md#live-aspects)).

## See Also

- [Built-in services](index.md) — Guide to ZIO's built-in services: Console, Clock, Random, and System with automatic environment management.
