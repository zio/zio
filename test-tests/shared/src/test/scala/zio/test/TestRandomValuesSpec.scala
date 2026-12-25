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

  /**
   * The values of the scalar `nextX` methods that `Drawn` leaves out, drawn
   * from a `TestRandom` of their own. A `nextInt` between two Gaussians checks
   * that advancing the seed keeps the second Gaussian of the pair.
   *
   * `nextGaussian` uses `math.log`, which may differ in the last bit from one
   * platform to another, so the Gaussians are compared with a tolerance; every
   * other value is compared exactly.
   */
  final case class DrawnMore(
    gaussians: Gaussians,
    intBetweenGaussians: Int,
    doublesBetween: List[Double],
    floatsBetween: List[Float],
    longsBounded: List[Long],
    uuids: List[String]
  )

  final case class Gaussians(values: List[Double]) {
    override def equals(that: Any): Boolean =
      that match {
        case Gaussians(thoseValues) =>
          values.length == thoseValues.length && values.zip(thoseValues).forall { case (value, thatValue) =>
            math.abs(value - thatValue) <= 1e-12
          }
        case _ => false
      }

    override def hashCode: Int = values.length
  }

  def drawMore(seed: Option[Long]): DrawnMore =
    Unsafe.unsafe { implicit unsafe =>
      val random = TestRandom.unsafe.make(DefaultData).unsafe
      seed.foreach(random.setSeed(_))
      val firstGaussian       = random.nextGaussian()
      val intBetweenGaussians = random.nextInt()
      val secondGaussian      = random.nextGaussian()
      DrawnMore(
        gaussians = Gaussians(List(firstGaussian, secondGaussian, random.nextGaussian())),
        intBetweenGaussians = intBetweenGaussians,
        doublesBetween = List.fill(3)(random.nextDoubleBetween(-2.5, 7.5)),
        floatsBetween = List.fill(3)(random.nextFloatBetween(-2.5f, 7.5f)),
        longsBounded = List.fill(3)(random.nextLongBounded(5000000000L)),
        uuids = List.fill(2)(random.nextUUID().toString)
      )
    }

  def spec =
    suite("TestRandomValuesSpec")(
      test("draws known values from the default seed") {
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
      test("draws known values from a set seed") {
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
      test("draws known values from the default seed with the other methods") {
        assertTrue(
          drawMore(None) == DrawnMore(
            gaussians = Gaussians(List(1.5751904636894847, 0.8437949122064818, -0.1549481484061555)),
            intBetweenGaussians = 21640766,
            doublesBetween = List(-2.110198169972267, 4.377527244645139, 2.100365124259195),
            floatsBetween = List(3.704441f, -1.3897222f, -0.09373307f),
            longsBounded = List(1894348342L, 1231074483L, 4764641114L),
            uuids = List("2a7d18cf-f4d7-4d11-958e-6a40e25738b5", "5527529f-2b34-4086-b5ce-5ca8c7f7ae10")
          )
        )
      },
      test("draws known values from a set seed with the other methods") {
        assertTrue(
          drawMore(Some(42L)) == DrawnMore(
            gaussians = Gaussians(List(1.1419053154730547, 0.9194079489827879, 0.27686040089698144)),
            intBetweenGaussians = 1325939940,
            doublesBetween = List(-1.5867538894158206, 2.012572194454507, 1.3164309078079564),
            floatsBetween = List(4.404258f, 2.1365356f, 5.1209016f),
            longsBounded = List(4115601137L, 4883065911L, 3431227457L),
            uuids = List("bff9d9d5-ee3d-4852-a2f6-0bdbcc5c8305", "2d68ad16-268a-478c-9827-50f4569b5949")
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
      },
      test("fed booleans, bytes, chars, floats, strings and UUIDs come before the values drawn from the seed") {
        val uuid = java.util.UUID.fromString("00000000-0000-0001-0000-000000000002")
        for {
          fresh       <- TestRandom.makeTest(DefaultData)
          boolean     <- fresh.nextBoolean
          byte        <- fresh.nextBytes(1)
          float       <- fresh.nextFloat
          char        <- fresh.nextPrintableChar
          random      <- TestRandom.makeTest(DefaultData)
          _           <- random.feedBooleans(true, true)
          _           <- random.feedBytes(Chunk[Byte](1, 2))
          _           <- random.feedChars('a', 'b')
          _           <- random.feedFloats(0.25f, 3.5f)
          _           <- random.feedStrings("fed")
          _           <- random.feedUUIDs(uuid)
          fedBoolean  <- random.nextBoolean
          fedBoolean2 <- random.nextBoolean
          drawnBool   <- random.nextBoolean
          bytes       <- random.nextBytes(3)
          fedChar     <- random.nextPrintableChar
          fedChar2    <- random.nextPrintableChar
          fedFloat    <- random.nextFloat
          between     <- random.nextFloatBetween(0.0f, 1.0f)
          drawnFloat  <- random.nextFloat
          fedString   <- random.nextString(10)
          fedUUID     <- random.nextUUID
          drawnChar   <- random.nextPrintableChar
        } yield assertTrue(
          fedBoolean,
          fedBoolean2,
          drawnBool == boolean,
          bytes == Chunk[Byte](1, 2) ++ byte,
          fedChar == 'a',
          fedChar2 == 'b',
          fedFloat == 0.25f,
          between == 3.5f,
          drawnFloat == float,
          fedString == "fed",
          fedUUID == uuid,
          drawnChar == char
        )
      }
    )
}
