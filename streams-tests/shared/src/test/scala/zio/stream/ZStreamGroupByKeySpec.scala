package zio.stream

import zio._
import zio.test._

object ZStreamGroupByKeySpec extends ZIOBaseSpec {
  def spec =
    suite("ZStreamGroupByKeySpec")(
      suite("groupByKey")(
        test("ends before its source when a group is full in an uninterruptible region") {
          val stream = ZStream.repeat(1).groupByKey(identity, 1) { case (_, group) => group }
          for {
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("ends before its source when each element has its own group in an uninterruptible region") {
          // Without the pause, a source that doesn't stop would fill the memory with groups.
          val source = ZStream.iterate(1)(_ + 1).tap(_ => ZIO.sleep(10.millis))
          val stream = source.groupByKey(identity) { case (_, group) => group }
          for {
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result.map(_.length) == Some(1))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the end of a group in an uninterruptible region") {
          val stream = ZStream(1, 2).rechunk(1).groupByKey(identity, 1) {
            case (1, group) => group
            case (_, _)     => ZStream.never
          }
          for {
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("lets the running effect of its source complete in an uninterruptible region") {
          for {
            started   <- Promise.make[Nothing, Unit]
            completed <- Ref.make(false)
            late       = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis) *> completed.set(true).as(1))
            source     = ZStream(1) ++ late ++ ZStream.repeat(1)
            stream     = source.groupByKey(identity, 1) { case (_, group) => group }
            fiber     <- stream.tap(_ => started.await).take(1).runCollect.uninterruptible.forkDaemon
            ended     <- fiber.join.timeout(30.seconds)
            result    <- completed.get
          } yield assertTrue(ended == Some(Chunk(1)), result)
        } @@ TestAspect.withLiveClock,
        test("gives all the elements of the groups after the end of its source in an uninterruptible region") {
          val source = ZStream(1, 2, 1, 2, 1, 2).rechunk(1)
          val stream = source.groupByKey(identity) { case (_, group) => group.tap(_ => ZIO.sleep(10.millis)) }
          for {
            fiber  <- stream.runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result.map(_.sorted) == Some(Chunk(1, 1, 1, 2, 2, 2)))
        } @@ TestAspect.withLiveClock
      ),
      suite("mapZIOParByKey")(
        test("ends before its source in an uninterruptible region") {
          val stream = ZStream.repeat(1).mapZIOParByKey(identity, 1)(a => ZIO.succeed(a + 1))
          for {
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock
      )
    )
}
