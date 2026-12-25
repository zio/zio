package zio.internal

import zio.ZIOBaseSpec
import zio.test.Assertion._
import zio.test._

/*
 * This spec is just a sanity check and tests RingBuffer correctness
 * in a single-threaded case.
 *
 * Concurrent tests are run via jcstress and are in [[RingBufferConcurrencyTests]].
 */
object MutableConcurrentQueueSpec extends ZIOBaseSpec {

  def spec = suite("MutableConcurrentQueueSpec")(
    suite("Make a bounded MutableConcurrentQueue")(
      test("of capacity 1 return a queue of capacity 1") {
        val q = MutableConcurrentQueue.bounded(1)

        assert(q.capacity)(equalTo(1))
      },
      test("of capacity 2 return a queue of capacity 2") {
        val q = MutableConcurrentQueue.bounded(2)

        assert(q.capacity)(equalTo(2))
      },
      test("of capacity 3 return a queue of capacity 3") {
        val q = MutableConcurrentQueue.bounded(3)

        assert(q.capacity)(equalTo(3))
      }
    ),
    suite("With a RingBuffer of capacity 2")(
      test("`offer` of 2 items succeeds, further offers fail") {
        val q = MutableConcurrentQueue.bounded[Int](2)

        (assert(q.offer(1))(isTrue)
        && assert(q.size())(equalTo(1))
        && assert(q.offer(2))(isTrue)
        && assert(q.size())(equalTo(2))
        && assert(q.offer(3))(isFalse)
        && assert(q.isFull())(isTrue))
      },
      test(
        "`poll` of 2 items from full queue succeeds, further `poll`s return default value"
      ) {
        val q = MutableConcurrentQueue.bounded[Int](2)
        q.offer(1)
        q.offer(2)

        (assert(q.poll(-1))(equalTo(1))
        && assert(q.poll(-1))(equalTo(2))
        && assert(q.poll(-1))(equalTo(-1))
        && assert(q.isEmpty())(isTrue))
      }
    ),
    suite("With a queue of capacity 1")(
      test("`bounded(1)` counts no offers or polls") {
        val q = MutableConcurrentQueue.bounded[Int](1)
        q.offer(1)
        q.poll(-1)
        q.offer(2)

        (assert(q.enqueuedCount())(equalTo(0L))
        && assert(q.dequeuedCount())(equalTo(0L))
        && assert(q.size())(equalTo(1))
        && assert(q.poll(-1))(equalTo(2)))
      },
      test("the no-argument constructor counts offers and polls") {
        val q = new OneElementConcurrentQueue[Int]()
        q.offer(1)
        q.poll(-1)
        q.offer(2)

        (assert(q.enqueuedCount())(equalTo(2L))
        && assert(q.dequeuedCount())(equalTo(1L)))
      }
    )
  )
}
