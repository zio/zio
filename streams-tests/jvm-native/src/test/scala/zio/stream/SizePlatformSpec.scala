package zio.stream

import zio._
import zio.test._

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
        test("fromPath: chunkSize") {
          for {
            zero     <- ZStream.fromPath(file, 0).runDrain.exit
            negative <- ZStream.fromPath(file, -1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "fromPath: chunkSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "fromPath: chunkSize must be at least 1, but was -1"
          )
        },
        test("fromFile: chunkSize") {
          for {
            zero     <- ZStream.fromFile(file.toFile, 0).runDrain.exit
            negative <- ZStream.fromFile(file.toFile, -1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "fromPath: chunkSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "fromPath: chunkSize must be at least 1, but was -1"
          )
        },
        test("fromReader: chunkSize") {
          for {
            zero     <- ZStream.fromReader(new StringReader("abc"), 0).runDrain.exit
            negative <- ZStream.fromReader(new StringReader("abc"), -1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "fromReader: chunkSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "fromReader: chunkSize must be at least 1, but was -1"
          )
        },
        test("deflate: bufferSize") {
          for {
            zero     <- bytes.via(ZPipeline.deflate(0)).runDrain.exit
            negative <- bytes.via(ZPipeline.deflate(-1)).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "deflate: bufferSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "deflate: bufferSize must be at least 1, but was -1"
          )
        },
        test("gzip: bufferSize") {
          for {
            zero     <- bytes.via(ZPipeline.gzip(0)).runDrain.exit
            negative <- bytes.via(ZPipeline.gzip(-1)).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "gzip: bufferSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "gzip: bufferSize must be at least 1, but was -1"
          )
        },
        test("inflate: bufferSize") {
          for {
            zero     <- bytes.via(ZPipeline.deflate() >>> ZPipeline.inflate(0)).runDrain.exit
            negative <- bytes.via(ZPipeline.deflate() >>> ZPipeline.inflate(-1)).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "inflate: bufferSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "inflate: bufferSize must be at least 1, but was -1"
          )
        },
        test("gunzip: bufferSize") {
          for {
            zero     <- bytes.via(ZPipeline.gzip() >>> ZPipeline.gunzip(0)).runDrain.exit
            negative <- bytes.via(ZPipeline.gzip() >>> ZPipeline.gunzip(-1)).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "gunzip: bufferSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "gunzip: bufferSize must be at least 1, but was -1"
          )
        },
        test("gunzipAuto: bufferSize (plain bytes)") {
          for {
            zero     <- bytes.via(ZPipeline.gunzipAuto(0)).runDrain.exit
            negative <- bytes.via(ZPipeline.gunzipAuto(-1)).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "gunzipAuto: bufferSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "gunzipAuto: bufferSize must be at least 1, but was -1"
          )
        },
        test("gunzipAuto: bufferSize (gzip)") {
          for {
            zero     <- bytes.via(ZPipeline.gzip() >>> ZPipeline.gunzipAuto(0)).runDrain.exit
            negative <- bytes.via(ZPipeline.gzip() >>> ZPipeline.gunzipAuto(-1)).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "gunzipAuto: bufferSize must be at least 1, but was 0",
            negative.is(_.die).getMessage == "gunzipAuto: bufferSize must be at least 1, but was -1"
          )
        }
      )
    )
}
