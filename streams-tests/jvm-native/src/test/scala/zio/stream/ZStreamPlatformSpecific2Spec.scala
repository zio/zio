package zio.stream

import zio.Clock.ClockLive
import zio._
import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.io._
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, NoSuchFileException, Paths}

object ZStreamPlatformSpecific2Spec extends ZIOBaseSpec {

  def spec = suite("ZStream JVM - Native")(
    suite("Constructors")(
      suite("fromFile")(
        test("reads from an existing file") {
          val data = (0 to 100).mkString

          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "fromFile"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            ZIO.attempt(Files.write(path, data.getBytes(StandardCharsets.UTF_8))) *>
              assertZIO(
                ZStream
                  .fromPath(path, 24)
                  .via(ZPipeline.utf8Decode)
                  .mkString
              )(equalTo(data))
          }
        },
        test("fails on a nonexistent file") {
          assertZIO(ZStream.fromPath(Paths.get("nonexistent"), 24).runDrain.exit)(
            fails(isSubtype[NoSuchFileException](anything))
          )
        }
      ),
      suite("from")(
        suite("java.util.stream.Stream")(
          test("JavaStream") {
            trait A
            trait JavaStreamLike[A] extends java.util.stream.Stream[A]
            lazy val javaStream: JavaStreamLike[A]        = ???
            lazy val actual                               = ZStream.from(javaStream)
            lazy val expected: ZStream[Any, Throwable, A] = actual
            lazy val _                                    = expected
            assertCompletes
          },
          // test("JavaStreamScoped") {
          //   trait R
          //   trait E extends Throwable
          //   trait A
          //   trait JavaStreamLike[A] extends java.util.stream.Stream[A]
          //   lazy val javaStreamScoped: ZIO[R with Scope, E, JavaStreamLike[A]] = ???
          //   lazy val actual                                               = ZStream.from(javaStreamScoped)
          //   lazy val expected: ZStream[R, Throwable, A]                   = actual
          //   lazy val _                                                    = expected
          //   assertCompletes
          // },
          test("JavaStreamZIO") {
            trait R
            trait E extends Throwable
            trait A
            trait JavaStreamLike[A] extends java.util.stream.Stream[A]
            lazy val javaStreamZIO: ZIO[R, E, JavaStreamLike[A]] = ???
            lazy val actual                                      = ZStream.from(javaStreamZIO)
            lazy val expected: ZStream[R, Throwable, A]          = actual
            lazy val _                                           = expected
            assertCompletes
          }
        )
      ),
      suite("fromReader")(
        test("reads non-empty file") {
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "reader"))
          } { path =>
            ZIO.succeed(Files.delete(path))
          } { path =>
            for {
              data <- ZIO.succeed((0 to 100).mkString)
              _    <- ZIO.attempt(Files.write(path, data.getBytes("UTF-8")))
              read <- ZStream.fromReader(new FileReader(path.toString)).runCollect.map(_.mkString)
            } yield assert(read)(equalTo(data))
          }
        },
        test("reads empty file") {
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "reader-empty"))
          } { path =>
            ZIO.succeed(Files.delete(path))
          } { path =>
            ZStream
              .fromReader(new FileReader(path.toString))
              .runCollect
              .map(_.mkString)
              .map(assert(_)(isEmptyString))
          }
        },
        test("fails on a failing reader") {
          final class FailingReader extends Reader {
            def read(x: Array[Char], a: Int, b: Int): Int = throw new IOException("failed")

            def close(): Unit = ()
          }

          ZStream
            .fromReader(new FailingReader)
            .runDrain
            .exit
            .map(assert(_)(fails(isSubtype[IOException](anything))))
        },
        test("evaluates the reader and the chunk size once per run") {
          for {
            readers <- ZIO.succeed(new java.util.concurrent.atomic.AtomicInteger(0))
            sizes   <- ZIO.succeed(new java.util.concurrent.atomic.AtomicInteger(0))
            stream = ZStream.fromReader(
                       { readers.incrementAndGet(); new StringReader("abcde") },
                       { sizes.incrementAndGet(); 2 }
                     )
            first  <- stream.runCollect
            second <- stream.runCollect
          } yield assertTrue(first.mkString == "abcde", second.mkString == "abcde", readers.get == 2, sizes.get == 2)
        },
        test("goes on after a read that returns no characters") {
          val underlying = new StringReader("abc")
          var isFirst    = true
          val reader = new Reader {
            override def ready(): Boolean = true
            def read(buffer: Array[Char], offset: Int, length: Int): Int =
              if (isFirst) { isFirst = false; 0 }
              else underlying.read(buffer, offset, length)
            def close(): Unit = underlying.close()
          }
          assertZIO(ZStream.fromReader(reader, 2).runCollect)(equalTo(Chunk('a', 'b', 'c')))
        },
        test("reads a ready reader without the blocking pool") {
          val data = ("abcdefghij" * 100) + "abc"
          for {
            blockingExecutor <- ZIO.blockingExecutor
            countingExecutor  = new CountingExecutor(blockingExecutor)
            read <- FiberRef.currentBlockingExecutor.locally(countingExecutor) {
                      ZStream.fromReader(new StringReader(data), 16).runCollect
                    }
          } yield assertTrue(read.mkString == data, countingExecutor.submitted.get == 0)
        },
        test("reads a reader that is not ready on the blocking pool") {
          val data = ("abcdefghij" * 100) + "abc"
          for {
            blockingExecutor <- ZIO.blockingExecutor
            countingExecutor  = new CountingExecutor(blockingExecutor)
            read <- FiberRef.currentBlockingExecutor.locally(countingExecutor) {
                      ZStream.fromReader(new NeverReadyReader(new StringReader(data)), 16).runCollect
                    }
          } yield assertTrue(read.mkString == data, countingExecutor.submitted.get > 0)
        },
        test("fails with the IOException thrown by the read of a ready reader") {
          val failure = new IOException("failed")
          ZStream
            .fromReader(new ReadyThrowingReader(failure))
            .runDrain
            .exit
            .map(assert(_)(fails(equalTo(failure))))
        },
        test("fails with the IOException thrown by ready") {
          val reader = new StringReader("abc")
          reader.close()
          ZStream
            .fromReader(reader)
            .runDrain
            .exit
            .map(assert(_)(fails(isSubtype[IOException](anything))))
        },
        test("dies with any other exception thrown by the read of a ready reader") {
          val defect = new IllegalStateException("boom")
          ZStream
            .fromReader(new ReadyThrowingReader(defect))
            .runDrain
            .exit
            .map(assert(_)(dies(equalTo(defect))))
        },
        test("dies with any other exception thrown by the read of a reader that is not ready") {
          val defect = new IllegalStateException("boom")
          ZStream
            .fromReader(new NeverReadyReader(new ReadyThrowingReader(defect)))
            .runDrain
            .exit
            .map(assert(_)(dies(equalTo(defect))))
        }
      ),
      suite("async")(
        test("ZStream.async must never drop any of the 10 elements on Native") {
          def asyncTenStream: ZStream[Any, Nothing, Int] =
            ZStream.async { cb =>
              var i = 1
              while (i <= 10) {
                cb(ZIO.succeed(Chunk.single(i)))
                i += 1
              }
              cb.end
              ()
            }
          asyncTenStream.runCount.map(_.toInt).map(count => assertTrue(count == 10))
        } @@ nonFlaky
      ),
      suite("fromInputStream")(
        test("should be interruptible") {
          for {
            latch1      <- Promise.make[Nothing, Unit]
            latch2      <- Promise.make[Nothing, Unit]
            ref         <- Ref.make[List[Byte]](List.empty)
            inputStream  = new PipedInputStream()
            outputStream = new PipedOutputStream(inputStream)
            arr          = Array.ofDim[Byte](10)
            fiber <- {
                       latch1.succeedUnit *> ZStream
                         .fromInputStream(inputStream)
                         .tapChunks(i => ref.update(_ ++ i) *> latch2.succeedUnit)
                         .runCollect
                     }.fork
            _      <- latch1.await
            _       = outputStream.write(Array[Byte](2, 3, 1))
            _       = outputStream.flush()
            _      <- latch2.await
            _      <- ClockLive.sleep(1.milli) // Ensure that we're blocking waiting on input
            _      <- fiber.interrupt
            result <- fiber.await
            _       = outputStream.write(0)    // Ensure that the stream is still open
            out    <- ref.get
          } yield assert(result)(isInterrupted) && assertTrue(out == List[Byte](2, 3, 1))
        } @@ TestAspect.timeout(10.seconds) @@ TestAspect.jvm(nonFlaky)
      )
    )
  )

  // Doesn't override `ready()`, so it is never ready, whatever the reader it wraps.
  final class NeverReadyReader(underlying: Reader) extends Reader {
    def read(buffer: Array[Char], offset: Int, length: Int): Int = underlying.read(buffer, offset, length)

    def close(): Unit = underlying.close()
  }

  final class ReadyThrowingReader(throwable: Throwable) extends Reader {
    override def ready(): Boolean = true

    def read(buffer: Array[Char], offset: Int, length: Int): Int = throw throwable

    def close(): Unit = ()
  }

  final class CountingExecutor(underlying: Executor) extends Executor {
    val submitted = new java.util.concurrent.atomic.AtomicInteger(0)

    def metrics(implicit unsafe: Unsafe): Option[zio.internal.ExecutionMetrics] = underlying.metrics

    def submit(runnable: Runnable)(implicit unsafe: Unsafe): Boolean = {
      submitted.incrementAndGet()
      underlying.submit(runnable)
    }
  }
}
