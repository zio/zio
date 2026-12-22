package zio.stream

import zio.Clock.ClockLive
import zio._
import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.io._
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.{
  FileSystemNotFoundException,
  Files,
  InvalidPathException,
  NoSuchFileException,
  Paths,
  StandardOpenOption
}
import java.util.concurrent.atomic.AtomicBoolean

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
        },
        test("fromFile, fromFileName and fromFileURI read an existing file on every run") {
          val data = (0 to 100).mkString

          ZIO.acquireReleaseWith {
            ZIO.attempt(Files.createTempFile("stream", "fromFile"))
          } { path =>
            ZIO.attempt(Files.delete(path)).orDie
          } { path =>
            val streams = List(
              ZStream.fromFile(path.toFile, 24),
              ZStream.fromFileName(path.toString, 24),
              ZStream.fromFileURI(path.toUri, 24)
            )
            ZIO.attempt(Files.write(path, data.getBytes(StandardCharsets.UTF_8))) *>
              ZIO
                .foreach(streams) { stream =>
                  val text = stream.via(ZPipeline.utf8Decode).mkString
                  text <*> text
                }
                .map(results => assert(results)(forall(equalTo((data, data)))))
          }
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
              } yield assertTrue(first.size == 10, second.size == 24)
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
            fails(isSubtype[InvalidPathException](anything))
          )
        } @@ jvmOnly,
        test("fromFileURI fails the stream on a URI without a file system provider") {
          assertZIO(ZStream.fromFileURI(new URI("http://localhost/file"), 24).runDrain.exit)(
            fails(isSubtype[FileSystemNotFoundException](anything))
          )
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
}
