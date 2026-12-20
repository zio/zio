package zio.internal

import zio._
import zio.test._
import zio.test.TestAspect.{flaky, jvmOnly}

import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}

object FiberSetSpec extends ZIOBaseSpec {
  final class Entry(val id: Int, @volatile var alive: Boolean = true)

  def spec =
    suite("FiberSetSpec")(
      test("basic add, remove, isEmpty, size, and null safety") {
        val set = FiberSet[Entry](16)
        val a   = new Entry(1)
        val b   = new Entry(2)

        assertTrue(
          set.isEmpty,
          set.size == 0,
          !set.add(null),
          !set.remove(null),
          set.add(a),
          !set.isEmpty,
          set.size == 1,
          set.add(b),
          set.size == 2,
          set.iterator().toSet == Set(a, b),
          set.remove(a),
          set.size == 1,
          !set.remove(a),
          set.iterator().toSet == Set(b),
          set.remove(b),
          set.isEmpty,
          set.size == 0
        )
      },
      test("handles overflow past nursery capacity accurately") {
        val set     = FiberSet[Entry](8)
        val entries = (1 to 500).map(new Entry(_)).toVector

        entries.foreach(set.add)
        val allPresent = set.iterator().toSet == entries.toSet

        val (toRemove, toKeep) = entries.splitAt(250)
        toRemove.foreach(set.remove)

        var seenByForeach = Set.empty[Entry]
        set.foreach(e => seenByForeach += e)

        assertTrue(
          allPresent,
          set.size == 250,
          set.iterator().toSet == toKeep.toSet,
          seenByForeach == toKeep.toSet
        )
      },
      test("respects isAlive predicate on eviction, iteration, foreach, and gc") {
        val set     = FiberSet[Entry](8, _.alive)
        val entries = (1 to 100).map(new Entry(_)).toVector
        entries.foreach(set.add)

        entries.filter(_.id % 2 == 0).foreach(_.alive = false)
        set.gc()

        val expected = entries.filter(_.alive).toSet
        var viaEach  = Set.empty[Entry]
        set.foreach(e => viaEach += e)

        assertTrue(
          set.size == 50,
          set.iterator().toSet == expected,
          viaEach == expected
        )
      },
      test("reclaims unreachable elements via ReferenceQueue after graduate and GC") {
        val set  = FiberSet[Entry](16)
        val kept = (1 to 50).map(new Entry(_)).toVector
        kept.foreach(set.add)

        var i = 0
        while (i < 500) {
          val _ = set.add(new Entry(1000 + i))
          i += 1
        }

        set.graduate()

        var attempt = 0
        while (attempt < 10 && set.size > 50) {
          java.lang.System.gc()
          Thread.sleep(20L)
          set.gc()
          attempt += 1
        }

        assertTrue(
          set.size == 50,
          set.iterator().toSet == kept.toSet
        )
      } @@ jvmOnly @@ flaky,
      test("high-churn short-lived additions do not leak memory") {
        val set = FiberSet[Entry](32)

        var i = 0
        while (i < 20000) {
          val _ = set.add(new Entry(i))
          i += 1
        }

        set.graduate()
        var attempt = 0
        while (attempt < 10 && set.size > 0) {
          java.lang.System.gc()
          Thread.sleep(20L)
          set.gc()
          attempt += 1
        }

        assertTrue(set.size == 0)
      } @@ jvmOnly @@ flaky,
      test("multi-threaded contention stress test (platform threads)") {
        ZIO.succeed {
          val set    = FiberSet[Entry](64)
          val pinned = (1 to 64).map(new Entry(_)).toVector
          pinned.foreach(set.add)

          val threads    = 8
          val iterations = 5000
          val pool       = Executors.newFixedThreadPool(threads)
          val start      = new CountDownLatch(1)
          val done       = new CountDownLatch(threads)
          val failure    = new AtomicReference[Throwable](null)
          val stop       = new AtomicBoolean(false)

          try {
            var t = 0
            while (t < threads) {
              val tid = t
              pool.execute(new Runnable {
                override def run(): Unit =
                  try {
                    start.await()
                    var i = 0
                    while (i < iterations && !stop.get()) {
                      val e = new Entry(tid * 100000 + i)
                      val _ = set.add(e)
                      if ((i & 31) == 0) {
                        val it = set.iterator()
                        var c  = 0
                        while (it.hasNext && c < 16) {
                          val _ = it.next()
                          c += 1
                        }
                      }
                      if ((i & 255) == 0) {
                        set.gc(force = false)
                      }
                      val _ = set.remove(e)
                      i += 1
                    }
                  } catch {
                    case ex: Throwable =>
                      val _ = failure.compareAndSet(null, ex)
                      stop.set(true)
                  } finally {
                    done.countDown()
                  }
              })
              t += 1
            }

            start.countDown()
            val finished = done.await(30L, TimeUnit.SECONDS)
            val iterSet  = set.iterator().toSet
            assertTrue(
              finished,
              failure.get() == null,
              pinned.forall(iterSet.contains)
            )
          } finally {
            pool.shutdownNow()
            val _ = pool.awaitTermination(5L, TimeUnit.SECONDS)
          }
        }
      } @@ jvmOnly,
      test("JDK 21 virtual threads stress test without monitor pinning") {
        ZIO.succeed {
          val vThreadExecutorOpt =
            try {
              val m = classOf[Executors].getMethod("newVirtualThreadPerTaskExecutor")
              Some(m.invoke(null).asInstanceOf[java.util.concurrent.ExecutorService])
            } catch {
              case _: NoSuchMethodException => None
            }

          vThreadExecutorOpt match {
            case None =>
              assertTrue(true)
            case Some(exec) =>
              val set    = FiberSet[Entry](64)
              val pinned = (1 to 32).map(new Entry(_)).toVector
              pinned.foreach(set.add)

              val tasks      = 128
              val iterations = 1000
              val start      = new CountDownLatch(1)
              val done       = new CountDownLatch(tasks)
              val failure    = new AtomicReference[Throwable](null)

              try {
                var t = 0
                while (t < tasks) {
                  val tid = t
                  exec.execute(new Runnable {
                    override def run(): Unit =
                      try {
                        start.await()
                        var i = 0
                        while (i < iterations) {
                          val e = new Entry(tid * 10000 + i)
                          val _ = set.add(e)
                          if ((i & 63) == 0) {
                            set.foreach(_ => ())
                          }
                          val _ = set.remove(e)
                          i += 1
                        }
                      } catch {
                        case ex: Throwable =>
                          val _ = failure.compareAndSet(null, ex)
                      } finally {
                        done.countDown()
                      }
                  })
                  t += 1
                }

                start.countDown()
                val finished = done.await(30L, TimeUnit.SECONDS)
                val iterSet  = set.iterator().toSet
                assertTrue(
                  finished,
                  failure.get() == null,
                  pinned.forall(iterSet.contains)
                )
              } finally {
                exec.shutdownNow()
                val _ = exec.awaitTermination(5L, TimeUnit.SECONDS)
              }
          }
        }
      } @@ jvmOnly,
      test("ZIO fiber children and roots tracking integration") {
        for {
          latch   <- Promise.make[Nothing, Unit]
          started <- Ref.make(0)
          parent <- ZIO
                      .foreachDiscard(1 to 40) { _ =>
                        (started.update(_ + 1) *> latch.await).fork
                      }
                      .flatMap { _ =>
                        ZIO.fiberId *> latch.await
                      }
                      .fork
          _     <- started.get.repeatUntil(_ == 40)
          kids  <- parent.children
          _     <- latch.succeed(())
          _     <- parent.interrupt
          after <- parent.children
        } yield assertTrue(kids.size == 40, after.isEmpty)
      }
    )
}
