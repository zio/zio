package zio.test

import zio._

object TestProvideSomeSharedSpec extends ZIOBaseSpec {

  final case class A(name: String)
  final case class B(name: String)
  class Animal
  class Cat extends Animal

  val layerAB: ULayer[A & B]     = ZLayer.succeed(A("layer")) ++ ZLayer.succeed(B("layer"))
  val layerBCat: ULayer[B & Cat] = ZLayer.succeed(B("layer")) ++ ZLayer.succeed(new Cat)

  def spec = suite("TestProvideSomeSharedSpec")(
    suite("a layer takes precedence over the remainder")(
      test("same type") {
        (ZIO.service[A] <*> ZIO.service[B]).map { case (a, b) => assertTrue(a.name == "layer", b.name == "layer") }
      }
    ).provideSomeShared[A](layerAB).provide(ZLayer.succeed(A("remainder"))),
    suite("a layer can provide a subtype of the remainder")(
      test("subtype") {
        (ZIO.service[Cat] *> ZIO.service[B]).map(b => assertTrue(b.name == "layer"))
      }
    ).provideSomeShared[Animal](layerBCat).provide(ZLayer.succeed(new Animal))
  )
}
