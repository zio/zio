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

  /**
   * Calls `pause` before the step `step` of the fiber `channelFiber`.
   */
  private final class PauseAtStep(step: Int) extends Supervisor[Unit] {
    @volatile var channelFiber: Fiber.Runtime[_, _] = null
    @volatile var pause: () => Unit                 = () => ()
    private var steps                               = 0

    def value(implicit trace: Trace): UIO[Unit] = ZIO.unit

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onEffect[E, A](fiber: Fiber.Runtime[E, A], effect: ZIO[_, _, _])(implicit unsafe: Unsafe): Unit =
      if (fiber eq channelFiber) {
        steps += 1
        if (steps == step) pause()
      }
  }

  /**
   * Pauses the fiber of the channel before its step `step`, lets its other
   * fibers go as far as they can, then interrupts it. Returns `None` when the
   * channel hangs.
   */
  private def interruptAtStep(
    step: Int,
    channel: ZChannel[Any, Any, Any, Any, Nothing, Int, Any]
  ): Option[Exit[Nothing, Any]] =
    Unsafe.unsafe { implicit unsafe =>
      val executor   = new ManualExecutor(lastSubmittedFirst = false)
      val supervisor = new PauseAtStep(step)

      // `runDrain` runs the channel in another fiber than the one that calls it
      val setChannelFiber =
        ZIO.withFiberRuntime[Any, Nothing, Unit] { (channelFiber, _) =>
          supervisor.channelFiber = channelFiber
          Exit.unit
        }

      val fiber = Runtime.default.unsafe.fork(
        (ZChannel.fromZIO(setChannelFiber) *> channel).runDrain
          .withRuntimeFlags(RuntimeFlags.enable(RuntimeFlag.OpSupervision))
          .supervised(supervisor)
          .onExecutor(executor)
      )
      supervisor.pause = () => {
        val thread = new Thread(() => {
          executor.runAll()
          fiber.tellInterrupt(Cause.interrupt(FiberId.None))
          executor.runAll()
        })
        thread.start()
        thread.join()
      }
      executor.awaitFirstTask()
      executor.runAll()
      // For the steps that the channel doesn't reach, when it never ends by itself
      fiber.tellInterrupt(Cause.interrupt(FiberId.None))
      executor.runAll()
      fiber.unsafe.poll
    }

  // `awaitFirstTask` blocks its thread until a thread of ZIO's scheduler has started the stream. On a machine with few
  // CPUs, these tests could block all the threads of the scheduler, so they run on the blocking pool.
  def spec = suite("mapZIOParUnordered with a full buffer")(
    test("fails when an element fails and is interrupted before the other ones are done") {
      for {
        exit <- ZIO.attemptBlocking(runWithFullBuffer(ZIO.fail("Boom"), lastSubmittedFirst = true))
      } yield assertTrue(exit.exists(_.causeOption.exists(_.failures == List("Boom"))))
    },
    test("fails when an element fails and is interrupted after the other ones are done") {
      for {
        exit <- ZIO.attemptBlocking(runWithFullBuffer(ZIO.fail("Boom"), lastSubmittedFirst = false))
      } yield assertTrue(exit.exists(_.causeOption.exists(_.failures == List("Boom"))))
    },
    test("is interrupted when an element interrupts itself before the other ones are done") {
      for {
        exit <- ZIO.attemptBlocking(runWithFullBuffer(ZIO.interrupt, lastSubmittedFirst = true))
      } yield assertTrue(exit.flatMap(_.causeOption).exists(cause => cause.isInterrupted && cause.isInterruptedOnly))
    },
    test("is interrupted when an element interrupts itself after the other ones are done") {
      for {
        exit <- ZIO.attemptBlocking(runWithFullBuffer(ZIO.interrupt, lastSubmittedFirst = false))
      } yield assertTrue(exit.flatMap(_.causeOption).exists(cause => cause.isInterrupted && cause.isInterruptedOnly))
    },
    test("can be interrupted at any step") {
      // The buffer is full, and the third element never ends
      val channel =
        ZChannel
          .writeAll(1, 2, 3)
          .mapOutZIOParUnordered(3, 1) {
            case 3 => ZIO.never
            case i => ZIO.succeed(i)
          }

      for {
        hangs <- ZIO.attemptBlocking((1 to 600).filter(step => interruptAtStep(step, channel).isEmpty))
      } yield assertTrue(hangs.isEmpty)
    },
    test("mapOutZIOPar can be interrupted at any step") {
      val channel = ZChannel.writeAll(1, 2, 3, 4).mapOutZIOPar(2, 1)(i => ZIO.succeed(i))

      for {
        hangs <- ZIO.attemptBlocking((1 to 600).filter(step => interruptAtStep(step, channel).isEmpty))
      } yield assertTrue(hangs.isEmpty)
    },
    test("dies when the number of permits is negative") {
      for {
        exit <- ZStream.empty.mapZIOParUnordered(-1, 1)(_ => ZIO.unit).runDrain.exit
      } yield assertTrue(exit.causeOption.exists(_.defects.nonEmpty))
    }
  )
}
