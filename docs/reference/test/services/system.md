---
id: "system"
title: "TestSystem"
description: "ZIO Test service for deterministic testing of system environment variables and JVM system properties in isolation."
keywords:
  - "TestSystem Service"
  - "Environment Variables"
  - "System Properties"
  - "Deterministic Testing"
  - "Test Isolation"
  - "JVM Properties"
---

`TestSystem` supports deterministic testing of effects involving environment variables and system properties.

With the increased usage of containers and runtimes like Kubernetes, more and more applications are being configured by means of environment variables. It is important to test this logic just like other parts of an application.

For this purpose ZIO Test exposes the `TestSystem` module. Besides setting _environment variables_, it also allows for setting _JVM system properties_, like in the code below:

```scala mdoc:compile-only
import zio._
import zio.test._
import zio.test.Assertion._

for {
  _      <- TestSystem.putProperty("java.vm.name", "VM")
  result <- System.property("java.vm.name")
} yield assertTrue(result == Some("VM"))
```

Internally, `TestSystem` maintains mappings of environment variables and system properties that can be set and accessed. It is worth noticing that no actual environment variables or system properties will be accessed or set as a result of these actions. So there will be no impact on other parts of the system.

## Operations

`TestSystem` has the following operations to change the mappings:

| Operation                    | Description                                                                                          |
|------------------------------|------------------------------------------------------------------------------------------------------|
| `putEnv(name, value)`        | Maps the environment variable `name` to `value`, replacing any value already mapped to that name.    |
| `clearEnv(name)`             | Removes the environment variable `name`. Other variables are kept.                                   |
| `putProperty(name, value)`   | Maps the system property `name` to `value`, replacing any value already mapped to that name.         |
| `clearProperty(name)`        | Removes the system property `name`. Other properties are kept.                                       |
| `setLineSeparator(lineSep)`  | Sets the string that `System.lineSeparator` returns.                                                 |

The `System` service reads what these operations set: `System.env`, `System.envOrElse`, `System.envOrOption` and `System.envs` read the environment variables, `System.property`, `System.propertyOrElse`, `System.propertyOrOption` and `System.properties` read the system properties, and `System.lineSeparator` reads the line separator.

Every test starts with no environment variables, no system properties and `"\n"` as the line separator, whatever the real system has. The following test sets an environment variable that an application could read to find its port, and the line separator:

```scala mdoc:compile-only
import zio._
import zio.test._

for {
  before <- System.env("APP_PORT")
  _      <- TestSystem.putEnv("APP_PORT", "8080")
  port   <- System.env("APP_PORT")
  _      <- TestSystem.clearEnv("APP_PORT")
  after  <- System.env("APP_PORT")
  _      <- TestSystem.setLineSeparator("\r\n")
  sep    <- System.lineSeparator
} yield assertTrue(
  before.isEmpty,
  port == Some("8080"),
  after.isEmpty,
  sep == "\r\n"
)
```

To read the real environment variables and system properties of the process in a test, we can use the [`TestAspect.withLiveSystem`](./live.md) aspect.

## Layers

The `testEnvironment` layer builds a `TestSystem` from `TestSystem.DefaultData`, which has no environment variables, no system properties and `"\n"` as the line separator, and installs it as the default `System` service. To build one on its own, we can use these layers:

- `TestSystem.default` builds a `TestSystem` from `TestSystem.DefaultData`.
- `TestSystem.live(data)` builds a `TestSystem` from a `TestSystem.Data(properties, envs, lineSeparator)` of our choice.
- `TestSystem.any` passes on the `TestSystem` that its input environment already has.

`TestSystem.save` returns an effect that restores the environment variables, the system properties and the line separator to their state at the save. The [`TestAspect.restoreTestSystem`](../aspects/restoring-state-of-test-services.md) aspect is built on this operation.

The accessors on the `TestSystem` object, such as `TestSystem.putEnv`, use the `TestSystem` of the current fiber. Outside a test, where `System` is the live service, they die with a `java.lang.Error` that says the `TestSystem` could not be found.
