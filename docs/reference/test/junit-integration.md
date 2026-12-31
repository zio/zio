---
id: junit-integration
title: "Integrating ZIO Test with JUnit"
sidebar_label: "JUnit Integration"
---

Unit testing is an essential practice in software development, enabling developers to validate the correctness and reliability of their code. JUnit, a widely adopted testing framework, has emerged as a standard choice for Java applications. With its robust features and extensive ecosystem, JUnit simplifies the process of writing and executing tests, empowering developers to deliver high-quality software.

In this section, we will explore the integration of ZIO Test, a powerful testing library for functional programming in Scala, with JUnit. By combining the strengths of both frameworks, developers can efficiently test ZIO-based applications under different build tools and IDEs.

To streamline the testing process, a custom JUnit runner is provided specifically for running ZIO Test specifications. Thus, we can conduct testing of ZIO specs within alternative build tools, such as Maven, Gradle, Bazel, and various integrated development environments (IDEs).

The JUnit runner is available on the JVM only.

By adding the necessary dependency definition to the build tool, developers can effortlessly incorporate the ZIO Test JUnit runner:

````scala mdoc:passthrough

println("""```scala""")
println(s"""// JUnit integration for ZIO Test (test scope)
libraryDependencies += "dev.zio" %% "zio-test-junit" % "${zio.BuildInfo.version.split('+').head}" % Test""")
println("""```""")
````

To make our spec appear as a JUnit test to build tools and IDEs, we can simply extend `zio.test.junit.JUnitRunnableSpec`. JUnit 4 creates the spec through a public no-argument constructor, so the spec must be a `class`; a Scala `object` cannot be run this way:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.junit.JUnitRunnableSpec

class MySpec extends JUnitRunnableSpec {
  def spec = suite("MySpec")(
    test("test") {
      for {
        _ <- ZIO.unit
      } yield assertCompletes
    }
  )
}
```

If the project also uses `zio-test-sbt`, we can run our spec from the command line by running `sbt test`. In that case, the report below is printed by ZIO Test's own sbt integration:

```bash
sbt:zio-quickstart-junit> test
+ MySpec
  + test
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 215 ms

[info] Completed tests
[success] Total time: 1 s, completed Jun 13, 2023, 4:39:27 PM
```

`JUnitRunnableSpec` is a `ZIOSpecDefault` that is already annotated with `@RunWith(classOf[ZTestJUnitRunner])`. If we prefer to extend `ZIOSpecDefault` directly, we can annotate our own class with `@RunWith(classOf[ZTestJUnitRunner])`:

```scala mdoc:compile-only
import org.junit.runner.RunWith
import zio._
import zio.test.{test, _}
import zio.test.junit.ZTestJUnitRunner

@RunWith(classOf[ZTestJUnitRunner])
class MySpec extends ZIOSpecDefault {
  def spec = suite("MySpec")(
    test("test") {
      for {
        _ <- ZIO.unit
      } yield assertCompletes
    }
  )
}
```

To run the above test using `sbt test` we also need to add the following line to our `build.sbt`:

```scala
// sbt JUnit test interface (test scope)
libraryDependencies += "com.github.sbt" % "junit-interface" % "0.13.3" % Test
```

Now, we can run our spec by running `sbt test` from the command line:

```bash
sbt:zio-quickstart-junit> test
+ MySpec
  + test
[info] Passed: Total 1, Failed 0, Errors 0, Passed 1
[success] Total time: 1 s, completed Jun 13, 2023, 4:37:32 PM
```

The runner needs to show the structure of the spec to JUnit before it runs the tests, so it runs the effects that build suites (for example, a suite built from a ZIO effect, as in [Test Hierarchies and Organization](test-hierarchies-and-organization.md)) twice: once to describe the spec and once to run it. Such an effect should be safe to run twice.

## JUnit Platform Engine

JUnit 4 is not the only way to run ZIO Test with JUnit. The `zio-test-junit-engine` module is a JUnit Platform (JUnit 5) `TestEngine` with the id `zio`. It is registered as a `TestEngine` service, so a build tool that runs tests on the JUnit Platform, such as Maven Surefire, finds it when the module is on the test class path:

````scala mdoc:passthrough

println("""```scala""")
println(s"""// JUnit Platform engine for ZIO Test (test scope)
libraryDependencies += "dev.zio" %% "zio-test-junit-engine" % "${zio.BuildInfo.version.split('+').head}" % Test""")
println("""```""")
````

With the engine, specs need no annotation and no special base class. The engine discovers the classes that are ZIO Test specs, including a spec that is an `object`:

```scala mdoc:compile-only
import zio.test._

object MyEngineSpec extends ZIOSpecDefault {
  def spec = suite("MyEngineSpec")(
    test("test")(assertCompletes)
  )
}
```

Each spec is reported to JUnit as a container, each suite as a nested container and each test as a test. The tags of a test (see `TestAspect.tag`) become its JUnit tags. A tag that is not a valid JUnit tag name, for example one with a space, is left out with a warning, and the test still runs. Then a tag filter of the build tool, such as the `groups` option of Surefire, selects tests by tag.

To see practical examples in action, we encourage you to check out [the example code base](https://github.com/zio/zio-quickstarts/tree/master/zio-quickstart-junit-integration) provided in the [ZIO Quickstarts](https://github.com/zio/zio-quickstarts/) project on GitHub. This code base will help you dive deeper into testing ZIO specs using JUnit within different build tools and IDEs, enabling you to enhance the quality and stability of your ZIO applications. Happy testing!
