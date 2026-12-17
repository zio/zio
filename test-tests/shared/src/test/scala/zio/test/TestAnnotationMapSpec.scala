package zio.test

import zio.test.Assertion._

object TestAnnotationMapSpec extends ZIOBaseSpec {

  def spec = suite("TestAnnotationMapSpec")(
    test("get retrieves the annotation of the specified type") {
      val annotations = TestAnnotationMap.empty.annotate(TestAnnotation.ignored, 1)
      assert(annotations.get(TestAnnotation.ignored))(equalTo(1)) &&
      assert(annotations.get(TestAnnotation.retried))(equalTo(0))
    },
    test("get returns a null annotation rather than the initial value") {
      val annotation  = TestAnnotation[String]("nullable", "initial", (_, next) => next)
      val annotations = TestAnnotationMap.empty.annotate(annotation, null)
      assert(annotations.get(annotation))(isNull) &&
      assert(TestAnnotationMap.empty.get(annotation))(equalTo("initial"))
    }
  )
}
