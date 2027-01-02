package zio.test.refined

import eu.timepit.refined.api.Refined
import eu.timepit.refined.string.{EndsWith, StartsWith}
import zio.test._
import zio.test.magnolia.DeriveGen
import zio.test.refined.all._

object StringInstancesSpec extends ZIOSpecDefault {

  def spec = suite("StringInstancesSpec")(
    test("derives a generator for StartsWith") {
      check(DeriveGen[String Refined StartsWith["ab"]])(s => assertTrue(s.value.startsWith("ab")))
    },
    test("derives a generator for EndsWith") {
      check(DeriveGen[String Refined EndsWith["ab"]])(s => assertTrue(s.value.endsWith("ab")))
    }
  )
}
