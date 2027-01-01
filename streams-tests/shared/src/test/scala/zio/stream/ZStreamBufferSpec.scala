package zio.stream

import zio._
import zio.test._

object ZStreamBufferSpec extends ZIOBaseSpec {

  def spec =
    suite("ZStreamBufferSpec")(
      suite("buffer")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber  <- ZStream.repeat(1).buffer(2).take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("waits for the finalizer of its source in an uninterruptible region") {
          for {
            finalized <- Ref.make(false)
            source     = ZStream.repeat(1).ensuring(ZIO.sleep(100.millis) *> finalized.set(true))
            fiber     <- source.buffer(2).take(1).runDrain.uninterruptible.forkDaemon
            _         <- fiber.join.timeout(30.seconds)
            result    <- finalized.get
          } yield assertTrue(result)
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its source in an uninterruptible region") {
          val slowEmpty = ZStream.execute(ZIO.sleep(100.millis))
          for {
            fiber  <- ZStream.empty.zipLatest(slowEmpty.buffer(2)).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock
      ),
      suite("bufferChunks")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber  <- ZStream.repeat(1).bufferChunks(2).take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("bufferChunksDropping")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber <- ZStream
                       .repeatZIO(ZIO.sleep(1.millis).as(1))
                       .bufferChunksDropping(2)
                       .take(1)
                       .runCollect
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("bufferChunksSliding")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber <- ZStream
                       .repeatZIO(ZIO.sleep(1.millis).as(1))
                       .bufferChunksSliding(2)
                       .take(1)
                       .runCollect
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("bufferDropping")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber <- ZStream
                       .repeatZIO(ZIO.sleep(1.millis).as(1))
                       .bufferDropping(2)
                       .take(1)
                       .runCollect
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("ends before the end of a finite source is read, in an uninterruptible region") {
          for {
            fiber  <- ZStream(1, 2, 3).bufferDropping(4).take(1).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("ends before it reads the end of its source, in an uninterruptible region") {
          for {
            fiber <- ZStream(1)
                       .bufferDropping(4)
                       .tap(_ => ZIO.sleep(100.millis))
                       .take(1)
                       .runCollect
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock,
        test("ends when another fiber waits for its source in an uninterruptible region") {
          val slowEmpty = ZStream.execute(ZIO.sleep(100.millis))
          for {
            fiber  <- ZStream.empty.zipLatest(slowEmpty.bufferDropping(2)).runCollect.uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk.empty))
        } @@ TestAspect.withLiveClock
      ),
      suite("bufferSliding")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber <- ZStream
                       .repeatZIO(ZIO.sleep(1.millis).as(1))
                       .bufferSliding(2)
                       .take(1)
                       .runCollect
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("bufferUnbounded")(
        test("ends before its source in an uninterruptible region") {
          for {
            fiber <- ZStream
                       .repeatZIO(ZIO.sleep(1.millis).as(1))
                       .bufferUnbounded
                       .take(1)
                       .runCollect
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Chunk(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("toQueue")(
        test("closes its scope before its source ends in an uninterruptible region") {
          for {
            fiber  <- ZIO.scoped(ZStream.repeat(1).toQueue(2).flatMap(_.take)).uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Take.single(1)))
        } @@ TestAspect.withLiveClock,
        test("gives its elements while the finalizer of its source runs") {
          for {
            closing <- Promise.make[Nothing, Unit]
            taken   <- Promise.make[Nothing, Take[Nothing, Int]]
            source   = (ZStream(1) ++ ZStream.never).ensuring(closing.succeed(()) *> taken.await)
            _ <- ZIO.scoped {
                   for {
                     queue <- source.toQueue(2)
                     _     <- queue.size.repeatUntil(_ == 1)
                     _     <- (closing.await *> queue.take).intoPromise(taken).forkDaemon
                   } yield ()
                 }
            result <- taken.await
          } yield assertTrue(result == Take.single(1))
        },
        test("gives its elements while the finalizer of its source runs in an uninterruptible region") {
          for {
            closing <- Promise.make[Nothing, Unit]
            taken   <- Promise.make[Nothing, Take[Nothing, Int]]
            source   = ZStream.repeat(1).ensuring(closing.succeed(()) *> taken.await)
            scoped = ZIO.scoped {
                       for {
                         queue <- source.toQueue(1)
                         _     <- queue.size.repeatUntil(_ == 2)
                         _     <- (closing.await *> queue.take).intoPromise(taken).forkDaemon
                       } yield ()
                     }
            fiber  <- scoped.uninterruptible.forkDaemon
            _      <- fiber.join.timeout(30.seconds)
            result <- taken.await.timeout(30.seconds)
          } yield assertTrue(result == Some(Take.single(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("toQueueDropping")(
        test("closes its scope before its source ends in an uninterruptible region") {
          for {
            fiber <- ZIO
                       .scoped(ZStream.repeatZIO(ZIO.sleep(1.millis).as(1)).toQueueDropping(2).flatMap(_.take))
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Take.single(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("toQueueOfElements")(
        test("closes its scope before its source ends in an uninterruptible region") {
          for {
            fiber  <- ZIO.scoped(ZStream.repeat(1).toQueueOfElements(2).flatMap(_.take)).uninterruptible.forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Exit.succeed(1)))
        } @@ TestAspect.withLiveClock,
        test("closes its scope before the end of its source is read in an uninterruptible region") {
          for {
            fiber <- ZIO
                       .scoped(ZStream(1).toQueueOfElements(1).flatMap(_.size.repeatUntil(_ == 2)))
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(2))
        } @@ TestAspect.withLiveClock
      ),
      suite("toQueueSliding")(
        test("closes its scope before its source ends in an uninterruptible region") {
          for {
            fiber <- ZIO
                       .scoped(ZStream.repeatZIO(ZIO.sleep(1.millis).as(1)).toQueueSliding(2).flatMap(_.take))
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Take.single(1)))
        } @@ TestAspect.withLiveClock
      ),
      suite("toQueueUnbounded")(
        test("closes its scope before its source ends in an uninterruptible region") {
          for {
            fiber <- ZIO
                       .scoped(ZStream.repeatZIO(ZIO.sleep(1.millis).as(1)).toQueueUnbounded.flatMap(_.take))
                       .uninterruptible
                       .forkDaemon
            result <- fiber.join.timeout(30.seconds)
          } yield assertTrue(result == Some(Take.single(1)))
        } @@ TestAspect.withLiveClock
      )
    )
}
