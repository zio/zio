package zio

import zio.test._

object CachedSpec extends ZIOBaseSpec {
  def spec = suite("CachedSpec")(
    test("manual") {
      for {
        ref    <- Ref.make(0)
        cached <- Cached.manual(ref.get)
        value1 <- cached.get
        value2 <- ref.set(1) *> cached.refresh *> cached.get
      } yield assertTrue(value1 == 0) && assertTrue(value2 == 1)
    },
    test("auto") {
      for {
        ref    <- Ref.make(0)
        cached <- Cached.auto(ref.get, Schedule.spaced(1.second))
        value1 <- cached.get
        value2 <- ref.set(1) *> TestClock.adjust(10.seconds) *> cached.get
      } yield assertTrue(value1 == 0) && assertTrue(value2 == 1)
    },
    test("failed refresh doesn't affect cached value") {
      for {
        ref    <- Ref.make[Either[String, Int]](Right(0))
        cached <- Cached.auto(ref.get.absolve, Schedule.spaced(1.second))
        value1 <- cached.get
        value2 <- ref.set(Left("Uh oh!")) *> TestClock.adjust(10.seconds) *> cached.get
      } yield assertTrue(value1 == 0) && assertTrue(value2 == 0)
    },
    suite("resources")(
      test("are released when a refresh replaces the value") {
        for {
          log    <- Log.make
          events <- ZIO.scoped(Cached.manual(log.acquire).flatMap(_.refresh.repeatN(1)) *> log.events)
          all    <- log.events
        } yield assertTrue(
          events == Chunk("acquire 1", "acquire 2", "release 1", "acquire 3", "release 2"),
          all == events :+ "release 3"
        )
      },
      test("are kept when a refresh fails, except the ones that it acquired") {
        for {
          log     <- Log.make
          failing <- Ref.make(false)
          acquire  = log.acquire <* ZIO.fail("Uh oh!").whenZIO(failing.get)
          cached  <- Cached.manual(acquire)
          exit    <- failing.set(true) *> cached.refresh.exit
          value   <- cached.get
          events  <- log.events
        } yield assertTrue(
          exit == Exit.fail("Uh oh!"),
          value == 1,
          events == Chunk("acquire 1", "acquire 2", "release 2")
        )
      },
      test("are released when the first acquisition fails") {
        for {
          log    <- Log.make
          cached <- Cached.manual(log.acquire *> ZIO.fail("Uh oh!"))
          exit   <- cached.get.exit
          events <- log.events
        } yield assertTrue(exit == Exit.fail("Uh oh!"), events == Chunk("acquire 1", "release 1"))
      },
      test("are released when a refresh is interrupted") {
        for {
          log     <- Log.make
          started <- Promise.make[Nothing, Unit]
          resume  <- Promise.make[Nothing, Unit]
          waiting <- Ref.make(false)
          acquire  = log.acquire <* (started.succeed(()) *> resume.await).whenZIO(waiting.get)
          value <- ZIO.scoped {
                     for {
                       cached <- Cached.manual(acquire)
                       _      <- waiting.set(true)
                       fiber  <- cached.refresh.fork
                       _      <- started.await
                       _      <- fiber.interruptFork
                       _      <- resume.succeed(())
                       _      <- fiber.await
                       value  <- cached.get
                     } yield value
                   }
          events <- log.events
        } yield assertTrue(value == 2, events == Chunk("acquire 1", "acquire 2", "release 1", "release 2"))
      },
      test("are released after the ones that were acquired after the cache") {
        for {
          log <- Log.make
          _ <- ZIO.scoped {
                 for {
                   cached <- Cached.manual(log.acquire)
                   _      <- ZIO.addFinalizer(log.add("release user"))
                   _      <- cached.refresh
                 } yield ()
               }
          events <- log.events
        } yield assertTrue(events == Chunk("acquire 1", "acquire 2", "release 1", "release user", "release 2"))
      },
      test("are released at once by a refresh after the scope has closed") {
        for {
          log    <- Log.make
          cached <- ZIO.scoped(Cached.manual(log.acquire))
          _      <- cached.refresh
          events <- log.events
        } yield assertTrue(events == Chunk("acquire 1", "release 1", "acquire 2", "release 2"))
      }
    )
  )

  /**
   * Numbers the resources that it acquires, and records their acquisitions and
   * releases.
   */
  final class Log(ids: Ref[Int], ref: Ref[Chunk[String]]) {
    val events: UIO[Chunk[String]] = ref.get

    def add(event: String): UIO[Unit] = ref.update(_ :+ event)

    val acquire: ZIO[Scope, Nothing, Int] =
      ZIO.acquireRelease(ids.updateAndGet(_ + 1).tap(id => add(s"acquire $id")))(id => add(s"release $id"))
  }

  object Log {
    val make: UIO[Log] = Ref.make(0).zipWith(Ref.make(Chunk.empty[String]))(new Log(_, _))
  }
}
