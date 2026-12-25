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
    },
    test("++ returns the other map itself when one side is empty") {
      val annotations = TestAnnotationMap.empty.annotate(TestAnnotation.ignored, 1)
      assertTrue(
        (annotations ++ TestAnnotationMap.empty) eq annotations,
        (TestAnnotationMap.empty ++ annotations) eq annotations
      )
    },
    test("++ combines the values of a key present on both sides") {
      val left     = TestAnnotationMap.empty.annotate(TestAnnotation.ignored, 1)
      val right    = TestAnnotationMap.empty.annotate(TestAnnotation.ignored, 2).annotate(TestAnnotation.retried, 3)
      val combined = left ++ right
      assertTrue(combined.get(TestAnnotation.ignored) == 3, combined.get(TestAnnotation.retried) == 3)
    }
  )
}
