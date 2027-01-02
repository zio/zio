package zio.test

object SmartAssertionScala3Spec extends ZIOBaseSpec {

  object Ids {
    opaque type Id = Int
    object Id {
      def make(value: Int): Either[String, Option[Id]] = if (value < 0) Left("negative") else Right(Some(value))
      def raw(value: Int): Id                          = value

      extension (self: Id) {
        def value: Int                                          = self
        def plus(n: Int): Int                                   = self + n
        def orElse(other: => Int): Int                          = if (self == 0) other else self
        def pairWith[A](a: A)(using ord: Ordering[A]): (Int, A) = (self, a)
      }
    }
  }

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
      suite("comparison overloads")(
        test("sizeIs") {
          assertTrue(List(1, 2).sizeIs > 1, List(1, 2).sizeIs >= 2, List(1).sizeIs < 2, List(1).sizeIs <= 1)
        },
        test("lengthIs") {
          assertTrue(List(1, 2).lengthIs > 1)
        }
      ),
      suite("extension methods after is")(
        test("without arguments") {
          assertTrue(Ids.Id.make(42).is(_.right).get.value == 42)
        },
        test("with arguments") {
          assertTrue(Ids.Id.make(42).is(_.right.some).plus(1) == 43)
        },
        test("with type, using and more methods after it") {
          assertTrue(Ids.Id.make(42).is(_.right).get.pairWith("a")._2 == "a")
        },
        test("that give another value than expected") {
          assertTrue(!(Ids.Id.make(42).is(_.right).get.value == 43))
        },
        test("don't evaluate a by-name argument that uses is") {
          val left: Either[String, Int] = Left("no")
          assertTrue(
            Option(1).getOrElse(left.is(_.right)) == 1,
            Ids.Id.raw(42).orElse(left.is(_.right)) == 42
          )
        }
      )
    )

}
