package zio.test.results

import zio.test._

import java.time.Instant

object ResultSerializerSpec extends zio.test.ZIOSpecDefault {
  override def spec =
    suite("ResultSerializerSpec")(
      suite("full")(test("test") {
        val input = ExecutionEvent.Test(
          List("test/Name", "suiteName"),
          Right(TestSuccess.Succeeded()),
          TestAnnotationMap.empty,
          List(SuiteId(1)),
          1,
          SuiteId(1),
          "dev.zio"
        )
        assertTrue(
          ResultSerializer.Json.render(input) ==
            """
              |    {
              |       "name" : "dev.zio/suiteName/test\/Name",
              |       "status" : "Success",
              |       "durationMillis" : "1",
              |       "annotations" : "",
              |       "fullyQualifiedClassName" : "dev.zio",
              |       "labels" : ["suiteName", "test\/Name"]
              |    },""".stripMargin
        )
      }),
      test("escapes the labels") {
        val input = ExecutionEvent.Test(
          List("a\\d+\n\u0001", "says \"hi\""),
          Right(TestSuccess.Succeeded()),
          TestAnnotationMap.empty,
          List(SuiteId(1)),
          1,
          SuiteId(1),
          "dev.zio"
        )
        val json = ResultSerializer.Json.render(input)
        assertTrue(
          json.contains(""""name" : "dev.zio/says \"hi\"/a\\d+\n\""" + """u0001""""),
          json.contains(""""labels" : ["says \"hi\"", "a\\d+\n\""" + """u0001"]""")
        )
      },
      suite("annotations map")(
        test("timed") {
          assertTrue(
            ResultSerializer.Json.render(
              TestAnnotationMap.empty.annotate(
                TestAnnotation.timing,
                TestDuration.fromInterval(Instant.parse("2020-01-01T00:00:00Z"), Instant.parse("2020-01-01T00:00:01Z"))
              )
            ) == "1 s"
          )
        }
      )
    )

}
