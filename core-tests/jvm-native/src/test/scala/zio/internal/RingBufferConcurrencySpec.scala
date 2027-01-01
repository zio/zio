package zio.internal

import zio._
import zio.test._

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong}

object RingBufferConcurrencySpec extends ZIOBaseSpec {

  private val threads    = 4
  private val iterations = 200000
  private val batch      = Chunk.fromIterable(1 to 8)

  /**
   * The most values that `neverFull` and the dropping queue test can have in
   * the buffer at one time.
   */
  private val maxOccupancy = threads * batch.size

  /**
   * Runs `body` repeatedly on several threads. Returns the number of threads
   * that did not finish before the deadline.
   *
   * The threads are daemons, so a failure does not keep the process alive.
   */
  private def countStuck(body: () => Unit): Int = {
    val workers = List.fill(threads) {
      val worker = new Thread(() => {
        var i = 0
        while (i < iterations) {
          body()
          i += 1
        }
      })
      worker.setDaemon(true)
      worker
    }
    workers.foreach(_.start())

    val deadline = java.lang.System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    workers.foreach { worker =>
      val left = TimeUnit.NANOSECONDS.toMillis(deadline - java.lang.System.nanoTime())
      worker.join(math.max(1L, left))
    }
    workers.count(_.isAlive)
  }

  /**
   * Keeps the buffer nearly full while several threads offer in bulk and poll.
   * If `offerAll` pairs a stale `head` with a newer `tail`, the buffer looks as
   * if it held more than `capacity` values. If `offerAll` then moves `tail`
   * backwards, the threads can spin forever.
   */
  private def nearlyFull(queue: RingBuffer[Int]): Task[TestResult] =
    ZIO.attemptBlocking {
      val tailShrank = new AtomicBoolean(false)
      val lastTail   = ThreadLocal.withInitial[java.lang.Long](() => 0L)
      (1 to queue.capacity).foreach(queue.offer(_))

      val stuck = countStuck { () =>
        val surplus = queue.offerAll(batch)
        val tail    = queue.enqueuedCount()
        if (tail < lastTail.get) tailShrank.set(true)
        lastTail.set(tail)
        surplus.foreach { a =>
          queue.poll(0)
          queue.offer(a)
        }
      }

      val size = queue.size()
      assertTrue(stuck == 0, !tailShrank.get, size >= 0, size <= queue.capacity)
    }

  /**
   * Each thread polls as many values as it placed before it offers again. The
   * other threads therefore hold at most `maxOccupancy - batch.size` values,
   * and there is always room for a whole batch. Any surplus means that
   * `offerAll` reported a full buffer that was not full.
   */
  private def neverFull(queue: RingBuffer[Int]): Task[TestResult] =
    ZIO.attemptBlocking {
      val rejected = new AtomicLong(0L)

      val stuck = countStuck { () =>
        val surplus = queue.offerAll(batch).size
        if (surplus > 0) rejected.addAndGet(surplus.toLong)
        queue.pollUpTo(batch.size - surplus)
        ()
      }

      val rejectedValues = rejected.get
      val size           = queue.size()
      assertTrue(stuck == 0, rejectedValues == 0L, size == 0)
    }

  /**
   * The buffer starts with one value, and each thread offers a value before it
   * polls one. So it always holds at least one value, and at most one more for
   * each thread.
   */
  private def neverEmpty(queue: RingBuffer[Int]): Task[TestResult] =
    ZIO.attemptBlocking {
      val emptySeen = new AtomicLong(0L)
      val wrongSize = new AtomicLong(0L)
      queue.offer(0)

      val stuck = countStuck { () =>
        queue.offer(1)
        if (queue.isEmpty()) emptySeen.incrementAndGet()
        val size = queue.size()
        if (size < 1 || size > threads + 1) wrongSize.incrementAndGet()
        queue.poll(0)
        ()
      }

      val emptyResults = emptySeen.get
      val wrongSizes   = wrongSize.get
      assertTrue(stuck == 0, emptyResults == 0L, wrongSizes == 0L)
    }

  def spec = suite("RingBufferConcurrencySpec")(
    suite("isEmpty and size are right while other threads offer and poll")(
      test("power of two capacity") {
        neverEmpty(RingBufferPow2[Int](8))
      },
      test("arbitrary capacity") {
        neverEmpty(RingBufferArb[Int](9))
      }
    ),
    suite("offerAll accepts every value while there is room")(
      test("power of two capacity") {
        neverFull(RingBufferPow2[Int](maxOccupancy))
      },
      test("arbitrary capacity") {
        neverFull(RingBufferArb[Int](maxOccupancy + 1))
      },
      // Unlike the threads of the other tests, the fibers of this one can keep the process alive if `offerAll` hangs.
      test("dropping queue") {
        for {
          queue   <- Queue.dropping[Int](maxOccupancy)
          dropped <- Ref.make(0L)
          round = queue.offerAll(batch).flatMap { surplus =>
                    dropped.update(_ + surplus.size).when(surplus.nonEmpty) *>
                      queue.takeUpTo(batch.size - surplus.size)
                  }
          fiber         <- ZIO.foreachParDiscard(1 to threads)(_ => round.repeatN(iterations)).forkDaemon
          finished      <- Live.live(fiber.join.timeout(20.seconds))
          droppedValues <- dropped.get
        } yield assertTrue(finished.isDefined, droppedValues == 0L)
      }
    ),
    suite("offerAll does not hang when the buffer is nearly full")(
      test("power of two capacity") {
        nearlyFull(RingBufferPow2[Int](64))
      },
      test("arbitrary capacity") {
        nearlyFull(RingBufferArb[Int](63))
      }
    )
  ) @@ TestAspect.sequential
}
