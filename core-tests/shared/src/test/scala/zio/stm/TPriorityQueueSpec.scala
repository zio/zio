package zio.stm

import zio.test.Assertion._
import zio.test._
import zio.{Chunk, ZIOBaseSpec}

object TPriorityQueueSpec extends ZIOBaseSpec {

  final case class Event(time: Int, description: String)

  implicit val eventOrdering: Ordering[Event] =
    Ordering.by(_.time)

  val genEvent: Gen[Any, Event] =
    for {
      time        <- Gen.int(-10, 10)
      description <- Gen.alphaNumericString
    } yield Event(time, description)

  val genEvents: Gen[Any, Chunk[Event]] =
    Gen.chunkOf(genEvent)

  val genPredicate: Gen[Any, Event => Boolean] =
    Gen.function(Gen.boolean)

  def spec = suite("TPriorityQueueSpec")(
    test("isEmpty") {
      check(genEvents) { as =>
        val transaction = for {
          queue <- TPriorityQueue.empty[Event]
          _     <- queue.offerAll(as)
          empty <- queue.isEmpty
        } yield empty
        assertZIO(transaction.commit)(equalTo(as.isEmpty))
      }
    },
    test("nonEmpty") {
      check(genEvents) { as =>
        val transaction = for {
          queue    <- TPriorityQueue.empty[Event]
          _        <- queue.offerAll(as)
          nonEmpty <- queue.nonEmpty
        } yield nonEmpty
        assertZIO(transaction.commit)(equalTo(as.nonEmpty))
      }
    },
    test("offerAll and takeAll") {
      check(genEvents) { as =>
        val transaction = for {
          queue  <- TPriorityQueue.empty[Event]
          _      <- queue.offerAll(as)
          values <- queue.takeAll
        } yield values
        assertZIO(transaction.commit)(hasSameElements(as) && isSorted)
      }
    },
    test("keeps its ordering after takeAll") {
      val transaction = for {
        queue  <- TPriorityQueue.make(Event(1, "a"))
        _      <- queue.takeAll
        _      <- queue.offer(Event(3, "c"))
        _      <- queue.offer(Event(2, "b"))
        values <- queue.takeAll
      } yield values
      transaction.commit.map(values => assertTrue(values == Chunk(Event(2, "b"), Event(3, "c"))))
    },
    test("removeIf") {
      check(genEvents, genPredicate) { (as, f) =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          _     <- queue.removeIf(f)
          list  <- queue.toChunk
        } yield list
        assertZIO(transaction.commit)(hasSameElements(as.filterNot(f)) && isSorted)
      }
    },
    test("retainIf") {
      check(Gen.listOf(genEvent), genPredicate) { (as, f) =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          _     <- queue.retainIf(f)
          list  <- queue.toList
        } yield list
        assertZIO(transaction.commit)(hasSameElements(as.filter(f)) && isSorted)
      }
    },
    test("take") {
      check(genEvents) { as =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          takes <- STM.collectAll(STM.replicate(as.length)(queue.take))
        } yield takes
        assertZIO(transaction.commit)(hasSameElements(as) && isSorted)
      }
    },
    test("peek, take and takeOption on an empty queue") {
      val transaction = for {
        queue <- TPriorityQueue.empty[Event]
        peek  <- queue.peek.orElse(STM.succeed(Event(-1, "none")))
        take  <- queue.take.orElse(STM.succeed(Event(-1, "none")))
        opt   <- queue.takeOption
      } yield (peek, take, opt)
      assertZIO(transaction.commit)(equalTo((Event(-1, "none"), Event(-1, "none"), None)))
    },
    test("peek, take and takeOption on a non-empty queue") {
      val transaction = for {
        queue <- TPriorityQueue.fromIterable(List(Event(2, "b"), Event(1, "a"), Event(2, "b"), Event(3, "c")))
        peek  <- queue.peek
        take  <- queue.take
        opt1  <- queue.takeOption
        opt2  <- queue.takeOption
        opt3  <- queue.takeOption
        opt4  <- queue.takeOption
      } yield (peek, take, List(opt1, opt2, opt3, opt4))
      assertZIO(transaction.commit)(
        equalTo(
          (Event(1, "a"), Event(1, "a"), List(Some(Event(2, "b")), Some(Event(2, "b")), Some(Event(3, "c")), None))
        )
      )
    },
    test("takeUpTo") {
      val gen = for {
        as <- genEvents
        n  <- Gen.int(0, as.length)
      } yield (as, n)
      check(gen) { case (as, n) =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          left  <- queue.takeUpTo(n)
          right <- queue.takeAll
        } yield left ++ right
        assertZIO(transaction.commit)(hasSameElements(as) && isSorted)
      }
    },
    test("toChunk") {
      check(genEvents) { as =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          list  <- queue.toChunk
        } yield list
        assertZIO(transaction.commit)(hasSameElements(as) && isSorted)
      }
    },
    test("toList") {
      check(genEvents) { as =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          list  <- queue.toList
        } yield list
        assertZIO(transaction.commit)(hasSameElements(as) && isSorted)
      }
    },
    test("toVector") {
      check(genEvents) { as =>
        val transaction = for {
          queue <- TPriorityQueue.fromIterable(as)
          list  <- queue.toVector
        } yield list
        assertZIO(transaction.commit)(hasSameElements(as) && isSorted)
      }
    }
  )
}
