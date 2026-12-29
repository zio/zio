package zio

import zio.test._
import zio.test.Assertion._
import zio.test.TestAspect._

object HubSpec extends ZIOBaseSpec {

  val smallInt: Gen[Any, Int] =
    Gen.small(Gen.const(_), 1)

  def spec = suite("HubSpec")(
    suite("sequential publishers and subscribers")(
      test("with one publisher and one subscriber") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.bounded[Int](n)
            subscriber <- ZIO.scoped {
                            hub.subscribe.flatMap { subscription =>
                              promise1.succeed(()) *> promise2.await *> ZIO.foreach(as.take(n))(_ => subscription.take)
                            }
                          }.fork
            _      <- promise1.await
            _      <- ZIO.foreach(as.take(n))(hub.publish)
            _      <- promise2.succeed(())
            values <- subscriber.join
          } yield assert(values)(equalTo(as.take(n)))
        }
      },
      test("with one publisher and two subscribers") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            promise3 <- Promise.make[Nothing, Unit]
            hub      <- Hub.bounded[Int](n)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe
                  .flatMap(subscription =>
                    promise1.succeed(()) *> promise3.await *> ZIO.foreach(as.take(n))(_ => subscription.take)
                  )
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe
                  .flatMap(subscription =>
                    promise2.succeed(()) *> promise3.await *> ZIO.foreach(as.take(n))(_ => subscription.take)
                  )
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as.take(n))(hub.publish)
            _       <- promise3.succeed(())
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1)(equalTo(as.take(n))) &&
            assert(values2)(equalTo(as.take(n)))
        }
      }
    ),
    suite("concurrent publishers and subscribers")(
      test("one to one") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise <- Promise.make[Nothing, Unit]
            hub     <- Hub.bounded[Int](n)
            subscriber <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            _      <- promise.await
            _      <- ZIO.foreach(as.take(n))(hub.publish).fork
            values <- subscriber.join
          } yield assert(values)(equalTo(as.take(n)))
        }
      },
      test("one to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.bounded[Int](n)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as.take(n))(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1)(equalTo(as.take(n))) &&
            assert(values2)(equalTo(as.take(n)))
        }
      },
      test("many to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.bounded[Int](n * 2)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach((as ::: as).take(n * 2))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach((as ::: as).take(n * 2))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as.take(n))(hub.publish).fork
            _       <- ZIO.foreach(as.take(n).map(-_))(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1.filter(_ > 0))(equalTo(as.take(n))) &&
            assert(values1.filter(_ < 0))(equalTo(as.take(n).map(-_))) &&
            assert(values2.filter(_ > 0))(equalTo(as.take(n))) &&
            assert(values2.filter(_ < 0))(equalTo(as.take(n).map(-_)))
        }
      }
    ),
    suite("back pressure")(
      test("one to one") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise <- Promise.make[Nothing, Unit]
            hub     <- Hub.bounded[Int](n)
            subscriber <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise.succeed(()) *> ZIO.foreach(as)(_ => subscription.take)
                }
              }.fork
            _      <- promise.await
            _      <- ZIO.foreach(as)(hub.publish).fork
            values <- subscriber.join
          } yield assert(values)(equalTo(as))
        }
      },
      test("one to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.bounded[Int](n)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach(as)(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach(as)(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as)(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1)(equalTo(as)) &&
            assert(values2)(equalTo(as))
        }
      },
      test("many to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.bounded[Int](n * 2)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach((as ::: as))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach((as ::: as))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as)(hub.publish).fork
            _       <- ZIO.foreach(as.map(-_))(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1.filter(_ > 0))(equalTo(as)) &&
            assert(values1.filter(_ < 0))(equalTo(as.map(-_))) &&
            assert(values2.filter(_ > 0))(equalTo(as)) &&
            assert(values2.filter(_ < 0))(equalTo(as.map(-_)))
        }
      }
    ),
    suite("dropping")(
      test("one to one") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise <- Promise.make[Nothing, Unit]
            hub     <- Hub.dropping[Int](n)
            subscriber <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            _      <- promise.await
            _      <- ZIO.foreach(as)(hub.publish).fork
            values <- subscriber.join
          } yield assert(values)(equalTo(as.take(n)))
        }
      },
      test("one to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.dropping[Int](n)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as)(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1)(equalTo(as.take(n))) &&
            assert(values2)(equalTo(as.take(n)))
        }
      },
      test("many to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.dropping[Int](n * 2)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach((as ::: as).take(n * 2))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach((as ::: as).take(n * 2))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as)(hub.publish).fork
            _       <- ZIO.foreach(as.map(-_))(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(as)(startsWith(values1.filter(_ > 0))) &&
            assert(as.map(-_))(startsWith(values1.filter(_ < 0))) &&
            assert(as)(startsWith(values2.filter(_ > 0))) &&
            assert(as.map(-_))(startsWith(values2.filter(_ < 0)))
        }
      }
    ),
    suite("sliding")(
      test("one to one") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise <- Promise.make[Nothing, Unit]
            hub     <- Hub.sliding[Int](n)
            subscriber <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            _         <- promise.await
            publisher <- ZIO.foreach(as.sorted)(hub.publish).fork
            _         <- publisher.join
            values    <- subscriber.join
          } yield assert(values)(isSorted)
        }
      },
      test("one to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.sliding[Int](n)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach(as.take(n))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as.sorted)(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1)(isSorted) &&
            assert(values2)(isSorted)
        }
      },
      test("many to many") {
        check(smallInt, Gen.listOf(smallInt)) { (n, as) =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.sliding[Int](n * 2)
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach((as ::: as).take(n * 2))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach((as ::: as).take(n * 2))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as.sorted)(hub.publish).fork
            _       <- ZIO.foreach(as.map(-_).sorted)(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1.filter(_ > 0))(isSorted) &&
            assert(values1.filter(_ < 0))(isSorted) &&
            assert(values2.filter(_ > 0))(isSorted) &&
            assert(values2.filter(_ < 0))(isSorted)
        }
      }
    ),
    suite("unbounded")(
      test("one to one") {
        check(Gen.listOf(smallInt)) { as =>
          for {
            promise <- Promise.make[Nothing, Unit]
            hub     <- Hub.unbounded[Int]
            subscriber <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise.succeed(()) *> ZIO.foreach(as)(_ => subscription.take)
                }
              }.fork
            _      <- promise.await
            _      <- ZIO.foreach(as)(hub.publish).fork
            values <- subscriber.join
          } yield assert(values)(equalTo(as))
        }
      },
      test("one to many") {
        check(Gen.listOf(smallInt)) { as =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.unbounded[Int]
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach(as)(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach(as)(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as)(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1)(equalTo(as)) &&
            assert(values2)(equalTo(as))
        }
      },
      test("many to many") {
        check(Gen.listOf(smallInt)) { as =>
          for {
            promise1 <- Promise.make[Nothing, Unit]
            promise2 <- Promise.make[Nothing, Unit]
            hub      <- Hub.unbounded[Int]
            subscriber1 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise1.succeed(()) *> ZIO.foreach((as ::: as))(_ => subscription.take)
                }
              }.fork
            subscriber2 <-
              ZIO.scoped {
                hub.subscribe.flatMap { subscription =>
                  promise2.succeed(()) *> ZIO.foreach((as ::: as))(_ => subscription.take)
                }
              }.fork
            _       <- promise1.await
            _       <- promise2.await
            _       <- ZIO.foreach(as)(hub.publish).fork
            _       <- ZIO.foreach(as.map(-_))(hub.publish).fork
            values1 <- subscriber1.join
            values2 <- subscriber2.join
          } yield assert(values1.filter(_ > 0))(equalTo(as)) &&
            assert(values1.filter(_ < 0))(equalTo(as.map(-_))) &&
            assert(values2.filter(_ > 0))(equalTo(as)) &&
            assert(values2.filter(_ < 0))(equalTo(as.map(-_)))
        }
      }
    ),
    suite("sliding")(
      test("a subscriber that waits is woken when several publishers slide the hub") {
        val last = -1
        val round =
          ZIO.scoped {
            for {
              hub        <- Hub.sliding[Int](1)
              _          <- hub.subscribe // never takes, so that the publishers have to slide
              subscriber <- hub.subscribe
              fiber      <- subscriber.take.repeatUntil(_ == last).fork
              _          <- ZIO.foreachParDiscard(1 to 4)(_ => ZIO.foreachDiscard(1 to 100)(hub.publish(_)))
              _          <- hub.publish(last)
              _          <- fiber.join
            } yield ()
          }
        round.repeatN(1999).as(assertCompletes)
      } @@ exceptJS @@ timeout(30.seconds) @@ withLiveClock
    ),
    suite("subscribers that wait")(
      test("a take ends when its subscription is shut down during a publish") {
        val round =
          ZIO.scoped {
            for {
              hub        <- Hub.bounded[Int](2)
              subscriber <- hub.subscribe
              fiber      <- subscriber.take.fork
              _          <- subscriber.shutdown.zipPar(hub.publish(1))
              _          <- fiber.await
            } yield ()
          }
        round.repeatN(4999).as(assertCompletes)
      } @@ exceptJS @@ timeout(30.seconds) @@ withLiveClock,
      test("a take ends when its subscription is shut down while another take of it is interrupted") {
        val round =
          ZIO.scoped {
            for {
              hub         <- Hub.bounded[Int](2)
              subscriber  <- hub.subscribe
              interrupted <- subscriber.take.fork
              waiting     <- subscriber.take.fork
              _           <- interrupted.interrupt.zipPar(subscriber.shutdown)
              _           <- waiting.await
            } yield ()
          }
        round.repeatN(19999).as(assertCompletes)
      } @@ exceptJS @@ timeout(30.seconds) @@ withLiveClock,
      test("a take is woken after another take of the same subscription is interrupted during a publish") {
        val round =
          ZIO.scoped {
            for {
              hub         <- Hub.bounded[Int](16)
              subscriber  <- hub.subscribe
              interrupted <- subscriber.take.fork
              waiting     <- subscriber.take.fork
              _           <- interrupted.interrupt.zipPar(hub.publish(1))
              _           <- hub.publish(2)
              _           <- waiting.join
            } yield ()
          }
        round.repeatN(4999).as(assertCompletes)
      } @@ exceptJS @@ timeout(30.seconds) @@ withLiveClock,
      test("a take gets the value that is published while another take of the same subscription is interrupted") {
        val round =
          ZIO.scoped {
            for {
              hub         <- Hub.bounded[Int](16)
              subscriber  <- hub.subscribe
              interrupted <- subscriber.take.fork
              waiting     <- subscriber.take.fork
              _           <- interrupted.interrupt.zipPar(hub.publish(1))
              // The interrupted take can have received the value. If it didn't, the other one must get it.
              unread <- subscriber.size
              _      <- waiting.join.when(unread > 0)
            } yield ()
          }
        round.repeatN(4999).as(assertCompletes)
      } @@ exceptJS @@ timeout(30.seconds) @@ withLiveClock
    ),
    suite("interruption")(
      test("a take that waits can be interrupted, and the next item is still delivered") {
        ZIO.scoped {
          for {
            hub          <- Hub.unbounded[Int]
            subscription <- hub.subscribe
            fiber        <- subscription.take.fork
            _            <- fiber.status.repeatUntil(_.isSuspended)
            _            <- fiber.interrupt
            _            <- hub.publish(1)
            item         <- subscription.take
          } yield assertTrue(item == 1)
        }
      } @@ timeout(30.seconds) @@ withLiveClock,
      test("a take interrupted after an item is published to it keeps the item") {
        takeInterrupted(publishFirst = true)
      },
      test("a take interrupted before an item is published to it keeps the item") {
        takeInterrupted(publishFirst = false)
      },
      test("a take interrupted while an item is published keeps the item") {
        ZIO.scoped {
          for {
            hub          <- Hub.unbounded[String]
            subscription <- hub.subscribe
            started      <- Promise.make[Nothing, Unit]
            taken        <- Ref.make(Option.empty[String])
            fiber <- ZIO.uninterruptibleMask { restore =>
                       started.succeed(()) *> restore(subscription.take).flatMap(a => taken.set(Some(a)))
                     }.forkDaemon
            _         <- (started.await *> fiber.interrupt) <&> hub.publish("a")
            tookItem  <- taken.get
            leftItems <- subscription.takeAll
          } yield assertTrue(tookItem.toList ++ leftItems == List("a"))
        }
      } @@ TestAspect.jvm(TestAspect.nonFlaky(100000))
    )
  )

  /**
   * Suspends a subscriber in `take`, then publishes an item and interrupts the
   * subscriber, in the given order, before the subscriber resumes. The item is
   * either returned by `take` or still in the subscription.
   */
  def takeInterrupted(publishFirst: Boolean): ZIO[Any, Nothing, TestResult] =
    ZIO.scoped {
      for {
        executor     <- ZIO.succeed(new ManualExecutor)
        hub          <- Hub.unbounded[String]
        subscription <- hub.subscribe
        taken        <- Ref.make(Option.empty[String])
        fiber <- ZIO.uninterruptibleMask { restore =>
                   restore(subscription.take).flatMap(a => taken.set(Some(a)))
                 }.onExecutor(executor).fork
        _       <- executor.submitted.await
        _       <- ZIO.succeed(executor.runAll())
        waiting <- fiber.status.map(_.isSuspended)
        _ <- if (publishFirst) hub.publish("a") *> fiber.interruptFork
             else fiber.interruptFork *> hub.publish("a")
        _         <- ZIO.succeed(executor.runAll())
        _         <- fiber.await
        tookItem  <- taken.get
        leftItems <- subscription.takeAll
      } yield assertTrue(waiting, tookItem.toList ++ leftItems == List("a"))
    }

  /**
   * An executor that runs the tasks submitted to it only when `runAll` is
   * called, on the calling thread.
   */
  final class ManualExecutor extends Executor {
    private val tasks = new java.util.concurrent.ConcurrentLinkedQueue[Runnable]()

    val submitted: Promise[Nothing, Unit] = Promise.unsafe.make[Nothing, Unit](FiberId.None)(Unsafe)

    def metrics(implicit unsafe: Unsafe): Option[zio.internal.ExecutionMetrics] = None

    def submit(runnable: Runnable)(implicit unsafe: Unsafe): Boolean = {
      tasks.add(runnable)
      submitted.unsafe.done(Exit.unit)
      true
    }

    def runAll(): Unit = {
      var task = tasks.poll()
      while (task ne null) {
        task.run()
        task = tasks.poll()
      }
    }
  }
}
