package zio.test.junit.maven

import zio.{Chunk, ZIO}
import zio.test._

object FailingSuiteSpec extends ZIOSpecDefault {
  override def spec = suite("FailingSuiteSpec")(
    test("should succeed") {
      assertTrue(true)
    },
    suite("needs a database")(
      ZIO.fail("no database").as(Chunk(test("never runs")(assertTrue(true))))
    )
  )
}
