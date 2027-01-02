package zio.test

import zio.Chunk

object SmartAssertionScala3Spec extends ZIOBaseSpec {

  trait Shown[A] {
    def show(a: A): String
  }
  implicit val shownInt: Shown[Int] = _.toString

  implicit class ShownOps[A](a: A)(implicit shown: Shown[A]) {
    def isShownAs(text: String): Boolean = shown.show(a) == text
  }

  implicit class ByNameOps[A](a: => A) {
    def fails: Boolean = scala.util.Try(a).isFailure
  }

  implicit class SingletonOps[A <: Singleton](a: A) {
    def nameOf: String = a.toString
  }

  trait Key { type Value; def value: Value }
  object IntKey extends Key { type Value = Int; def value = 1 }
  final class KeyOps[K <: Key](val key: K) { def holds(value: key.Value): Boolean = key.value == value }
  implicit def keyOps(key: Key): KeyOps[key.type] = new KeyOps[key.type](key)

  final class Outer                           { final class Inner(val n: Int); val inner = new Inner(2) }
  implicit class InnerOps(inner: Outer#Inner) { def double: Int = inner.n * 2                           }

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
        } @@ shows("distance = 42", "Meters("),
        test("with an implicit parameter") {
          val number = 42
          assertTrue(number.isShownAs("43"))
        } @@ shows("number = 42", "ShownOps"),
        test("that is written in the code is shown") {
          val string = "text"
          assertTrue(augmentString(string).sizeIs == 1)
        } @@ shows("augmentString(string) = scala.collection.StringOps", "string = \"text\""),
        test("with a by-name parameter doesn't evaluate the value") {
          def boom(): Int = throw new RuntimeException("boom")
          assertTrue(boom().fails)
        },
        test("that needs a singleton type") {
          val z = "q"
          assertTrue(z.nameOf == "q")
        },
        test("whose result type depends on the value") {
          val key: Key = IntKey
          assertTrue(key.holds(key.value))
        },
        test("of a value of an inner class") {
          val outer = new Outer
          assertTrue(outer.inner.double == 4)
        }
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
   * Expects a failure with an intermediate result that starts with `expected`,
   * and none that contains `unexpected`.
   */
  private def shows(expected: String, unexpected: String) =
    TestAspect.failing[Nothing] {
      case TestFailure.Assertion(result, _) =>
        val path = FailureCase.fromTrace(result.result, Chunk.empty).flatMap(_.path).map { case (code, value) =>
          s"$code = $value"
        }
        path.exists(_.startsWith(expected)) && !path.exists(_.contains(unexpected))
      case _ => false
    }
}
