package zio.stream

import zio._
import zio.test._

object ZStreamZipSpec extends ZIOBaseSpec {

  def spec =
    suite("ZStreamZipSpec")(
      suite("combine")(
        test("ends before its sources in an uninterruptible region") {
          val stream = ZStream.repeat(1).combine[Any, Nothing, Unit, Int, Int](ZStream.repeat(2))(()) {
            (_, left, right) => left.zipWith(right)((a, b) => (a + b, ())).exit
          }
          for {
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(3)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the element of a source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            late     = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis).as(1))
            first    = ZStream.fromZIO(started.await.as(2))
            stream = late.combine[Any, Nothing, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the failure of a source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            late     = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis) *> ZIO.fail("boom"))
            first    = ZStream.fromZIO(started.await.as(2))
            stream = late.combine[Any, String, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the end of a source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            late     = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            first    = ZStream.fromZIO(started.await.as(2))
            stream = late.combine[Any, Nothing, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its left source in an uninterruptible region") {
          for {
            started  <- Promise.make[Nothing, Unit]
            slowEmpty = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            stream = slowEmpty.combine[Any, Nothing, Unit, Int, Int](ZStream.empty)(()) { (_, left, _) =>
                       left.as((1, ())).exit
                     }
            fiber  <- ZStream.execute(started.await).zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its right source in an uninterruptible region") {
          for {
            started  <- Promise.make[Nothing, Unit]
            slowEmpty = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            stream = ZStream.empty.combine[Any, Nothing, Unit, Int, Int](slowEmpty)(()) { (_, _, right) =>
                       right.as((1, ())).exit
                     }
            fiber  <- ZStream.execute(started.await).zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for a left source that failed in an uninterruptible region") {
          val slowEmpty = ZStream.execute(ZIO.sleep(100.millis))
          val stream = ZStream.fail("boom").combine[Any, String, Unit, Int, Int](ZStream.empty)(()) { (_, left, _) =>
            left.exit *> left.as((1, ())).exit
          }
          for {
            fiber  <- slowEmpty.zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for a right source that failed in an uninterruptible region") {
          val slowEmpty = ZStream.execute(ZIO.sleep(100.millis))
          val stream = ZStream.empty.combine[Any, String, Unit, Int, Int](ZStream.fail("boom"))(()) { (_, _, right) =>
            right.exit *> right.as((1, ())).exit
          }
          for {
            fiber  <- slowEmpty.zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("lets the running effect of a source complete in an uninterruptible region") {
          for {
            started   <- Promise.make[Nothing, Unit]
            completed <- Ref.make(false)
            late       = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis) *> completed.set(true).as(1))
            first      = ZStream.fromZIO(started.await.as(2))
            stream = late.combine[Any, Nothing, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            ended  <- fiber.join.timeout(30.seconds)
            result <- completed.get
          } yield assertTrue(ended == Some(Chunk(2)), result)
        } @@ TestAspect.withLiveClock
      ),
      suite("combineChunks")(
        test("ends before its sources in an uninterruptible region") {
          val stream = ZStream.repeat(1).combineChunks[Any, Nothing, Unit, Int, Int](ZStream.repeat(2))(()) {
            (_, left, right) => left.zipWith(right)((a, b) => (a ++ b, ())).exit
          }
          for {
            fiber  <- stream.take(2).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1, 2)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the element of a source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            late     = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis).as(1))
            first    = ZStream.fromZIO(started.await.as(2))
            stream = late.combineChunks[Any, Nothing, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the failure of a source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            late     = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis) *> ZIO.fail("boom"))
            first    = ZStream.fromZIO(started.await.as(2))
            stream = late.combineChunks[Any, String, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the end of a source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            late     = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            first    = ZStream.fromZIO(started.await.as(2))
            stream = late.combineChunks[Any, Nothing, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(2)))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its left source in an uninterruptible region") {
          for {
            started  <- Promise.make[Nothing, Unit]
            slowEmpty = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            stream = slowEmpty.combineChunks[Any, Nothing, Unit, Int, Int](ZStream.empty)(()) { (_, left, _) =>
                       left.as((Chunk(1), ())).exit
                     }
            fiber  <- ZStream.execute(started.await).zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its right source in an uninterruptible region") {
          for {
            started  <- Promise.make[Nothing, Unit]
            slowEmpty = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            stream = ZStream.empty.combineChunks[Any, Nothing, Unit, Int, Int](slowEmpty)(()) { (_, _, right) =>
                       right.as((Chunk(1), ())).exit
                     }
            fiber  <- ZStream.execute(started.await).zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for a left source that failed in an uninterruptible region") {
          val slowEmpty = ZStream.execute(ZIO.sleep(100.millis))
          val stream =
            ZStream.fail("boom").combineChunks[Any, String, Unit, Int, Int](ZStream.empty)(()) { (_, left, _) =>
              left.exit *> left.as((Chunk(1), ())).exit
            }
          for {
            fiber  <- slowEmpty.zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for a right source that failed in an uninterruptible region") {
          val slowEmpty = ZStream.execute(ZIO.sleep(100.millis))
          val stream =
            ZStream.empty.combineChunks[Any, String, Unit, Int, Int](ZStream.fail("boom"))(()) { (_, _, right) =>
              right.exit *> right.as((Chunk(1), ())).exit
            }
          for {
            fiber  <- slowEmpty.zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("lets the running effect of a source complete in an uninterruptible region") {
          for {
            started   <- Promise.make[Nothing, Unit]
            completed <- Ref.make(false)
            late       = ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis) *> completed.set(true).as(1))
            first      = ZStream.fromZIO(started.await.as(2))
            stream = late.combineChunks[Any, Nothing, Unit, Int, Int](first)(()) { (_, left, right) =>
                       left.interruptible.race(right.interruptible).map(a => (a, ())).exit
                     }
            fiber  <- stream.take(1).runCollect.uninterruptible.forkDaemon
            ended  <- fiber.join.timeout(30.seconds)
            result <- completed.get
          } yield assertTrue(ended == Some(Chunk(2)), result)
        } @@ TestAspect.withLiveClock
      ),
      suite("interleave")(
        test("ends before its sources in an uninterruptible region") {
          for {
            fiber  <- ZStream.repeat(1).interleave(ZStream.repeat(2)).take(2).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1, 2)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the failure of a source in an uninterruptible region") {
          val failing = ZStream(1) ++ ZStream.fail("boom")
          for {
            fiber  <- failing.interleave(ZStream.repeat(2)).take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("ends when nobody takes the end of a source in an uninterruptible region") {
          for {
            fiber  <- ZStream(1).interleave(ZStream.repeat(2)).take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its left source in an uninterruptible region") {
          for {
            started  <- Promise.make[Nothing, Unit]
            slowEmpty = ZStream.execute(started.succeed(()) *> ZIO.sleep(100.millis))
            stream    = slowEmpty.interleave(ZStream.empty)
            fiber    <- ZStream.execute(started.await).zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result   <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its right source in an uninterruptible region") {
          for {
            started <- Promise.make[Nothing, Unit]
            // `interleave` first reads the end of its left source. The first sleep gives it time to wait for the right one.
            right   = ZStream.execute(ZIO.sleep(100.millis) *> started.succeed(()) *> ZIO.sleep(100.millis))
            stream  = ZStream.empty.interleave(right)
            fiber  <- ZStream.execute(started.await).zipLatest(stream).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock,
        test("lets the running effect of a source complete in an uninterruptible region") {
          for {
            started   <- Promise.make[Nothing, Unit]
            completed <- Ref.make(false)
            left =
              ZStream(1) ++ ZStream.fromZIO(started.succeed(()) *> ZIO.sleep(100.millis) *> completed.set(true).as(2))
            stream  = left.interleave(ZStream.repeat(3)).tap(_ => started.await).take(1)
            fiber  <- stream.runCollect.uninterruptible.forkDaemon
            ended  <- fiber.join.timeout(30.seconds)
            result <- completed.get
          } yield assertTrue(ended == Some(Chunk(1)), result)
        } @@ TestAspect.withLiveClock
      ),
      suite("zip")(
        test("ends before its sources in an uninterruptible region") {
          for {
            fiber  <- ZStream.repeat(1).zip(ZStream.repeat(2)).take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk((1, 2))))
        } @@ TestAspect.withLiveClock,
        test("ends when one of its finite sources is shorter in an uninterruptible region") {
          for {
            fiber  <- ZStream(1, 2).rechunk(1).zip(ZStream(3)).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk((1, 3))))
        } @@ TestAspect.withLiveClock,
        test("ends when one of its sources fails in an uninterruptible region") {
          for {
            fiber  <- ZStream.repeat(1).zip(ZStream.fail("boom")).either.runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(Left("boom"))))
        } @@ TestAspect.withLiveClock
      )
    )
}
