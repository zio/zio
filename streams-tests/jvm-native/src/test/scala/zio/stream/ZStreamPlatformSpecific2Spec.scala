package zio.stream

import zio.Clock.ClockLive
import zio._
import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.io._
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, NoSuchFileException, Paths, StandardOpenOption}
import java.util.concurrent.atomic.AtomicBoolean

object ZStreamPlatformSpecific2Spec extends ZIOBaseSpec {

  def spec = suite("ZStream JVM - Native")(
    suite("Constructors")(
      suite("fromFile")(
        test("fromFile reads an existing file on every run") {
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "fromFile"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            val text = ZStream.fromFile(path.toFile, 24).via(ZPipeline.utf8Decode).mkString
            for {
              _ <-
                ZIO.attempt(Files.write(path, "some text in a file of 37 characters.".getBytes(StandardCharsets.UTF_8)))
              first  <- text
              second <- text
            } yield assertTrue(
              first == "some text in a file of 37 characters.",
              second == "some text in a file of 37 characters."
            )
          }
        },
        test("fromFileName reads an existing file on every run") {
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "fromFileName"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            val text = ZStream.fromFileName(path.toString, 24).via(ZPipeline.utf8Decode).mkString
            for {
              _ <-
                ZIO.attempt(Files.write(path, "some text in a file of 37 characters.".getBytes(StandardCharsets.UTF_8)))
              first  <- text
              second <- text
            } yield assertTrue(
              first == "some text in a file of 37 characters.",
              second == "some text in a file of 37 characters."
            )
          }
        },
        test("fromFileURI reads an existing file on every run") {
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "fromFileURI"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            val text = ZStream.fromFileURI(path.toUri, 24).via(ZPipeline.utf8Decode).mkString
            for {
              _ <-
                ZIO.attempt(Files.write(path, "some text in a file of 37 characters.".getBytes(StandardCharsets.UTF_8)))
              first  <- text
              second <- text
            } yield assertTrue(
              first == "some text in a file of 37 characters.",
              second == "some text in a file of 37 characters."
            )
          }
        },
        test("fromFileName fails on a nonexistent file") {
          assertZIO(ZStream.fromFileName("nonexistent", 24).runDrain.exit)(
            fails(isSubtype[NoSuchFileException](anything))
          )
        },
        test("fromFile fails the stream when its argument throws") {
          val error = new IOException("boom")
          assertZIO(ZStream.fromFile(throw error).runDrain.exit)(fails(equalTo(error)))
        },
        test("fromFileName fails the stream on an invalid name") {
          assertZIO(ZStream.fromFileName("invalid\u0000name", 24).runDrain.exit)(
            fails(isSubtype[java.nio.file.InvalidPathException](anything))
          )
        } @@ jvmOnly,
        test("fromFileURI fails the stream on a URI without a file system provider") {
          assertZIO(ZStream.fromFileURI(new java.net.URI("http://localhost/file"), 24).runDrain.exit)(
            fails(isSubtype[java.nio.file.FileSystemNotFoundException](anything))
          )
        } @@ jvmOnly,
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
        },
        test("fromPath reads full chunks after a short read") {
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "fromPath"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            // The first read reaches the end of the 10 bytes written so far; 30 more bytes are appended before the
            // second read, which then fills the whole chunk.
            ZIO.scoped {
              for {
                _      <- ZIO.attempt(Files.write(path, Array.fill[Byte](10)(1)))
                pull   <- ZStream.fromPath(path, 24).toPull
                first  <- pull
                _      <- ZIO.attempt(Files.write(path, Array.fill[Byte](30)(2), StandardOpenOption.APPEND))
                second <- pull
              } yield assertTrue(first == Chunk.fill[Byte](10)(1), second == Chunk.fill[Byte](24)(2))
            }
          }
        },
        test("fromPath fails the stream when a read fails") {
          // Opening a directory succeeds, and reading it throws an IOException.
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempDirectory("fromPath"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            assertZIO(ZStream.fromPath(path, 24).runDrain.exit)(fails(isSubtype[IOException](anything)))
          }
        } @@ jvmOnly,
        test("fromPath keeps the log annotations when a read fails") {
          // Opening a directory succeeds, and reading it throws an IOException.
          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempDirectory("fromPath"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            for {
              cause <- ZIO.logAnnotate("key", "value")(ZStream.fromPath(path, 24).runDrain).sandbox.flip
            } yield assertTrue(cause.annotations == Map("key" -> "value"))
          }
        } @@ jvmOnly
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
            def read(buffer: Array[Char], offset: Int, length: Int): Int =
              if (isFirst) { isFirst = false; 0 }
              else underlying.read(buffer, offset, length)
            def close(): Unit = underlying.close()
          }
          assertZIO(ZStream.fromReader(reader, 2).runCollect)(equalTo(Chunk('a', 'b', 'c')))
        },
        test("reads a StringReader or a CharArrayReader without the blocking pool") {
          val data = ("abcdefghij" * 100) + "abc"
          for {
            string <- readCountingSubmissions(new StringReader(data))
            array  <- readCountingSubmissions(new CharArrayReader(data.toCharArray))
          } yield assertTrue(string == ((data, 0)), array == ((data, 0)))
        },
        test("reads any other reader on the blocking pool, even when it is ready") {
          val data = ("abcdefghij" * 100) + "abc"
          for {
            buffered <- readCountingSubmissions(new BufferedReader(new StringReader(data)))
            subclass <- readCountingSubmissions(new StringReader(data) {})
          } yield assertTrue(buffered._1 == data, buffered._2 > 0, subclass._1 == data, subclass._2 > 0)
        },
        test("fails with the IOException thrown by a closed StringReader") {
          val reader = new StringReader("abc")
          reader.close()
          ZStream
            .fromReader(reader)
            .runDrain
            .exit
            .map(assert(_)(fails(isSubtype[IOException](anything))))
        },
        test("dies with any other exception thrown by the reader") {
          val defect = new IllegalStateException("boom")
          ZStream
            .fromReader(new ThrowingReader(defect))
            .runDrain
            .exit
            .map(assert(_)(dies(equalTo(defect))))
        },
        test("dies with an InterruptedException thrown by the reader, without being interrupted") {
          val defect = new InterruptedException("boom")
          for {
            exit <- ZStream.fromReader(new ThrowingReader(defect)).runDrain.exit
          } yield assertTrue(exit == Exit.die(defect), !exit.isInterrupted)
        },
        test("fromReaderZIO closes the scope of the effect when the stream ends") {
          for {
            log <- Ref.make(Chunk.empty[String])
            reader = ZIO
                       .acquireRelease(log.update(_ :+ "open"))(_ => log.update(_ :+ "close"))
                       .as(new StringReader("abc"))
            _      <- ZIO.scoped(ZStream.fromReaderZIO(reader).runDrain *> log.update(_ :+ "after the stream"))
            events <- log.get
          } yield assertTrue(events == Chunk("open", "close", "after the stream"))
        },
        test("fromReaderZIO closes the reader when the stream ends") {
          for {
            closed <- ZIO.succeed(new AtomicBoolean(false))
            reader = new StringReader("abc") {
                       override def close(): Unit = closed.set(true)
                     }
            chars    <- ZStream.fromReaderZIO(ZIO.succeed(reader)).runCollect
            isClosed <- ZIO.succeed(closed.get)
          } yield assertTrue(chars.mkString == "abc", isClosed)
        },
        test("fromReaderZIO closes the reader when the stream stops early") {
          for {
            closed <- ZIO.succeed(new AtomicBoolean(false))
            reader = new StringReader("abc") {
                       override def close(): Unit = closed.set(true)
                     }
            chars    <- ZStream.fromReaderZIO(ZIO.succeed(reader), 1).take(1).runCollect
            isClosed <- ZIO.succeed(closed.get)
          } yield assertTrue(chars.mkString == "a", isClosed)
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

  // Reads everything, and returns it with the number of tasks submitted to the blocking executor.
  private def readCountingSubmissions(reader: => Reader): IO[IOException, (String, Int)] =
    for {
      blockingExecutor <- ZIO.blockingExecutor
      countingExecutor  = new CountingExecutor(blockingExecutor)
      read <- FiberRef.currentBlockingExecutor.locally(countingExecutor) {
                ZStream.fromReader(reader, 16).runCollect
              }
    } yield (read.mkString, countingExecutor.submitted.get)

  final class ThrowingReader(throwable: Throwable) extends Reader {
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
