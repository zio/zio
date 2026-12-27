package zio.stm

import zio.ZIOBaseSpec
import zio.test.Assertion._
import zio.test._

object TPromiseSpec extends ZIOBaseSpec {
  override def spec = suite("TPromise")(
    test("ref is private") {
      assertZIO(typeCheck("(promise: TPromise[String, Int]) => promise.ref"))(
        isLeft(containsString("value ref"))
      )
    }
  )
}
