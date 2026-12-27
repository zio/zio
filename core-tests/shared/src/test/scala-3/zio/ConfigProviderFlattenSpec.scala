package zio

import zio.test._
import zio.test.Assertion._

object ConfigProviderFlattenSpec extends ZIOBaseSpec {

  def spec =
    suite("ConfigProviderFlattenSpec")(
      // The `typeCheck` of Scala 2 can't compile this code, with or without `flatten`
      test("a provider without flatten does not compile") {
        val provider =
          """
          new ConfigProvider {
            def load[A](config: Config[A])(implicit trace: Trace): IO[Config.Error, A] = ZIO.never
          }
          """
        assertZIO(typeCheck(provider))(isLeft(containsString("flatten")))
      }
    )
}
