package zio.stream

import zio._
import zio.internal.ExecutionMetrics
import zio.test._

import java.util.concurrent.ConcurrentLinkedDeque

object MapZIOParUnorderedHangSpec extends ZIOBaseSpec {

  /**
   * Keeps the submitted tasks until `runAll`, which runs them on the calling
   * thread, so the order of the steps is always the same. This order decides
   * whether the stream first interrupts the elements, or first sees that they
   * are all done.
   */
  private final class ManualExecutor(lastSubmittedFirst: Boolean) extends Executor {
    private val tasks = new ConcurrentLinkedDeque[Runnable]

    def metrics(implicit unsafe: Unsafe): Option[ExecutionMetrics] = None

    def submit(runnable: Runnable)(implicit unsafe: Unsafe): Boolean =
      if (lastSubmittedFirst) tasks.offerFirst(runnable) else tasks.offerLast(runnable)

    def awaitFirstTask(): Unit = while (tasks.isEmpty) Thread.sleep(1)

    def runAll(): Unit = {
      var task = tasks.pollFirst()
      while (task ne null) {
        task.run()
        task = tasks.pollFirst()
      }
    }
  }

  /**
   * The third element ends with `last` while the buffer is full, so its fiber
   * is interrupted while it waits to report how it ended. Returns `None` when
   * the stream hangs.
   */
  private def runWithFullBuffer(last: IO[String, Int], lastSubmittedFirst: Boolean): Option[Exit[String, Unit]] =
    Unsafe.unsafe { implicit unsafe =>
      val executor = new ManualExecutor(lastSubmittedFirst)
      val endThird = Promise.unsafe.make[Nothing, Unit](FiberId.None)
      val consume  = Promise.unsafe.make[Nothing, Unit](FiberId.None)
      val stream =
        ZStream(1, 2, 3)
          .mapZIOParUnordered(3, 1) {
            case 3 => endThird.await *> last
            case i => ZIO.succeed(i)
          }
          .mapZIO(_ => consume.await)

      val fiber = Runtime.default.unsafe.fork(stream.runDrain.onExecutor(executor))
      executor.awaitFirstTask()
      // One element waits in `mapZIO`, and another one fills the buffer
      executor.runAll()
      endThird.unsafe.done(Exit.unit)
      executor.runAll()
      consume.unsafe.done(Exit.unit)
      executor.runAll()
      fiber.unsafe.poll
    }

  def spec = suite("mapZIOParUnordered with a full buffer")(
    test("fails when an element fails and is interrupted before the other ones are done") {
      val exit = runWithFullBuffer(ZIO.fail("Boom"), lastSubmittedFirst = true)
      assertTrue(exit.exists(_.causeOption.exists(_.failures == List("Boom"))))
    },
    test("fails when an element fails and is interrupted after the other ones are done") {
      val exit = runWithFullBuffer(ZIO.fail("Boom"), lastSubmittedFirst = false)
      assertTrue(exit.exists(_.causeOption.exists(_.failures == List("Boom"))))
    },
    test("is interrupted when an element interrupts itself before the other ones are done") {
      val exit = runWithFullBuffer(ZIO.interrupt, lastSubmittedFirst = true)
      assertTrue(exit.exists(_.isFailure))
    },
    test("is interrupted when an element interrupts itself after the other ones are done") {
      val exit = runWithFullBuffer(ZIO.interrupt, lastSubmittedFirst = false)
      assertTrue(exit.exists(_.isFailure))
    }
  )
}
