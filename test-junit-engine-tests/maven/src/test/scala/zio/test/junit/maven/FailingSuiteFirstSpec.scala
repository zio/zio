package zio.test.junit.maven

import zio.{Chunk, ZIO}
import zio.test._

object FailingSuiteFirstSpec extends ZIOSpecDefault {
  override def spec = suite("FailingSuiteFirstSpec")(
    suite("needs a database")(
      ZIO.fail("no database").as(Chunk(test("never runs")(assertTrue(true))))
    ),
    test("should succeed") {
      assertTrue(true)
    }
  )
}
