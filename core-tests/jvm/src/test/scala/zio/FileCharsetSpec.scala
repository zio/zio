package zio

import zio.test._

import java.nio.charset.{Charset, StandardCharsets}
import java.nio.file.{Files, Path, Paths}

object FileCharsetSpec extends ZIOBaseSpec {
  import FileCharsetChildJvm.{Text, TextRead}

  private val textBytes = Chunk.fromArray(Text.getBytes(StandardCharsets.UTF_8))

  def spec = suite("FileCharsetSpec")(
    test("`ZIO.readFile` and `ZIO.writeFile` use UTF-8 when the default charset is another one") {
      for {
        toRead   <- tempFile
        written  <- tempFile
        _        <- ZIO.attemptBlockingIO(Files.write(toRead, textBytes.toArray))
        exitCode <- runChildJvm(toRead, written)
        bytes    <- ZIO.attemptBlockingIO(Chunk.fromArray(Files.readAllBytes(written)))
      } yield assertTrue(exitCode == TextRead, bytes == textBytes)
    }
  )

  private val tempFile: ZIO[Scope, Throwable, Path] =
    ZIO.acquireRelease(ZIO.attemptBlockingIO(Files.createTempFile("zio-charset", ".txt")))(path =>
      ZIO.attemptBlockingIO(Files.deleteIfExists(path)).orDie
    )

  // The default charset is chosen when a JVM starts, so the test needs another JVM
  private def runChildJvm(toRead: Path, written: Path): Task[Int] =
    ZIO.attemptBlockingIO {
      new ProcessBuilder(
        Paths.get(java.lang.System.getProperty("java.home"), "bin", "java").toString,
        "-Dfile.encoding=ISO-8859-1",
        "-cp",
        java.lang.System.getProperty("java.class.path"),
        "zio.FileCharsetChildJvm",
        toRead.toString,
        written.toString
      ).inheritIO().start().waitFor()
    }
}

/**
 * Writes `Text` to the file of its second argument, reads the file of its first
 * argument, and exits with `TextRead` when it holds `Text`.
 */
object FileCharsetChildJvm {
  // ISO-8859-1 has no euro sign, and encodes the accented letter differently from UTF-8
  val Text = "caf\u00e9 5 \u20ac"

  val TextRead     = 0
  val OtherText    = 10
  val OtherCharset = 11

  def main(args: Array[String]): Unit = {
    val writeAndRead = ZIO.writeFile(args(1), Text) *> ZIO.readFile(args(0))
    val textRead     = Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.run(writeAndRead).getOrThrow())

    java.lang.System.exit(
      if (Charset.defaultCharset != StandardCharsets.ISO_8859_1) OtherCharset
      else if (textRead == Text) TextRead
      else OtherText
    )
  }
}
