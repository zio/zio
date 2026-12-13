package zio.test

import zio._
import zio.test.TestRandom.DefaultData

object TestRandomValuesSpec extends ZIOBaseSpec {

  final case class Drawn(
    ints: List[Int],
    intsBetween: List[Int],
    intsBounded: List[Int],
    longs: List[Long],
    longsBetween: List[Long],
    doubles: List[Double],
    floats: List[Float],
    booleans: List[Boolean],
    chars: List[Int],
    strings: List[String]
  )

  def draw(seed: Option[Long]): Drawn =
    Unsafe.unsafe { implicit unsafe =>
      val random = TestRandom.unsafe.make(DefaultData).unsafe
      seed.foreach(random.setSeed(_))
      Drawn(
        ints = List.fill(5)(random.nextInt()),
        intsBetween = List.fill(5)(random.nextIntBetween(-10, 1000)),
        intsBounded = List.fill(5)(random.nextIntBounded(7)),
        longs = List.fill(3)(random.nextLong()),
        longsBetween = List.fill(3)(random.nextLongBetween(-5L, 5000000000L)),
        doubles = List.fill(3)(random.nextDouble()),
        floats = List.fill(3)(random.nextFloat()),
        booleans = List.fill(8)(random.nextBoolean()),
        chars = List.fill(5)(random.nextPrintableChar().toInt),
        strings = List.fill(2)(random.nextString(3).map(_.toInt).mkString(","))
      )
    }

  def spec =
    suite("TestRandomValuesSpec")(
      test("the values drawn from the default seed are unchanged") {
        assertTrue(
          draw(None) == Drawn(
            ints = List(-1295463240, 421138995, -1691075023, 296005039, 21640766),
            intsBetween = List(712, 281, 584, 722, 500),
            intsBounded = List(4, 2, 5, 3, 3),
            longs = List(-7001569764641582647L, 4438779126385177511L, -4301887157344624205L),
            longsBetween = List(3081397393L, 1732195685L, 2872083987L),
            doubles = List(0.8841433872674593, 0.1687689194110048, 0.7811230563433599),
            floats = List(0.9320292f, 0.30195647f, 0.46808517f),
            booleans = List(false, false, true, false, false, false, true, false),
            chars = List(118, 106, 96, 79, 36),
            strings = List("51632,14201,16105", "6910,10949,33850")
          )
        )
      },
      test("the values drawn from a set seed are unchanged") {
        assertTrue(
          draw(Some(42L)) == Drawn(
            ints = List(-1170105035, 234785527, -1360544799, 205897768, 1325939940),
            intsBetween = List(955, 195, 418, 469, 323),
            intsBounded = List(3, 4, 0, 0, 1),
            longs = List(-5710636755842891759L, -4388661819516108785L, -33599001222115087L),
            longsBetween = List(1041841817L, 1173867166L, 2899146771L),
            doubles = List(0.7982866194453608, 0.1505474834792303, 0.338307935145014),
            floats = List(0.2506613f, 0.8259658f, 0.36516118f),
            booleans = List(false, false, true, false, true, true, true, false),
            chars = List(102, 59, 54, 34, 92),
            strings = List("7009,26694,38796", "36359,43202,36966")
          )
        )
      },
      test("fed values are returned before the values drawn from the seed") {
        for {
          fresh    <- TestRandom.makeTest(DefaultData)
          int      <- fresh.nextInt
          double   <- fresh.nextDouble
          random   <- TestRandom.makeTest(DefaultData)
          _        <- random.feedInts(1, 2000)
          _        <- random.feedDoubles(0.25, 0.5, 0.75)
          _        <- random.feedLongs(3L)
          fedInt   <- random.nextInt
          between  <- random.nextIntBetween(0, 10)
          drawnInt <- random.nextInt
          gaussian <- random.nextGaussian
          inRange  <- random.nextDoubleBetween(0.0, 1.0)
          fedDbl   <- random.nextDouble
          drawnDbl <- random.nextDouble
          fedLong  <- random.nextLongBounded(2L)
        } yield assertTrue(
          fedInt == 1,
          between == 2000,
          drawnInt == int,
          gaussian == 0.25,
          inRange == 0.5,
          fedDbl == 0.75,
          drawnDbl == double,
          fedLong == 3L
        )
      }
    )
}
