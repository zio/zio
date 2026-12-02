---
id: zpipeline
title: "ZPipeline"
---

```scala mdoc:invisible
import zio.stream.{UStream, ZStream, ZPipeline, ZSink}
import zio.{Schedule, Chunk, IO, ZIO}
import zio.Console._
import java.nio.file.Paths
```

## Introduction

A `ZPipeline[-Env, +Err, -In, +Out]` is a stream transformer. Pipelines accept a stream as input and return the transformed stream as output.

ZPipelines can be thought of as a recipe for calling a bunch of methods on a source stream to yield a new (transformed) stream. A nice mental model is the following type alias:

```scala
type ZPipeline[Env, Err, In, Out] = ZStream[Env, Err, In] => ZStream[Env, Err, Out]
```

There is no fundamental requirement for pipelines to exist, because everything pipelines do can be done directly on a stream. However, because pipelines separate the stream transformation from the source stream itself, it becomes possible to abstract over stream transformations at the level of values, creating, storing, and passing around reusable transformation pipelines that can be applied to many different streams. 

## Creation

### From Function

By using `ZPipeline.map` we convert a function into a pipeline. Let's create a pipeline which converts a stream of strings into a stream of characters:

```scala mdoc:silent:nest
val chars = 
 ZPipeline.map[String, Chunk[Char]](s => Chunk.fromArray(s.toArray)) >>>
   ZPipeline.mapChunks[Chunk[Char], Char](_.flatten)
```

There is also a `ZPipeline.mapZIO` which is an effectful version of this constructor.

To turn a whole stream transformation into a pipeline, we use `ZPipeline.fromFunction`. It takes a function of type `ZStream[Any, Nothing, In] => ZStream[Env, Err, Out]`, close to the mental model above. The following pipeline keeps the first three even numbers:

```scala mdoc:silent:nest
val firstThreeEven: ZPipeline[Any, Nothing, Int, Int] =
  ZPipeline.fromFunction[Any, Nothing, Int, Int](_.filter(_ % 2 == 0).take(3))

ZStream(1, 2, 3, 4, 5, 6, 7, 8, 9, 10).via(firstThreeEven)
// Output: 2, 4, 6
```

### From a Sink

`ZPipeline.fromSink` creates a pipeline that runs a [sink](zsink/index.md) repeatedly: each time the sink completes, the pipeline emits its result and starts a new run of the sink on the sink's leftovers and the rest of the stream. `ZStream#transduce` is the same operation applied to a stream. To group a stream into chunks of at most three elements:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5).via(ZPipeline.fromSink(ZSink.collectAllN[Int](3)))
// Output: Chunk(1, 2, 3), Chunk(4, 5)
```

### From Custom Channels

For stateful transformations that can't be expressed with `map` or `mapZIO`, you can build pipelines directly from [`ZChannel`](zchannel/index.md) using `ZChannel.readWithCause`. Here is a pipeline that pairs each element with its predecessor:

```scala mdoc:silent:nest
import zio.{ZNothing, Cause}
import zio.stream.ZChannel

def pairwise[A]: ZPipeline[Any, Nothing, A, (A, A)] =
  ZPipeline.fromChannel(pairwiseGo[A](None))

def pairwiseGo[A](
  prev: Option[A]
): ZChannel[Any, ZNothing, Chunk[A], Any, ZNothing, Chunk[(A, A)], Any] =
  ZChannel.readWithCause(
    (in: Chunk[A]) => {
      val buf  = Chunk.newBuilder[(A, A)]
      var last = prev
      in.foreach { a =>
        last.foreach(p => buf += ((p, a)))
        last = Some(a)
      }
      val out = buf.result()
      (if (out.nonEmpty) ZChannel.write(out) else ZChannel.unit) *> pairwiseGo(last)
    },
    (err: Cause[ZNothing]) => ZChannel.refailCause(err),
    (_: Any) => ZChannel.unit
  )
```

The three-case `readWithCause` pattern handles:
- **Case 1 (in):** Process incoming chunk, emit outputs, recurse to read next chunk
- **Case 2 (err):** Handle errors from upstream (usually propagate with `refailCause`)
- **Case 3 (done):** Handle stream completion (finalize any pending state)

:::note
Use `ZNothing` (not `Nothing`) as the error type in channel signatures. `ZNothing` is ZIO's abstract bottom type that avoids Scala type inference issues when composing channels with `readWithCause`.
:::

:::info
**Why channels instead of functions?** Pipelines are channels because they need to compose seamlessly with sinks and other pipelines. A function-based pipeline couldn't be composed with a sink—the channel abstraction provides a unified interface for all streaming components.
:::

## Built-in Pipelines

### Identity

The identity pipeline passes elements through without any modification:

```scala mdoc:silent:nest
ZStream(1,2,3).via(ZPipeline.identity[Int])
// Output: 1, 2, 3
```

### Splitting

**ZPipeline.splitOn** — A pipeline that splits strings on a delimiter:

```scala mdoc:silent:nest
ZStream(
  "5-6-7-8", 
  "-9-10-1",
  "1-12-13"
)
  .via(ZPipeline.splitOn("-"))
  .map(_.toInt)
// Output: 5, 6, 7, 8, 9, 10, 11, 12, 13
```

**ZPipeline.splitLines** — A pipeline that splits strings on newlines. Handles both Windows newlines (`\r\n`) and UNIX newlines (`\n`):

```scala mdoc:silent:nest
ZStream("This is the first line.\nSecond line.\nAnd the last line.")
  .via(ZPipeline.splitLines)
// Output: "This is the first line.", "Second line.", "And the last line."
```

**ZPipeline.splitOnChunk** — A pipeline that splits elements on a delimiter sequence and drops the delimiters. Each part is emitted as its own chunk of the stream, but the elements keep their type, so collecting the stream gives back the elements without the delimiter:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
  .via(ZPipeline.splitOnChunk(Chunk(4, 5, 6)))
// Output: 1, 2, 3, 7, 8, 9, 10
```

To get each part as a `Chunk` value, use `ZStream#splitOnChunk` instead:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
  .splitOnChunk(Chunk(4, 5, 6))
// Output: Chunk(1, 2, 3), Chunk(7, 8, 9, 10)
```

### Dropping

**ZPipeline.dropWhile** — Creates a pipeline that drops elements while the given predicate holds, and emits every element from the first one that fails it:

```scala mdoc:silent:nest
ZStream(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
  .via(ZPipeline.dropWhile((x: Int) => x <= 5))
// Output: 6, 7, 8, 9, 10
```

The `ZPipeline` also has `dropWhileZIO` which takes an effectful predicate `p: I => ZIO[R, E, Boolean]`.

### Prepending

The `ZPipeline.prepend` creates a pipeline that emits the provided chunk before emitting any other values:

```scala mdoc:silent:nest
ZStream(2, 3, 4).via(
  ZPipeline.prepend(Chunk(0, 1))
)
// Output: 0, 1, 2, 3, 4
```

### Compression

:::note
The compression and decompression pipelines (`ZPipeline.deflate`, `ZPipeline.inflate`, `ZPipeline.gzip`, `ZPipeline.gunzip` and `ZPipeline.gunzipAuto`) are available on the JVM and Scala Native, not on Scala.js. The file streams and sinks used in some examples below (`ZStream.fromFileName`, `ZSink.fromFileName`) are not available on Scala.js either.
:::

**ZPipeline.deflate** — The `deflate` pipeline compresses a stream of bytes with `java.util.zip.Deflater`. The output is in the zlib format ([RFC 1950](https://tools.ietf.org/html/rfc1950)), or raw deflate data ([RFC 1951](https://tools.ietf.org/html/rfc1951)) when `noWrap` is `true`:

```scala mdoc:silent
import zio.stream.ZStream
import zio.stream.ZPipeline.deflate
import zio.stream.compression.{CompressionLevel, CompressionStrategy, FlushMode}

def compressWithDeflate(clearText: ZStream[Any, Nothing, Byte]): ZStream[Any, Nothing, Byte] = {
  val bufferSize: Int = 64 * 1024 // Internal buffer size. Few times bigger than upstream chunks should work well.
  val noWrap: Boolean = false // For HTTP Content-Encoding should be false.
  val level: CompressionLevel = CompressionLevel.DefaultCompression
  val strategy: CompressionStrategy = CompressionStrategy.DefaultStrategy
  val flushMode: FlushMode = FlushMode.NoFlush
  clearText.via(deflate(bufferSize, noWrap, level, strategy, flushMode))
}

def deflateWithDefaultParameters(clearText: ZStream[Any, Nothing, Byte]): ZStream[Any, Nothing, Byte] =
  clearText.via(deflate())
```

**ZPipeline.gzip** — The `gzip` pipeline compresses a stream of bytes using gzip:

```scala mdoc:silent:nest
import zio.stream.compression._

ZStream
  .fromFileName("file.txt")
  .via(
    ZPipeline.gzip(
      bufferSize = 64 * 1024,
      level = CompressionLevel.DefaultCompression,
      strategy = CompressionStrategy.DefaultStrategy,
      flushMode = FlushMode.NoFlush
    )
  )
  .run(
    ZSink.fromFileName("file.gz")
  )
```

The three settings come from `zio.stream.compression`, and each value maps to the matching setting of `java.util.zip.Deflater`:

| Setting               | Values                                                                                                                                                                     |
| --------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `CompressionLevel`    | `DefaultCompression` (-1), `NoCompression` (0), `BestSpeed` (1), `CompressionLevel2` to `CompressionLevel8`, `BestCompression` (9)                                         |
| `CompressionStrategy` | `DefaultStrategy`, `Filtered`, `HuffmanOnly`                                                                                                                               |
| `FlushMode`           | `NoFlush` (the deflater decides when to write), `SyncFlush` (writes all pending output after each chunk), `FullFlush` (like `SyncFlush`, and resets the compression state) |

`SyncFlush` lets the receiver decompress each chunk as it arrives, at some cost in compression ratio, which suits a long-lived connection that sends messages. `CompressionParameters` groups the three settings in one value, for code that passes them around together.

### Decompression

If we are reading `Content-Encoding: deflate`, `Content-Encoding: gzip` streams, or other such streams of compressed data, the following pipelines can be helpful. They fail with `CompressionException` when the compressed input is not valid:

**ZPipeline.inflate** — This pipeline decompresses a stream of _deflated_ bytes with `java.util.zip.Inflater`. It expects the zlib format ([RFC 1950](https://tools.ietf.org/html/rfc1950)), or raw deflate data ([RFC 1951](https://tools.ietf.org/html/rfc1951)) when `noWrap` is `true`:

```scala mdoc:silent:nest
import zio.stream.ZStream
import zio.stream.ZPipeline.{ gunzip, inflate }
import zio.stream.compression.CompressionException

def decompressDeflated(deflated: ZStream[Any, Nothing, Byte]): ZStream[Any, CompressionException, Byte] = {
  val bufferSize: Int = 64 * 1024 // Internal buffer size. Few times bigger than upstream chunks should work well.
  val noWrap: Boolean = false     // For HTTP Content-Encoding should be false.
  deflated.via(inflate(bufferSize, noWrap))
}
```

**ZPipeline.gunzip** — This pipeline can be used to decompress stream of _gzipped_ inputs, according to [RFC 1952](https://tools.ietf.org/html/rfc1952):

```scala mdoc:silent:nest
import zio.stream.ZStream
import zio.stream.ZPipeline.{ gunzip, inflate }
import zio.stream.compression.CompressionException

def decompressGzipped(gzipped: ZStream[Any, Nothing, Byte]): ZStream[Any, CompressionException, Byte] = {
  val bufferSize: Int = 64 * 1024 // Internal buffer size. Few times bigger than upstream chunks should work well.
  gzipped.via(gunzip(bufferSize))
}
```

**ZPipeline.gunzipAuto** — This pipeline can be used to decompress stream of *possibly* _gzipped_ inputs, according to [RFC 1952](https://tools.ietf.org/html/rfc1952). If the input is gzipped, it will be decompressed; if not, it will be passed downstream as-is:

```scala mdoc:silent:nest
import zio.stream.ZStream
import zio.stream.ZPipeline.gunzipAuto
import zio.stream.compression.CompressionException

def decompressMaybeGzipped(maybeGzipped: ZStream[Any, Nothing, Byte]): ZStream[Any, CompressionException, Byte] = {
  val bufferSize: Int = 64 * 1024 // Internal buffer size. Few times bigger than upstream chunks should work well.
  maybeGzipped.via(gunzipAuto(bufferSize))
}
```

### Decoders

ZIO stream has a wide variety of pipelines to decode chunks of bytes into strings:

| Decoder                      | Input                                                            | Output |
|------------------------------|------------------------------------------------------------------|--------|
| `ZPipeline.utfDecode`        | UTF-8, UTF-16 or UTF-32 bytes, chosen by the BOM (UTF-8 if none) | String |
| `ZPipeline.utf8Decode`       | UTF-8 bytes (a leading BOM is dropped)                           | String |
| `ZPipeline.utf16Decode`      | UTF-16 bytes (big-endian if there is no BOM)                     | String |
| `ZPipeline.utf16BEDecode`    | UTF-16BE bytes                                                   | String |
| `ZPipeline.utf16LEDecode`    | UTF-16LE bytes                                                   | String |
| `ZPipeline.utf32Decode`      | UTF-32 bytes (big-endian if there is no BOM)                     | String |
| `ZPipeline.utf32BEDecode`    | UTF-32BE bytes                                                   | String |
| `ZPipeline.utf32LEDecode`    | UTF-32LE bytes                                                   | String |
| `ZPipeline.usASCIIDecode`    | US-ASCII bytes                                                   | String |
| `ZPipeline.iso_8859_1Decode` | ISO-8859-1 bytes                                                 | String |

For any other charset, `ZPipeline.decodeStringWith(charset)` decodes bytes with the given `java.nio.charset.Charset`. All decoders fail with `CharacterCodingException` when the input is not valid in their charset.

### Encoders

Each decoder has a matching encoder that turns a stream of strings into a stream of bytes:

| Encoder                                              | Output                             |
|------------------------------------------------------|------------------------------------|
| `ZPipeline.utf8Encode`                               | UTF-8 bytes, no BOM                |
| `ZPipeline.utf16BEEncode`, `ZPipeline.utf16LEEncode` | UTF-16BE or UTF-16LE bytes, no BOM |
| `ZPipeline.utf16Encode`                              | UTF-16BE bytes, preceded by a BOM  |
| `ZPipeline.utf32BEEncode`, `ZPipeline.utf32LEEncode` | UTF-32BE or UTF-32LE bytes, no BOM |
| `ZPipeline.utf32Encode`                              | UTF-32BE bytes, no BOM             |
| `ZPipeline.usASCIIEncode`                            | US-ASCII bytes                     |
| `ZPipeline.iso_8859_1Encode`                         | ISO-8859-1 bytes                   |

The `*WithBomEncode` variants (`utf8WithBomEncode`, `utf16BEWithBomEncode`, `utf16LEWithBomEncode`, `utf16WithBomEncode`, `utf32BEWithBomEncode`, `utf32LEWithBomEncode`, `utf32WithBomEncode`) write a BOM before the bytes, and `ZPipeline.encodeStringWith(charset)` encodes with any `Charset`. To encode a string as UTF-8 bytes:

```scala mdoc:silent:nest
ZStream("ZIO").via(ZPipeline.utf8Encode)
// Output: 90, 73, 79
```

For hexadecimal text, `ZPipeline.hexEncode` turns each byte into two lowercase hex digits (`Byte` to `Char`), and `ZPipeline.hexDecode` turns each pair of hex digits back into a byte; it fails with `EncodingException` on a character that is not a hex digit or on an odd number of characters.

### More Built-in Pipelines

The `ZPipeline` companion object has a pipeline for most stream operators. These ones have no section above:

| Pipeline                                                                                            | What it does                                                                                                |
| --------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------- |
| `ZPipeline.groupAdjacentBy(f)`                                                                      | Groups consecutive elements with the same key into `(key, NonEmptyChunk)` pairs                             |
| `ZPipeline.mapStream(f)`                                                                            | Maps each element to a stream and emits its elements                                                        |
| `ZPipeline.flattenStreamsPar(n)`                                                                    | Flattens a stream of streams, running up to `n` of them at the same time                                    |
| `ZPipeline.branchAfter(n)(f)`                                                                       | Collects the first `n` elements, then builds the pipeline for the rest from them, for example from a header |
| `ZPipeline.mapZIOChunked(f)`                                                                        | Maps each element with an effect, keeping the chunk structure                                               |
| `ZPipeline.mapEitherChunked(f)`, `ZPipeline.mapChunksEither(f)`                                     | Maps elements or chunks with a function that returns `Either`; fails at the first `Left`                    |
| `ZPipeline.scanZIO(s)(f)`                                                                           | Emits `s` and then the state after each element, computed effectfully                                       |
| `ZPipeline.takeWhileZIO`, `ZPipeline.takeUntilZIO`, `ZPipeline.dropUntil`, `ZPipeline.dropUntilZIO` | Effectful and inclusive variants of the take and drop pipelines                                             |
| `ZPipeline.changesWithZIO(f)`                                                                       | Emits an element only when an effectful comparison says it differs from the previous one                    |
| `ZPipeline.decodeCharsWith(charset)`, `ZPipeline.decodeCharsWithDecoder(decoder)`                   | Decodes bytes into characters with any `Charset` or `CharsetDecoder`                                        |
| `ZPipeline.encodeCharsWith(charset)`                                                                | Encodes characters into bytes with any `Charset`                                                            |
| `ZPipeline.serviceWithPipeline[S](f)`, `ZPipeline.environmentWithPipeline[R](f)`                    | Builds the pipeline from a service or from the environment                                                  |
| `ZPipeline.fromPush(push)`                                                                          | Builds a pipeline from a low-level push function over optional chunks; you rarely need it                   |

A pipeline built from a stream operator can also be extended with its own operators: `ZPipeline#flattenExit`, `ZPipeline#flattenIterables`, `ZPipeline#collectWhileSuccess`, `ZPipeline#mapAccumZIO` and `ZPipeline#mapErrorZIO` work like the `ZStream` operators of the same names.

## Operations

### Output Transformation (Mapping)

To transform the _outputs_ of the pipeline, we can use the `ZPipeline#map` combinator for the success channel, and the `ZPipeline#mapError` combinator for the failure channel. Also, the `ZPipeline#mapChunks` takes a function of type `Chunk[O] => Chunk[O2]` and transforms chunks emitted by the pipeline.

### Input Transformation (Contramap)

To transform the _inputs_ of the pipeline, we can use the `ZPipeline#contramap` combinator. It takes a map function of type `J => I` and converts a `ZPipeline[R, E, I, O]` to `ZPipeline[R, E, J, O]`:

```scala
class ZPipeline[-R, +E, -I, +O] {
  def contramap[J](f: J => I): ZPipeline[R, E, J, O] = ???
}
```

For example, `ZPipeline.filter[Int](_ > 0)` accepts `Int` values; calling `ZPipeline#contramap` with a parser turns it into a pipeline that accepts `String` values:

```scala mdoc:silent:nest
val positiveInts: ZPipeline[Any, Nothing, String, Int] =
  ZPipeline.filter[Int](_ > 0).contramap[String](_.toInt)

ZStream("1", "-2", "3").via(positiveInts)
// Output: 1, 3
```

### Composing

We can compose pipelines in two ways:

1. **Composing Two Pipelines** — One pipeline can be composed with another pipeline, resulting in a composite pipeline:

```scala mdoc:silent:nest
val lines: ZStream[Any, Throwable, String] =
  ZStream
    .fromFileName("file.txt")
    .via(
      ZPipeline.utf8Decode >>> ZPipeline.splitLines
    )
```

`p1 >>> p2` (or `p1.andThen(p2)`) applies `p1` first and then `p2`. `p2 <<< p1` (or `p2.compose(p1)`) is the same composition written right to left, so the following pipeline is the same as the one above:

```scala mdoc:silent:nest
val decodeLines: ZPipeline[Any, java.nio.charset.CharacterCodingException, Byte, String] =
  ZPipeline.splitLines <<< ZPipeline.utf8Decode
```

2. **Composing ZPipeline with ZSink** — One pipeline can be composed with a sink, resulting in a sink that processes elements by piping them through the pipeline and piping the results into the sink:

```scala mdoc:silent:nest
import java.nio.charset.CharacterCodingException

val refine: ZIO[Any, Throwable, Long] = {
  val stream: ZStream[Any, Throwable, Byte] = ZStream.fromFileName("file.txt")
  val pipeline: ZPipeline[Any, CharacterCodingException, Byte, String] =
    ZPipeline.utf8Decode >>> ZPipeline.splitLines >>> ZPipeline.filter[String](_.contains('₿'))
  val fileSink: ZSink[Any, Throwable, String, Byte, Long] = ZSink
    .fromFileName("file.refined.txt")
    .contramapChunks[String](
      _.flatMap(line => (line + System.lineSeparator()).getBytes())
    )
  val pipeSink: ZSink[Any, Throwable, Byte, Byte, Long] = pipeline >>> fileSink
  stream >>> pipeSink
}
```
