package zio.test.junit.maven

import zio.ZIO
import zio.test._

object FailingBeforeAllSpec extends ZIOSpecDefault {
  override def spec = suite("FailingBeforeAllSpec")(
    test("never runs")(assertTrue(true))
  ) @@ TestAspect.beforeAll(ZIO.fail("no migration"))
}
