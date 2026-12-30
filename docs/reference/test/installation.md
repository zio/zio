---
id: installation
title: "Installing ZIO Test"
sidebar_label: "Installation"
---

In order to use ZIO Test, we need to add the required configuration in our SBT settings:

````scala mdoc:passthrough

println("""```scala""")
println(s"""// ZIO Test: the test library (test scope)
libraryDependencies += "dev.zio" %% "zio-test" % "${zio.BuildInfo.version.split('+').head}" % Test

// ZIO Test sbt integration (test scope)
libraryDependencies += "dev.zio" %% "zio-test-sbt" % "${zio.BuildInfo.version.split('+').head}" % Test

// ZIO Test derivation of test generators (test scope)
libraryDependencies += "dev.zio" %% "zio-test-magnolia" % "${zio.BuildInfo.version.split('+').head}" % Test""")
println("""```""")
````

In a cross-project for Scala.js or Scala Native, use `%%%` instead of `%%` so that sbt picks the artifact of the platform.

Since SBT 1.8.0, ZIO Test is supported out of the box ("Adds out-of-box ZIO Test support", [sbt 1.8.0 release notes](https://github.com/sbt/sbt/releases/tag/v1.8.0)). If our SBT version is older than 1.8.0, we also need to add the test framework manually:

````scala mdoc:passthrough
println("""```scala""")
println("""testFrameworks += new TestFramework("zio.test.sbt.ZTestFramework")""")
println("""```""")
````

**NOTE**: In order to use the live version of a service in our tests, we can use the test aspects `withLiveClock`, `withLiveConsole`, `withLiveRandom`, `withLiveSystem` and `withLiveEnvironment`. See [Live Aspects](services/live.md#live-aspects).
