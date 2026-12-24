package zio

import zio.QueueSpecUtil._
import zio.concurrent.CountdownLatch
import zio.internal.MutableConcurrentQueue
import zio.test.Assertion._
import zio.test.TestAspect.{exceptJS, jvm, nonFlaky, samples, sequential}
import zio.test._

import java.util.concurrent.atomic.AtomicReference

object QueueSpec extends ZIOBaseSpec {
  import ZIOTag._

  def spec = suite("QueueSpec")(
    test("sequential offer and take") {
      for {
        queue <- Queue.bounded[Int](100)
        o1    <- queue.offer(10)
        v1    <- queue.take
        o2    <- queue.offer(20)
        v2    <- queue.take
      } yield assert(v1)(equalTo(10)) &&
        assert(v2)(equalTo(20)) &&
        assert(o1)(isTrue) &&
        assert(o2)(isTrue)
    },
    test("sequential take and offer") {
      for {
        queue <- Queue.bounded[String](100)
        f1    <- queue.take.zipWith(queue.take)(_ + _).fork
        _     <- queue.offer("don't ") *> queue.offer("give up :D")
        v     <- f1.join
      } yield assert(v)(equalTo("don't give up :D"))
    },
    test("parallel takes and sequential offers ") {
      for {
        queue <- Queue.bounded[Int](10)
        f     <- ZIO.forkAll(List.fill(10)(queue.take))
        values = Range.inclusive(1, 10).toList
        _     <- values.map(queue.offer).foldLeft[UIO[Boolean]](ZIO.succeed(false))(_ *> _)
        v     <- f.join
      } yield assert(v.toSet)(equalTo(values.toSet))
    },
    test("parallel offers and sequential takes") {
      for {
        queue <- Queue.bounded[Int](10)
        values = Range.inclusive(1, 10).toList
        f     <- ZIO.forkAll(values.map(queue.offer))
        _     <- waitForSize(queue, 10)
        out   <- Ref.make[List[Int]](Nil)
        _     <- queue.take.flatMap(i => out.update(i :: _)).repeatN(9)
        l     <- out.get
        _     <- f.join
      } yield assert(l.toSet)(equalTo(values.toSet))
    },
    test("offers are suspended by back pressure") {
      for {
        queue        <- Queue.bounded[Int](10)
        _            <- queue.offer(1).repeatN(9)
        refSuspended <- Ref.make[Boolean](true)
        f            <- (queue.offer(2) *> refSuspended.set(false)).fork
        _            <- waitForSize(queue, 11)
        isSuspended  <- refSuspended.get
        _            <- f.interrupt
      } yield assertTrue(isSuspended)
    },
    test("back pressured offers are retrieved") {
      for {
        queue <- Queue.bounded[Int](5)
        values = Range.inclusive(1, 10).toList
        f     <- ZIO.forkAll(values.map(queue.offer))
        _     <- waitForSize(queue, 10)
        out   <- Ref.make[List[Int]](Nil)
        _     <- queue.take.flatMap(i => out.update(i :: _)).repeatN(9)
        l     <- out.get
        _     <- f.join
      } yield assert(l.toSet)(equalTo(values.toSet))
    },
    test("take interruption") {
      for {
        queue <- Queue.bounded[Int](100)
        f     <- queue.take.fork
        _     <- waitForSize(queue, -1)
        _     <- f.interrupt
        size  <- queue.size
      } yield assert(size)(equalTo(0))
    } @@ zioTag(interruption),
    test("take on an empty queue is blocked on the taking fiber") {
      for {
        queue <- Queue.bounded[Int](100)
        f     <- queue.take.fork
        blockingOn <- f.status
                        .collect(()) { case Fiber.Status.Suspended(_, _, blockingOn) =>
                          blockingOn
                        }
                        .eventually
        _     <- queue.offer(1)
        taken <- f.join
      } yield assertTrue(blockingOn == f.id, taken == 1)
    },
    test("offer interruption") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.offer(1)
        _     <- queue.offer(1)
        f     <- queue.offer(1).fork
        _     <- waitForSize(queue, 3)
        _     <- f.interrupt
        size  <- queue.size
      } yield assert(size)(equalTo(2))
    } @@ zioTag(interruption),
    test("queue is ordered") {
      for {
        queue <- Queue.unbounded[Int]
        _     <- queue.offer(1)
        _     <- queue.offer(2)
        _     <- queue.offer(3)
        v1    <- queue.take
        v2    <- queue.take
        v3    <- queue.take
      } yield assert(v1)(equalTo(1)) &&
        assert(v2)(equalTo(2)) &&
        assert(v3)(equalTo(3))
    },
    test("takeAll") {
      for {
        queue <- Queue.unbounded[Int]
        _     <- queue.offer(1)
        _     <- queue.offer(2)
        _     <- queue.offer(3)
        v     <- queue.takeAll
      } yield assert(v)(equalTo(Chunk(1, 2, 3)))
    },
    test("takeAll with empty queue") {
      for {
        queue <- Queue.unbounded[Int]
        c     <- queue.takeAll
        _     <- queue.offer(1)
        _     <- queue.take
        v     <- queue.takeAll
      } yield assert(c)(equalTo(Chunk.empty)) &&
        assert(v)(equalTo(Chunk.empty))
    },
    test("takeAll doesn't return more than the queue size") {
      for {
        queue <- Queue.bounded[Int](4)
        values = List(1, 2, 3, 4)
        _     <- values.map(queue.offer).foldLeft(ZIO.succeed(false))(_ *> _)
        _     <- queue.offer(5).fork
        _     <- waitForSize(queue, 5)
        v     <- queue.takeAll
        c     <- queue.take
      } yield assert(v.toSet)(equalTo(values.toSet)) &&
        assert(c)(equalTo(5))
    },
    test("takeUpTo") {
      for {
        queue <- Queue.bounded[Int](100)
        _     <- queue.offer(10)
        _     <- queue.offer(20)
        chunk <- queue.takeUpTo(2)
      } yield assert(chunk)(equalTo(Chunk(10, 20)))
    },
    test("takeUpTo with empty queue") {
      for {
        queue <- Queue.bounded[Int](100)
        chunk <- queue.takeUpTo(2)
      } yield assert(chunk.isEmpty)(isTrue)
    },
    test("takeUpTo with empty queue, with max higher than queue size") {
      for {
        queue <- Queue.bounded[Int](100)
        chunk <- queue.takeUpTo(101)
      } yield assert(chunk.isEmpty)(isTrue)
    },
    test("takeUpTo with remaining items") {
      for {
        queue <- Queue.bounded[Int](100)
        _     <- queue.offer(10)
        _     <- queue.offer(20)
        _     <- queue.offer(30)
        _     <- queue.offer(40)
        chunk <- queue.takeUpTo(2)
      } yield assert(chunk)(equalTo(Chunk(10, 20)))
    },
    test("takeUpTo with not enough items") {
      for {
        queue <- Queue.bounded[Int](100)
        _     <- queue.offer(10)
        _     <- queue.offer(20)
        _     <- queue.offer(30)
        _     <- queue.offer(40)
        chunk <- queue.takeUpTo(10)
      } yield assert(chunk)(equalTo(Chunk(10, 20, 30, 40)))
    },
    test("takeUpTo 0") {
      for {
        queue <- Queue.bounded[Int](100)
        _     <- queue.offer(10)
        _     <- queue.offer(20)
        _     <- queue.offer(30)
        _     <- queue.offer(40)
        chunk <- queue.takeUpTo(0)
      } yield assert(chunk.isEmpty)(isTrue)
    },
    test("takeUpTo -1") {
      for {
        queue <- Queue.bounded[Int](100)
        _     <- queue.offer(10)
        chunk <- queue.takeUpTo(-1)
      } yield assert(chunk.isEmpty)(isTrue)
    },
    test("takeUpTo Int.MaxValue") {
      for {
        queue <- Queue.bounded[Int](100)
        _     <- queue.offer(10)
        chunk <- queue.takeUpTo(Int.MaxValue)
      } yield assert(chunk)(equalTo(Chunk(10)))
    },
    test("multiple takeUpTo") {
      for {
        queue  <- Queue.bounded[Int](100)
        _      <- queue.offer(10)
        _      <- queue.offer(20)
        chunk1 <- queue.takeUpTo(2)
        _      <- queue.offer(30)
        _      <- queue.offer(40)
        chunk2 <- queue.takeUpTo(2)
      } yield assert(chunk1)(equalTo(Chunk(10, 20))) &&
        assert(chunk2)(equalTo(Chunk(30, 40)))
    },
    test("consecutive takeUpTo") {
      for {
        queue  <- Queue.bounded[Int](100)
        _      <- queue.offer(10)
        _      <- queue.offer(20)
        _      <- queue.offer(30)
        _      <- queue.offer(40)
        chunk1 <- queue.takeUpTo(2)
        chunk2 <- queue.takeUpTo(2)
      } yield assert(chunk1)(equalTo(Chunk(10, 20))) &&
        assert(chunk2)(equalTo(Chunk(30, 40)))
    },
    test("takeUpTo doesn't return back-pressured offers") {
      for {
        queue <- Queue.bounded[Int](4)
        values = List(1, 2, 3, 4)
        _     <- values.map(queue.offer).foldLeft(ZIO.succeed(false))(_ *> _)
        f     <- queue.offer(5).fork
        _     <- waitForSize(queue, 5)
        c     <- queue.takeUpTo(5)
        _     <- f.interrupt
      } yield assert(c)(equalTo(Chunk(1, 2, 3, 4)))
    },
    suite("takeBetween")(
      test("returns immediately if there is enough elements") {
        for {
          queue <- Queue.bounded[Int](100)
          _     <- queue.offer(10)
          _     <- queue.offer(20)
          _     <- queue.offer(30)
          res   <- queue.takeBetween(2, 5)
        } yield assert(res)(equalTo(Chunk(10, 20, 30)))
      },
      test("returns an empty list if boundaries are inverted") {
        for {
          queue <- Queue.bounded[Int](100)
          _     <- queue.offer(10)
          _     <- queue.offer(20)
          _     <- queue.offer(30)
          res   <- queue.takeBetween(5, 2)
        } yield assert(res)(isEmpty)
      },
      test("returns an empty list if boundaries are negative") {
        for {
          queue <- Queue.bounded[Int](100)
          _     <- queue.offer(10)
          _     <- queue.offer(20)
          _     <- queue.offer(30)
          res   <- queue.takeBetween(-5, -2)
        } yield assert(res)(isEmpty)
      },
      test("blocks until a required minimum of elements is collected") {
        for {
          queue  <- Queue.bounded[Int](100)
          updater = queue.offer(10).forever
          getter  = queue.takeBetween(5, 10)
          res    <- getter.race(updater)
        } yield assert(res)(hasSize(isGreaterThanEqualTo(5)))
      },
      test("returns a single-element chunk when it waits for the only element") {
        for {
          queue <- Queue.bounded[Int](100)
          f     <- queue.takeBetween(1, 16).fork
          _     <- waitForSize(queue, -1)
          _     <- queue.offer(10)
          res   <- f.join
        } yield {
          val isSingleChunk = res.getClass == Chunk.single(10).getClass
          assertTrue(res == Chunk(10), isSingleChunk)
        }
      },
      test("returns a null element it waits for") {
        for {
          queue <- Queue.bounded[String](100)
          f     <- queue.takeBetween(1, 16).fork
          _     <- waitForSize(queue, -1)
          _     <- queue.offer(null)
          res   <- f.join
        } yield assertTrue(res == Chunk(null), res.length == 1)
      },
      test("collects the elements it waits for one at a time in order") {
        for {
          queue <- Queue.bounded[Int](100)
          f     <- queue.takeBetween(3, 16).fork
          _     <- ZIO.foreachDiscard(List(10, 20, 30))(i => waitForSize(queue, -1) *> queue.offer(i))
          res   <- f.join
        } yield assertTrue(res == Chunk(10, 20, 30))
      },
      test("returns elements in the correct order") {
        check(Gen.chunkOf(Gen.int(-10, 10))) { as =>
          for {
            queue <- Queue.bounded[Int](100)
            f     <- ZIO.foreach(as)(queue.offer).fork
            bs    <- queue.takeBetween(as.length, as.length)
            _     <- f.interrupt
          } yield assert(as)(equalTo(bs))
        }
      }
    ),
    suite("takeN")(
      test("returns immediately if there is enough elements") {
        for {
          queue <- Queue.bounded[Int](100)
          _     <- queue.offerAll(List(1, 2, 3, 4, 5))
          res   <- queue.takeN(3)
        } yield assert(res)(equalTo(Chunk(1, 2, 3)))
      },
      test("returns an empty list if a negative number or zero is specified") {
        for {
          queue       <- Queue.bounded[Int](100)
          _           <- queue.offerAll(List(1, 2, 3))
          resNegative <- queue.takeN(-3)
          resZero     <- queue.takeN(0)
        } yield assert(resNegative)(isEmpty) && assert(resZero)(isEmpty)
      },
      test("blocks until the required number of elements is available") {
        for {
          queue  <- Queue.bounded[Int](100)
          updater = queue.offer(10).forever
          getter  = queue.takeN(5)
          res    <- getter.race(updater)
        } yield assert(res)(hasSize(equalTo(5)))
      }
    ),
    test("offerAll with takeAll") {
      for {
        queue <- Queue.bounded[Int](10)
        orders = Chunk.fromIterable(Range.inclusive(1, 10))
        _     <- queue.offerAll(orders)
        _     <- waitForSize(queue, 10)
        l     <- queue.takeAll
      } yield assert(l)(equalTo(orders))
    },
    test("offerAll with takeAll and back pressure") {
      for {
        queue <- Queue.bounded[Int](2)
        orders = Range.inclusive(1, 3).toList
        f     <- queue.offerAll(orders).fork
        size  <- waitForSize(queue, 3)
        c     <- queue.takeAll
        _     <- f.interrupt
      } yield assert(size)(equalTo(3)) &&
        assert(c)(equalTo(Chunk(1, 2)))
    },
    test("offerAll with takeAll and back pressure + interruption") {
      for {
        queue  <- Queue.bounded[Int](2)
        orders1 = Chunk.fromIterable(Range.inclusive(1, 2))
        orders2 = Chunk.fromIterable(Range.inclusive(3, 4))
        _      <- queue.offerAll(orders1)
        f      <- queue.offerAll(orders2).fork
        _      <- waitForSize(queue, 4)
        _      <- f.interrupt
        l1     <- queue.takeAll
        l2     <- queue.takeAll
      } yield assert(l1)(equalTo(orders1)) &&
        assert(l2)(equalTo(Chunk.empty))
    } @@ zioTag(interruption),
    test("offerAll with takeAll and back pressure, check ordering") {
      for {
        queue <- Queue.bounded[Int](64)
        orders = Chunk.fromIterable(Range.inclusive(1, 128))
        f     <- queue.offerAll(orders).fork
        _     <- waitForSize(queue, 128)
        l     <- queue.takeAll
        _     <- f.interrupt
      } yield assert(l)(equalTo(Chunk.fromIterable(Range.inclusive(1, 64))))
    },
    test("offerAll with pending takers") {
      for {
        queue  <- Queue.bounded[Int](50)
        orders  = Range.inclusive(1, 100).toList
        takers <- ZIO.forkAll(List.fill(100)(queue.take))
        _      <- waitForSize(queue, -100)
        _      <- queue.offerAll(orders)
        l      <- takers.join
        s      <- queue.size
      } yield assert(l.toSet)(equalTo(orders.toSet)) &&
        assert(s)(equalTo(0))
    },
    test("offerAll with pending takers, check ordering") {
      for {
        queue  <- Queue.bounded[Int](256)
        orders  = Range.inclusive(1, 128).toList
        takers <- ZIO.forkAll(List.fill(64)(queue.take))
        _      <- waitForSize(queue, -64)
        _      <- queue.offerAll(orders)
        l      <- takers.join
        s      <- queue.size
        values  = orders.take(64)
      } yield assert(l.toSet)(equalTo(values.toSet)) &&
        assert(s)(equalTo(64))
    },
    test("offerAll with pending takers, check ordering of taker resolution") {
      for {
        queue  <- Queue.bounded[Int](200)
        values  = Range.inclusive(1, 100).toList
        takers <- ZIO.forkAll(List.fill(100)(queue.take))
        _      <- waitForSize(queue, -100)
        f      <- ZIO.forkAll(List.fill(100)(queue.take))
        _      <- waitForSize(queue, -200)
        _      <- queue.offerAll(values)
        l      <- takers.join
        s      <- queue.size
        _      <- f.interrupt
      } yield assert(l.toSet)(equalTo(values.toSet)) &&
        assert(s)(equalTo(-100))
    },
    test("offerAll with take and back pressure") {
      for {
        queue <- Queue.bounded[Int](2)
        orders = Range.inclusive(1, 3).toList
        _     <- queue.offerAll(orders).fork
        _     <- waitForSize(queue, 3)
        v1    <- queue.take
        v2    <- queue.take
        v3    <- queue.take
      } yield assert(v1)(equalTo(1)) &&
        assert(v2)(equalTo(2)) &&
        assert(v3)(equalTo(3))
    },
    test("multiple offerAll with back pressure") {
      for {
        queue  <- Queue.bounded[Int](2)
        orders  = Range.inclusive(1, 3).toList
        orders2 = Range.inclusive(4, 5).toList
        _      <- queue.offerAll(orders).fork
        _      <- waitForSize(queue, 3)
        _      <- queue.offerAll(orders2).fork
        _      <- waitForSize(queue, 5)
        v1     <- queue.take
        v2     <- queue.take
        v3     <- queue.take
        v4     <- queue.take
        v5     <- queue.take
      } yield assert(v1)(equalTo(1)) &&
        assert(v2)(equalTo(2)) &&
        assert(v3)(equalTo(3)) &&
        assert(v4)(equalTo(4)) &&
        assert(v5)(equalTo(5))
    },
    test("offerAll + takeAll, check ordering") {
      for {
        queue <- Queue.bounded[Int](1000)
        orders = Range.inclusive(2, 1000).toList
        _     <- queue.offer(1)
        _     <- queue.offerAll(orders)
        _     <- waitForSize(queue, 1000)
        v1    <- queue.takeAll
      } yield assert(v1)(equalTo(Chunk.fromIterable(Range.inclusive(1, 1000))))
    },
    test("combination of offer, offerAll, take, takeAll") {
      for {
        queue <- Queue.bounded[Int](32)
        orders = Chunk.fromIterable(Range.inclusive(3, 35))
        _     <- queue.offer(1)
        _     <- queue.offer(2)
        _     <- queue.offerAll(orders).fork
        _     <- waitForSize(queue, 35)
        v     <- queue.takeAll
        v1    <- queue.take
        v2    <- queue.take
        v3    <- queue.take
      } yield assert(v)(equalTo(Chunk.fromIterable(Range.inclusive(1, 32)))) &&
        assert(v1)(equalTo(33)) &&
        assert(v2)(equalTo(34)) &&
        assert(v3)(equalTo(35))
    },
    test("shutdown with take fiber") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](3)
        f      <- queue.take.fork
        _      <- waitForSize(queue, -1)
        _      <- queue.shutdown
        res    <- f.join.sandbox.either
      } yield assert(res.left.map(_.untraced))(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with offer fiber") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](2)
        _      <- queue.offer(1)
        _      <- queue.offer(1)
        f      <- queue.offer(1).fork
        _      <- waitForSize(queue, 3)
        _      <- queue.shutdown
        res    <- f.join.sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with offer") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](1)
        _      <- queue.shutdown
        res    <- queue.offer(1).sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with take") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](1)
        _      <- queue.shutdown
        res    <- queue.take.sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with take on a non-empty queue") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](1)
        _      <- queue.offer(1)
        _      <- queue.shutdown
        res    <- queue.take.sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with takeAll") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](1)
        _      <- queue.shutdown
        res    <- queue.takeAll.sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with takeUpTo") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](1)
        _      <- queue.shutdown
        res    <- queue.takeUpTo(1).sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("shutdown with size") {
      for {
        selfId <- ZIO.fiberId
        queue  <- Queue.bounded[Int](1)
        _      <- queue.shutdown
        res    <- queue.size.sandbox.either
      } yield assert(res)(isLeft(equalTo(Cause.interrupt(selfId))))
    },
    test("back-pressured offer completes after take") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.offerAll(List(1, 2))
        f     <- queue.offer(3).fork
        _     <- waitForSize(queue, 3)
        v1    <- queue.take
        v2    <- queue.take
        _     <- f.join
      } yield assert(v1)(equalTo(1)) &&
        assert(v2)(equalTo(2))
    },
    test("back-pressured offer completes after takeAll") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.offerAll(List(1, 2))
        f     <- queue.offer(3).fork
        _     <- waitForSize(queue, 3)
        v1    <- queue.takeAll
        _     <- f.join
      } yield assert(v1)(equalTo(Chunk(1, 2)))
    },
    test("back-pressured offer completes after takeUpTo") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.offerAll(List(1, 2))
        f     <- queue.offer(3).fork
        _     <- waitForSize(queue, 3)
        v1    <- queue.takeUpTo(2)
        _     <- f.join
      } yield assert(v1)(equalTo(Chunk(1, 2)))
    },
    test("back-pressured offerAll completes after takeAll") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.offerAll(List(1, 2))
        f     <- queue.offerAll(List(3, 4, 5)).fork
        _     <- waitForSize(queue, 5)
        v1    <- queue.takeAll
        v2    <- queue.takeAll
        v3    <- queue.takeAll
        _     <- f.join
      } yield assert(v1)(equalTo(Chunk(1, 2))) &&
        assert(v2)(equalTo(Chunk(3, 4))) &&
        assert(v3)(equalTo(Chunk(5)))
    },
    test("sliding strategy with offer") {
      for {
        queue <- Queue.sliding[Int](2)
        _     <- queue.offer(1)
        v1    <- queue.offer(2)
        v2    <- queue.offer(3)
        l     <- queue.takeAll
      } yield assert(l)(equalTo(Chunk(2, 3))) &&
        assert(v1)(isTrue) &&
        assert(v2)(isTrue)
    },
    test("sliding strategy with offerAll") {
      for {
        queue <- Queue.sliding[Int](2)
        v     <- queue.offerAll(List(1, 2, 3))
        size  <- queue.size
      } yield assert(size)(equalTo(2)) &&
        assert(v)(isEmpty)
    },
    test("sliding strategy with enough capacity") {
      for {
        queue <- Queue.sliding[Int](100)
        _     <- queue.offer(1)
        _     <- queue.offer(2)
        _     <- queue.offer(3)
        l     <- queue.takeAll
      } yield assert(l)(equalTo(Chunk(1, 2, 3)))
    },
    test("sliding strategy with offerAll and takeAll") {
      for {
        queue <- Queue.sliding[Int](2)
        v1    <- queue.offerAll(Iterable(1, 2, 3, 4, 5, 6))
        l     <- queue.takeAll
      } yield assert(l)(equalTo(Chunk(5, 6))) &&
        assert(v1)(isEmpty)
    },
    test("awaitShutdown") {
      for {
        queue <- Queue.bounded[Int](3)
        p     <- Promise.make[Nothing, Boolean]
        _     <- (queue.awaitShutdown *> p.succeed(true)).fork
        _     <- queue.shutdown
        res   <- p.await
      } yield assert(res)(isTrue)
    },
    test("multiple awaitShutdown") {
      for {
        queue <- Queue.bounded[Int](3)
        p1    <- Promise.make[Nothing, Boolean]
        p2    <- Promise.make[Nothing, Boolean]
        _     <- (queue.awaitShutdown *> p1.succeed(true)).fork
        _     <- (queue.awaitShutdown *> p2.succeed(true)).fork
        _     <- queue.shutdown
        res1  <- p1.await
        res2  <- p2.await
      } yield assert(res1)(isTrue) &&
        assert(res2)(isTrue)
    },
    test("awaitShutdown when queue is already shutdown") {
      for {
        queue <- Queue.bounded[Int](3)
        _     <- queue.shutdown
        p     <- Promise.make[Nothing, Boolean]
        _     <- (queue.awaitShutdown *> p.succeed(true)).fork
        res   <- p.await
      } yield assert(res)(isTrue)
    },
    test("dropping strategy with offerAll") {
      for {
        capacity <- ZIO.succeed(4)
        queue    <- Queue.dropping[Int](capacity)
        iter      = Range.inclusive(1, 5)
        _        <- queue.offerAll(iter)
        ta       <- queue.takeAll
      } yield assert(ta)(equalTo(Chunk(1, 2, 3, 4)))
    },
    test("dropping strategy with offerAll, check offer returns false") {
      for {
        capacity <- ZIO.succeed(2)
        queue    <- Queue.dropping[Int](capacity)
        v1       <- queue.offerAll(Iterable(1, 2, 3, 4, 5, 6))
        _        <- queue.takeAll
      } yield assert(v1)(equalTo(Chunk(3, 4, 5, 6)))
    },
    test("dropping strategy with offerAll, check ordering") {
      for {
        capacity <- ZIO.succeed(128)
        queue    <- Queue.dropping[Int](capacity)
        iter      = Range.inclusive(1, 256)
        _        <- queue.offerAll(iter)
        ta       <- queue.takeAll
      } yield assert(ta)(equalTo(Chunk.fromIterable(Range.inclusive(1, 128))))
    },
    test("dropping strategy with pending taker") {
      for {
        capacity <- ZIO.succeed(2)
        queue    <- Queue.dropping[Int](capacity)
        iter      = Range.inclusive(1, 4)
        f        <- queue.take.fork
        _        <- waitForSize(queue, -1)
        oa       <- queue.offerAll(iter.toList)
        j        <- f.join
      } yield assert(j)(equalTo(1)) &&
        assert(oa)(equalTo(Chunk(4)))
    },
    test("sliding strategy with pending taker") {
      for {
        capacity <- ZIO.succeed(2)
        queue    <- Queue.sliding[Int](capacity)
        iter      = Range.inclusive(1, 4)
        _        <- queue.take.fork
        _        <- waitForSize(queue, -1)
        oa       <- queue.offerAll(iter.toList)
        t        <- queue.take
      } yield assert(t)(equalTo(3)) &&
        assert(oa)(isEmpty)
    },
    test("sliding strategy, check offerAll returns true") {
      for {
        capacity <- ZIO.succeed(5)
        queue    <- Queue.sliding[Int](capacity)
        iter      = Range.inclusive(1, 3)
        oa       <- queue.offerAll(iter.toList)
      } yield assert(oa)(isEmpty)
    },
    test("bounded strategy, check offerAll returns true") {
      for {
        capacity <- ZIO.succeed(5)
        queue    <- Queue.bounded[Int](capacity)
        iter      = Range.inclusive(1, 3)
        oa       <- queue.offerAll(iter.toList)
      } yield assert(oa)(isEmpty)
    },
    test("poll on empty queue") {
      for {
        queue <- Queue.bounded[Int](5)
        t     <- queue.poll
      } yield assert(t)(isNone)
    },
    test("poll on queue just emptied") {
      for {
        queue <- Queue.bounded[Int](5)
        iter   = Range.inclusive(1, 4)
        _     <- queue.offerAll(iter.toList)
        _     <- queue.takeAll
        t     <- queue.poll
      } yield assert(t)(isNone)
    },
    test("interrupting poll doesn't remove item from the queue") {
      for {
        q  <- Queue.unbounded[String]
        p  <- Promise.make[Nothing, Unit]
        ref = new AtomicReference[String]
        fib <- ZIO.uninterruptibleMask { restore =>
                 p.unsafe.succeed(())(implicitly, Unsafe)
                 restore(q.take).map(ref.set)
               }.forkDaemon
        _ <- (p.await *> fib.interrupt) zipPar q.offer("foo")
        s  = ref.get()
        out <- if (s eq null) {
                 // take was cancelled, item should be in q
                 q.poll.flatMap { item =>
                   if (item.isEmpty) ZIO.left("incorrect item: " + item)
                   else ZIO.right(())
                 }
               } else {
                 // take was completed, q should be empty
                 q.isEmpty.flatMap { empty =>
                   if (!empty) ZIO.left("nonempty q after completed take")
                   else ZIO.right(())
                 }
               }
      } yield assertTrue(out.isRight)
    } @@ jvm(nonFlaky(100000)),
    test("multiple polls") {
      for {
        queue <- Queue.bounded[Int](5)
        iter   = Range.inclusive(1, 2)
        _     <- queue.offerAll(iter.toList)
        t1    <- queue.poll
        t2    <- queue.poll
        t3    <- queue.poll
        t4    <- queue.poll
      } yield assert(t1)(isSome(equalTo(1))) &&
        assert(t2)(isSome(equalTo(2))) &&
        assert(t3)(isNone) &&
        assert(t4)(isNone)
    },
    test("queue isShutdown") {
      for {
        queue <- Queue.bounded[Int](5)
        r1    <- queue.isShutdown
        _     <- queue.offer(1)
        r2    <- queue.isShutdown
        _     <- queue.takeAll
        r3    <- queue.isShutdown
        _     <- queue.shutdown
        r4    <- queue.isShutdown
      } yield assert(r1)(isFalse) &&
        assert(r2)(isFalse) &&
        assert(r3)(isFalse) &&
        assert(r4)(isTrue)
    },
    test("shutdown race condition with offer") {
      for {
        q <- Queue.bounded[Int](2)
        f <- q.offer(1).forever.fork
        _ <- q.shutdown
        _ <- f.await
      } yield assertCompletes
    } @@ exceptJS(nonFlaky),
    test("shutdown race condition with take") {
      for {
        q <- Queue.bounded[Int](2)
        _ <- q.offer(1)
        _ <- q.offer(1)
        f <- q.take.forever.fork
        _ <- q.shutdown
        _ <- f.await
      } yield assertCompletes
    } @@ exceptJS(nonFlaky),
    suite("back-pressured bounded queue stress testing") {
      val genChunk = Gen.chunkOfBounded(20, 100)(smallInt)
      List(
        test("many to many unbounded parallelism") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue    <- Queue.bounded[Int](n)
              offerors <- ZIO.foreach(as)(a => queue.offer(a).fork)
              takers   <- ZIO.foreach(as)(_ => queue.take.fork)
              _        <- ZIO.foreach(offerors)(_.join)
              taken    <- ZIO.foreach(takers)(_.join)
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("many to many bounded parallelism") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue  <- Queue.bounded[Int](n)
              takers <- ZIO.foreachPar(as)(_ => queue.take).withParallelism(10).fork
              _      <- ZIO.foreachPar(as)(a => queue.offer(a)).withParallelism(10)
              taken  <- takers.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("single to many") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue  <- Queue.bounded[Int](n)
              takers <- ZIO.foreachPar(as)(_ => queue.take).withParallelism(10).fork
              _      <- ZIO.foreach(as)(a => queue.offer(a))
              taken  <- takers.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("many to single") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue <- Queue.bounded[Int](n)
              taker <- ZIO.foreach(as)(_ => queue.take).fork
              _     <- ZIO.foreachPar(as)(a => queue.offer(a)).withParallelism(10)
              taken <- taker.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("fewer to more") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue  <- Queue.bounded[Int](n)
              takers <- ZIO.foreachPar(as)(_ => queue.take).withParallelism(10).fork
              _      <- ZIO.foreachPar(as)(a => queue.offer(a)).withParallelism(3)
              taken  <- takers.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("more to fewer") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue  <- Queue.bounded[Int](n)
              takers <- ZIO.foreachPar(as)(_ => queue.take).withParallelism(3).fork
              _      <- ZIO.foreachPar(as)(a => queue.offer(a)).withParallelism(10)
              taken  <- takers.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("offer all to many consumers") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue  <- Queue.bounded[Int](n)
              takers <- ZIO.foreachPar(as)(_ => queue.take).withParallelism(10).fork
              _      <- queue.offerAll(as)
              taken  <- takers.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        },
        test("offer all to one consumers") {
          check(smallInt, genChunk) { (n, as) =>
            for {
              queue  <- Queue.bounded[Int](n)
              takers <- ZIO.foreach(as)(_ => queue.take).fork
              _      <- queue.offerAll(as)
              taken  <- takers.join
            } yield assertTrue(as.sorted == taken.sorted)
          }
        }
      )
    } @@ jvm(samples(500)) @@ sequential,
    test("isEmpty") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.take.fork
        _     <- waitForSize(queue, -1)
        empty <- queue.isEmpty
      } yield assertTrue(empty)
    },
    test("isFull") {
      for {
        queue <- Queue.bounded[Int](2)
        _     <- queue.offerAll(Chunk(1, 2, 3)).fork
        _     <- waitForSize(queue, 3)
        full  <- queue.isFull
      } yield assertTrue(full)
    },
    test("bounded queue preserves ordering") {
      for {
        queue   <- Queue.bounded[Int](16)
        expected = Chunk.fromIterable(0 until 100)
        _       <- queue.offerAll(expected).fork
        actual  <- queue.take.replicateZIO(100).map(Chunk.fromIterable)
      } yield assertTrue(actual == expected)
    } @@ exceptJS(nonFlaky(1000)),
    suite("suspension of take methods") {

      def testSuspension(takeF: Queue[?] => UIO[Any]): UIO[TestResult] =
        for {
          q <- Queue.unbounded[String]
          f <- takeF(q).fork
          _ <- f.status.repeatUntil(_.isSuspended)
          _ <- f.interrupt
        } yield assertCompletes

      List(
        test("take")(testSuspension(_.take)),
        test("takeN(1)")(testSuspension(_.takeN(1))),
        test("takeN(>1)")(testSuspension(_.takeN(10))),
        test("takeBetween with min 1")(testSuspension(_.takeBetween(1, 10))),
        test("takeBetween with min >= 1")(testSuspension(_.takeBetween(5, 10)))
      )
    } @@ TestAspect.timeout(5.seconds),
    test("offerAll does not silently drop messages (i10884)") {
      ZIO
        .foreachPar(1 to 1000)(_ =>
          for {
            queue  <- Queue.bounded[Int](10)
            pulled <- Ref.make[List[Int]](Nil)
            latch  <- CountdownLatch.make(5)
            fibers <-
              ZIO.foreach(1 to 5)(_ =>
                ZIO.uninterruptibleMask(r => r(latch.countDown *> queue.take).flatMap(v => pulled.update(v :: _))).fork
              )
            _         <- latch.await
            f         <- ZIO.foreachPar(fibers)(_.interrupt).fork // and then interrupt all of them
            remaining <- queue.offerAll(1 to 5)
            _         <- f.await
            items     <- queue.takeAll
            p         <- pulled.get
            total      = p.size + items.size + remaining.size
          } yield assertTrue(total == 5)
        )
        .map(_.foldLeft(assertTrue(true))(_ && _))
    } @@ exceptJS(nonFlaky),
    suite("sliding strategy loses the offer race (i10885)")(
      test("retries the unplaced values rather than dropping them") {
        // Simulates a competing producer that claims the space freed by the
        // drop inside `unsafeSlidingOffer`: the first `failures` bulk offers
        // come back entirely unplaced. The loop must retry with exactly those
        // values, or they are silently dropped.
        val failures = 1000
        val queue    = new FlakyOfferQueue[Int](failures)
        Queue.Strategy.Sliding[Int]().unsafeSlidingOffer(Chunk(1, 2, 3), queue)
        assertTrue(
          // capacity is 2, so 1 cannot survive the slide
          queue.accepted == List(2, 3),
          queue.offerAllCalls == failures + 1,
          // the queue reports one free slot and two values are in hand, so
          // each round drops exactly the one slot it is short
          queue.pollCalls == failures + 1
        )
      },
      test("terminates when the first bulk offer succeeds") {
        val queue = new FlakyOfferQueue[Int](0)
        Queue.Strategy.Sliding[Int]().unsafeSlidingOffer(Chunk(1, 2, 3), queue)
        assertTrue(
          queue.accepted == List(2, 3),
          queue.offerAllCalls == 1
        )
      },
      test("retries a single value without dropping when there is room") {
        // A single value goes through `offer`, not `offerAll`. The first
        // `failures` offers are rejected, and the loop must keep the value. The
        // queue always reports a free slot, so no round may drop anything.
        val failures = 1000
        val queue    = new FlakyOfferQueue[Int](failures)
        Queue.Strategy.Sliding[Int]().unsafeSlidingOffer(Chunk.single(1), queue)
        assertTrue(
          queue.accepted == List(1),
          queue.offerCalls == failures + 1,
          queue.pollCalls == 0
        )
      },
      test("places every value against a producer that keeps stealing the space") {
        // The queue starts full of another producer's values, and that producer
        // refills every slot we free for the first two rounds.
        // `Enqueue.offerAll` documents that a sliding queue returns no
        // leftovers, so the loop must keep displacing until our values are in.
        // The number of values it displaces to get there is not bounded.
        var next  = 0
        val queue = new EvictionWitnessQueue[Int](4, List(4, 4), () => { next -= 1; next })
        Queue.Strategy.Sliding[Int]().unsafeSlidingOffer(Chunk(1, 2, 3, 4), queue)
        assertTrue(
          queue.contents == List(1, 2, 3, 4),
          queue.evicted == (-1 to -12 by -1).toList
        )
      },
      test("retries the rest of a batch that was placed in part") {
        // The other producer takes two of the four slots we free in the first
        // round, so only 1 and 2 fit. The next round must drop the two stolen
        // values and place 3 and 4 behind 1 and 2.
        var next  = 0
        val queue = new EvictionWitnessQueue[Int](4, List(2), () => { next -= 1; next })
        Queue.Strategy.Sliding[Int]().unsafeSlidingOffer(Chunk(1, 2, 3, 4), queue)
        assertTrue(
          queue.contents == List(1, 2, 3, 4),
          queue.evicted == (-1 to -6 by -1).toList
        )
      }
    ) @@ TestAspect.timeout(30.seconds)
  )
}

object QueueSpecUtil {

  /**
   * A queue that rejects the first `failures` attempts to `offer` or
   * `offerAll`, placing nothing, simulating a competing producer that claims
   * the space freed by a concurrent drop.
   *
   * It reports one free slot, so a drop sized by the shortfall and one sized by
   * the whole batch differ, and `pollCalls` tells them apart.
   *
   * Only the members `unsafeSlidingOffer` calls are implemented.
   */
  final class FlakyOfferQueue[A](failures: Int) extends MutableConcurrentQueue[A] {
    private[this] var remaining: Int   = failures
    private[this] var acceptedReversed = List.empty[A]

    var offerCalls: Int    = 0
    var offerAllCalls: Int = 0
    var pollCalls: Int     = 0

    def accepted: List[A] = acceptedReversed.reverse

    override val capacity: Int = 2

    override def offerAll[A1 <: A](as: Iterable[A1]): Chunk[A1] = {
      offerAllCalls += 1
      if (remaining > 0) {
        remaining -= 1
        Chunk.fromIterable(as)
      } else {
        acceptedReversed = as.toList.reverse ::: acceptedReversed
        Chunk.empty
      }
    }

    override def offer(a: A): Boolean = {
      offerCalls += 1
      if (remaining > 0) {
        remaining -= 1
        false
      } else {
        acceptedReversed = a :: acceptedReversed
        true
      }
    }

    override def poll(default: A): A = {
      pollCalls += 1
      default
    }

    // one slot free, so the shortfall for the two values in hand is one, not
    // two: a drop sized by `remaining.length` instead would poll twice
    override def size(): Int = capacity - 1

    override def pollUpTo(n: Int): Chunk[A] = ???
    override def enqueuedCount(): Long      = ???
    override def dequeuedCount(): Long      = ???
    override def isEmpty(): Boolean         = ???
    override def isFull(): Boolean          = ???
  }

  /**
   * A full queue in which a concurrent producer takes some of the slots we free
   * before we can use them. `steals` holds the number of slots it takes in each
   * round, and `stolen` makes the values it puts there. It takes none after the
   * last of `steals`.
   *
   * `evicted` records the values our drops remove, in order.
   */
  final class EvictionWitnessQueue[A](override val capacity: Int, steals: List[Int], stolen: () => A)
      extends MutableConcurrentQueue[A] {
    private[this] var remainingSteals = steals

    var contents: List[A] = Nil
    var evicted: List[A]  = Nil

    // start full of values belonging to someone else
    contents = List.fill(capacity)(stolen())

    override def poll(default: A): A =
      contents match {
        case Nil => default
        case head :: rest =>
          contents = rest
          evicted = evicted :+ head
          head
      }

    override def offerAll[A1 <: A](as: Iterable[A1]): Chunk[A1] = {
      contents = contents ::: List.fill(remainingSteals.headOption.getOrElse(0))(stolen())
      remainingSteals = remainingSteals.drop(1)
      val (placed, unplaced) = as.toList.splitAt(capacity - contents.length)
      contents = contents ::: placed
      Chunk.fromIterable(unplaced)
    }

    override def size(): Int = contents.length

    override def offer(a: A): Boolean       = ???
    override def pollUpTo(n: Int): Chunk[A] = ???
    override def enqueuedCount(): Long      = ???
    override def dequeuedCount(): Long      = ???
    override def isEmpty(): Boolean         = ???
    override def isFull(): Boolean          = ???
  }

  def waitForValue[T](ref: UIO[T], value: T): UIO[T] =
    Live.live((ref <* Clock.sleep(10.millis)).repeatUntil(_ == value))

  def waitForSize[A](queue: Queue[A], size: Int): UIO[Int] =
    waitForValue(queue.size, size)

  val smallInt: Gen[Any, Int] =
    Gen.small(Gen.const(_), 1)
}
