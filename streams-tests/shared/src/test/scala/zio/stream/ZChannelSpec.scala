package zio.stream

import zio._
import zio.test.Assertion._
import zio.test.TestAspect.{exceptJS, jvmOnly, nonFlaky, timeout}
import zio.test._
import zio.Clock.ClockLive

object ZChannelSpec extends ZIOBaseSpec {
  import ZIOTag._

  def spec = suite("ZChannelSpec")(
    suite("interpreter")(
      test("ZChannel.succeed") {
        for {
          tuple     <- ZChannel.succeed(1).runCollect
          (chunk, z) = tuple
        } yield assert(chunk)(equalTo(Chunk.empty)) && assert(z)(equalTo(1))
      },
      test("ZChannel.fail") {
        for {
          exit <- ZChannel.fail("Uh oh!").runCollect.exit
        } yield assert(exit)(fails(equalTo("Uh oh!")))
      },
      suite("ZChannel.fromZIO")(
        test("ZIO.unit produces unit") {
          for {
            res <- ZChannel.fromZIO(ZIO.unit).run
          } yield assert(res)(isUnit)
        },
        test("ZIO.unit loops are interruptible") {
          for {
            fiber <- ZChannel.fromZIO(ZIO.unit).repeated.runDrain.fork
            _     <- fiber.interrupt
          } yield assertCompletes
        },
        test("ZIO.unit flatMap") {
          val channel = ZChannel.fromZIO(ZIO.unit) *> ZChannel.write(1)
          for {
            res <- channel.runCollect
          } yield assert(res._1)(equalTo(Chunk(1)))
        }
      ),
      test("ZChannel.map") {
        for {
          tuple     <- ZChannel.succeed(1).map(_ + 1).runCollect
          (chunk, z) = tuple
        } yield assert(chunk)(equalTo(Chunk.empty)) && assert(z)(equalTo(2))
      },
      suite("ZChannel.writeChunk")(
        test("writes the elements in order, then ends with Unit") {
          ZIO
            .foreach(List(0, 1, 2, 5)) { size =>
              ZChannel.writeChunk(Chunk.fromIterable(1 to size)).runCollect
            }
            .map { results =>
              assertTrue(results == List(0, 1, 2, 5).map(size => (Chunk.fromIterable(1 to size), ())))
            }
        },
        test("continues with what follows once every element is written") {
          ZIO
            .foreach(List(0, 1, 3)) { size =>
              (ZChannel.writeChunk(Chunk.fromIterable(1 to size)) *> ZChannel.write(0) *> ZChannel.succeed(
                "done"
              )).runCollect
            }
            .map { results =>
              assertTrue(results == List(0, 1, 3).map(size => (Chunk.fromIterable(1 to size) :+ 0, "done")))
            }
        },
        test("writes the same elements each time it runs") {
          val channel = ZChannel.writeChunk(Chunk(1, 2, 3))
          for {
            first  <- channel.runCollect
            second <- channel.runCollect
          } yield assertTrue(first == second, first == ((Chunk(1, 2, 3), ())))
        },
        test("writes null elements") {
          ZChannel.writeChunk(Chunk[String](null, "a", null)).runCollect.map { case (chunk, _) =>
            assertTrue(chunk == Chunk[String](null, "a", null))
          }
        }
      ),
      suite("ZChannel#flatMap")(
        test("simple") {
          val conduit = for {
            x <- ZChannel.succeed(1)
            y <- ZChannel.succeed(x * 2)
            z <- ZChannel.succeed(x + y)
          } yield x + y + z
          for {
            tuple     <- conduit.runCollect
            (chunk, z) = tuple
          } yield assert(chunk)(equalTo(Chunk.empty)) && assert(z)(equalTo(6))
        },
        test("flatMap structure confusion") {
          assertZIO(
            (ZChannel
              .write(Chunk(1, 2))
              .concatMap(chunk => ZChannel.writeAll(chunk: _*))
              *> ZChannel.fail("hello")).runDrain.exit
          )(fails(equalTo("hello")))
        }
      ),
      suite("ZChannel#catchAll") {
        test("catchAll structure confusion") {
          assertZIO(
            ZChannel
              .write(8)
              .catchAll { _ =>
                ZChannel.write(0).concatMap(_ => ZChannel.fail("err0"))
              }
              .concatMap { _ =>
                ZChannel.fail("err1")
              }
              .runCollect
              .exit
          )(fails(equalTo("err1")))
        }
      },
      suite("ZChannel#ensuring")(
        test("a finalizer that dies fails the channel, which stops") {
          val boom = new RuntimeException("boom")
          (ZChannel.write(1).ensuring(ZIO.die(boom)) *> ZChannel.write(2)).runCollect.exit.map { exit =>
            assert(exit)(dies(equalTo(boom)))
          }
        },
        test("a finalizer that dies fails the channel read through mapOut") {
          val boom     = new RuntimeException("boom")
          val upstream = ZChannel.write(1).ensuring(ZIO.die(boom)) *> ZChannel.write(2)
          (upstream >>> ZChannel.identity[Nothing, Int, Any].mapOut(_ + 1)).runCollect.exit.map { exit =>
            assert(exit)(dies(equalTo(boom)))
          }
        },
        test("the other finalizers run after a finalizer that dies, which runs once") {
          val boom = new RuntimeException("boom")
          for {
            dyingRuns <- Ref.make(0)
            outerRan  <- Ref.make(false)
            exit <- (ZChannel.write(1).ensuring(dyingRuns.update(_ + 1) *> ZIO.die(boom)) *> ZChannel.write(2))
                      .ensuring(outerRan.set(true))
                      .runCollect
                      .exit
            runs <- dyingRuns.get
            ran  <- outerRan.get
          } yield assertTrue(exit.causeOption.map(_.defects) == Some(List(boom)), runs == 1, ran)
        },
        test("a finalizer that dies fails the channel read through concatMap") {
          val boom     = new RuntimeException("boom")
          val upstream = ZChannel.write(1).ensuring(ZIO.die(boom)) *> ZChannel.write(2)
          upstream.concatMap(ZChannel.write(_)).runCollect.exit.map { exit =>
            assert(exit)(dies(equalTo(boom)))
          }
        },
        test("a reader that recovers and reads again gets the failure of the finalizer again") {
          val boom                                                = new RuntimeException("boom")
          val upstream                                            = ZChannel.write(1).ensuring(ZIO.die(boom)) *> ZChannel.write(2)
          val reader: ZChannel[Any, Any, Int, Any, Any, Int, Any] = ZChannel.identity[Any, Int, Any]
          (upstream >>> reader.catchAllCause(_ => reader)).runCollect.exit.map { exit =>
            assertTrue(exit.causeOption.map(_.defects) == Some(List(boom)))
          }
        },
        test("a failure and a finalizer that dies are both in the cause") {
          val boom = new RuntimeException("boom")
          (ZChannel.fail("typed").ensuring(ZIO.die(boom)) *> ZChannel.write(2)).runCollect.exit.map { exit =>
            assertTrue(
              exit.causeOption.map(_.failures) == Some(List("typed")),
              exit.causeOption.map(_.defects) == Some(List(boom))
            )
          }
        },
        test("flatMap with a function that throws fails the channel, which runs its effect once") {
          val boom                                                  = new RuntimeException("boom")
          def fail: ZChannel[Any, Any, Any, Any, Nothing, Int, Any] = throw boom
          for {
            runs  <- Ref.make(0)
            exit  <- ZChannel.fromZIO(runs.update(_ + 1)).flatMap(_ => fail).runCollect.exit
            count <- runs.get
          } yield assertTrue(exit.causeOption.map(_.defects) == Some(List(boom)), count == 1)
        },
        test("catchAllCause recovers from a function that throws in flatMap") {
          val boom                                                  = new RuntimeException("boom")
          def fail: ZChannel[Any, Any, Any, Any, Nothing, Int, Any] = throw boom
          val channel                                               = ZChannel.fromZIO(ZIO.succeed(1)).flatMap(_ => fail)
          channel.catchAllCause(_ => ZChannel.write(3)).runCollect.map { case (result, _) =>
            assertTrue(result == Chunk(3))
          }
        },
        test("acquireReleaseOutWith whose acquire throws fails the channel") {
          val boom              = new RuntimeException("boom")
          def acquire: UIO[Int] = throw boom
          ZChannel.acquireReleaseOutWith(acquire)(_ => ZIO.unit).runCollect.exit.map { exit =>
            assertTrue(exit.causeOption.map(_.defects) == Some(List(boom)))
          }
        } @@ timeout(10.seconds),
        test("catchAllCause recovers from acquireReleaseOutWith whose acquire throws") {
          val boom              = new RuntimeException("boom")
          def acquire: UIO[Int] = throw boom
          val channel           = ZChannel.acquireReleaseOutWith(acquire)(_ => ZIO.unit)
          channel.catchAllCause(_ => ZChannel.write(3)).runCollect.map { case (result, _) =>
            assertTrue(result == Chunk(3))
          }
        } @@ timeout(10.seconds),
        test("a reader whose failure handler throws doesn't hang mapOutZIOPar") {
          val boom     = new RuntimeException("boom")
          val upstream = ZChannel.write(1).ensuring(ZIO.dieMessage("finalizer")) *> ZChannel.write(2)
          lazy val reader: ZChannel[Any, Any, Int, Any, Nothing, Int, Any] =
            ZChannel.readWithCause(
              (i: Int) => ZChannel.write(i) *> reader,
              (_: Cause[Any]) => throw boom,
              (_: Any) => ZChannel.unit
            )
          val parallel = ZChannel.identity[Nothing, Int, Any].mapOutZIOPar(2)(ZIO.succeed(_))
          (upstream >>> reader >>> parallel).runCollect.exit.map { exit =>
            assertTrue(exit.causeOption.map(_.defects) == Some(List(boom)))
          }
        } @@ timeout(10.seconds),
        test("a reader whose handlers all throw doesn't hang mapOutZIOPar") {
          val boom     = new RuntimeException("boom")
          val upstream = ZChannel.fromZIO(ZIO.unit) *> ZChannel.write(1)
          val reader: ZChannel[Any, Any, Int, Any, Nothing, Int, Any] =
            ZChannel.readWithCause(
              (_: Int) => throw new RuntimeException("element"),
              (_: Cause[Any]) => throw boom,
              (_: Any) => ZChannel.unit
            )
          val parallel = ZChannel.identity[Nothing, Int, Any].mapOutZIOPar(2)(ZIO.succeed(_))
          (upstream >>> reader >>> parallel).runCollect.exit.map { exit =>
            assertTrue(exit.causeOption.map(_.defects) == Some(List(boom)))
          }
        } @@ timeout(10.seconds),
        test("a nested concatMap stops at the first child whose finalizer dies") {
          val effect   = ZChannel.fromZIO(ZIO.unit)
          val upstream = ZChannel.write(1) *> effect *> ZChannel.write(2) *> effect *> ZChannel.write(3)
          for {
            closed <- Ref.make(Set.empty[Int])
            _ <- upstream
                   .concatMap(n => effect.ensuring(closed.update(_ + n) *> ZIO.dieMessage("boom")))
                   .concatMap((n: Int) => ZChannel.write(n))
                   .runCollect
                   .exit
            result <- closed.get
          } yield assertTrue(result == Set(1))
        },
        test("the environment is restored after a function given to ensuringWith throws") {
          val inner =
            ZChannel
              .fromZIO(ZIO.service[Int])
              .ensuringWith(_ => throw new RuntimeException("boom"))
              .provideEnvironment(ZEnvironment(100))
          inner
            .catchAllCause(_ => ZChannel.fromZIO(ZIO.service[Int]))
            .run
            .provideEnvironment(ZEnvironment(1))
            .map(result => assertTrue(result == 1))
        },
        test("prompt closure between continuations") {
          Ref.make(Chunk[String]()).flatMap { events =>
            (ZChannel
              .fromZIO(events.update(_ :+ "Acquire1"))
              .ensuring(events.update(_ :+ "Release11"))
              .ensuring(events.update(_ :+ "Release12")) *>
              ZChannel.fromZIO(events.update(_ :+ "Acquire2")).ensuring(events.update(_ :+ "Release2"))).runDrain *>
              events.get.map(assert(_)(equalTo(Chunk("Acquire1", "Release11", "Release12", "Acquire2", "Release2"))))
          }
        },
        test("last finalizers are deferred to the Scope") {
          Ref.make(Chunk[String]()).flatMap { events =>
            def event(label: String) = events.update(_ :+ label)
            val channel =
              (ZChannel.fromZIO(event("Acquire1")).ensuring(event("Release11")).ensuring(event("Release12")) *>
                ZChannel.fromZIO(event("Acquire2")).ensuring(event("Release2"))).ensuring(event("ReleaseOuter"))

            ZIO.scoped {
              channel.toPull.flatMap { pull =>
                pull.exit *> events.get
              }
            }.flatMap { eventsInScope =>
              events.get.map { eventsAfterScope =>
                assert(eventsInScope)(equalTo(Chunk("Acquire1", "Release11", "Release12", "Acquire2"))) &&
                assert(eventsAfterScope)(
                  equalTo(Chunk("Acquire1", "Release11", "Release12", "Acquire2", "Release2", "ReleaseOuter"))
                )
              }
            }
          }
        },
        test("mixture of concatMap and ensuring") {
          Ref.make(Chunk[String]()).flatMap { events =>
            case class First(i: Int)
            case class Second(i: First)

            val conduit = ZChannel
              .writeAll(1, 2, 3)
              .ensuring(events.update(_ :+ "Inner"))
              .concatMap(i => ZChannel.write(First(i)).ensuring(events.update(_ :+ "First write")))
              .ensuring(events.update(_ :+ "First concatMap"))
              .concatMap(j => ZChannel.write(Second(j)).ensuring(events.update(_ :+ "Second write")))
              .ensuring(events.update(_ :+ "Second concatMap"))

            conduit.runCollect.zip(events.get).map { case (elements, _, events) =>
              assert(events)(
                equalTo(
                  Chunk(
                    "Second write",
                    "First write",
                    "Second write",
                    "First write",
                    "Second write",
                    "First write",
                    "Inner",
                    "First concatMap",
                    "Second concatMap"
                  )
                )
              ) &&
              assert(elements)(
                equalTo(
                  Chunk(
                    Second(First(1)),
                    Second(First(2)),
                    Second(First(3))
                  )
                )
              )
            }

          }
        },
        test("finalizer ordering 2") {
          for {
            effects <- Ref.make(List[String]())
            push     = (i: String) => effects.update(i :: _)
            _ <- ZChannel
                   .writeAll(1, 2)
                   .mapOutZIO(n => push(s"pulled $n").as(n))
                   .concatMap(n =>
                     ZChannel
                       .write(n)
                       .ensuring(push(s"close $n"))
                   )
                   .runDrain
            result <- effects.get
          } yield assert(result.reverse)(
            equalTo(
              List(
                "pulled 1",
                "close 1",
                "pulled 2",
                "close 2"
              )
            )
          )
        },
        test("ensuring(ZIO.unit) does nothing") {
          ZChannel.unit
            .ensuring(ZIO.unit)
            .run
            .as(assertCompletes)
        },
        test("ensuring(ZIO.unit) mixed with real finalizers") {
          Ref.make(0).flatMap { ref =>
            ZChannel.unit
              .ensuring(ref.update(_ + 1))
              .ensuring(ZIO.unit)
              .ensuring(ref.update(_ + 1))
              .runDrain *> ref.get.map(n => assert(n)(equalTo(2)))
          }
        },
        test("mixed unit and non-unit finalizers run correctly on interruption") {
          for {
            ref <- Ref.make(List.empty[String])
            channel = ZChannel.never
                        .ensuring(ref.update("A" :: _))
                        .ensuring(ZIO.unit)
                        .ensuring(ref.update("B" :: _))
                        .ensuring(ZIO.unit)
            fiber <- channel.runDrain.interruptible.forkDaemon.uninterruptible
            _     <- ClockLive.sleep(1.milli)
            _     <- fiber.interrupt
            res   <- ref.get
          } yield assert(res)(hasSameElements(List("A", "B")))
        } @@ TestAspect.flaky
      ),
      suite("ZChannel#mapOut")(
        test("simple") {
          for {
            tuple     <- ZChannel.writeAll(1, 2, 3).mapOut(_ + 1).runCollect
            (chunk, z) = tuple
          } yield assert(chunk)(equalTo(Chunk(2, 3, 4))) && assert(z)(isUnit)
        },
        test("mixed with flatMap") {
          ZChannel
            .write(1)
            .mapOut(_.toString)
            .flatMap(_ => ZChannel.write("x"))
            .runCollect
            .map(_._1)
            .map { result =>
              assert(result)(equalTo(Chunk("1", "x")))
            }
        },
        test("writes null elements") {
          for {
            tuple <- ZChannel.writeAll[String]("a", null, "b").mapOut(identity).runCollect
          } yield assertTrue(tuple._1 == Chunk("a", null, "b"))
        },
        test("dies when the function throws, and runs the finalizers") {
          val error = new RuntimeException("boom")
          for {
            finalized <- Ref.make(false)
            exit <- ZChannel
                      .writeAll(1, 2, 3)
                      .ensuring(finalized.set(true))
                      .mapOut(n => if (n == 2) throw error else n)
                      .runCollect
                      .exit
            isFinalized <- finalized.get
          } yield assert(exit)(dies(equalTo(error))) && assertTrue(isFinalized)
        },
        test("gives the same result when the same channel runs twice") {
          val channel = ZChannel.writeAll(1, 2, 3).mapOut(_ + 1)
          for {
            first  <- channel.runCollect
            second <- channel.runCollect
          } yield assertTrue(first == second, first._1 == Chunk(2, 3, 4))
        },
        test("reuses one continuation for every element it writes") {
          val reader = unwrapSuspend(ZChannel.identity[Nothing, Int, Any].mapOut(_ + 1))
          assertTrue(continuationAfter(reader, 1) eq continuationAfter(reader, 2))
        }
      ),
      suite("ZChannel.identity")(
        test("reuses one continuation for every element it writes") {
          val identity = ZChannel.identity[Nothing, Int, Any]
          assertTrue(continuationAfter(identity, 1) eq continuationAfter(identity, 2))
        }
      ),
      suite("ZSink.foreach and ZSink.foreachChunk")(
        test("foreach reuses one continuation for every chunk it reads") {
          val sink = ZSink.foreach((_: Int) => ZIO.unit).channel
          assertTrue(continuationAfter(sink, Chunk(1)) eq continuationAfter(sink, Chunk(2)))
        },
        test("foreachChunk reuses one continuation for every chunk it reads") {
          val sink = ZSink.foreachChunk((_: Chunk[Int]) => ZIO.unit).channel
          assertTrue(continuationAfter(sink, Chunk(1)) eq continuationAfter(sink, Chunk(2)))
        }
      ),
      suite("ZChannel#mapOutZIO")(
        test("writes the results in order") {
          for {
            tuple <- ZChannel.writeAll(1, 2, 3).mapOutZIO(n => ZIO.succeed(n * 2)).runCollect
          } yield assertTrue(tuple._1 == Chunk(2, 4, 6))
        },
        test("writes null results") {
          for {
            tuple <- ZChannel.writeAll(1, 2).mapOutZIO(n => ZIO.succeed(if (n == 1) null else "b")).runCollect
          } yield assertTrue(tuple._1 == Chunk(null, "b"))
        },
        test("fails with the error of the effect and stops reading") {
          for {
            calls <- Ref.make(0)
            exit <- ZChannel
                      .writeAll(1, 2, 3)
                      .mapOutZIO(n => calls.update(_ + 1) *> (if (n == 2) ZIO.fail("boom") else ZIO.succeed(n)))
                      .runCollect
                      .exit
            callCount <- calls.get
          } yield assert(exit)(fails(equalTo("boom"))) && assertTrue(callCount == 2)
        },
        test("runs the function once per element on each run") {
          for {
            calls  <- Ref.make(0)
            channel = ZChannel.writeAll(1, 2, 3).mapOutZIO(n => calls.update(_ + 1).as(n))
            _      <- channel.runDrain
            _      <- channel.runDrain
            count  <- calls.get
          } yield assertTrue(count == 6)
        },
        test("runs the finalizers when interrupted inside the effect") {
          for {
            started   <- Promise.make[Nothing, Unit]
            finalized <- Promise.make[Nothing, Unit]
            fiber <- ZChannel
                       .writeAll(1, 2, 3)
                       .ensuring(finalized.succeed(()))
                       .mapOutZIO(_ => started.succeed(()) *> ZIO.never)
                       .runDrain
                       .fork
            _    <- started.await
            exit <- fiber.interrupt
            _    <- finalized.await
          } yield assertTrue(exit.isInterrupted)
        },
        test("reuses one continuation for every element it reads") {
          val reader = unwrapSuspend(ZChannel.identity[Nothing, Int, Any].mapOutZIO(n => ZIO.succeed(n + 1)))
          assertTrue(continuationAfter(reader, 1) eq continuationAfter(reader, 2))
        }
      ),
      suite("ZChannel#mapOutZIOPar")(
        test("mapOutZIOPar in uninterruptible region") {
          for {
            _ <- ZChannel.unit.mapOutZIOPar(4)(_ => ZIO.unit).runDrain.uninterruptible
          } yield assertCompletes
        } @@ timeout(5.seconds),
        test("mergeAllWith in uninterruptible region") {
          for {
            _ <- ZChannel
                   .mergeAllWith(ZChannel.unit, 4, mergeStrategy = ZChannel.MergeStrategy.BufferSliding)((l, _) => l)
                   .runDrain
                   .uninterruptible
          } yield assertCompletes
        } @@ timeout(5.seconds),
        test("mergeAllWith combines a null inner done value like any other") {
          val channels =
            ZChannel
              .writeAll(ZChannel.write(1).as(null: String), ZChannel.write(2).as("b"))
              .as("outer")
          assertZIO(ZChannel.mergeAllWith(channels, 1)((l, r) => s"$l+$r").runCollect)(
            equalTo((Chunk(1, 2), "null+b+outer"))
          )
        },
        test("mergeAllWith succeeds with the outer done value when no inner channel runs") {
          val channels = ZChannel.unit.as("outer").mapOut((_: Nothing) => ZChannel.write(1).as("inner"))
          assertZIO(ZChannel.mergeAllWith(channels, 1)((l, r) => s"$l+$r").runCollect)(
            equalTo((Chunk.empty[Int], "outer"))
          )
        }
      ),
      suite("ZChannel#mapOutZIOParUnordered")(
        test("mapOutZIOParUnordered in uninterruptible region") {
          for {
            _ <- ZChannel.unit.mapOutZIOParUnordered(4)(_ => ZIO.unit).runDrain.uninterruptible
          } yield assertCompletes
        } @@ timeout(5.seconds),
        test("returns the done value of the channel when every effect succeeds") {
          val channel = ZChannel.writeAll(1, 2, 3).as("done").mapOutZIOParUnordered(2)(i => ZIO.succeed(i * 10))
          for {
            first  <- channel.runCollect
            second <- channel.runCollect
          } yield assertTrue(
            first._1.toSet == Set(10, 20, 30),
            first._2 == "done",
            second._1.toSet == Set(10, 20, 30),
            second._2 == "done"
          )
        },
        test("fails with the failure of an effect instead of returning the done value") {
          val channel = ZChannel
            .writeAll(1, 2, 3)
            .as("done")
            .mapOutZIOParUnordered(2)(i => if (i == 2) ZIO.fail("boom") else ZIO.succeed(i))
          assertZIO(channel.runCollect.exit)(fails(equalTo("boom")))
        },
        test("dies with the defect of an effect") {
          val exception = new RuntimeException("boom")
          val channel = ZChannel
            .writeAll(1, 2, 3)
            .as("done")
            .mapOutZIOParUnordered(2)(i => if (i == 2) ZIO.die(exception) else ZIO.succeed(i))
          assertZIO(channel.runCollect.exit)(dies(equalTo(exception)))
        },
        test("fails with the failure of the channel") {
          val channel = (ZChannel.writeAll(1, 2) *> ZChannel.fail("boom")).mapOutZIOParUnordered(2)(ZIO.succeed(_))
          assertZIO(channel.runCollect.exit)(fails(equalTo("boom")))
        },
        test("dies with the defect of the channel") {
          val exception = new RuntimeException("boom")
          val channel =
            (ZChannel.writeAll(1, 2) *> ZChannel.failCause(Cause.die(exception)))
              .mapOutZIOParUnordered(2)(ZIO.succeed(_))
          assertZIO(channel.runCollect.exit)(dies(equalTo(exception)))
        }
      ),
      suite("ZChannel.concatMap")(
        test("plain") {
          ZChannel.writeAll(1, 2, 3).concatMap(i => ZChannel.writeAll(i, i)).runCollect.map { case (chunk, _) =>
            assert(chunk)(equalTo(Chunk(1, 1, 2, 2, 3, 3)))
          }
        },
        test("complex") {
          case class First[A](a: A)
          case class Second[A](a: A)
          val conduit = ZChannel
            .writeAll(1, 2)
            .concatMap(i => ZChannel.writeAll(i, i))
            .mapOut(First(_))
            .concatMap(i => ZChannel.writeAll(i, i))
            .mapOut(Second(_))

          val expected =
            Chunk(
              Second(First(1)),
              Second(First(1)),
              Second(First(1)),
              Second(First(1)),
              Second(First(2)),
              Second(First(2)),
              Second(First(2)),
              Second(First(2))
            )

          conduit.runCollect.map { case (chunk, _) =>
            assert(chunk)(equalTo(expected))
          }
        },
        test("read from inner conduit") {
          val source = ZChannel.writeAll(1, 2, 3, 4)
          val reader = ZChannel.read[Int].flatMap(ZChannel.write(_))
          val readers =
            ZChannel.writeAll((), ()).concatMap(_ => reader *> reader)

          (source >>> readers).runCollect.map { case (chunk, _) =>
            assert(chunk)(equalTo(Chunk(1, 2, 3, 4)))
          }
        },
        test("downstream failure") {
          for {
            exit <- ZChannel
                      .write(0)
                      .concatMap(_ => ZChannel.fail("error"))
                      .runCollect
                      .exit
          } yield assert(exit)(fails(equalTo("error")))
        },
        test("upstream acquireReleaseOut + downstream failure") {
          assertZIO(Ref.make(Chunk[String]()).flatMap { events =>
            ZChannel
              .acquireReleaseOutWith(events.update(_ :+ "Acquired"))(_ => events.update(_ :+ "Released"))
              .concatMap(_ => ZChannel.fail("error"))
              .runDrain
              .exit <*> events.get
          })(equalTo((Exit.fail("error"), Chunk("Acquired", "Released"))))
        },
        test("multiple concatMaps with failure in first") {
          for {
            exit <- ZChannel
                      .write(())
                      .concatMap(_ => ZChannel.write(ZChannel.fail("error")))
                      .concatMap(e => e)
                      .runCollect
                      .exit
          } yield assert(exit)(fails(equalTo("error")))
        },
        test("concatMap with failure then flatMap") {
          for {
            exit <- ZChannel
                      .write(())
                      .concatMap(_ => ZChannel.fail("error"))
                      .flatMap(_ => ZChannel.write(()))
                      .runCollect
                      .exit
          } yield assert(exit)(fails(equalTo("error")))
        },
        test("multiple concatMaps with failure in first and catchAll in second") {
          for {
            exit <- ZChannel
                      .write(())
                      .concatMap(_ => ZChannel.write(ZChannel.fail("error")))
                      .concatMap(e => e.catchAllCause(_ => ZChannel.fail("error2")))
                      .runCollect
                      .exit
          } yield assert(exit)(fails(equalTo("error2")))
        },
        test("done value combination") {
          assertZIO(
            ZChannel
              .writeAll(1, 2, 3)
              .as(List("Outer-0"))
              .concatMapWith(i => ZChannel.write(i).as(List(s"Inner-$i")))(_ ++ _, (_, _))
              .runCollect
          )(equalTo((Chunk(1, 2, 3), (List("Inner-1", "Inner-2", "Inner-3"), List("Outer-0")))))
        },
        test("combines a null inner done value like any other") {
          assertZIO(
            ZChannel
              .writeAll(1, 2, 3)
              .as("outer")
              .concatMapWith(i => ZChannel.write(i).as(if (i == 1) null else s"inner-$i"))(
                (l: String, r: String) => s"$l+$r",
                (l: String, r: String) => s"$l/$r"
              )
              .runCollect
          )(equalTo((Chunk(1, 2, 3), "null+inner-2+inner-3/outer")))
        },
        test("passes null as the inner done value when no inner channel runs") {
          assertZIO(
            ZChannel.unit
              .as("outer")
              .concatMapWith((i: Int) => ZChannel.write(i).as(s"inner-$i"))(
                (l: String, r: String) => s"$l+$r",
                (l: String, r: String) => s"$l/$r"
              )
              .runCollect
          )(equalTo((Chunk.empty[Int], "null/outer")))
        }
      ),
      suite("ZChannel#scoped")(
        test("failure") {
          for {
            exit <- ZChannel.scoped(ZIO.fail("error")).runCollect.exit
          } yield assert(exit)(fails(equalTo("error")))
        }
      ),
      suite("ZChannel#mergeWith")(
        test("simple merge") {
          val conduit = ZChannel
            .writeAll(1, 2, 3)
            .mergeWith(ZChannel.writeAll(4, 5, 6))(
              ZChannel.MergeDecision.awaitConst,
              ZChannel.MergeDecision.awaitConst
            )

          conduit.runCollect.map { case (chunk, _) =>
            assert(chunk.toSet)(equalTo(Set(1, 2, 3, 4, 5, 6)))
          }
        },
        test("merge with different types") {
          val left  = ZChannel.write(1) *> ZChannel.fromZIO(ZIO.attempt("Whatever").refineToOrDie[RuntimeException])
          val right = ZChannel.write(2) *> ZChannel.fromZIO(ZIO.attempt(true).refineToOrDie[IllegalStateException])

          val merged = left.mergeWith(right)(
            ex => ZChannel.MergeDecision.await(ex2 => ex <*> ex2),
            ex2 => ZChannel.MergeDecision.await(ex => ex <*> ex2)
          )

          merged.runCollect.map { case (chunk, result) =>
            assert(chunk.toSet)(equalTo(Set(1, 2))) &&
            assert(result)(equalTo(("Whatever", true)))
          }
        },
        test("handles polymorphic failures") {
          val left  = ZChannel.write(1) *> ZChannel.fail("Boom").as(true)
          val right = ZChannel.write(2) *> ZChannel.fail(true).as(true)

          val merged = left.mergeWith(right)(
            ex => ZChannel.MergeDecision.await(ex2 => ex.flip.zip(ex2.flip).flip),
            ex2 => ZChannel.MergeDecision.await(ex => ex.flip.zip(ex2.flip).flip)
          )

          merged.runDrain.exit.map(ex => assert(ex)(fails(equalTo(("Boom", true)))))
        },
        test("interrupts losing side") {
          Promise.make[Nothing, Unit].flatMap { latch =>
            Ref.make(false).flatMap { interrupted =>
              val left = ZChannel.write(1) *>
                ZChannel.fromZIO((latch.succeed(()) *> ZIO.never).onInterrupt(interrupted.set(true)))
              val right = ZChannel.write(2) *> ZChannel.fromZIO(latch.await)

              val merged = left.mergeWith(right)(
                ex => ZChannel.MergeDecision.done(ex),
                _ => ZChannel.MergeDecision.done(interrupted.get.map(assert(_)(isTrue)))
              )

              merged.runDrain
            }
          }
        }
      ),
      suite("ZChannel#mergeAll")(
        test("simple merge all") {
          val conduit =
            ZChannel.writeAll(1, 2, 3) >>>
              ZChannel.mergeAll(
                ZChannel.writeAll(
                  ZChannel.read[Int].flatMap(ZChannel.write),
                  ZChannel.read[Int].map(_ * 2).flatMap(ZChannel.write),
                  ZChannel.read[Int].map(_ * 3).flatMap(ZChannel.write)
                ),
                16
              )

          conduit.runCollect.map { case (chunk, _) =>
            assert(chunk.toSet)(equalTo(Set(1, 4, 9))) ||
            assert(chunk.toSet)(equalTo(Set(1, 6))) ||
            assert(chunk.toSet)(equalTo(Set(2, 3, 6))) ||
            assert(chunk.toSet)(equalTo(Set(2, 9))) ||
            assert(chunk.toSet)(equalTo(Set(3, 4)))
          }
        }
      ),
      suite("ZChannel#interruptWhen")(
        suite("interruptWhen(Promise)")(
          test("interrupts the current element") {
            for {
              interrupted <- Ref.make(false)
              latch       <- Promise.make[Nothing, Unit]
              halt        <- Promise.make[Nothing, Unit]
              started     <- Promise.make[Nothing, Unit]
              fiber <- ZChannel
                         .fromZIO(
                           (started.succeed(()) *> latch.await).onInterrupt(interrupted.set(true))
                         )
                         .interruptWhen(halt)
                         .runDrain
                         .fork
              _      <- started.await *> halt.succeed(())
              _      <- fiber.await
              result <- interrupted.get
            } yield assert(result)(isTrue)
          },
          test("propagates errors") {
            for {
              halt <- Promise.make[String, Nothing]
              _    <- halt.fail("Fail")
              result <- (ZChannel.write(1) *> ZChannel.fromZIO(ZIO.never))
                          .interruptWhen(halt.await)
                          .runDrain
                          .either
            } yield assert(result)(isLeft(equalTo("Fail")))
          } @@ zioTag(errors)
        ) @@ zioTag(interruption),
        suite("interruptWhen(IO)")(
          test("interrupts the current element") {
            for {
              interrupted <- Ref.make(false)
              latch       <- Promise.make[Nothing, Unit]
              halt        <- Promise.make[Nothing, Unit]
              started     <- Promise.make[Nothing, Unit]
              fiber <- ZChannel
                         .fromZIO(
                           (started.succeed(()) *> latch.await).onInterrupt(interrupted.set(true))
                         )
                         .interruptWhen(halt.await)
                         .runDrain
                         .fork
              _      <- started.await *> halt.succeed(())
              _      <- fiber.await
              result <- interrupted.get
            } yield assert(result)(isTrue)
          },
          test("propagates errors") {
            for {
              halt <- Promise.make[String, Nothing]
              _    <- halt.fail("Fail")
              result <- ZChannel
                          .fromZIO(ZIO.never)
                          .interruptWhen(halt.await)
                          .runDrain
                          .either
            } yield assert(result)(isLeft(equalTo("Fail")))
          } @@ zioTag(errors)
        ) @@ zioTag(interruption)
      ),
      test("pure streams can be interrupted")(
        for {
          latch <- Promise.make[Nothing, Unit]
          fiber <- ZIO.uninterruptibleMask(restore => latch.succeed(()) *> restore(ZStream.repeat("1").runDrain)).fork
          _     <- latch.await
          _     <- fiber.interrupt
        } yield (assertCompletes)
      ) @@ timeout(2.second) @@ zioTag(interruption),
      suite("reads")(
        test("simple reads") {
          case class Whatever(i: Int)

          val left = ZChannel.writeAll(1, 2, 3)
          val right = ZChannel
            .read[Int]
            .catchAll(_ => ZChannel.succeedNow(4))
            .flatMap(i => ZChannel.write(Whatever(i)))

          val conduit = left >>> (right *> right *> right *> right)

          conduit.runCollect.map { case (outputs, _) =>
            assert(outputs)(equalTo(Chunk(1, 2, 3, 4).map(Whatever(_))))
          }
        },
        test("pipeline") {
          val effect = ZChannel.fromZIO(Ref.make[List[Int]](Nil)).flatMap { ref =>
            lazy val inner: ZChannel[Any, Any, Int, Any, Nothing, Int, Unit] =
              ZChannel.readWith(
                (i: Int) => ZChannel.fromZIO(ref.update(i :: _)) *> ZChannel.write(i) *> inner,
                (_: Any) => ZChannel.unit,
                (_: Any) => ZChannel.unit
              )

            inner *> ZChannel.fromZIO(ref.get)
          }

          val conduit = ZChannel.writeAll(1, 2) >>>
            mapper(i => i) >>>
            mapper((i: Int) => List(i, i)).concatMap(is => ZChannel.writeAll(is: _*)).as(()) >>>
            effect

          conduit.runCollect.map { case (outputs, result) =>
            assert(outputs)(equalTo(Chunk(1, 1, 2, 2))) &&
            assert(result)(equalTo(List(2, 2, 1, 1)))
          }
        },
        test("another pipeline") {
          Ref.make(Chunk[Int]()).flatMap { sums =>
            val intProducer: ZChannel[Any, Any, Any, Any, Nothing, Int, Unit] = ZChannel.writeAll(1, 2, 3, 4, 5)

            def readNInts(n: Int): ZChannel[Any, Any, Int, Any, Nothing, Int, String] =
              if (n > 0)
                ZChannel.readWith(
                  (i: Int) => ZChannel.write(i) *> readNInts(n - 1),
                  (_: Any) => ZChannel.succeedNow("EOF"),
                  (_: Any) => ZChannel.succeedNow("EOF")
                )
              else ZChannel.succeedNow("end")

            def sum(label: String, acc: Int): ZChannel[Any, Any, Int, Any, Any, Nothing, Unit] =
              ZChannel.readWith(
                (i: Int) => sum(label, acc + i),
                (_: Any) => ZChannel.fromZIO(sums.update(_ :+ acc)),
                (_: Any) => ZChannel.fromZIO(sums.update(_ :+ acc))
              )

            val channel =
              intProducer >>> ((readNInts(2) >>> sum("left", 0)) *> (readNInts(2) >>> sum("right", 0)))

            channel.run *>
              assertZIO(sums.get)(equalTo(Chunk(3, 7)))
          }
        },
        test("pipeline with failure") {
          val sut = ZChannel.fail("Boom") pipeToOrFail ZChannel
            .readWithCause[Any, Nothing, Any, Any, String, Nothing, Unit](
              _ => ZChannel.unit,
              cause => ZChannel.refailCause(Cause.fail("kaboom") && cause),
              _ => ZChannel.unit
            )

          assertZIO(sut.run.exit)(failsCause(containsCause(Cause.fail("Boom"))))
        },
        test("resources") {
          Ref.make(Chunk[String]()).flatMap { events =>
            val left = ZChannel
              .acquireReleaseOutWith(events.update(_ :+ "Acquire outer"))(_ => events.update(_ :+ "Release outer"))
              .concatMap { _ =>
                ZChannel
                  .writeAll(1, 2, 3)
                  .concatMap { i =>
                    ZChannel.acquireReleaseOutWith(events.update(_ :+ s"Acquire $i").as(i))(_ =>
                      events.update(_ :+ s"Release $i")
                    )
                  }
              }

            val read =
              ZChannel.read[Int].mapZIO { i =>
                events.update(_ :+ s"Read $i").unit
              }

            val right = (read *> read).catchAll(_ => ZChannel.unit)

            (left >>> right).runDrain *> events.get.map { events =>
              assert(events)(
                hasSameElements(
                  Chunk(
                    "Acquire outer",
                    "Acquire 1",
                    "Read 1",
                    "Release 1",
                    "Acquire 2",
                    "Read 2",
                    "Release 2",
                    "Release outer"
                  )
                )
              )
            }
          }
        },
        suite("concurrent reads")(
          test("simple concurrent reads") {
            val capacity = 128

            ZIO.collectAll(List.fill(capacity)(Random.nextInt)).flatMap { data =>
              Ref.make(data).zip(Ref.make(List[Int]())).flatMap { case (source, dest) =>
                val twoWriters = refWriter(dest).mergeWith(refWriter(dest))(
                  _ => ZChannel.MergeDecision.awaitConst(ZIO.unit),
                  _ => ZChannel.MergeDecision.awaitConst(ZIO.unit)
                )

                (refReader(source) >>> twoWriters).mapZIO(_ => dest.get).run.map { result =>
                  val missing = data.toSet -- result.toSet
                  val surplus = result.toSet -- data.toSet

                  assert(missing)(isEmpty ?? "No missing elements") &&
                  assert(surplus)(isEmpty ?? "No surplus elements")
                }

              }
            }
          } @@ exceptJS(nonFlaky(50)),
          test("nested concurrent reads") {
            val capacity      = 128
            val f: Int => Int = _ + 1

            ZIO.collectAll(List.fill(capacity)(Random.nextInt)).flatMap { data =>
              Ref.make(data).zip(Ref.make(List[Int]())).flatMap { case (source, dest) =>
                val twoWriters = (mapper(f) >>> refWriter(dest)).mergeWith((mapper(f) >>> refWriter(dest)))(
                  _ => ZChannel.MergeDecision.awaitConst(ZIO.unit),
                  _ => ZChannel.MergeDecision.awaitConst(ZIO.unit)
                )

                (refReader(source) >>> twoWriters).mapZIO(_ => dest.get.map(_.toSet)).run.map { result =>
                  val expected = data.map(f).toSet
                  val missing  = expected -- result
                  val surplus  = result -- expected

                  assert(missing)(isEmpty ?? "No missing elements") &&
                  assert(surplus)(isEmpty ?? "No surplus elements")
                }
              }
            }
          } @@ exceptJS(nonFlaky(50))
        ),
        suite("ZChannel#mapError")(
          test("mapError structure confusion") {
            assertZIO(
              ZChannel
                .fail("err")
                .mapError(_ => 1)
                .runCollect
                .exit
            )(fails(equalTo(1)))
          },
          test("mapErrorZIO") {
            assertZIO(
              ZChannel
                .fail("err")
                .mapErrorZIO(_ => ZIO.succeed(1))
                .runCollect
                .exit
            )(fails(equalTo(1)))
          }
        )
      ),
      suite("provide")(
        test("simple provide") {
          assertZIO(
            ZChannel
              .fromZIO(ZIO.service[Int])
              .provideEnvironment(ZEnvironment(100))
              .run
          )(equalTo(100))
        },
        test("provide <*> provide") {
          assertZIO(
            (ZChannel.fromZIO(ZIO.service[Int]).provideEnvironment(ZEnvironment(100)) <*>
              ZChannel.fromZIO(ZIO.service[Int]).provideEnvironment(ZEnvironment(200))).run
          )(equalTo((100, 200)))
        },
        test("concatMap(provide).provide") {
          assertZIO(
            (ZChannel
              .fromZIO(ZIO.service[Int])
              .emitCollect
              .mapOut(_._2)
              .concatMap(n =>
                ZChannel
                  .fromZIO(ZIO.service[Int].map(m => (n, m)))
                  .provideEnvironment(ZEnvironment(200))
                  .flatMap(ZChannel.write)
              )
              .provideEnvironment(ZEnvironment(100)))
              .runCollect
          )(equalTo((Chunk((100, 200)), ())))
        },
        test("provide is modular") {
          assertZIO(
            (for {
              v1 <- ZChannel.fromZIO(ZIO.service[Int])
              v2 <- ZChannel.fromZIO(ZIO.service[Int]).provideEnvironment(ZEnvironment(2))
              v3 <- ZChannel.fromZIO(ZIO.service[Int])
            } yield (v1, v2, v3)).runDrain.provideEnvironment(ZEnvironment(4))
          )(equalTo((4, 2, 4)))
        },
        test("a finalizer on the left of a pipe doesn't see the environment provided on the right") {
          for {
            seen <- Ref.make(0)
            left  = ZChannel.write(1).ensuring(ZIO.serviceWithZIO[Int](seen.set))
            right = ZChannel.identity[Nothing, Int, Any].provideEnvironment(ZEnvironment(101))
            _    <- (left >>> right).runDrain.provideEnvironment(ZEnvironment(1))
            seen <- seen.get
          } yield assertTrue(seen == 1)
        }
      ),
      suite("stack safety")(
        test("mapOut is stack safe") {
          val N = 100000
          assertZIO(
            (1 to N)
              .foldLeft(ZChannel.write(1L)) { case (channel, n) =>
                channel.mapOut(_ + n)
              }
              .runCollect
              .map(_._1.head)
          )(equalTo((1 to N).foldLeft(1L)(_ + _)))
        } @@ TestAspect.ignore,
        test("a thousand mapOut stages over single elements") {
          val channel = (1 to 1000).foldLeft(ZChannel.writeChunk(Chunk.range(0, 100))) { (channel, _) =>
            channel.mapOut(_ + 1)
          }
          assertZIO(channel.runCollect.map(_._1))(equalTo(Chunk.range(1000, 1100)))
        },
        test("map, filter, mapChunksZIO and run over a long stream of single-element chunks") {
          val n = 100000
          val stream = ZStream
            .range(0, n, 1)
            .map(_ + 1)
            .filter(_ % 2 == 0)
            .mapChunksZIO(chunk => ZIO.succeed(chunk.map(_.toLong)))
          for {
            count <- stream.runCount
            sum   <- stream.runSum
          } yield assertTrue(count == n / 2L, sum == (1L to n.toLong).filter(_ % 2 == 0).sum)
        },
        test("concatMap is stack safe") {
          val N = 100000L
          assertZIO(
            (1L to N)
              .foldLeft(ZChannel.write(1L)) { case (channel, n) =>
                channel.concatMap(_ => ZChannel.write(n)).unit
              }
              .runCollect
              .map(_._1.head)
          )(equalTo(N))
        },
        test("flatMap is stack safe") {
          val N = 100000L
          assertZIO(
            (1L to N)
              .foldLeft(ZChannel.write(0L)) { case (channel, n) =>
                channel.flatMap(_ => ZChannel.write(n))
              }
              .runCollect
              .map(_._1)
          )(equalTo(Chunk.fromIterable(0L to N)))
        }
      ) @@ jvmOnly,
      test("cause is propagated on channel interruption") {
        for {
          promise  <- Promise.make[Nothing, Unit]
          finished <- Promise.make[Nothing, Unit]
          ref      <- Ref.make[Exit[Any, Any]](Exit.unit)
          _ <- ZChannel
                 .fromZIO(promise.succeed(()) *> ZIO.never)
                 .runDrain
                 .onExit(ref.set)
                 .ensuring(finished.succeed(()))
                 .raceEither(promise.await)
          _    <- finished.await // Note: interruption in race is now done in the background
          exit <- ref.get
        } yield assertTrue(exit.isInterrupted)
      },
      test("acquireReleaseOutWith acquire is executed uninterruptibly") {
        for {
          ref    <- Ref.make(0)
          acquire = ref.update(_ + 1) *> ZIO.yieldNow
          release = ref.update(_ - 1)
          _ <- ZChannel
                 .acquireReleaseOutWith(acquire)(_ => release)
                 .as(ZChannel.never)
                 .runDrain
                 .fork
                 .flatMap(fiber => ZIO.yieldNow *> fiber.interrupt)
                 .repeatN(100000)
          value <- ref.get
        } yield assertTrue(value == 0)
      } @@ jvmOnly,
      test("scoped closes the scope") {
        for {
          ref    <- Ref.make(0)
          acquire = ref.update(_ + 1) *> ZIO.yieldNow
          release = ref.update(_ - 1)
          scoped  = ZIO.acquireRelease(acquire)(_ => release)
          _ <- ZChannel
                 .unwrapScoped(scoped.as(ZChannel.never))
                 .runDrain
                 .fork
                 .flatMap(fiber => ZIO.yieldNow *> fiber.interrupt)
                 .repeatN(100000)
          value <- ref.get
        } yield assertTrue(value == 0)
      } @@ jvmOnly,
      test("runScoped in uninterruptible region") {
        for {
          _ <- ZChannel.unit.run.uninterruptible
        } yield assertCompletes
      },
      test("finalizer failure is propagated") {
        for {
          exit <- ZChannel.unit
                    .ensuring(ZIO.dieMessage("die"))
                    .ensuring(ZIO.unit)
                    .runDrain
                    .exit
        } yield assertTrue(exit.isFailure)
      },
      test("fiberRef values are restored") {
        for {
          fiberRef <- FiberRef.make(true)
          _        <- ZChannel.scoped(fiberRef.locallyScoped(false)).runDrain
          value    <- fiberRef.get
        } yield assertTrue(value)
      },
      suite("pipeTo")(
        test("identity.pipeTo(channel) is ZChannel.Suspend(channel)") {
          val channel = ZChannel.refailCause(Cause.empty)
          val result  = ZChannel.identity.pipeTo(channel)

          assertTrue(result match {
            case ZChannel.Suspend(effect) => effect() == channel
            case _                        => false
          })
        },
        test("identity.pipeTo(channel) produces correct results") {
          val channel = ZChannel.writeAll(1, 2, 3)
          val result  = ZChannel.identity.pipeTo(channel)

          result.runCollect.map { tuple =>
            assertTrue(tuple._1 == Chunk(1, 2, 3))
          }
        },
        test("identity.pipeTo(channel) produces failure") {
          val channel = ZChannel.fail("error")
          val result  = ZChannel.identity.pipeTo(channel)

          result.runDrain.exit.map { exit =>
            assertTrue(exit == Exit.fail("error"))
          }
        }
      ),
      suite("pipeToOrFail")(
        test("identity.pipeToOrFail(channel) is skipped") {
          val channel      = ZChannel.writeAll(1, 2, 3)
          val identityChan = ZChannel.identity[Nothing, Any, Any]
          val result       = identityChan.pipeToOrFail(channel)

          assertTrue(result match {
            case ZChannel.Suspend(effect) => effect() == channel
            case _                        => false
          })
        },
        test("identity.pipeToOrFail(channel) produces correct results") {
          val channel = ZChannel.writeAll(1, 2, 3)
          val identityChan: ZChannel[Any, Nothing, Any, Any, Nothing, Any, Any] =
            ZChannel.identity[Nothing, Any, Any]
          val result = identityChan.pipeToOrFail(channel)

          result.runCollect.map { tuple =>
            assertTrue(tuple._1 == Chunk(1, 2, 3))
          }
        },
        test("identity.pipeToOrFail(channel) produces failure") {
          val channel      = ZChannel.fail("error")
          val identityChan = ZChannel.identity[Nothing, Any, Any]
          val result       = identityChan.pipeToOrFail(channel)

          result.runDrain.exit.map { exit =>
            assertTrue(exit == Exit.fail("error"))
          }
        },
        test("channel.pipeToOrFail(identity) is skipped") {
          val channel = ZChannel.writeAll(1, 2, 3)
          val result  = channel.pipeToOrFail(ZChannel.identity)

          assertTrue(result match {
            case ZChannel.Suspend(effect) => effect() == channel
            case _                        => false
          })
        },
        test("channel.pipeToOrFail(identity) produces correct results") {
          val channel = ZChannel.writeAll(1, 2, 3)
          val result  = channel.pipeToOrFail(ZChannel.identity)

          result.runCollect.map { tuple =>
            assertTrue(tuple._1 == Chunk(1, 2, 3))
          }
        },
        test("channel.pipeToOrFail(identity) produces failure") {
          val channel = ZChannel.fail("error")
          val result  = channel.pipeToOrFail(ZChannel.identity)

          result.runDrain.exit.map { exit =>
            assertTrue(exit == Exit.fail("error"))
          }
        },
        test("reuses one continuation for the elements it reads, and one for those it writes") {
          val channel        = ZChannel.identity[Nothing, Int, Any].mapOut(_ + 1).failOnInputError[Nothing]
          val (rest, writer) = unwrapPipe(unwrapSuspend(channel))
          val (reader, _)    = unwrapPipe(rest)
          assertTrue(
            continuationAfter(reader, 1) eq continuationAfter(reader, 2),
            continuationAfter(writer, 1) eq continuationAfter(writer, 2)
          )
        },
        test("passes every element through both sides, null included") {
          val upstream = ZChannel.writeAll[String]("a", null, "b")
          val result   = upstream.pipeToOrFail(ZChannel.identity[Nothing, String, Any].mapOut(identity))

          result.runCollect.map { tuple =>
            assertTrue(tuple._1 == Chunk("a", null, "b"))
          }
        },
        test("fails with the error of this channel after writing the elements before it") {
          val upstream = ZChannel.writeAll(1, 2) *> ZChannel.fail("error")
          val result   = upstream.pipeToOrFail(ZChannel.identity[Nothing, Int, Any].mapOut(_ + 1))

          for {
            elements <- Ref.make(Chunk.empty[Int])
            exit     <- result.mapOutZIO(n => elements.update(_ :+ n)).runDrain.exit
            written  <- elements.get
          } yield assertTrue(exit == Exit.fail("error"), written == Chunk(2, 3))
        }
      )
    )
  )

  type AnyChannel = ZChannel[Nothing, Nothing, Nothing, Nothing, Any, Any, Any]

  /**
   * The continuation that `channel`, which reads, runs after it has handled the
   * element `in`.
   */
  def continuationAfter(channel: AnyChannel, in: Any): AnyRef =
    channel
      .asInstanceOf[ZChannel.Read[Any, Any, Any, Any, Any, Any, Any, Any, Any, Any]]
      .more(in)
      .asInstanceOf[ZChannel.Fold[Any, Any, Any, Any, Any, Any, Any, Any, Any]]
      .k

  def unwrapSuspend(channel: AnyChannel): AnyChannel =
    channel.asInstanceOf[ZChannel.Suspend[Any, Any, Any, Any, Any, Any, Any]].effect()

  def unwrapPipe(channel: AnyChannel): (AnyChannel, AnyChannel) = {
    val pipe = channel.asInstanceOf[ZChannel.PipeTo[Any, Any, Any, Any, Any, Any, Any, Any, Any, Any]]
    (pipe.left(), pipe.right())
  }

  def refReader[T](ref: Ref[List[T]]): ZChannel[Any, Any, Any, Any, Nothing, T, Unit] =
    ZChannel
      .fromZIO(ref.modify {
        case head :: tail => (Some(head), tail)
        case Nil          => (None, Nil)
      })
      .flatMap {
        case Some(i) => ZChannel.write(i) *> refReader(ref)
        case None    => ZChannel.unit
      }

  def refWriter[T](ref: Ref[List[T]]): ZChannel[Any, Any, T, Any, Nothing, Nothing, Unit] =
    ZChannel.readWith(
      (in: T) => ZChannel.fromZIO(ref.update(in :: _).unit) *> refWriter(ref),
      (_: Any) => ZChannel.unit,
      (_: Any) => ZChannel.unit
    )

  def mapper[T, U](f: T => U): ZChannel[Any, Any, T, Any, Nothing, U, Unit] =
    ZChannel.readWith(
      (in: T) => ZChannel.write(f(in)) *> mapper(f),
      (_: Any) => ZChannel.unit,
      (_: Any) => ZChannel.unit
    )
}
