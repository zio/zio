package zio.internal

import zio.ZIOBaseSpec
import zio.test._

object PlatformSpecificSpec extends ZIOBaseSpec {

  def spec = suite("PlatformSpecificSpec")(
    test("hasGreenThreads is true from Java 21") {
      assertTrue(Platform.hasGreenThreads == (java.lang.Runtime.version().feature() >= 21))
    },
    test("supportsGreenThreads reads every kind of specification version") {
      val android = Platform.supportsGreenThreads("0.9")
      val java8   = Platform.supportsGreenThreads("1.8")
      val java17  = Platform.supportsGreenThreads("17")
      val java21  = Platform.supportsGreenThreads("21")
      val java25  = Platform.supportsGreenThreads("25")
      assertTrue(!android, !java8, !java17, java21, java25)
    },
    test("supportsGreenThreads is false without a readable specification version") {
      val missing    = Platform.supportsGreenThreads(null)
      val empty      = Platform.supportsGreenThreads("")
      val notANumber = Platform.supportsGreenThreads("unknown")
      assertTrue(!missing, !empty, !notANumber)
    }
  )
}
