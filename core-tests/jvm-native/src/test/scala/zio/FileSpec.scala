package zio

import zio.test._

import java.nio.charset.MalformedInputException
import java.nio.file.{Files, Path}

object FileSpec extends ZIOBaseSpec {

  def spec = suite("FileSpec")(
    suite("writeFile")(
      test("encodes the text as UTF-8") {
        for {
          file  <- tempFile
          _     <- ZIO.writeFile(file, "caf\u00e9")
          bytes <- ZIO.attemptBlockingIO(Chunk.fromArray(Files.readAllBytes(file)))
        } yield assertTrue(bytes == Chunk[Byte](99, 97, 102, -61, -87))
      },
      test("replaces what the file held") {
        for {
          file  <- tempFile
          _     <- ZIO.writeFile(file, "abc")
          _     <- ZIO.writeFile(file, "d")
          bytes <- ZIO.attemptBlockingIO(Chunk.fromArray(Files.readAllBytes(file)))
        } yield assertTrue(bytes == Chunk[Byte](100))
      }
    ),
    suite("readFile")(
      test("decodes the file as UTF-8") {
        for {
          file <- tempFile
          _    <- ZIO.attemptBlockingIO(Files.write(file, Array[Byte](99, 97, 102, -61, -87)))
          text <- ZIO.readFile(file)
        } yield assertTrue(text == "caf\u00e9")
      },
      test("fails when the file isn't valid UTF-8") {
        for {
          file  <- tempFile
          _     <- ZIO.attemptBlockingIO(Files.write(file, Array[Byte](99, 97, 102, -23)))
          error <- ZIO.readFile(file).flip
        } yield assertTrue(error.isInstanceOf[MalformedInputException])
      }
    )
  )

  private val tempFile: ZIO[Scope, Throwable, Path] =
    ZIO.acquireRelease(ZIO.attemptBlockingIO(Files.createTempFile("zio-file", ".txt")))(path =>
      ZIO.attemptBlockingIO(Files.deleteIfExists(path)).orDie
    )
}
