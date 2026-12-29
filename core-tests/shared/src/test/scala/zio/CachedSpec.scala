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
    test("concurrent refreshes run one after another") {
      for {
        running    <- Ref.make(0)
        maxRunning <- Ref.make(0)
        acquire = for {
                    n <- running.updateAndGet(_ + 1)
                    _ <- maxRunning.update(_.max(n))
                    _ <- ZIO.yieldNow
                    _ <- running.update(_ - 1)
                  } yield ()
        cached <- Cached.manual(acquire)
        _      <- ZIO.foreachParDiscard(1 to 20)(_ => cached.refresh)
        max    <- maxRunning.get
      } yield assertTrue(max == 1)
    },
    test("get fails with the error of the first acquisition when a finalizer of that acquisition dies") {
      val defect = new RuntimeException("finalizer")
      for {
        cached <- Cached.manual(ZIO.addFinalizer(ZIO.die(defect)) *> ZIO.fail("Uh oh!"))
        cause  <- cached.get.sandbox.flip
      } yield assertTrue(cause.failures == List("Uh oh!"), cause.defects == List(defect))
    },
    test("the finalizers of a failed acquisition receive its failure") {
      for {
        received <- Ref.make[Option[Exit[Any, Any]]](None)
        _        <- Cached.manual(ZIO.addFinalizerExit(exit => received.set(Some(exit))) *> ZIO.fail("Uh oh!"))
        exit     <- received.get
      } yield assertTrue(exit == Some(Exit.fail("Uh oh!")))
    },
    test("refresh dies when a finalizer of the previous value dies, and get returns the new value") {
      val defect = new RuntimeException("finalizer")
      for {
        counter <- Ref.make(0)
        acquire  = counter.updateAndGet(_ + 1).tap(n => ZIO.addFinalizer(ZIO.die(defect)).when(n == 1))
        cached  <- Cached.manual(acquire)
        exit    <- cached.refresh.exit
        value   <- cached.get
      } yield assertTrue(exit == Exit.die(defect), value == 2)
    },
    test("auto goes on refreshing after a finalizer of a replaced value has died") {
      for {
        counter <- Ref.make(0)
        acquire  = counter.updateAndGet(_ + 1).tap(n => ZIO.addFinalizer(ZIO.dieMessage("finalizer")).when(n == 1))
        cached  <- Cached.auto(acquire, Schedule.spaced(1.second))
        _       <- TestClock.adjust(3.seconds)
        value   <- cached.get
      } yield assertTrue(value == 4)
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
      test("are released when the creation of the cache is interrupted during the acquisition") {
        for {
          log     <- Log.make
          started <- Promise.make[Nothing, Unit]
          resume  <- Promise.make[Nothing, Unit]
          acquire  = ZIO.uninterruptible(log.acquire <* started.succeed(()) <* resume.await)
          fiber   <- ZIO.scoped(Cached.manual(acquire)).fork
          _       <- started.await
          _       <- fiber.interruptFork
          _       <- resume.succeed(())
          _       <- fiber.await
          events  <- log.events
        } yield assertTrue(events == Chunk("acquire 1", "release 1"))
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
      test("of one value are released in reverse order, also in a scope with parallel finalizers") {
        for {
          log <- Log.make
          acquire = ZIO.addFinalizer(log.add("close pool")) *>
                      ZIO.addFinalizer(ZIO.yieldNow.repeatN(10) *> log.add("close connection"))
          _      <- ZIO.scoped(ZIO.parallelFinalizers(Cached.manual(acquire)))
          events <- log.events
        } yield assertTrue(events == Chunk("close connection", "close pool"))
      },
      test("are released in reverse order when the scope closes during a refresh") {
        for {
          log     <- Log.make
          started <- Promise.make[Nothing, Unit]
          resume  <- Promise.make[Nothing, Unit]
          waiting <- Ref.make(false)
          acquire  = log.acquire *> (started.succeed(()) *> resume.await).whenZIO(waiting.get) *> log.acquire
          fiber <- ZIO.scoped {
                     for {
                       cached <- Cached.manual(acquire)
                       _      <- waiting.set(true)
                       fiber  <- cached.refresh.forkDaemon
                       _      <- started.await
                     } yield fiber
                   }
          _      <- resume.succeed(())
          _      <- fiber.join
          events <- log.events
        } yield assertTrue(
          events == Chunk(
            "acquire 1",
            "acquire 2",
            "acquire 3",
            "release 2",
            "release 1",
            "acquire 4",
            "release 4",
            "release 3"
          )
        )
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
