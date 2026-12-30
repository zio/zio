---
id: environment-specific-tests
title: "Environment-specific Tests"
---

## OS-specific Tests

To run a test on a specific operating system, we can use one of the `unix`, `mac` or `windows` test aspects or a combination of them. Additionally, we can use the `os` test aspect directly:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

suite("os")(
  test("unix test") {
    ZIO.attempt("running on unix/linux os")
      .debug
      .map(_ => assertTrue(true))
  } @@ TestAspect.unix,
  test("macos test") {
    ZIO.attempt("running on macos")
      .debug
      .map(_ => assertTrue(true))
  } @@ TestAspect.os(_.isMac)
)
```

The aspects decide by the operating system that `System.os` reports. On any other system, the test is ignored:

| Aspect        | Runs the test on                                                                                         |
|---------------|----------------------------------------------------------------------------------------------------------|
| `unix`        | Systems whose `os.name` contains "nix", "nux" or "aix" and neither "win" nor "mac", such as Linux. macOS is not one of them: use `mac` for it. |
| `mac`         | macOS.                                                                                                   |
| `windows`     | Windows.                                                                                                 |
| `os(f)`       | The systems that the predicate `f` accepts, given `System.os`.                                           |

On Scala.js, `System.os` is `OS.Unknown`, so `unix`, `mac` and `windows` ignore the test there.

## Platform-specific Tests

Sometimes we have platform-specific tests. Instead of creating separate sources for each platform to test those tests, we can use a proper aspect to run those tests on a specific platform.

There are two shapes of platform aspects:

- **Aspects that ignore tests.** If we want to run our test only on one of the platforms, we can use one of the `jvmOnly`, `jsOnly`, or `nativeOnly` test aspects. To exclude one of the platforms, we can use the `exceptJS`, `exceptJVM`, or `exceptNative` test aspects. On the other platforms, the test is ignored.
- **Aspects that apply another aspect.** The `jvm`, `js`, and `native` test aspects take another test aspect and apply it only on that platform, and leave the test unchanged elsewhere. For example, `jvm(timeout(5.seconds))` times out the test only on the JVM. The `exceptJVM`, `exceptJS`, and `exceptNative` test aspects have overloads that take an aspect and apply it on all platforms except that one.

Here is the full list, including the GraalVM native-image aspects, which detect native-image by the system property `org.graalvm.nativeimage.imagecode` being set:

| Platform             | Runs the test only there   | Ignores the test there       | Applies an aspect only there | Applies an aspect everywhere else |
|----------------------|----------------------------|------------------------------|------------------------------|-----------------------------------|
| JVM                  | `jvmOnly`                  | `exceptJVM`                  | `jvm(aspect)`                | `exceptJVM(aspect)`               |
| Scala.js             | `jsOnly`                   | `exceptJS`                   | `js(aspect)`                 | `exceptJS(aspect)`                |
| Scala Native         | `nativeOnly`               | `exceptNative`               | `native(aspect)`             | `exceptNative(aspect)`            |
| GraalVM native-image | `graalVMNativeImageOnly`   | `exceptGraalVMNativeImage`   | `graalVMNativeImage(aspect)` | `exceptGraalVMNativeImage(aspect)`|

**See also:** [How to Build and Run a ZIO Application on Scala Native](../../../guides/scala-native.md) — setting up a cross-project so that `nativeOnly` / `exceptNative` guards have a real Native target to run against.

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("Java virtual machine name can be accessed") {
  for {
    vm <- live(System.property("java.vm.name"))
  } yield
    assertTrue(vm.get.contains("VM"))
} @@ TestAspect.jvmOnly
```

The platform aspects decide with the `TestPlatform` object, whose constants `TestPlatform.isJVM`, `TestPlatform.isJS` and `TestPlatform.isNative` tell which platform the tests run on. A test that only needs a different expected value on each platform, such as the text of a whole `Double`, which Scala.js renders without `.0`, can read them directly instead of being split in two:

```scala mdoc:compile-only
import zio.test.{test, _}

test("a whole Double renders as text") {
  val expected = if (TestPlatform.isJS) "1" else "1.0"
  assertTrue(1.0.toString == expected)
}
```

## Version-specific Tests

Various test aspects can be used to run tests for specific versions of Scala: Scala 2 (any version), 2.12, 2.13 and 3. They have the same shapes as the platform aspects, with these names:

| Version    | Runs the test only there | Ignores the test there | Applies an aspect only there |
|------------|--------------------------|------------------------|------------------------------|
| Scala 2    | `scala2Only`             | `exceptScala2`         | `scala2(aspect)`             |
| Scala 2.12 | `scala212Only`           | `exceptScala212`       | `scala212(aspect)`           |
| Scala 2.13 | `scala213Only`           | `exceptScala213`       | `scala213(aspect)`           |
| Scala 3    | `scala3Only`             | `exceptScala3`         | `scala3(aspect)`             |

The following example uses both shapes:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

suite("environment-specific aspects")(
  test("runs only on Scala 3") {
    assertCompletes
  } @@ TestAspect.scala3Only,
  test("is repeated only on Scala 2.13") {
    assertCompletes
  } @@ TestAspect.scala213(TestAspect.nonFlaky(5)),
  test("is not run on Scala Native") {
    assertCompletes
  } @@ TestAspect.exceptNative
)
```
