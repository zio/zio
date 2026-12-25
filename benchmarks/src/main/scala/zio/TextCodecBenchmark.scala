package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.unsafeRun
import zio.stream.{ZPipeline, ZStream}

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 10, timeUnit = TimeUnit.SECONDS, time = 1)
@Warmup(iterations = 10, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(value = 1)
class TextCodecBenchmark {

  @Param(Array("16", "4096"))
  var chunkSize: Int = _

  @Param(Array("262144"))
  var textLength: Int = _

  var utf8Chunks: Array[Chunk[Byte]]     = _
  var utf16Chunks: Array[Chunk[Byte]]    = _
  var stringChunks: Array[Chunk[String]] = _
  var lineChunks: Array[Chunk[String]]   = _
  var charChunks: Array[Chunk[Char]]     = _
  var byteChunks: Array[Chunk[Byte]]     = _
  var hexChunks: Array[Chunk[Char]]      = _

  @Setup
  def setup(): Unit = {
    val words =
      Array("stream", "chunk", "caf\u00e9", "na\u00efve", "\u4e2d\u6587", "\u65e5\u672c\u8a9e", "\ud83d\ude00", "zio")
    val text = {
      val builder = new java.lang.StringBuilder(textLength + 16)
      var i       = 0
      while (builder.length < textLength) {
        builder.append(words(i % words.length))
        builder.append(if (i % 7 == 6) '\n' else ' ')
        i += 1
      }
      builder.toString
    }

    def chunked[A](chunk: Chunk[A]): Array[Chunk[A]] =
      chunk.grouped(chunkSize).toArray

    utf8Chunks = chunked(Chunk.fromArray(text.getBytes(StandardCharsets.UTF_8)))
    utf16Chunks = chunked(Chunk.fromArray(text.getBytes(StandardCharsets.UTF_16)))
    stringChunks = text.grouped(chunkSize).map(Chunk.single).toArray
    lineChunks = Chunk.fromArray(text.split("(?<=\n)")).grouped(math.max(1, chunkSize / 32)).toArray
    charChunks = chunked(Chunk.fromArray(text.toCharArray))
    byteChunks = chunked(Chunk.fromArray(Array.tabulate(textLength)(_.toByte)))
    hexChunks = chunked(Chunk.fromArray(Array.tabulate(textLength * 2)(i => "0123456789abcdef".charAt(i % 16))))
  }

  @Benchmark
  def utf8Decode(): Long =
    unsafeRun(ZStream.fromChunks(utf8Chunks: _*).via(ZPipeline.utf8Decode).runCount)

  @Benchmark
  def utf16Decode(): Long =
    unsafeRun(ZStream.fromChunks(utf16Chunks: _*).via(ZPipeline.utf16Decode).runCount)

  @Benchmark
  def decodeCharsWithUtf8(): Long =
    unsafeRun(ZStream.fromChunks(utf8Chunks: _*).via(ZPipeline.decodeCharsWith(StandardCharsets.UTF_8)).runCount)

  @Benchmark
  def utf8Encode(): Long =
    unsafeRun(ZStream.fromChunks(stringChunks: _*).via(ZPipeline.utf8Encode).runCount)

  @Benchmark
  def utf8EncodeLines(): Long =
    unsafeRun(ZStream.fromChunks(lineChunks: _*).via(ZPipeline.utf8Encode).runCount)

  @Benchmark
  def utf16Encode(): Long =
    unsafeRun(ZStream.fromChunks(stringChunks: _*).via(ZPipeline.utf16Encode).runCount)

  @Benchmark
  def encodeCharsWithUtf8(): Long =
    unsafeRun(ZStream.fromChunks(charChunks: _*).via(ZPipeline.encodeCharsWith(StandardCharsets.UTF_8)).runCount)

  @Benchmark
  def hexEncode(): Long =
    unsafeRun(ZStream.fromChunks(byteChunks: _*).via(ZPipeline.hexEncode).runCount)

  @Benchmark
  def hexDecode(): Long =
    unsafeRun(ZStream.fromChunks(hexChunks: _*).via(ZPipeline.hexDecode).runCount)
}
