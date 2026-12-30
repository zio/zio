package zio.internal

import zio.test._
import zio.{ZIO, ZIOBaseSpec}

import java.nio.charset.StandardCharsets

object PlatformSpecificSpec extends ZIOBaseSpec {

  def spec = suite("PlatformSpecificSpec")(
    test("hasGreenThreads is true from Java 21") {
      assertTrue(Platform.hasGreenThreads == (java.lang.Runtime.version().feature() >= 21))
    },
    test("doesn't use java.lang.Runtime.Version, which Android doesn't have") {
      for {
        bytes <- ZIO.acquireReleaseWith(
                   ZIO.attempt(getClass.getResourceAsStream("/zio/internal/PlatformSpecific.class"))
                 )(in => ZIO.succeed(in.close()))(in => ZIO.attempt(in.readAllBytes()))
        // The names of the classes that a class uses are plain text in its class file.
        content = new String(bytes, StandardCharsets.ISO_8859_1)
        // Checked outside `assertTrue`, which would print the whole class file on a failure.
        readsProperty      = content.contains("java.specification.version")
        usesRuntimeVersion = content.contains("java/lang/Runtime$Version")
      } yield assertTrue(readsProperty, !usesRuntimeVersion)
    },
    test("supportsGreenThreads reads every kind of specification version") {
      val android = Platform.supportsGreenThreads("0.9")
      val java8   = Platform.supportsGreenThreads("1.8")
      val java17  = Platform.supportsGreenThreads("17")
      val java20  = Platform.supportsGreenThreads("20")
      val java21  = Platform.supportsGreenThreads("21")
      val java25  = Platform.supportsGreenThreads("25")
      assertTrue(!android, !java8, !java17, !java20, java21, java25)
    },
    test("supportsGreenThreads is false without a readable specification version") {
      val missing    = Platform.supportsGreenThreads(null)
      val empty      = Platform.supportsGreenThreads("")
      val notANumber = Platform.supportsGreenThreads("unknown")
      assertTrue(!missing, !empty, !notANumber)
    }
  )
}
