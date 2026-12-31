package zio.autowire

import zio._
import zio.test._

/**
 * Tests the code that the layer macros generate for shared sub-graphs. See
 * https://github.com/zio/zio/issues/11053.
 */
object LayerSharingSpec extends ZIOBaseSpec {

  trait AbstractEnv {
    type Env
    def layer: ZLayer[Int, Nothing, Env & Boolean]
    def use: ZIO[Env & Boolean, Nothing, (String, Boolean)]
  }

  object StringEnv extends AbstractEnv {
    type Env = String
    val layer = ZLayer.fromFunction((n: Int) => s"n=$n") ++ ZLayer.succeed(true)
    val use   = ZIO.service[String].zip(ZIO.service[Boolean])
  }

  final class A
  final class B
  final class C
  final class D

  private def logged[R, O: Tag](log: Ref[List[String]], name: String)(make: ZIO[R, String, O]): ZLayer[R, String, O] =
    ZLayer.scoped[R](
      ZIO.acquireRelease(log.update(s"+$name" :: _))(_ => log.update(s"-$name" :: _)) *> make
    )

  // B and C both depend on A, and D depends on B and C.
  private def runDiamond(makeD: ZIO[B & C, String, D]) =
    for {
      log  <- Ref.make(List.empty[String])
      a0    = logged[Any, Long](log, "a0")(ZIO.succeed(1L))
      a     = logged(log, "a")(ZIO.service[Long].as(new A))
      b     = logged(log, "b")(ZIO.service[A].as(new B))
      c     = logged(log, "c")(ZIO.service[A].as(new C))
      d     = logged(log, "d")(makeD)
      exit <- ZIO.service[D].unit.provide(a0, a, b, c, d).exit
      log  <- log.get
    } yield (exit, log.sorted)

  private val eachOnce = List("a0", "a", "b", "c", "d").flatMap(n => List(s"+$n", s"-$n")).sorted

  // Layer `i` depends on layers `i - 1` and `i - 2`, which gives more than a
  // million paths. If the macro expands them, this file does not compile.
  final class T0
  final class T1
  final class T2
  final class T3
  final class T4
  final class T5
  final class T6
  final class T7
  final class T8
  final class T9
  final class T10
  final class T11
  final class T12
  final class T13
  final class T14
  final class T15
  final class T16
  final class T17
  final class T18
  final class T19
  final class T20
  final class T21
  final class T22
  final class T23
  final class T24
  final class T25
  final class T26
  final class T27
  final class T28
  final class T29

  private def link[R, O: Tag](o: O): ZLayer[R, Nothing, O] = ZLayer.fromZIO(ZIO.environment[R].as(o))

  def spec = suite("LayerSharingSpec")(
    test("a composed layer needs no Tag for its output") {
      def wire[O](layer: ZLayer[Int, Nothing, O]): ULayer[String & O] =
        ZLayer.make[String & O](ZLayer.succeed(1), ZLayer.succeed("s"), layer)

      ZIO
        .scoped(wire(ZLayer.fromFunction((n: Int) => n.toLong)).build)
        .map(env => assertTrue(env.get[String] == "s", env.get[Long] == 1L))
    },
    test("a composed layer can provide an abstract type") {
      def run(spec: AbstractEnv): UIO[(String, Boolean)] =
        spec.use.provide(ZLayer.succeed(7), spec.layer)

      run(StringEnv).map(result => assertTrue(result == (("n=7", true))))
    },
    test("a layer with inputs that provides two targets is built once") {
      for {
        builds <- Ref.make(0)
        both = ZLayer.fromZIO(ZIO.service[Int] *> builds.update(_ + 1)).flatMap { _ =>
                 ZLayer.succeed(new B) ++ ZLayer.succeed(new C)
               }
        _ <- (ZIO.service[B] *> ZIO.service[C]).provide(ZLayer.succeed(1), both)
        n <- builds.get
      } yield assertTrue(n == 1)
    },
    suite("fresh")(
      // The macro shares the composition of a layer with its dependencies, so a
      // fresh layer that has inputs is built once per wiring. A fresh layer with
      // no inputs is used directly, so it is built once per use.
      test("a fresh layer with inputs is built once per wiring") {
        for {
          builds <- Ref.make(0)
          a       = ZLayer.fromZIO(ZIO.service[Int] *> builds.update(_ + 1).as(new A))
          b       = ZLayer.fromZIO(ZIO.service[A].as(new B))
          c       = ZLayer.fromZIO(ZIO.service[A].as(new C))
          _      <- (ZIO.service[B] *> ZIO.service[C]).provide(ZLayer.succeed(1), a.fresh, b, c)
          n      <- builds.get
        } yield assertTrue(n == 1)
      },
      test("a fresh layer without inputs is built once per use") {
        for {
          builds <- Ref.make(0)
          a       = ZLayer.fromZIO(builds.update(_ + 1).as(new A))
          b       = ZLayer.fromZIO(ZIO.service[A].as(new B))
          c       = ZLayer.fromZIO(ZIO.service[A].as(new C))
          _      <- (ZIO.service[B] *> ZIO.service[C]).provide(a.fresh, b, c)
          n      <- builds.get
        } yield assertTrue(n == 2)
      }
    ),
    suite("diamond")(
      test("acquires and releases each layer once on success") {
        runDiamond(ZIO.succeed(new D)).map { case (exit, log) =>
          assertTrue(exit == Exit.unit, log == eachOnce)
        }
      },
      test("acquires and releases each layer once on failure") {
        runDiamond(ZIO.fail("boom")).map { case (exit, log) =>
          assertTrue(exit.causeOption.exists(_.failures == List("boom")), log == eachOnce)
        }
      }
    ),
    test("compiles a graph with exponentially many paths") {
      ZIO
        .service[T29]
        .provide(
          link[Any, T0](new T0),
          link[T0, T1](new T1),
          link[T1 & T0, T2](new T2),
          link[T2 & T1, T3](new T3),
          link[T3 & T2, T4](new T4),
          link[T4 & T3, T5](new T5),
          link[T5 & T4, T6](new T6),
          link[T6 & T5, T7](new T7),
          link[T7 & T6, T8](new T8),
          link[T8 & T7, T9](new T9),
          link[T9 & T8, T10](new T10),
          link[T10 & T9, T11](new T11),
          link[T11 & T10, T12](new T12),
          link[T12 & T11, T13](new T13),
          link[T13 & T12, T14](new T14),
          link[T14 & T13, T15](new T15),
          link[T15 & T14, T16](new T16),
          link[T16 & T15, T17](new T17),
          link[T17 & T16, T18](new T18),
          link[T18 & T17, T19](new T19),
          link[T19 & T18, T20](new T20),
          link[T20 & T19, T21](new T21),
          link[T21 & T20, T22](new T22),
          link[T22 & T21, T23](new T23),
          link[T23 & T22, T24](new T24),
          link[T24 & T23, T25](new T25),
          link[T25 & T24, T26](new T26),
          link[T26 & T25, T27](new T27),
          link[T27 & T26, T28](new T28),
          link[T28 & T27, T29](new T29)
        )
        .as(assertCompletes)
    },
    test("compiles a graph with exponentially many paths to the remainder") {
      val layer: ZLayer[String, Nothing, T29] =
        ZLayer.makeSome[String, T29](
          link[String, T0](new T0),
          link[T0, T1](new T1),
          link[T1 & T0, T2](new T2),
          link[T2 & T1, T3](new T3),
          link[T3 & T2, T4](new T4),
          link[T4 & T3, T5](new T5),
          link[T5 & T4, T6](new T6),
          link[T6 & T5, T7](new T7),
          link[T7 & T6, T8](new T8),
          link[T8 & T7, T9](new T9),
          link[T9 & T8, T10](new T10),
          link[T10 & T9, T11](new T11),
          link[T11 & T10, T12](new T12),
          link[T12 & T11, T13](new T13),
          link[T13 & T12, T14](new T14),
          link[T14 & T13, T15](new T15),
          link[T15 & T14, T16](new T16),
          link[T16 & T15, T17](new T17),
          link[T17 & T16, T18](new T18),
          link[T18 & T17, T19](new T19),
          link[T19 & T18, T20](new T20),
          link[T20 & T19, T21](new T21),
          link[T21 & T20, T22](new T22),
          link[T22 & T21, T23](new T23),
          link[T23 & T22, T24](new T24),
          link[T24 & T23, T25](new T25),
          link[T25 & T24, T26](new T26),
          link[T26 & T25, T27](new T27),
          link[T27 & T26, T28](new T28),
          link[T28 & T27, T29](new T29)
        )

      ZIO.service[T29].provide(ZLayer.succeed("remainder"), layer).as(assertCompletes)
    }
  )
}
