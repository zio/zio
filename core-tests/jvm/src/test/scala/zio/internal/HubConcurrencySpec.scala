package zio.internal

import zio.test._
import zio.{Chunk, Hub => ZHub, Task, ZIO, ZIOBaseSpec}

import java.util.concurrent.{CyclicBarrier, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger

object HubConcurrencySpec extends ZIOBaseSpec {

  private val publishers  = 4
  private val subscribers = 3
  private val workers     = publishers + 2 * subscribers
  private val batches     = Chunk(1, 2, 3, 5).map(n => Chunk.fromIterable(1 to n))

  /**
   * In each round, publishers slide batches into a new hub and subscribers poll
   * it. Then every subscriber unsubscribes, as `Hub#shutdown` does, and the
   * publishers continue for a few more batches. No publisher may wait for a
   * slot that the last subscribers left behind.
   *
   * The threads are daemons, so a failure does not keep the JVM alive.
   */
  private def unsubscribeWhilePublishing(makeHub: () => Hub[Int]): Task[TestResult] =
    ZIO.attemptBlocking {
      val strategy = ZHub.Strategy.Sliding[Int]()
      val barrier  = new CyclicBarrier(workers + 1)
      val gone     = new AtomicInteger(0)
      val finished = new AtomicInteger(0)

      @volatile var stop                                        = false
      @volatile var hub: Hub[Int]                               = null
      @volatile var subscriptions: Chunk[Hub.Subscription[Int]] = Chunk.empty

      def worker(body: () => Unit): Unit = {
        val thread = new Thread(() => {
          barrier.await()
          while (!stop) {
            body()
            finished.incrementAndGet()
            barrier.await()
          }
        })
        thread.setDaemon(true)
        thread.start()
      }

      (0 until publishers).foreach { p =>
        worker { () =>
          var i     = p
          var after = 0
          while (after < 5) {
            val surplus = hub.publishAll(batches(i % batches.length))
            strategy.unsafeSlidingPublish(surplus, hub)
            i += 1
            if (gone.get == subscribers) after += 1
          }
        }
      }
      (0 until subscribers).foreach { s =>
        worker(() => while (gone.get < subscribers) subscriptions(s).poll(0))
        worker { () =>
          val start = java.lang.System.nanoTime()
          while (java.lang.System.nanoTime() - start < 5000L) ()
          subscriptions(s).unsubscribe()
          gone.incrementAndGet()
          ()
        }
      }

      val start = java.lang.System.nanoTime()
      var stuck = 0
      while (stuck == 0 && java.lang.System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2)) {
        hub = makeHub()
        subscriptions = Chunk.fill(subscribers)(hub.subscribe())
        gone.set(0)
        finished.set(0)
        barrier.await()
        val roundStart = java.lang.System.nanoTime()
        while (
          finished.get < workers &&
          java.lang.System.nanoTime() - roundStart < TimeUnit.SECONDS.toNanos(20)
        ) Thread.`yield`()
        stuck = workers - finished.get
      }
      stop = true
      if (stuck == 0) barrier.await()
      assertTrue(stuck == 0)
    }

  def spec = suite("HubConcurrencySpec")(
    suite("publishers finish after the last subscriber leaves (i10885)")(
      test("power of two capacity") {
        unsubscribeWhilePublishing(() => Hub.bounded[Int](2))
      },
      test("arbitrary capacity") {
        unsubscribeWhilePublishing(() => Hub.bounded[Int](3))
      }
    )
  ) @@ TestAspect.sequential
}
