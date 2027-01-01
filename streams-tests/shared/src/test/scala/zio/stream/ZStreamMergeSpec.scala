package zio.stream

import zio._
import zio.test._

object ZStreamMergeSpec extends ZIOBaseSpec {
  def spec =
    suite("ZStreamMergeSpec")(
      suite("merge")(
        test("ends when its left side is a merge, in an uninterruptible region") {
          val stream = ZStream(1).merge(ZStream(2)).merge(ZStream(3))
          for {
            fiber  <- stream.runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result.map(_.sorted) == Some(Chunk(1, 2, 3)))
        } @@ TestAspect.withLiveClock,
        test("ends when its right side is a merge, in an uninterruptible region") {
          val stream = ZStream(1).merge(ZStream(2).merge(ZStream(3)))
          for {
            fiber  <- stream.runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result.map(_.sorted) == Some(Chunk(1, 2, 3)))
        } @@ TestAspect.withLiveClock,
        test("ends before its sources when one side is a merge, in an uninterruptible region") {
          val stream = ZStream.repeat(1).merge(ZStream.repeat(1)).merge(ZStream.repeat(1))
          for {
            fiber  <- stream.take(3).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1, 1, 1)))
        } @@ TestAspect.withLiveClock
      )
    )
}
