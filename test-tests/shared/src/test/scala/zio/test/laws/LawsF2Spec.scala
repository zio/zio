package zio.test.laws

import zio.test._

object LawsF2Spec extends ZIOBaseSpec {

  trait Compose[F[-_, +_]] {
    def andThen[A, B, C](fab: F[A, B], f: B => C): F[A, C]
  }

  object Compose {
    implicit val functionCompose: Compose[Function1] =
      new Compose[Function1] {
        def andThen[A, B, C](fab: A => B, f: B => C): A => C = fab.andThen(f)
      }
  }

  trait AnyF[A]

  object AnyF {
    implicit def anyF[A]: AnyF[A] =
      new AnyF[A] {}
  }

  def composeLaw(result: Boolean): ZLawsF2.Divariant.ComposeLaw[Compose, AnyF] =
    new ZLawsF2.Divariant.ComposeLaw[Compose, AnyF]("compose") {
      def apply[F[-_, +_]: Compose, A: AnyF, B: AnyF, A1: AnyF, A2: AnyF](
        fa: F[A, B],
        f: A => A1,
        g: A1 => A2
      ): TestResult = assertTrue(result)
    }

  def spec = suite("LawsF2Spec")(
    test("a ComposeLaw runs with one generator") {
      for {
        holds <- composeLaw(true).run[Any, Function1, Int, Int](GenF2.function1, Gen.int)
        fails <- composeLaw(false).run[Any, Function1, Int, Int](GenF2.function1, Gen.int)
      } yield assertTrue(holds.isSuccess, fails.isFailure)
    }
  )
}
