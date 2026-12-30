package zio.autowire

import zio._
import zio.test._

/**
 * The layer macros generate untyped compositions, and check their types
 * themselves. These tests cover the types for which that check, and not the
 * graph of `LayerBuilder`, decides whether the code compiles.
 */
object LayerTypeSafetySpec extends ZIOBaseSpec {

  final case class A(name: String)
  final case class B(name: String)
  final case class C(a: A, b: B)
  final case class D(name: String)
  final case class Foo[T](name: String)
  trait Named

  val a1: ULayer[A]            = ZLayer.succeed(A("a1"))
  val a2: ULayer[A]            = ZLayer.succeed(A("a2"))
  val b: ULayer[B]             = ZLayer.succeed(B("b"))
  val c: URLayer[A & B, C]     = ZLayer.fromFunction(C(_, _))
  val d: ULayer[D]             = ZLayer.succeed(D("d"))
  val fooInt: ULayer[Foo[Int]] = ZLayer.succeed(Foo[Int]("int"))

  val needsFoo: URLayer[Foo[?], B]         = ZLayer(ZIO.serviceWith[Foo[?]](foo => B(foo.name)))
  val needsFooAndA: URLayer[A & Foo[?], B] = ZLayer(ZIO.service[A] *> ZIO.serviceWith[Foo[?]](foo => B(foo.name)))
  val needsAOrD: URLayer[A | D, B]         = ZLayer(ZIO.serviceWith[A | D](_ => B("a or d")))

  type FromA = URLayer[A, B]
  type FromD = URLayer[D, B]
  val fromA: FromA = ZLayer.fromFunction((a: A) => B(a.name))
  val fromD: FromD = ZLayer.fromFunction((d: D) => B(d.name))

  object Opaque {
    opaque type LayerA <: ULayer[A] = ULayer[A]
    val layerA: LayerA = a1

    opaque type FromAOrD <: FromA | FromD = FromA | FromD
    val fromAOrD: FromAOrD = fromD

    // Three parameters like `ZLayer`, but in another order
    opaque type Service[+Out, -In, +E] <: ZLayer[In, E, Out] = ZLayer[In, E, Out]
    def service[In, E, Out](layer: ZLayer[In, E, Out]): Service[Out, In, E] = layer
  }

  trait Module {
    type Layer <: FromA | FromD
    def layer: Layer
  }

  // The last layer is the right operand of `++`, which needs the tag of its output
  val getA: URIO[D & A, String] = ZIO.service[D] *> ZIO.serviceWith[A](_.name)
  val getB: URIO[B, String]     = ZIO.serviceWith[B](_.name)

  def failsWith(code: UIO[Either[String, Unit]])(missing: String): UIO[TestResult] =
    code.map { result =>
      val error = result.left.getOrElse("")
      assertTrue(error.contains("Cannot provide the following types automatically"), error.contains(missing))
    }

  def spec = suite("LayerTypeSafetySpec")(
    suite("layers whose type is not written as `ZLayer[_, _, _]`")(
      test("union of the same layer types") {
        def name(first: Boolean) = getA.provide(d, if (first) a1 else a2)
        (name(true) <*> name(false)).map(names => assertTrue(names == ("a1", "a2")))
      },
      test("union of layers with different inputs needs both") {
        def name(first: Boolean) = getB.provide(if (first) fromA else fromD, a1, d)
        (name(true) <*> name(false)).map(names => assertTrue(names == ("a1", "d")))
      },
      test("bounded type parameter") {
        def name[L <: ULayer[A]](layer: L) = getA.provide(d, layer)
        name(a1).map(name => assertTrue(name == "a1"))
      },
      test("intersection") {
        // Only has to compile: there is no value of this type
        def name(layer: ULayer[A] & Named) = getA.provide(d, layer)
        assertTrue((name _) != null)
      },
      test("opaque type") {
        getA.provide(d, Opaque.layerA).map(name => assertTrue(name == "a1"))
      },
      test("opaque type with three parameters in another order") {
        val a: Opaque.Service[A, Any, Nothing] = Opaque.service(a1)
        val b: Opaque.Service[B, Any, Nothing] = Opaque.service(this.b)
        ZIO.service[C].provide(a, b, c).map(c => assertTrue(c == C(A("a1"), B("b"))))
      },
      test("wildcard output") {
        def name(layer: ULayer[? <: A]) = getA.provide(d, layer)
        name(a1).map(name => assertTrue(name == "a1"))
      },
      test("wildcard input") {
        def name(layer: ZLayer[? >: A, Nothing, B]) = getB.provide(layer, a1)
        name(fromA).map(name => assertTrue(name == "a1"))
      },
      test("type parameter bounded by a union") {
        def name[L <: FromA | FromD](layer: L) = getB.provide(layer, a1, d)
        (name(fromA) <*> name(fromD)).map(names => assertTrue(names == ("a1", "d")))
      },
      test("abstract type member bounded by a union") {
        def name(module: Module) = getB.provide(module.layer, a1, d)
        val module = new Module {
          type Layer = FromD
          def layer = fromD
        }
        name(module).map(name => assertTrue(name == "d"))
      },
      test("opaque type bounded by a union") {
        getB.provide(Opaque.fromAOrD, a1, d).map(name => assertTrue(name == "d"))
      },
      test("intersection with a union") {
        def name(layer: (FromA | FromD) & Named) = getB.provide(layer, a1, d)
        assertTrue((name _) != null)
      }
    ),
    suite("wildcard requirements")(
      test("missing") {
        failsWith(typeCheck("getB.provide(needsFoo)"))("Foo[")
      },
      test("missing in `ZLayer.make`") {
        failsWith(typeCheck("ZLayer.make[B](needsFoo)"))("Foo[")
      },
      test("missing next to a requirement that is provided") {
        failsWith(typeCheck("getB.provide(needsFooAndA, a1)"))("Foo[")
      },
      test("missing for a layer that another layer depends on") {
        failsWith(typeCheck("ZIO.service[C].provide(c, a1, needsFoo)"))("Foo[")
      },
      test("not provided by the remainder when a layer hides it") {
        failsWith(typeCheck("getB.provideSome[Foo[?]](needsFooAndA, a1)"))("Foo[")
      },
      test("provided by the remainder") {
        val effect: URIO[Foo[?], String] = getB.provideSome[Foo[?]](needsFoo)
        effect.provideLayer(fooInt).map(name => assertTrue(name == "int"))
      },
      test("inferred by `provideSomeAuto`") {
        val effect                      = getB.provideSomeAuto(needsFoo)
        val typed: URIO[Foo[?], String] = effect
        for {
          name   <- typed.provideLayer(fooInt)
          result <- typeCheck("val effect: UIO[String] = getB.provideSomeAuto(needsFoo)")
        } yield assertTrue(name == "int", result.isLeft)
      },
      test("of the effect, provided by a layer that provides something else too") {
        val both: ULayer[Foo[Int] & B] = fooInt ++ b
        (ZIO.serviceWith[Foo[?]](_.name) <* ZIO.service[B]).provide(both).map(name => assertTrue(name == "int"))
      },
      test("wildcard outputs that are not needed are not ambiguous") {
        val fooAndA: ULayer[Foo[?] & A] = fooInt ++ a1
        val fooAndD: ULayer[Foo[?] & D] = fooInt ++ d
        getA.provide(fooAndA, fooAndD).map(name => assertTrue(name == "a1"))
      }
    ),
    suite("union requirements")(
      test("missing") {
        failsWith(typeCheck("getB.provide(needsAOrD)"))("A | ")
      },
      test("missing for a type parameter") {
        failsWith(typeCheck("def name[L <: URLayer[A | D, B]](layer: L) = getB.provide(layer)"))("A | ")
      },
      test("provided by the remainder") {
        def effect[L <: URLayer[A | D, B]](layer: L): URIO[A | D, String] = getB.provideSome[A | D](layer)
        val name                                                          = effect(needsAOrD).provideEnvironment(ZEnvironment[A | D](A("a")))
        name.map(name => assertTrue(name == "a or d"))
      }
    ),
    suite("the remainder")(
      test("is the input of `ZLayer.makeSome`") {
        val layer: URLayer[A, C] = ZLayer.makeSome[A, C](c, b)
        ZIO.serviceWith[C](_.a.name).provideLayer(a1 >>> layer).map(name => assertTrue(name == "a1"))
      },
      test("is inferred by `provideSomeAuto`") {
        val effect                 = ZIO.serviceWith[C](_.a.name).provideSomeAuto(c, b)
        val typed: URIO[A, String] = effect
        typed.provideLayer(a1).map(name => assertTrue(name == "a1"))
      }
    )
  )
}
