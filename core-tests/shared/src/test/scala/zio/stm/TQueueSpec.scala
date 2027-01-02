package zio.stm

import zio.{Chunk, ZIOBaseSpec}
import zio.test.Assertion._
import zio.test._

object TQueueSpec extends ZIOBaseSpec {

  def spec = suite("TQueue")(
    suite("factories")(
      test("bounded") {
        val capacity = 5
        val tq       = TQueue.bounded[Int](capacity).map(_.capacity)
        assertZIO(tq.commit)(equalTo(capacity))
      },
      test("unbounded") {
        val tq = TQueue.unbounded[Int].map(_.capacity)
        assertZIO(tq.commit)(equalTo(Int.MaxValue))
      }
    ),
    suite("insertion and removal")(
      test("offer & take") {
        val tx = for {
          tq    <- TQueue.bounded[Int](5)
          _     <- tq.offer(1)
          _     <- tq.offer(2)
          _     <- tq.offer(3)
          one   <- tq.take
          two   <- tq.take
          three <- tq.take
        } yield List(one, two, three)
        assertZIO(tx.commit)(equalTo(List(1, 2, 3)))
      },
      test("take keeps the order across offers between takes") {
        val tx = for {
          tq <- TQueue.unbounded[Int]
          _  <- tq.offerAll(List(1, 2))
          a  <- tq.take
          _  <- tq.offer(3)
          b  <- tq.take
          c  <- tq.take
          s  <- tq.size
        } yield (List(a, b, c), s)
        assertZIO(tx.commit)(equalTo((List(1, 2, 3), 0)))
      },
      test("take on an empty queue retries") {
        val tx = for {
          tq <- TQueue.bounded[Int](5)
          a  <- tq.take.orElse(STM.succeed(-1))
          _  <- tq.offer(1)
          b  <- tq.take.orElse(STM.succeed(-1))
          c  <- tq.take.orElse(STM.succeed(-1))
        } yield List(a, b, c)
        assertZIO(tx.commit)(equalTo(List(-1, 1, -1)))
      },
      test("take on an empty queue waits for an offer") {
        for {
          tq    <- TQueue.bounded[Int](5).commit
          fiber <- tq.take.commit.fork
          _     <- tq.offer(42).commit
          v     <- fiber.join
        } yield assert(v)(equalTo(42))
      },
      test("offer to a full sliding queue drops the oldest value") {
        val tx = for {
          tq  <- TQueue.sliding[Int](2)
          r1  <- tq.offer(1)
          r2  <- tq.offer(2)
          r3  <- tq.offer(3)
          a   <- tq.take
          r4  <- tq.offer(4)
          r5  <- tq.offer(5)
          all <- tq.takeAll
        } yield (List(r1, r2, r3, r4, r5), a, all)
        assertZIO(tx.commit)(equalTo((List(true, true, true, true, true), 2, Chunk(4, 5))))
      },
      test("offer to a sliding queue of capacity 0 keeps it empty") {
        val tx = for {
          tq  <- TQueue.sliding[Int](0)
          r   <- tq.offer(1)
          all <- tq.takeAll
        } yield (r, all)
        assertZIO(tx.commit)(equalTo((true, Chunk.empty)))
      },
      test("takeUpTo") {
        val tx = for {
          tq   <- TQueue.bounded[Int](5)
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          ans  <- tq.takeUpTo(3)
          size <- tq.size
        } yield (ans, size)
        assertZIO(tx.commit)(equalTo((Chunk(1, 2, 3), 2)))
      },
      test("offerAll to a sliding queue keeps the newest values") {
        val tx = for {
          tq     <- TQueue.sliding[Int](3)
          r1     <- tq.offerAll(List(1, 2, 3, 4, 5))
          first  <- tq.peekAll
          r2     <- tq.offerAll(List(6, 7))
          second <- tq.takeAll
        } yield (r1, first, r2, second)
        assertZIO(tx.commit)(equalTo((true, Chunk(3, 4, 5), true, Chunk(5, 6, 7))))
      },
      test("offerAll & takeAll") {
        val tx = for {
          tq  <- TQueue.bounded[Int](5)
          _   <- tq.offerAll(List(1, 2, 3, 4, 5))
          ans <- tq.takeAll
        } yield ans
        assertZIO(tx.commit)(equalTo(Chunk(1, 2, 3, 4, 5)))
      },
      test("takeUpTo") {
        val tx = for {
          tq   <- TQueue.bounded[Int](5)
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          ans  <- tq.takeUpTo(3)
          size <- tq.size
        } yield (ans, size)
        assertZIO(tx.commit)(equalTo((Chunk(1, 2, 3), 2)))
      },
      test("takeUpTo larger than container") {
        val tx = for {
          tq   <- TQueue.bounded[Int](5)
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          ans  <- tq.takeUpTo(7)
          size <- tq.size
        } yield (ans, size)
        assertZIO(tx.commit)(equalTo((Chunk(1, 2, 3, 4, 5), 0)))
      },
      test("poll value") {
        val tx = for {
          tq  <- TQueue.bounded[Int](5)
          _   <- tq.offerAll(List(1, 2, 3))
          ans <- tq.poll
        } yield ans
        assertZIO(tx.commit)(isSome(equalTo(1)))
      },
      test("poll empty queue") {
        val tx = for {
          tq  <- TQueue.bounded[Int](5)
          ans <- tq.poll
        } yield ans
        assertZIO(tx.commit)(isNone)
      },
      test("seek element") {
        val tx = for {
          tq   <- TQueue.bounded[Int](5)
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          ans  <- tq.seek(_ == 3)
          size <- tq.size
        } yield (ans, size)
        assertZIO(tx.commit)(equalTo((3, 2)))
      }
    ),
    suite("lookup")(
      test("size") {
        val tx = for {
          tq   <- TQueue.unbounded[Int]
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          size <- tq.size
        } yield size
        assertZIO(tx.commit)(equalTo(5))
      },
      test("peek the next value") {
        val tx = for {
          tq   <- TQueue.unbounded[Int]
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          next <- tq.peek
          size <- tq.size
        } yield (next, size)
        assertZIO(tx.commit)(equalTo((1, 5)))
      },
      test("peek on an empty queue retries") {
        val tx = for {
          tq   <- TQueue.bounded[Int](5)
          a    <- tq.peek.orElse(STM.succeed(-1))
          _    <- tq.offerAll(List(1, 2))
          _    <- tq.take
          _    <- tq.offer(3)
          b    <- tq.peek.orElse(STM.succeed(-1))
          size <- tq.size
        } yield (a, b, size)
        assertZIO(tx.commit)(equalTo((-1, 2, 2)))
      },
      test("peek all the values") {
        val tx = for {
          tq   <- TQueue.unbounded[Int]
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          ans  <- tq.peekAll
          size <- tq.size
        } yield (ans, size)
        assertZIO(tx.commit)(equalTo((Chunk(1, 2, 3, 4, 5), 5)))
      },
      test("peekOption value") {
        val tx = for {
          tq   <- TQueue.unbounded[Int]
          _    <- tq.offerAll(List(1, 2, 3, 4, 5))
          next <- tq.peekOption
          size <- tq.size
        } yield (next, size)
        assertZIO(tx.commit)(equalTo((Some(1), 5)))
      },
      test("peekOption empty queue") {
        val tx = for {
          tq   <- TQueue.bounded[Int](5)
          next <- tq.peekOption
        } yield next
        assertZIO(tx.commit)(isNone)
      },
      test("check isEmpty") {
        val tx = for {
          tq1 <- TQueue.unbounded[Int]
          tq2 <- TQueue.unbounded[Int]
          _   <- tq1.offerAll(List(1, 2, 3, 4, 5))
          qb1 <- tq1.isEmpty
          qb2 <- tq2.isEmpty
        } yield (qb1, qb2)
        assertZIO(tx.commit)(equalTo((false, true)))
      },
      test("check isFull") {
        val tx = for {
          tq1 <- TQueue.bounded[Int](5)
          tq2 <- TQueue.bounded[Int](5)
          _   <- tq1.offerAll(List(1, 2, 3, 4, 5))
          qb1 <- tq1.isFull
          qb2 <- tq2.isFull
        } yield (qb1, qb2)
        assertZIO(tx.commit)(equalTo((true, false)))
      }
    )
  )
}
