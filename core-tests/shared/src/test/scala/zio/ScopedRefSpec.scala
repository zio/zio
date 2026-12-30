package zio

import zio.test._

object ScopedRefSpec extends ZIOBaseSpec {
  case class Counter(ref: Ref[(Int, Int)]) {
    def incrementAcquire: UIO[Int] = ref.modify { case (l, r) => (l + 1) -> ((l + 1, r)) }
    def incrementRelease: UIO[Int] = ref.modify { case (l, r) => (r + 1) -> ((l, r + 1)) }

    def acquired: UIO[Int] = ref.get.map(_._1)

    def released: UIO[Int] = ref.get.map(_._2)

    def acquire: ZIO[Scope, Nothing, Int] =
      ZIO.uninterruptible(incrementAcquire *> ZIO.addFinalizer(incrementRelease) *> acquired)
  }
  object Counter {
    def make: UIO[Counter] = Ref.make((0, 0)).map(Counter(_))
  }

  def spec = suite("ScopedRefSpec")(
    suite("setting") {
      test("single set") {
        for {
          counter <- Counter.make
          ref     <- ScopedRef.make(0)
          _       <- ref.set(counter.acquire)
          value   <- ref.get
        } yield assertTrue(value == 1)
      } +
        test("dual set") {
          for {
            counter <- Counter.make
            ref     <- ScopedRef.make(0)
            _       <- ref.set(counter.acquire) *> ref.set(counter.acquire)
            value   <- ref.get
          } yield assertTrue(value == 2)
        }
    } +
      suite("releasing") {
        test("release on swap") {
          for {
            counter <- Counter.make
            ref     <- ScopedRef.make(0)
            _       <- ref.set(counter.acquire) *> ref.set(counter.acquire)
            acquire <- counter.acquired
            release <- counter.released
          } yield assertTrue(acquire == 2 && release == 1)
        } +
          test("double release on double swap") {
            for {
              counter <- Counter.make
              ref     <- ScopedRef.make(0)
              _       <- ref.set(counter.acquire) *> ref.set(counter.acquire) *> ref.set(counter.acquire)
              acquire <- counter.acquired
              release <- counter.released
            } yield assertTrue(acquire == 3 && release == 2)
          } +
          test("full release") {
            for {
              counter <- Counter.make
              _ <- ZIO.scoped(
                     ScopedRef
                       .make(0)
                       .flatMap(ref => ref.set(counter.acquire) *> ref.set(counter.acquire) *> ref.set(counter.acquire))
                   )
              acquire <- counter.acquired
              release <- counter.released
            } yield assertTrue(acquire == 3 && release == 3)
          } +
          test("eager release") {
            for {
              ref <- Ref.make(0)
              acquire = ZIO.acquireRelease {
                          ref.modify(n => if (n == 0) (ZIO.unit, 1) else (ZIO.dieMessage("die"), n)).flatten
                        } { _ =>
                          ref.update(_ - 1)
                        }
              scopedRef <- ScopedRef.fromAcquire(acquire)
              _         <- scopedRef.set(acquire)
            } yield assertCompletes
          }
      } +
      suite("closed scope")(
        test("a set that starts after the scope has closed releases its value") {
          for {
            counter <- Counter.make
            ref     <- ZIO.scoped(ScopedRef.fromAcquire(counter.acquire))
            _       <- ref.set(counter.acquire)
            acquire <- counter.acquired
            release <- counter.released
          } yield assertTrue(acquire == 2, release == 2)
        },
        test("a set that is running when the scope closes releases its value") {
          for {
            counter <- Counter.make
            started <- Promise.make[Nothing, Unit]
            resume  <- Promise.make[Nothing, Unit]
            fiber <- ZIO.scoped {
                       for {
                         ref   <- ScopedRef.fromAcquire(counter.acquire)
                         fiber <- ref.set(started.succeed(()) *> resume.await *> counter.acquire).forkDaemon
                         _     <- started.await
                       } yield fiber
                     }
            _       <- resume.succeed(())
            _       <- fiber.join
            acquire <- counter.acquired
            release <- counter.released
          } yield assertTrue(acquire == 2, release == 2)
        },
        test("a set that is running when the scope closes releases its resources in reverse order") {
          for {
            events  <- Ref.make(Chunk.empty[String])
            started <- Promise.make[Nothing, Unit]
            resume  <- Promise.make[Nothing, Unit]
            acquire = ZIO.addFinalizer(events.update(_ :+ "close pool")) *>
                        started.succeed(()) *> resume.await *>
                        events.update(_ :+ "open connection") *>
                        ZIO.addFinalizer(events.update(_ :+ "close connection")).unit
            fiber  <- ZIO.scoped(ScopedRef.make(()).flatMap(_.set(acquire).forkDaemon <* started.await))
            _      <- resume.succeed(())
            _      <- fiber.join
            events <- events.get
          } yield assertTrue(events == Chunk("open connection", "close connection", "close pool"))
        },
        test("a value is released after the resources that were acquired after the reference") {
          for {
            events <- Ref.make(Chunk.empty[String])
            _ <- ZIO.scoped {
                   for {
                     ref <- ScopedRef.make(())
                     _   <- ZIO.addFinalizer(events.update(_ :+ "release user"))
                     _   <- ref.set(ZIO.addFinalizer(events.update(_ :+ "release value")).unit)
                   } yield ()
                 }
            events <- events.get
          } yield assertTrue(events == Chunk("release user", "release value"))
        },
        test("a failed fromAcquire releases what it acquired, with its failure") {
          for {
            exits  <- Ref.make(List.empty[Exit[Any, Any]])
            acquire = ZIO.addFinalizerExit(exit => exits.update(exit :: _)) *> ZIO.fail("boom")
            result <- ScopedRef.fromAcquire[Scope, String, Int](acquire).exit
            exits  <- exits.get
          } yield assertTrue(result == Exit.fail("boom"), exits == List(Exit.fail("boom")))
        },
        test("a failed fromAcquire leaves no finalizer in the scope") {
          for {
            scope  <- Scope.make
            result <- scope.extend[Any](ScopedRef.fromAcquire(ZIO.fail("boom"))).exit
          } yield assertTrue(result == Exit.fail("boom"), scope.size == 0)
        },
        test("a fromAcquire that is interrupted during its acquisition releases the value") {
          for {
            counter <- Counter.make
            started <- Promise.make[Nothing, Unit]
            resume  <- Promise.make[Nothing, Unit]
            acquire  = ZIO.uninterruptible(counter.acquire <* started.succeed(()) <* resume.await)
            fiber   <- ZIO.scoped(ScopedRef.fromAcquire(acquire)).fork
            _       <- started.await
            _       <- fiber.interruptFork
            _       <- resume.succeed(())
            _       <- fiber.await
            acquire <- counter.acquired
            release <- counter.released
          } yield assertTrue(acquire == 1, release == 1)
        },
        test("the finalizers of the value receive the exit of the scope") {
          for {
            exits <- Ref.make(List.empty[Exit[Any, Any]])
            scope <- Scope.make
            _     <- scope.extend[Any](ScopedRef.fromAcquire(ZIO.addFinalizerExit(exit => exits.update(exit :: _))))
            _     <- scope.close(Exit.fail("boom"))
            exits <- exits.get
          } yield assertTrue(exits == List(Exit.fail("boom")))
        }
      ) +
      suite("failed set")(
        test("get does not return the released old value after a failed set") {
          for {
            counter <- Counter.make
            ref     <- ScopedRef.fromAcquire(counter.acquire)
            result  <- ref.set(ZIO.fail("boom")).either
            release <- counter.released
            exit    <- ref.get.exit
          } yield assertTrue(
            result == Left("boom"),
            release == 1,
            exit.causeOption.flatMap(_.dieOption).exists(_.isInstanceOf[IllegalStateException]),
            exit.causeOption.flatMap(_.dieOption).map(_.getCause).contains(FiberFailure(Cause.fail("boom")))
          )
        },
        test("a successful set after a failed set gives get a value again") {
          for {
            counter <- Counter.make
            ref     <- ScopedRef.fromAcquire(counter.acquire)
            _       <- ref.set(ZIO.fail("boom")).ignore
            _       <- ref.set(counter.acquire)
            value   <- ref.get
          } yield assertTrue(value == 2)
        },
        test("closing the scope after a failed set releases each value once") {
          for {
            counter <- Counter.make
            _ <- ZIO.scoped {
                   ScopedRef.fromAcquire(counter.acquire).flatMap(_.set(counter.acquire *> ZIO.fail("boom")).ignore)
                 }
            acquire <- counter.acquired
            release <- counter.released
          } yield assertTrue(acquire == 2 && release == 2)
        },
        test("a failed set whose finalizer dies keeps the error") {
          val defect = new RuntimeException("finalizer")
          for {
            ref   <- ScopedRef.make(1)
            cause <- ref.set(ZIO.addFinalizer(ZIO.die(defect)) *> ZIO.fail("boom")).sandbox.flip
          } yield assertTrue(cause.failures == List("boom"), cause.defects == List(defect))
        },
        test("a failed set whose finalizer dies does not leave the released old value") {
          for {
            ref  <- ScopedRef.make(1)
            _    <- ref.set(ZIO.addFinalizer(ZIO.dieMessage("finalizer")) *> ZIO.fail("boom")).exit
            exit <- ref.get.exit
          } yield assertTrue(exit.isFailure)
        },
        test("the finalizers of a failed set receive its failure") {
          for {
            received <- Ref.make[Option[Exit[Any, Any]]](None)
            ref      <- ScopedRef.make(1)
            _        <- ref.set(ZIO.addFinalizerExit(exit => received.set(Some(exit))) *> ZIO.fail("boom")).ignore
            exit     <- received.get
          } yield assertTrue(exit == Some(Exit.fail("boom")))
        },
        test("get returns the new value after a set that was interrupted during its acquisition") {
          for {
            counter <- Counter.make
            ref     <- ScopedRef.fromAcquire(counter.acquire)
            started <- Promise.make[Nothing, Unit]
            resume  <- Promise.make[Nothing, Unit]
            fiber   <- ref.set(started.succeed(()) *> resume.await *> counter.acquire).fork
            _       <- started.await
            _       <- fiber.interruptFork
            _       <- Live.live(ZIO.sleep(100.millis))
            _       <- resume.succeed(())
            _       <- fiber.await
            value   <- ref.get
            release <- counter.released
          } yield assertTrue(value == 2, release == 1)
        },
        test("concurrent sets run one after another") {
          for {
            counter <- Counter.make
            ref     <- ScopedRef.fromAcquire(counter.acquire)
            _       <- ZIO.foreachParDiscard(1 to 20)(_ => ref.set(counter.acquire <* ZIO.yieldNow))
            acquire <- counter.acquired
            release <- counter.released
          } yield assertTrue(acquire == 21 && release == 20)
        }
      )
  )
}
