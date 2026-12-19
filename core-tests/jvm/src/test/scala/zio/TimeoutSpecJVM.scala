package zio

import zio.test.TestAspect.timeout
import zio.test._

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean

object TimeoutSpecJVM extends ZIOBaseSpec {
  private def afterStart(started: CountDownLatch)(duration: Duration): Duration =
    if (started.await(2, TimeUnit.SECONDS)) duration
    else throw new IllegalStateException("The timed effect did not start")

  def spec = suite("TimeoutSpecJVM")(
    test("the live timeout duration is evaluated concurrently with the timed effect") {
      val started = new CountDownLatch(1)
      val effect  = ZIO.succeed(started.countDown()) *> ZIO.never

      Live.live(effect.timeout(afterStart(started)(1.millisecond))).map(result => assertTrue(result.isEmpty))
    },
    test("the timed effect waits for a duration thunk that has already started") {
      val started = new CountDownLatch(1)
      val done    = new AtomicBoolean(false)
      val effect  = ZIO.attemptBlocking(started.await(2, TimeUnit.SECONDS)).orDie

      def duration: Duration = {
        started.countDown()
        Thread.sleep(200)
        done.set(true)
        1.hour
      }

      Live.live(effect.timeout(duration)).map(result => assertTrue(result.contains(true), done.get()))
    },
    test("a live scheduler failure waits for the timed effect's finalizer") {
      val started = new CountDownLatch(1)

      for {
        finalized <- Ref.make(false)
        effect     = (ZIO.succeed(started.countDown()) *> ZIO.never).ensuring(finalized.set(true))
        duration   = java.time.Duration.ofSeconds(Long.MaxValue)
        result    <- Live.live(effect.timeout(afterStart(started)(duration)).exit)
        done      <- finalized.get
      } yield assertTrue(result.causeOption.exists(_.defects.exists(_.isInstanceOf[ArithmeticException])), done)
    }
  ) @@ timeout(10.seconds)
}
