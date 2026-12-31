package zio.managed

import zio._
import zio.stream._
import zio.test.Assertion._
import zio.test._

import java.io.{ByteArrayOutputStream, File, IOException, OutputStream}
import java.nio.file.Files
import java.{util => ju}

object ZManagedPlatformSpecificSpec extends ZIOBaseSpec {

  def spec = suite("ZManagedPlatformSpecificSpec")(
    test("ZSink.fromOutputStreamManaged writes to the stream and closes it") {
      val fixture = Chunk[Byte](1, 2, 3)
      for {
        closed <- Ref.make(false)
        out     = new ByteArrayOutputStream
        managed = ZManaged.acquireReleaseWith(ZIO.succeed[OutputStream](out))(_ => closed.set(true))
        count  <- ZStream.fromChunk(fixture).run(ZSink.fromOutputStreamManaged(managed))
        closed <- closed.get
      } yield assertTrue(count == 3L, Chunk.fromArray(out.toByteArray) == fixture, closed)
    },
    test("writeFile & readFile & OutputStream.write & InputStream.readAll") {
      val fixture = Chunk[Byte](1, 2, 3, 6, 5, 4)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _      <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged.readFile(path).use(fis => fis.readAll(4096))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(fixture))
    },
    test("writeFile & readFile & OutputStream.write & InputStream.skip & InputStream.readAll") {
      val fixture       = Chunk[Byte](1, 2, 3, 6, 5, 4)
      val skipped2Bytes = Chunk[Byte](3, 6, 5, 4)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _      <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged.readFile(path).use(fis => fis.skip(2) *> fis.readAll(4096))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(skipped2Bytes))
    },
    test("writeFile & readFile & OutputStream.write & InputStream.readN") {
      val fixture    = Chunk[Byte](1, 2, 3, 6, 5, 4)
      val read4Bytes = Chunk[Byte](1, 2, 3, 6)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _      <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged.readFile(path).use(fis => fis.readN(4))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(read4Bytes))
    },
    test("writeFile & readURI & OutputStream.write & InputStream.readAll") {
      val fixture = Chunk[Byte](1, 2, 3, 6, 5, 4)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _      <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged.readURI(path.toUri()).use(is => is.readAll(4096))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(fixture))
    },
    test("writeFile & readURI & OutputStream.write & InputStream.readN") {
      val fixture    = Chunk[Byte](1, 2, 3, 6, 5, 4)
      val read4Bytes = Chunk[Byte](1, 2, 3, 6)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _      <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged.readURI(path.toUri()).use(is => is.readN(4))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(read4Bytes))
    },
    test("writeFile & readURI & OutputStream.write & InputStream.skip & InputStream.readAll") {
      val fixture    = Chunk[Byte](1, 2, 3, 6, 5, 4)
      val read4Bytes = Chunk[Byte](3, 6, 5, 4)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _      <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged.readURI(path.toUri()).use(is => is.skip(2) *> is.readAll(4096))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(read4Bytes))
    },
    test("writeFile & readURL & OutputStream.write & InputStream.readAll") {
      val fixture = Chunk[Byte](1, 2, 3, 6, 5, 4)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _ <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged
                                        .readURL(s"file://${path.toString()}")
                                        .use(is => is.readAll(4096))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(fixture))
    },
    test("writeFile & readURL & OutputStream.write & InputStream.readN") {
      val fixture    = Chunk[Byte](1, 2, 3, 6, 5, 4)
      val read4Bytes = Chunk[Byte](1, 2, 3, 6)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _ <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged
                                        .readURL(s"file://${path.toString()}")
                                        .use(is => is.readN(4))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(read4Bytes))
    },
    test("writeFile & readURL & OutputStream.write & InputStream.skip & InputStream.readAll") {
      val fixture    = Chunk[Byte](1, 2, 3, 6, 5, 4)
      val read4Bytes = Chunk[Byte](3, 6, 5, 4)
      for {
        readResult <- ZManagedPlatformSpecificSpecHelper
                        .tempFileResource()
                        .mapAttempt(f => f.toPath())
                        .use { path =>
                          for {
                            _ <- ZManaged.writeFile(path).use(fos => fos.write(fixture))
                            result <- ZManaged
                                        .readURL(s"file://${path.toString()}")
                                        .use(is => is.skip(2) *> is.readAll(4096))
                          } yield result
                        }
      } yield assert(readResult)(equalTo(read4Bytes))
    }
  ) @@ TestAspect.unix

}

object ZManagedPlatformSpecificSpecHelper {
  def tempFileResource(): ZManaged[Any, IOException, File] =
    ZManaged
      .acquireReleaseWith(
        ZIO.attempt(File.createTempFile(ju.UUID.randomUUID().toString(), null)).refineToOrDie[IOException]
      )(f => ZIO.attempt(Files.delete(f.toPath)).orDie)
}
