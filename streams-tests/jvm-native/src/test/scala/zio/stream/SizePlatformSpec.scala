package zio.stream

import zio._
import zio.stream.SizeSpec.diesBelowOne

import java.io.StringReader
import java.nio.file.{Files, Path}

object SizePlatformSpec extends ZIOBaseSpec {

  private val bytes = ZStream.fromChunk(Chunk[Byte](97, 98, 99))

  private val file: Path = {
    val path = Files.createTempFile("SizePlatformSpec", ".txt")
    path.toFile.deleteOnExit()
    Files.write(path, Array[Byte](97, 98, 99))
  }

  def spec =
    suite("SizePlatformSpec")(
      suite("a size below 1 is a defect that names the operator, the parameter and the size")(
        diesBelowOne("fromPath", "chunkSize")(ZStream.fromPath(file, _)),
        diesBelowOne("fromPath", "chunkSize", "fromFile")(ZStream.fromFile(file.toFile, _)),
        diesBelowOne("fromReader", "chunkSize")(ZStream.fromReader(new StringReader("abc"), _)),
        diesBelowOne("deflate", "bufferSize")(bytes >>> ZPipeline.deflate(_)),
        diesBelowOne("gzip", "bufferSize")(bytes >>> ZPipeline.gzip(_)),
        diesBelowOne("inflate", "bufferSize")(bytes >>> ZPipeline.deflate() >>> ZPipeline.inflate(_)),
        diesBelowOne("gunzip", "bufferSize")(bytes >>> ZPipeline.gzip() >>> ZPipeline.gunzip(_))
      )
    )
}
