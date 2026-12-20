package zio.test

import zio._

import java.io.{ByteArrayOutputStream, PrintStream}
import java.util.concurrent.{ExecutorService, Executors, ThreadFactory}

object TestExecutorOutputSpec extends ZIOBaseSpec {

  def spec =
    suite("TestExecutorOutputSpec")(
      test("a runtime failure is reported without being printed to the standard output") {
        // Printed by the test itself, so that the test fails if the capture misses what the executor prints.
        val marker = "printed by the interrupted test"
        val interrupted =
          zio.test.test("interrupted")(assertCompletes) @@
            TestAspect.aspect[Any, Nothing](_ => ZIO.succeed(println(marker)) *> ZIO.interrupt)
        for {
          result           <- capturingConsoleOut(TestUtils.execute(interrupted))
          (summary, output) = result
          lines             = output.linesIterator.toList
        } yield assertTrue(
          summary.success == 0,
          summary.failureDetails.contains("- interrupted"),
          summary.failureDetails.contains("InterruptedException"),
          lines.contains(marker),
          !lines.exists(_.startsWith("CR:"))
        )
      }
    )

  /**
   * Runs `zio` on threads whose `scala.Console.out` writes to a buffer, and
   * returns its result together with what was written to that buffer.
   */
  private def capturingConsoleOut[A](zio: UIO[A]): UIO[(A, String)] =
    ZIO.acquireReleaseWith(
      ZIO.succeed {
        val bytes  = new ByteArrayOutputStream()
        val stream = new PrintStream(bytes, true)
        val threadFactory = new ThreadFactory {
          def newThread(runnable: Runnable): Thread = {
            val thread = new Thread(new Runnable {
              def run(): Unit = scala.Console.withOut(stream)(runnable.run())
            })
            thread.setDaemon(true)
            thread
          }
        }
        (bytes, stream, Executors.newFixedThreadPool(2, threadFactory))
      }
    ) { case (_, _, executorService: ExecutorService) =>
      ZIO.succeed(executorService.shutdown())
    } { case (bytes, stream, executorService) =>
      zio.onExecutor(Executor.fromJavaExecutor(executorService)).map { a =>
        stream.flush()
        (a, bytes.toString)
      }
    }
}
