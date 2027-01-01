---
id: platforms
title: "Platforms"
description: "Configure ZIO for different platforms including JVM, JavaScript, and Native with platform-specific services and runtimes."
keywords:
  - "ZIO Platforms"
  - "JVM"
  - "Scala.js"
  - "Scala Native"
  - "Platform Configuration"
---

ZIO provides a consistent interface across platforms to the maximum extent possible, allowing developers to write code once and deploy it everywhere. However, there are some unavoidable differences between platforms to be aware of.

## JVM

ZIO supports Java versions 17 and above, and Scala versions 2.12, 2.13, and 3.9 and above.

On the JVM, effects may be executed on a blocking thread pool using methods like `ZIO.blocking` and `ZIO.attemptBlocking`. See the documentation on [Creating Effects](creating-effects.md) for further discussion on blocking operations.

## Scala.js

ZIO supports Scala.js 1.x. [Build and Run a ZIO Application on Scala.js](../guides/scala-js.md) walks through a complete project.

While ZIO is a zero dependency library, some basic capabilities of the platform are assumed. In particular, due to the absence of implementations for certain `java.time` methods in Scala.js, users must bring their own `java.time` dependency. The one used by ZIO in its own internal test suites is [scala-java-time](https://github.com/cquiroz/scala-java-time). It can be added as a dependency like so:

```scala
// java.time API for Scala.js and Scala Native
libraryDependencies += "io.github.cquiroz" %%% "scala-java-time" % "2.7.0"

// Time zone data for java.time on Scala.js and Scala Native
libraryDependencies += "io.github.cquiroz" %%% "scala-java-time-tzdb" % "2.7.0"
```

Because of the single threaded execution model of Javascript, blocking operations are not supported on Scala.js. In addition, several other methods are not supported or are unsafe on Scala.js:

* The `readLine` method in the `Console` service is not supported because reading a line from the console blocks until input is received and the underlying method from the Scala standard library is not implemented on Scala.js.
* The synchronous execution methods on `Runtime` are not safe. All of these methods return a value synchronously and may require blocking if the effect includes asynchronous operations, including yield points introduced by the runtime to guarantee fairness. Users should use asynchronous execution methods instead.

## Scala Native

ZIO supports Scala Native 0.5. [Build and Run a ZIO Application on Scala Native](../guides/scala-native.md) walks through a complete project, and the table below shows which artifacts are published for Scala Native.

## Module Support

Not every published artifact (see [Modules](modules.md)) supports every platform:

| Artifact | JVM | Scala.js | Scala Native |
| --- | :---: | :---: | :---: |
| `zio` | ✅ | ✅ | ✅ |
| `zio-streams` | ✅ | ✅ | ✅ |
| `zio-test` | ✅ | ✅ | ✅ |
| `zio-test-sbt` | ✅ | ✅ | ✅ |
| `zio-test-magnolia` | ✅ | ✅ | — |
| `zio-test-refined` | ✅ | ✅ | — |
| `zio-test-scalacheck` | ✅ | ✅ | ✅ |
| `zio-test-junit` | ✅ | — | — |
| `zio-test-junit-engine` | ✅ | — | — |
| `zio-concurrent` | ✅ | ✅ | ✅ |
| `zio-managed` | ✅ | ✅ | ✅ |
| `zio-macros` | ✅ | ✅ | ✅ |
| `zio-stacktracer` | ✅ | ✅ | ✅ |

## Next Steps

This is the last page of the Getting Started section. From here, the [reference](../reference/index.md) covers each data type in depth, and the [guides](../guides/index.md) show how to build complete applications with ZIO.
