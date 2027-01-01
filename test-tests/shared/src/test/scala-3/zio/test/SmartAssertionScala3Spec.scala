package zio.test

import zio.Chunk

object SmartAssertionScala3Spec extends ZIOBaseSpec {

  override def spec =
    suite("SmartAssertionScala3Spec")(
      suite("Java static method calls")(
        test("on java.lang.Math") {
          assertTrue(java.lang.Math.abs(-1) == 1)
        },
        test("on java.lang.Integer") {
          assertTrue(java.lang.Integer.parseInt("42") == 42)
        },
        test("nested inside boolean operators") {
          assertTrue(java.lang.Math.abs(-1) == 1 && java.lang.Math.max(1, 2) == 2)
        }
      ),
      suite("new instance creation")(
        test("anonymous class (trait) with overload and type args - new instance") {
          trait ClassWithOverload[X] {
            def overloaded: Int         = 1
            def overloaded(x: Int): Int = 1
          }
          assertTrue(new ClassWithOverload[Int]() {}.overloaded == 1)
        },
        test("anonymous class with overload - new instance") {
          class ClassWithOverload {
            def overloaded: Int         = 1
            def overloaded(x: Int): Int = 1
          }
          assertTrue(new ClassWithOverload() {}.overloaded == 1)
        },
        test("anonymous class (trait) with overload - new instance") {
          trait ClassWithOverload {
            def overloaded: Int         = 1
            def overloaded(x: Int): Int = 1
          }
          assertTrue(new ClassWithOverload() {}.overloaded == 1)
        },
        test("trait with parameter and overloaded methods") {
          trait TraitOverloadedWithParameter(x: Int) {
            def overloaded: Int = 1

            def overloaded(x: Int) = 1
          }

          assertTrue(new TraitOverloadedWithParameter(1) {}.overloaded == 1)
        },
        test("trait with overloaded methods with type args") {
          trait TraitOverloadedAndTypeArgs[A] {
            def overloaded: Int = 1

            def overloaded(x: Int) = 1
          }

          assertTrue(new TraitOverloadedAndTypeArgs[Int] {}.overloaded == 1)
        },
        test("trait with parameter and overloaded methods with type args") {
          trait TraitOverloadedWithParameterAndTypeArgs[A](x: A) {
            def overloaded: Int = 1

            def overloaded(x: Int) = 1
          }

          assertTrue(new TraitOverloadedWithParameterAndTypeArgs[Int](1) {}.overloaded == 1)
        },
        test("inlined trait with overloaded methods and parameter and type arg") {
          trait TraitOverloadedWithParameterAndTypeArgs[A](x: A) {
            def overloaded: Int = 1

            def overloaded(x: Int) = 1
          }
          @scala.annotation.nowarn
          inline def create = new TraitOverloadedWithParameterAndTypeArgs[Int](1) {}

          assertTrue(create.overloaded == 1)
        },
        test("inlined trait with overloaded methods and parameter") {
          trait TraitOverloadedWithParameter(x: Int) {
            def overloaded: Int = 1

            def overloaded(x: Int) = 1
          }
          @scala.annotation.nowarn
          inline def create =
            new TraitOverloadedWithParameter(1) {}

          assertTrue(create.overloaded == 1)
        },
        test("inlined class with overloaded methods and parameter") {
          class ClassOverloadedWithParameter(x: Int) {
            def overloaded: Int = 1

            def overloaded(x: Int) = 1
          }

          @scala.annotation.nowarn
          inline def create =
            new ClassOverloadedWithParameter(1)

          assertTrue(create.overloaded == 1)
        }
      ),
      suite("== overloads")(
        test("sizeIs") {
          assertTrue(List(1).sizeIs == 1)
        },
        test("lengthIs") {
          assertTrue(List(1, 2).lengthIs == 2)
        }
      ),
      suite("implicit conversions")(
        test("show the value that is converted") {
          val string = "text"
          assertTrue(string.isEmpty || string.reverse.sizeIs == 1)
        } @@ shows("string = \"text\"", "StringOps"),
        test("given Conversion") {
          final case class Meters(value: Int) {
            def isFar: Boolean = value > 100
          }
          given Conversion[Int, Meters] = Meters(_)
          val distance                  = 42
          assertTrue(distance.isFar)
        } @@ shows("distance = 42", "Meters(")
      ),
      suite("comparison overloads")(
        test("sizeIs") {
          assertTrue(List(1, 2).sizeIs > 1, List(1, 2).sizeIs >= 2, List(1).sizeIs < 2, List(1).sizeIs <= 1)
        },
        test("lengthIs") {
          assertTrue(List(1, 2).lengthIs > 1)
        }
      )
    )

  /**
   * Expects a failure whose intermediate results contain `expected` and not
   * `unexpected`.
   */
  private def shows(expected: String, unexpected: String) =
    TestAspect.failing[Nothing] {
      case TestFailure.Assertion(result, _) =>
        val path = FailureCase.fromTrace(result.result, Chunk.empty).flatMap(_.path).map { case (code, value) =>
          s"$code = $value"
        }
        path.contains(expected) && !path.exists(_.contains(unexpected))
      case _ => false
    }
}
