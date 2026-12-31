package zio.test

import zio.test.render.IntelliJRenderer

object TestArgsSpec extends ZIOBaseSpec {

  def spec = suite("TestArgsSpec")(
    test("parses every flag with its value") {
      val args = TestArgs.parse(
        Array(
          "-t",
          "login",
          "-t",
          "logout",
          "-tags",
          "fast",
          "-ignore-tags",
          "slow",
          "-policy",
          "name",
          "-renderer",
          "intellij",
          "-summary",
          "false",
          "-reports",
          "out"
        )
      )
      assertTrue(
        args.testSearchTerms == List("login", "logout"),
        args.tagSearchTerms == List("fast"),
        args.tagIgnoreTerms == List("slow"),
        args.testTaskPolicy == Some("name"),
        args.testRenderer == IntelliJRenderer,
        !args.printSummary,
        args.reportsParent == "out"
      )
    },
    test("reads the flags after an unknown argument") {
      val single    = TestArgs.parse(Array("-verbose", "-t", "login"))
      val withValue = TestArgs.parse(Array("-level", "high", "-t", "login"))
      assertTrue(
        single.testSearchTerms == List("login"),
        withValue.testSearchTerms == List("login")
      )
    },
    test("ignores a flag without a value") {
      assertTrue(TestArgs.parse(Array("-t")) == TestArgs.empty)
    }
  )
}
