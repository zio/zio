package zio.test

import zio._
import zio.test.ReporterEventRenderer.ConsoleEventRenderer

object TestExecutorSpec extends ZIOBaseSpec {

  def spec = suite("TestExecutorSpec")(
    test("reports the running tests when the run is interrupted") {
      for {
        started <- Promise.make[Nothing, Unit]
        events  <- Ref.make(Chunk.empty[ExecutionEvent])
        executor = TestExecutor.default[TestEnvironment, Any](
                     testEnvironment,
                     Scope.default <*> testEnvironment,
                     ExecutionEventSink.live(Console.ConsoleLive, ConsoleEventRenderer),
                     new ZTestEventHandler {
                       def handle(event: ExecutionEvent): UIO[Unit] = events.update(_ :+ event)
                     }
                   )
        running = suite("suite")(test("running test")((started.succeed(()) *> ZIO.never).as(assertCompletes)))
        fiber  <- executor.run("TestExecutorSpec", running, ExecutionStrategy.Sequential).fork
        _      <- started.await
        _      <- fiber.interrupt
        result <- events.get
      } yield {
        val failures = result.collect {
          case ExecutionEvent.RuntimeFailure(_, labels, TestFailure.Runtime(cause, _), _) =>
            (labels, cause.isInterrupted)
        }
        assertTrue(failures == Chunk((List("running test", "suite"), true)))
      }
    }
  )
}
