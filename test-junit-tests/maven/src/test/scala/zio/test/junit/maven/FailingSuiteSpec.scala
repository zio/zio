package zio.test.junit.maven

import zio.{Chunk, ZIO}
import zio.test._
import zio.test.junit.JUnitRunnableSpec

class FailingSuiteSpec extends JUnitRunnableSpec {
  override def spec = suite("FailingSuiteSpec")(
    test("should succeed") {
      assertTrue(true)
    },
    suite("needs a database")(
      ZIO.fail("no database").as(Chunk(test("never runs")(assertTrue(true))))
    )
  )
}
