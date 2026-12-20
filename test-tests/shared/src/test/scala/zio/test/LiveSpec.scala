package zio.test

import zio._
import zio.test.Assertion._

import java.util.concurrent.TimeUnit

object LiveSpec extends ZIOBaseSpec {

  def spec = suite("LiveSpec")(
    test("live can access real environment") {
      for {
        test <- Clock.currentTime(TimeUnit.MILLISECONDS)
        live <- Live.live(Clock.currentTime(TimeUnit.MILLISECONDS))
      } yield assert(test)(equalTo(0L)) && assert(live)(not(equalTo(0L)))
    },
    test("withLive provides real environment to single effect") {
      for {
        _      <- Live.withLive(Console.print("woot"))(_.delay(1.nanosecond))
        result <- TestConsole.output
      } yield assert(result)(equalTo(Vector("woot")))
    },
    test("live uses the real clock every time it is called") {
      val epoch2020 = 1577836800000L
      for {
        first  <- Live.live(Clock.currentTime(TimeUnit.MILLISECONDS))
        _      <- TestClock.adjust(1.hour)
        second <- Live.live(Clock.currentTime(TimeUnit.MILLISECONDS))
        forked <- Live.live(Clock.currentTime(TimeUnit.MILLISECONDS)).fork.flatMap(_.join)
        inner  <- ZIO.withClock(Clock.ClockLive)(Live.live(Clock.currentTime(TimeUnit.MILLISECONDS)))
        test   <- Clock.currentTime(TimeUnit.MILLISECONDS)
      } yield assertTrue(
        first > epoch2020,
        second >= first,
        forked >= second,
        inner >= forked,
        test == 1.hour.toMillis
      )
    } @@ TestAspect.repeats(3),
    test("live keeps the other default services of the fiber calling it") {
      val key = Config.string("live-spec-key")
      val a   = ConfigProvider.fromMap(Map("live-spec-key" -> "a"))
      val b   = ConfigProvider.fromMap(Map("live-spec-key" -> "b"))
      for {
        first  <- ZIO.withConfigProvider(a)(Live.live(ZIO.config(key)))
        second <- ZIO.withConfigProvider(b)(Live.live(ZIO.config(key)))
        third  <- ZIO.withConfigProvider(a)(Live.live(ZIO.config(key)))
        fourth <- ZIO.withConfigProvider(a)(Live.live(ZIO.config(key)))
      } yield assertTrue(first == "a", second == "b", third == "a", fourth == "a")
    }
  )
}
