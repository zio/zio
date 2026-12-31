package zio.stream

import zio._
import zio.stream.internal.CharacterSet._
import zio.test.TestAspect.{ignore, jvmOnly, nondeterministic}
import zio.test._

import java.nio.charset.{
  CharacterCodingException,
  Charset,
  CodingErrorAction,
  MalformedInputException,
  StandardCharsets,
  UnmappableCharacterException
}

object TextCodecPipelineSpec extends ZIOBaseSpec {

  type UtfDecodingPipeline = ZPipeline[Any, CharacterCodingException, Byte, String]

  type UtfEncodingPipeline = ZPipeline[Any, CharacterCodingException, String, Byte]

  private def stringToByteChunkOf(charset: Charset, source: String): Chunk[Byte] =
    Chunk.fromArray(source.getBytes(charset))

  private def testDecoderUsing(
    decodingPipeline: UtfDecodingPipeline,
    sourceCharset: Charset,
    byteGenerator: Gen[Any, Chunk[Byte]],
    bom: Chunk[Byte] = Chunk.empty
  ) = {
    def fixIfGeneratedBytesBeginWithBom(generated: Chunk[Byte]) =
      // If no BOM will be prepended to the generated chunk,
      // then we want to make sure the generated doesn't start with BOM;
      // if it does start with BOM, we'll remove it otherwise the assertion
      // of `originalBytes == roundTripBytes` won't match
      if (bom.isEmpty)
        sourceCharset match {
          case StandardCharsets.UTF_8 if generated.take(3) == BOM.Utf8 =>
            generated.drop(3)
          case StandardCharsets.UTF_16BE if generated.take(2) == BOM.Utf16BE =>
            generated.drop(2)
          case CharsetUtf32 if generated.take(4) == BOM.Utf32BE =>
            generated.drop(4)
          case CharsetUtf32BE if generated.take(4) == BOM.Utf32BE =>
            generated.drop(4)
          case CharsetUtf32LE if generated.take(4) == BOM.Utf32LE =>
            generated.drop(4)
          case _ =>
            generated
        }
      else if (bom == BOM.Utf16LE)
        // The UTF-16LE BOM (FF FE) followed by a NUL char (00 00) is byte-for-byte
        // the UTF-32LE BOM (FF FE 00 00), so `utfDecode` rightfully detects UTF-32LE.
        // Drop leading NUL chars from the generated data to keep the input unambiguous.
        dropLeadingUtf16Nuls(generated)
      else generated

    def dropLeadingUtf16Nuls(bytes: Chunk[Byte]): Chunk[Byte] =
      if (bytes.take(2) == Chunk[Byte](0, 0)) dropLeadingUtf16Nuls(bytes.drop(2))
      else bytes

    check(byteGenerator, Gen.int(1, 1024)) { (generatedBytes, chunkSize) =>
      val originalBytes = fixIfGeneratedBytesBeginWithBom(generatedBytes)
      ZStream
        .fromChunk(bom ++ originalBytes)
        .rechunk(chunkSize)
        .via(decodingPipeline)
        .mkString
        .map { decodedString =>
          val roundTripBytes = stringToByteChunkOf(sourceCharset, decodedString)

          assertTrue(originalBytes == roundTripBytes)
        }
    }
  }

  private def testDecoderWithRandomStringUsing(
    decodingPipeline: UtfDecodingPipeline,
    sourceCharset: Charset,
    bom: Chunk[Byte] = Chunk.empty,
    stringGenerator: Gen[Any, String] = Gen.string
  ) =
    testDecoderUsing(
      decodingPipeline,
      sourceCharset,
      stringGenerator.map(stringToByteChunkOf(sourceCharset, _)),
      bom
    )

  private def testEncoderUsing(
    textDecodingPipeline: UtfDecodingPipeline,
    encoderUnderTest: UtfEncodingPipeline,
    sourceCharset: Charset,
    byteGenerator: Gen[Any, Chunk[Byte]],
    bom: Chunk[Byte]
  ) = {
    def fixIfGeneratedBytesBeginWithBom(generated: Chunk[Byte]) =
      // we want to make sure the generated doesn't start with BOM;
      // if it does start with BOM, we'll remove it otherwise the assertion
      // of `bom ++ originalBytes == roundTripBytes` won't match
      sourceCharset match {
        case StandardCharsets.UTF_8 if generated.take(3) == BOM.Utf8 =>
          generated.drop(3)
        case CharsetUtf32BE if generated.take(4) == BOM.Utf32BE =>
          generated.drop(4)
        case CharsetUtf32LE if generated.take(4) == BOM.Utf32LE =>
          generated.drop(4)
        case _ =>
          generated
      }

    check(byteGenerator, Gen.int(1, 1024)) { (generatedBytes, chunkSize) =>
      val originalBytes = fixIfGeneratedBytesBeginWithBom(generatedBytes)
      ZStream
        .fromChunk(generatedBytes)
        .rechunk(chunkSize)
        .via(textDecodingPipeline)
        .via(encoderUnderTest)
        .runCollect
        .map { roundTripBytes =>
          assertTrue((bom ++ originalBytes) == roundTripBytes)
        }
    }
  }

  private def testEncoderWithRandomStringUsing(
    textDecodingPipeline: UtfDecodingPipeline,
    encoderUnderTest: UtfEncodingPipeline,
    sourceCharset: Charset,
    bom: Chunk[Byte] = Chunk.empty,
    stringGenerator: Gen[Any, String] = Gen.string
  ) =
    testEncoderUsing(
      textDecodingPipeline,
      encoderUnderTest,
      sourceCharset,
      stringGenerator.map(stringToByteChunkOf(sourceCharset, _)),
      bom
    )

  private def bytes(values: Int*): Chunk[Byte] =
    Chunk.fromIterable(values.map(_.toByte))

  private def decodeAtEverySplit(
    decodingPipeline: UtfDecodingPipeline,
    charset: Charset,
    text: String
  ): ZIO[Any, CharacterCodingException, TestResult] = {
    val encoded = stringToByteChunkOf(charset, text)
    ZIO
      .foreach(Chunk.fromIterable(0 to encoded.length)) { split =>
        val (left, right) = encoded.splitAt(split)
        ZStream.fromChunks(left, right).via(decodingPipeline).mkString
      }
      .zipWith(ZStream.fromChunk(encoded).rechunk(1).via(decodingPipeline).mkString) { (atSplits, byteByByte) =>
        assertTrue(atSplits.forall(_ == text), byteByByte == text)
      }
  }

  private def encodeAtEverySplit(
    encodingPipeline: UtfEncodingPipeline,
    charset: Charset,
    text: String
  ): ZIO[Any, CharacterCodingException, TestResult] = {
    val expected = stringToByteChunkOf(charset, text)
    ZIO
      .foreach(Chunk.fromIterable(0 to text.length)) { split =>
        val (left, right) = text.splitAt(split)
        ZStream
          .fromChunk(Chunk(left, right))
          .via(encodingPipeline)
          .runCollect
          .zip(ZStream.fromChunks(Chunk(left), Chunk(right)).via(encodingPipeline).runCollect)
      }
      .map(results =>
        assertTrue(results.forall { case (sameChunk, twoChunks) => sameChunk == expected && twoChunks == expected })
      )
  }

  private def isMalformed[A](exit: Exit[CharacterCodingException, A]): Boolean =
    exit match {
      case Exit.Failure(cause) => cause.failureOption.exists(_.isInstanceOf[MalformedInputException])
      case _                   => false
    }

  private def isUnmappable[A](exit: Exit[CharacterCodingException, A]): Boolean =
    exit match {
      case Exit.Failure(cause) => cause.failureOption.exists(_.isInstanceOf[UnmappableCharacterException])
      case _                   => false
    }

  // `ZStream.fromChunks` drops empty chunks: this stream emits every chunk given, the empty ones too
  private def withEmptyChunks[A](chunks: Chunk[A]*): ZStream[Any, Nothing, A] =
    ZStream.fromChannel(ZChannel.writeAll(chunks: _*))

  // Builds a chunk with the same elements as each kind of chunk a pipeline can receive
  private def chunkKinds[A](filler: A): List[(String, Chunk[A] => Chunk[A])] =
    List(
      "array"             -> ((c: Chunk[A]) => Chunk.fromIterable(c.toList)),
      "slice of an array" -> ((c: Chunk[A]) => Chunk.fromIterable(filler :: c.toList).drop(1)),
      "concatenation"     -> ((c: Chunk[A]) => c.take(c.length / 2) ++ c.drop(c.length / 2)),
      "slice of a concatenation" -> ((c: Chunk[A]) =>
        (Chunk.fill(3)(filler) ++ c ++ Chunk(filler)).slice(3, 3 + c.length)
      ),
      "vector"              -> ((c: Chunk[A]) => Chunk.fromIterable(c.toVector)),
      "appended one by one" -> ((c: Chunk[A]) => c.foldLeft(Chunk.empty[A])(_ :+ _))
    )

  // Runs `run` on `input` cut in two at each split, with both parts built as each kind of chunk, and describes
  // every run whose output is not `expected`
  private def wrongOutputs[A, E, B](input: Chunk[A], kinds: List[(String, Chunk[A] => Chunk[A])], splits: Seq[Int])(
    run: ZStream[Any, Nothing, A] => ZIO[Any, E, B]
  )(expected: B): UIO[List[String]] =
    ZIO
      .foreach(for { kind <- kinds; split <- splits.toList } yield (kind, split)) { case ((kind, build), split) =>
        val (left, right) = input.splitAt(split)
        run(ZStream.fromChunks(build(left), build(right))).either.map { out =>
          if (out == Right(expected)) None else Some(s"$kind split at $split: $out")
        }
      }
      .map(_.flatten)

  private def runOnlyIfSupporting(charset: String) =
    if (Charset.isSupported(charset)) jvmOnly
    else ignore

  override def spec =
    suite("TextCodecPipelineSpec")(
      suite("Text Decoders")(
        test("iso_8859_1Decode") {
          testDecoderWithRandomStringUsing(
            ZPipeline.iso_8859_1Decode,
            StandardCharsets.ISO_8859_1,
            stringGenerator = Gen.iso_8859_1
          )
        } @@ runOnlyIfSupporting(StandardCharsets.ISO_8859_1.name),
        test("usASCIIDecode") {
          testDecoderWithRandomStringUsing(
            ZPipeline.usASCIIDecode,
            StandardCharsets.US_ASCII
          )
        } @@ runOnlyIfSupporting(StandardCharsets.US_ASCII.name),
        suite("utfDecode")(
          test("UTF-8 with BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utfDecode, StandardCharsets.UTF_8, BOM.Utf8)
          },
          test("UTF-8 without BOM (default)") {
            testDecoderWithRandomStringUsing(ZPipeline.utfDecode, StandardCharsets.UTF_8)
          } @@ runOnlyIfSupporting(StandardCharsets.UTF_8.name),
          test("UTF-8 with BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utfDecode,
              StandardCharsets.UTF_8,
              Gen.const(BOM.Utf8 ++ Chunk[Byte](97, 98)),
              BOM.Utf8
            )
          },
          test("UTF-8 without BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utfDecode,
              StandardCharsets.UTF_8,
              Gen.const(BOM.Utf8 ++ Chunk[Byte](97, 98))
            )
          },
          test("UTF-16BE with BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utfDecode, StandardCharsets.UTF_16BE, BOM.Utf16BE)
          } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
          test("UTF-16BE with BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utfDecode,
              StandardCharsets.UTF_16BE,
              Gen.const(BOM.Utf16BE ++ Chunk[Byte](0, 97, 0, 98)),
              BOM.Utf16BE
            )
          } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
          test("UTF-16LE with BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utfDecode, StandardCharsets.UTF_16LE, BOM.Utf16LE)
          } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
          test("UTF-16LE with BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utfDecode,
              StandardCharsets.UTF_16LE,
              Gen.const(BOM.Utf16LE ++ Chunk[Byte](97, 0, 98, 0)),
              BOM.Utf16LE
            )
          } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
          test("UTF-32BE with BOM") {
            testDecoderWithRandomStringUsing(
              ZPipeline.utfDecode,
              CharsetUtf32BE,
              BOM.Utf32BE
            )
          } @@ runOnlyIfSupporting("UTF-32BE"),
          test("UTF-32BE with BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utfDecode,
              CharsetUtf32BE,
              Gen.const(BOM.Utf32BE ++ Chunk[Byte](0, 0, 0, 97, 0, 0, 0, 98)),
              BOM.Utf32BE
            )
          } @@ runOnlyIfSupporting("UTF-32BE"),
          test("UTF-32LE with BOM") {
            testDecoderWithRandomStringUsing(
              ZPipeline.utfDecode,
              CharsetUtf32LE,
              BOM.Utf32LE
            )
          } @@ runOnlyIfSupporting("UTF-32LE"),
          test("UTF-32LE with BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utfDecode,
              CharsetUtf32LE,
              Gen.const(BOM.Utf32LE ++ Chunk[Byte](97, 0, 0, 0, 98, 0, 0, 0)),
              BOM.Utf32LE
            )
          } @@ runOnlyIfSupporting("UTF-32LE")
        ),
        suite("utf8Decode")(
          test("with BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf8Decode, StandardCharsets.UTF_8, BOM.Utf8)
          },
          test("without BOM") {
            testDecoderWithRandomStringUsing(
              ZPipeline.utf8Decode,
              StandardCharsets.UTF_8
            )
          } @@ runOnlyIfSupporting(StandardCharsets.UTF_8.name),
          test("Data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf8Decode,
              StandardCharsets.UTF_8,
              Gen.const(BOM.Utf8 ++ Chunk[Byte](97, 98))
            )
          },
          test("Data that happens to start with BOM, with BOM prepended") {
            testDecoderUsing(
              ZPipeline.utf8Decode,
              StandardCharsets.UTF_8,
              Gen.const(BOM.Utf8 ++ Chunk[Byte](97, 98)),
              BOM.Utf8
            )
          }
        ),
        suite("utf16BEDecode")(
          test("Random data") {
            testDecoderWithRandomStringUsing(ZPipeline.utf16BEDecode, StandardCharsets.UTF_16BE)
          },
          test("Data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf16BEDecode,
              StandardCharsets.UTF_16BE,
              Gen.const(BOM.Utf16BE ++ Chunk[Byte](0, 97, 0, 98))
            )
          }
        ) @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        suite("utf16LEDecode")(
          test("Random data") {
            testDecoderWithRandomStringUsing(ZPipeline.utf16LEDecode, StandardCharsets.UTF_16LE)
          },
          test("Data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf16LEDecode,
              StandardCharsets.UTF_16LE,
              Gen.const(BOM.Utf16LE ++ Chunk[Byte](97, 0, 98, 0))
            )
          }
        ) @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        suite("utf16Decode")(
          test("UTF-16 without BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf16Decode, StandardCharsets.UTF_16)
          },
          test("UTF-16 without BOM but data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf16Decode,
              StandardCharsets.UTF_16,
              Gen.const(BOM.Utf16BE ++ Chunk[Byte](0, 97, 0, 98))
            )
          },
          test("UTF-16BE without BOM (default)") {
            testDecoderWithRandomStringUsing(ZPipeline.utf16Decode, StandardCharsets.UTF_16BE)
          },
          test("UTF-16BE without BOM but data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf16Decode,
              StandardCharsets.UTF_16BE,
              Gen.const(BOM.Utf16BE ++ Chunk[Byte](0, 97, 0, 98))
            )
          },
          test("Big Endian BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf16Decode, StandardCharsets.UTF_16BE, BOM.Utf16BE)
          },
          test("Big Endian BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf16Decode,
              StandardCharsets.UTF_16BE,
              Gen.const(BOM.Utf16BE ++ Chunk[Byte](0, 97, 0, 98)),
              BOM.Utf16BE
            )
          },
          test("Little Endian BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf16Decode, StandardCharsets.UTF_16LE, BOM.Utf16LE)
          },
          test("Little Endian BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf16Decode,
              StandardCharsets.UTF_16LE,
              Gen.const(BOM.Utf16LE ++ Chunk[Byte](97, 0, 98, 0)),
              BOM.Utf16LE
            )
          }
        ) @@ runOnlyIfSupporting(StandardCharsets.UTF_16.name),
        suite("utf32BEDecode")(
          test("Random data") {
            testDecoderWithRandomStringUsing(
              ZPipeline.utf32BEDecode,
              CharsetUtf32BE
            )
          },
          test("Data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf32BEDecode,
              CharsetUtf32BE,
              Gen.const(BOM.Utf32BE ++ Chunk[Byte](0, 0, 0, 97, 0, 0, 0, 98))
            )
          },
          test("Data that happens to start with BOM, with BOM prepended") {
            testDecoderUsing(
              ZPipeline.utf32BEDecode,
              CharsetUtf32BE,
              Gen.const(BOM.Utf32BE ++ Chunk[Byte](0, 0, 0, 97, 0, 0, 0, 98)),
              BOM.Utf32BE
            )
          }
        ) @@ runOnlyIfSupporting("UTF-32BE"),
        suite("utf32LEDecode")(
          test("Random data") {
            testDecoderWithRandomStringUsing(
              ZPipeline.utf32LEDecode,
              CharsetUtf32LE
            )
          },
          test("Data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf32LEDecode,
              CharsetUtf32LE,
              Gen.const(BOM.Utf32LE ++ Chunk[Byte](97, 0, 0, 0, 98, 0, 0, 0))
            )
          },
          test("Data that happens to start with BOM, with BOM prepended") {
            testDecoderUsing(
              ZPipeline.utf32LEDecode,
              CharsetUtf32LE,
              Gen.const(BOM.Utf32LE ++ Chunk[Byte](97, 0, 0, 0, 98, 0, 0, 0)),
              BOM.Utf32LE
            )
          }
        ) @@ runOnlyIfSupporting("UTF-32LE"),
        suite("utf32Decode")(
          test("UTF-32 without BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf32Decode, CharsetUtf32)
          },
          test("UTF-32 without BOM but data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf32Decode,
              CharsetUtf32,
              Gen.const(BOM.Utf32BE ++ Chunk[Byte](0, 0, 0, 97, 0, 0, 0, 98))
            )
          },
          test("UTF-32BE without BOM (default)") {
            testDecoderWithRandomStringUsing(ZPipeline.utf32Decode, CharsetUtf32BE)
          },
          test("UTF-32BE without BOM but data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf32Decode,
              CharsetUtf32BE,
              Gen.const(BOM.Utf32BE ++ Chunk[Byte](0, 0, 0, 97, 0, 0, 0, 98))
            )
          },
          test("Big Endian BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf32Decode, CharsetUtf32BE, BOM.Utf32BE)
          },
          test("Big Endian BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf32Decode,
              CharsetUtf32BE,
              Gen.const(BOM.Utf32BE ++ Chunk[Byte](0, 0, 0, 97, 0, 0, 0, 98)),
              BOM.Utf32BE
            )
          },
          test("Little Endian BOM") {
            testDecoderWithRandomStringUsing(ZPipeline.utf32Decode, CharsetUtf32LE, BOM.Utf32LE)
          },
          test("Little Endian BOM, with data that happens to start with BOM") {
            testDecoderUsing(
              ZPipeline.utf32Decode,
              CharsetUtf32LE,
              Gen.const(BOM.Utf32LE ++ Chunk[Byte](97, 0, 0, 0, 98, 0, 0, 0)),
              BOM.Utf32LE
            )
          }
        ) @@ runOnlyIfSupporting("UTF-32")
      ),
      suite("Output shape")(
        test("utf8Decode emits one string per input chunk and one at the end") {
          ZStream
            .fromChunks(bytes(0x61, 0x62, 0x63), bytes(0xc3), bytes(0xa9, 0x64))
            .via(ZPipeline.utf8Decode)
            .runCollect
            .map(out => assertTrue(out == Chunk("abc", "", "\u00e9d", "")))
        },
        test("utf8Decode emits nothing for an empty stream") {
          ZStream.empty.via(ZPipeline.utf8Decode).runCollect.map(out => assertTrue(out.isEmpty))
        },
        test("utf8Decode decodes a stream shorter than the BOM") {
          ZStream(0x61.toByte).via(ZPipeline.utf8Decode).runCollect.map(out => assertTrue(out == Chunk("a", "")))
        },
        test("utf8Decode emits an empty string for a chunk holding only the BOM") {
          ZStream
            .fromChunks(BOM.Utf8, bytes(0x61))
            .via(ZPipeline.utf8Decode)
            .runCollect
            .map(out => assertTrue(out == Chunk("", "a", "")))
        },
        test("utf8Decode emits the strings decoded before malformed input, then fails") {
          ZStream
            .fromChunks(bytes(0x61, 0x62, 0x63), bytes(0x64, 0xff))
            .via(ZPipeline.utf8Decode)
            .either
            .runCollect
            .map { out =>
              assertTrue(
                out.length == 2,
                out(0) == Right("abc"),
                out(1).swap.exists(_.isInstanceOf[MalformedInputException])
              )
            }
        },
        test("utfDecode decodes a stream shorter than the BOM as UTF-8") {
          ZStream(0x61.toByte, 0x62.toByte).via(ZPipeline.utfDecode).runCollect.map { out =>
            assertTrue(out == Chunk("ab", ""))
          }
        },
        test("utf16Decode drops the BOM") {
          ZStream
            .fromChunks(bytes(0xfe, 0xff, 0x00, 0x61), bytes(0x00, 0x62))
            .via(ZPipeline.utf16Decode)
            .runCollect
            .map(out => assertTrue(out == Chunk("a", "b", "")))
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("decodeCharsWith emits one chunk per input chunk and one at the end") {
          ZStream
            .fromChunks(bytes(0x61, 0xc3), bytes(0xa9))
            .via(ZPipeline.decodeCharsWith(StandardCharsets.UTF_8))
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(Chunk('a'), Chunk('\u00e9'), Chunk.empty)))
        },
        test("utf8Encode emits one chunk per input chunk and one at the end") {
          ZStream
            .fromChunks(Chunk("a", "b"), Chunk("c"))
            .via(ZPipeline.utf8Encode)
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(bytes(0x61, 0x62), bytes(0x63), Chunk.empty)))
        },
        test("utf8WithBomEncode emits the BOM for an empty stream") {
          ZStream.empty
            .via(ZPipeline.utf8WithBomEncode)
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(BOM.Utf8, Chunk.empty)))
        },
        test("utf8Encode emits all the bytes of an input chunk with that chunk") {
          val text = "\u4e2d" * 2000
          ZStream(text)
            .via(ZPipeline.utf8Encode)
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(stringToByteChunkOf(StandardCharsets.UTF_8, text), Chunk.empty)))
        },
        test("utf8Encode emits all the bytes of an input chunk longer than its character buffer") {
          val text = "a" * 10000
          ZStream(text)
            .via(ZPipeline.utf8Encode)
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(stringToByteChunkOf(StandardCharsets.UTF_8, text), Chunk.empty)))
        },
        test("utf8Encode fails on an input chunk that ends with invalid input without emitting its valid start") {
          ZStream("\u4e2d" * 1400 + "\udc00")
            .via(ZPipeline.utf8Encode)
            .chunks
            .either
            .runCollect
            .map { out =>
              assertTrue(
                out.length == 1,
                out(0).swap.exists(_.isInstanceOf[MalformedInputException])
              )
            }
        },
        test("utf32BEDecode emits all the characters of an input chunk with that chunk") {
          val text = "\ud83d\ude00" * 1024
          ZStream
            .fromChunk(stringToByteChunkOf(CharsetUtf32BE, text))
            .via(ZPipeline.utf32BEDecode)
            .runCollect
            .map(out => assertTrue(out == Chunk(text, "")))
        } @@ runOnlyIfSupporting("UTF-32BE"),
        test("encodeCharsWith emits one chunk per input chunk and one at the end") {
          ZStream
            .fromChunks(Chunk('a', '\u00e9'), Chunk('b'))
            .via(ZPipeline.encodeCharsWith(StandardCharsets.UTF_8))
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(bytes(0x61, 0xc3, 0xa9), bytes(0x62), Chunk.empty)))
        }
      ),
      suite("Chunk boundaries")(
        test("utf8Decode decodes 2-, 3- and 4-byte characters split at every byte") {
          decodeAtEverySplit(ZPipeline.utf8Decode, StandardCharsets.UTF_8, "a\u00e9b\u20acc\ud83d\ude00d")
        },
        test("decodeStringWith decodes ISO-8859-1 split at every byte") {
          decodeAtEverySplit(ZPipeline.iso_8859_1Decode, StandardCharsets.ISO_8859_1, "a\u00e9b\u00ff")
        },
        test("utf16BEDecode decodes a surrogate pair split at every byte") {
          decodeAtEverySplit(ZPipeline.utf16BEDecode, StandardCharsets.UTF_16BE, "a\ud83d\ude00b")
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("utf16LEDecode decodes a surrogate pair split at every byte") {
          decodeAtEverySplit(ZPipeline.utf16LEDecode, StandardCharsets.UTF_16LE, "a\ud83d\ude00b")
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        test("utf32BEDecode decodes a code point split at every byte") {
          decodeAtEverySplit(ZPipeline.utf32BEDecode, CharsetUtf32BE, "a\ud83d\ude00b")
        } @@ runOnlyIfSupporting("UTF-32BE"),
        test("utf32LEDecode decodes a code point split at every byte") {
          decodeAtEverySplit(ZPipeline.utf32LEDecode, CharsetUtf32LE, "a\ud83d\ude00b")
        } @@ runOnlyIfSupporting("UTF-32LE"),
        test("utfDecode decodes UTF-16LE with BOM split at every byte") {
          val text    = "a\ud83d\ude00b"
          val encoded = BOM.Utf16LE ++ stringToByteChunkOf(StandardCharsets.UTF_16LE, text)
          ZIO
            .foreach(Chunk.fromIterable(0 to encoded.length)) { split =>
              val (left, right) = encoded.splitAt(split)
              ZStream.fromChunks(left, right).via(ZPipeline.utfDecode).mkString
            }
            .map(decoded => assertTrue(decoded.forall(_ == text)))
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        test("utf8Decode fails on a stream that ends in the middle of a character") {
          ZStream
            .fromChunks(bytes(0x61), bytes(0xe2, 0x82))
            .via(ZPipeline.utf8Decode)
            .runCollect
            .exit
            .map(exit => assertTrue(isMalformed(exit)))
        },
        test("utf16BEDecode fails on a stream that ends in the middle of a surrogate pair") {
          ZStream
            .fromChunks(bytes(0x00, 0x61), bytes(0xd8, 0x3d))
            .via(ZPipeline.utf16BEDecode)
            .runCollect
            .exit
            .map(exit => assertTrue(isMalformed(exit)))
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("utf8Encode encodes a surrogate pair split across strings and chunks") {
          encodeAtEverySplit(ZPipeline.utf8Encode, StandardCharsets.UTF_8, "a\u00e9\ud83d\ude00b")
        },
        test("utf16LEEncode encodes a surrogate pair split across strings and chunks") {
          encodeAtEverySplit(ZPipeline.utf16LEEncode, StandardCharsets.UTF_16LE, "a\ud83d\ude00b")
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        test("utf32BEEncode encodes a surrogate pair split across strings and chunks") {
          encodeAtEverySplit(ZPipeline.utf32BEEncode, CharsetUtf32BE, "a\ud83d\ude00b")
        } @@ runOnlyIfSupporting("UTF-32BE"),
        test("encodeCharsWith encodes a surrogate pair split across chunks") {
          ZStream
            .fromChunks(Chunk('a', '\ud83d'), Chunk('\ude00', 'b'))
            .via(ZPipeline.encodeCharsWith(StandardCharsets.UTF_8))
            .runCollect
            .map(out => assertTrue(out == stringToByteChunkOf(StandardCharsets.UTF_8, "a\ud83d\ude00b")))
        },
        test("utf8Encode fails on a lone high surrogate at the end of the stream") {
          ZStream("a", "\ud83d")
            .via(ZPipeline.utf8Encode)
            .runCollect
            .exit
            .map(exit => assertTrue(isMalformed(exit)))
        },
        test("utf8Encode encodes many small strings in large chunks") {
          val strings = Chunk.fromIterable((1 to 5000).map(i => s"line $i \u00e9\u4e2d\ud83d\ude00\n"))
          val text    = strings.mkString
          ZStream
            .fromChunk(strings)
            .rechunk(1000)
            .via(ZPipeline.utf8Encode)
            .runCollect
            .map(out => assertTrue(out == stringToByteChunkOf(StandardCharsets.UTF_8, text)))
        },
        test("utf8Decode decodes chunks larger than its buffer") {
          val text = (1 to 5000).map(i => s"line $i \u00e9\u4e2d\ud83d\ude00\n").mkString
          ZStream
            .fromChunk(stringToByteChunkOf(StandardCharsets.UTF_8, text))
            .rechunk(10000)
            .via(ZPipeline.utf8Decode)
            .mkString
            .map(out => assertTrue(out == text))
        }
      ),
      suite("Empty chunks")(
        test("utf8Decode decodes a character split by an empty chunk") {
          withEmptyChunks(bytes(0x61, 0x62, 0x63, 0xc3), Chunk.empty, bytes(0xa9))
            .via(ZPipeline.utf8Decode)
            .runCollect
            .map(out => assertTrue(out == Chunk("abc", "", "\u00e9", "")))
        },
        test("utf8Decode decodes a character split by an empty chunk before the BOM is detected") {
          withEmptyChunks(bytes(0xc3), Chunk.empty, bytes(0xa9))
            .via(ZPipeline.utf8Decode)
            .runCollect
            .map(out => assertTrue(out == Chunk("\u00e9", "")))
        },
        test("utf8Decode drops a BOM split by an empty chunk") {
          withEmptyChunks(bytes(0xef), Chunk.empty, bytes(0xbb, 0xbf, 0x61))
            .via(ZPipeline.utf8Decode)
            .runCollect
            .map(out => assertTrue(out == Chunk("a", "")))
        },
        test("utfDecode detects a UTF-16LE BOM split by an empty chunk") {
          withEmptyChunks(bytes(0xff), Chunk.empty, bytes(0xfe, 0x61, 0x00))
            .via(ZPipeline.utfDecode)
            .runCollect
            .map(out => assertTrue(out == Chunk("a", "")))
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        test("decodeCharsWith decodes a character split by an empty chunk") {
          withEmptyChunks(bytes(0x61, 0xc3), Chunk.empty, bytes(0xa9))
            .via(ZPipeline.decodeCharsWith(StandardCharsets.UTF_8))
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(Chunk('a'), Chunk.empty, Chunk('\u00e9'), Chunk.empty)))
        },
        test("utf8Encode emits an empty chunk for an empty chunk") {
          withEmptyChunks(Chunk("a"), Chunk.empty, Chunk("b"))
            .via(ZPipeline.utf8Encode)
            .chunks
            .runCollect
            .map(out => assertTrue(out == Chunk(bytes(0x61), Chunk.empty, bytes(0x62), Chunk.empty)))
        },
        test("utf8Encode encodes a surrogate pair split by an empty chunk") {
          withEmptyChunks(Chunk("a\ud83d"), Chunk.empty, Chunk("\ude00b"))
            .via(ZPipeline.utf8Encode)
            .chunks
            .runCollect
            .map(out =>
              assertTrue(out == Chunk(bytes(0x61), Chunk.empty, bytes(0xf0, 0x9f, 0x98, 0x80, 0x62), Chunk.empty))
            )
        },
        test("encodeCharsWith encodes a surrogate pair split by an empty chunk") {
          withEmptyChunks(Chunk('a', '\ud83d'), Chunk.empty, Chunk('\ude00', 'b'))
            .via(ZPipeline.encodeCharsWith(StandardCharsets.UTF_8))
            .chunks
            .runCollect
            .map(out =>
              assertTrue(out == Chunk(bytes(0x61), Chunk.empty, bytes(0xf0, 0x9f, 0x98, 0x80, 0x62), Chunk.empty))
            )
        }
      ),
      suite("Coding errors")(
        test("decodeCharsWithDecoder replaces malformed input when the decoder is set to REPLACE") {
          ZStream
            .fromChunks(bytes(0x61, 0xff, 0x62, 0xc3), bytes(0x63, 0xe2, 0x82))
            .via(
              ZPipeline.decodeCharsWithDecoder(
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
              )
            )
            .runCollect
            .map(out => assertTrue(out.mkString == "a\ufffdb\ufffdc\ufffd"))
        },
        test("usASCIIEncode fails on a character that US-ASCII cannot encode") {
          ZStream("a\u00e9")
            .via(ZPipeline.usASCIIEncode)
            .runCollect
            .exit
            .map(exit => assertTrue(isUnmappable(exit)))
        }
      ),
      suite("Reuse and chunk kinds")(
        test("a decoding pipeline runs again cleanly after a run that failed mid-character") {
          val pipeline = ZPipeline.utf8Decode
          val text     = "héllo €😀"
          for {
            first  <- ZStream(0xe2.toByte, 0x82.toByte).via(pipeline).runCollect.either
            second <- ZStream.fromChunk(stringToByteChunkOf(StandardCharsets.UTF_8, text)).via(pipeline).mkString
          } yield assertTrue(first.isLeft, second == text)
        },
        test("an encoding pipeline runs again cleanly after a run that failed on a lone surrogate") {
          val pipeline = ZPipeline.utf8Encode
          val text     = "héllo €😀"
          for {
            first  <- ZStream("a\ud83d").via(pipeline).runCollect.either
            second <- ZStream(text).via(pipeline).runCollect
          } yield assertTrue(first.isLeft, second == stringToByteChunkOf(StandardCharsets.UTF_8, text))
        },
        test("one decoding pipeline gives each concurrent run its own state") {
          val pipeline = ZPipeline.utf8Decode
          val texts    = (1 to 8).map(i => s"run $i: é中😀" * 50).toList
          ZIO
            .foreachPar(texts) { text =>
              ZStream.fromChunk(stringToByteChunkOf(StandardCharsets.UTF_8, text)).rechunk(1).via(pipeline).mkString
            }
            .map(out => assertTrue(out == texts))
        },
        test("decodeCharsWith with a 4-byte buffer decodes every kind of chunk split at every byte") {
          val text  = "a\u00e9\u20ac\ud83d\ude00b"
          val input = stringToByteChunkOf(StandardCharsets.UTF_8, text)
          wrongOutputs(input, chunkKinds(0.toByte), 0 to input.length)(
            _.via(ZPipeline.decodeCharsWith(StandardCharsets.UTF_8, 4)).runCollect.map(_.mkString)
          )(text).map(wrong => assertTrue(wrong.isEmpty))
        },
        test("encodeCharsWith with a 4-byte buffer encodes every kind of chunk split at every character") {
          val text  = "a\u00e9\u20ac\ud83d\ude00b"
          val input = Chunk.fromArray(text.toCharArray)
          wrongOutputs(input, chunkKinds('0'), 0 to input.length)(
            _.via(ZPipeline.encodeCharsWith(StandardCharsets.UTF_8, 4)).runCollect
          )(stringToByteChunkOf(StandardCharsets.UTF_8, text)).map(wrong => assertTrue(wrong.isEmpty))
        },
        test("utf8Decode and decodeCharsWith decode every kind of chunk longer than their buffer") {
          val text   = "a\u00e9b\u20acc\ud83d\ude00d" * 500
          val input  = stringToByteChunkOf(StandardCharsets.UTF_8, text)
          val splits = List(0, 1, 4095, 4097)
          for {
            strings <- wrongOutputs(input, chunkKinds(0.toByte), splits)(_.via(ZPipeline.utf8Decode).mkString)(text)
            chars <- wrongOutputs(input, chunkKinds(0.toByte), splits)(
                       _.via(ZPipeline.decodeCharsWith(StandardCharsets.UTF_8)).runCollect.map(_.mkString)
                     )(text)
          } yield assertTrue(strings.isEmpty, chars.isEmpty)
        },
        test("encodeCharsWith encodes every kind of chunk longer than its buffer") {
          val text  = "a\u00e9b\u20acc\ud83d\ude00d" * 500
          val input = Chunk.fromArray(text.toCharArray)
          wrongOutputs(input, chunkKinds('0'), List(0, 1, 3723, 3725))(
            _.via(ZPipeline.encodeCharsWith(StandardCharsets.UTF_8)).runCollect
          )(stringToByteChunkOf(StandardCharsets.UTF_8, text)).map(wrong => assertTrue(wrong.isEmpty))
        },
        test("utf8Encode encodes every kind of chunk of strings, array chunks with an offset included") {
          val input = Chunk("a", "\u00e9\u20ac", "", "\ud83d", "\ude00b", "c")
          val withOffset = List[(String, Chunk[String] => Chunk[String])](
            "array with an offset" -> ((c: Chunk[String]) => Chunk.AnyRefArray(("x" +: c.toArray) :+ "y", 1, c.length)),
            "slice of an array with an offset" ->
              ((c: Chunk[String]) => Chunk.AnyRefArray(("x" +: "y" +: c.toArray) :+ "z", 1, c.length + 1).drop(1))
          )
          wrongOutputs(input, chunkKinds("") ++ withOffset, 0 to input.length)(
            _.via(ZPipeline.utf8Encode).runCollect
          )(stringToByteChunkOf(StandardCharsets.UTF_8, input.mkString)).map(wrong => assertTrue(wrong.isEmpty))
        },
        test("hexDecode decodes every kind of chunk split at every character, array chunks with an offset included") {
          val input = Chunk.fromArray("00ff10abcdef7f80".toCharArray)
          val withOffset = List[(String, Chunk[Char] => Chunk[Char])](
            "array with an offset" -> ((c: Chunk[Char]) => Chunk.CharArray(('x' +: c.toArray) :+ 'y', 1, c.length)),
            "slice of an array with an offset" ->
              ((c: Chunk[Char]) => Chunk.CharArray(('x' +: 'y' +: c.toArray) :+ 'z', 1, c.length + 1).drop(1))
          )
          wrongOutputs(input, chunkKinds('0') ++ withOffset, 0 to input.length)(_.via(ZPipeline.hexDecode).runCollect)(
            bytes(0x00, 0xff, 0x10, 0xab, 0xcd, 0xef, 0x7f, 0x80)
          ).map(wrong => assertTrue(wrong.isEmpty))
        },
        test("hexEncode encodes every kind of chunk split at every byte") {
          val input = bytes(0x00, 0xff, 0x10, 0xab, 0xcd)
          wrongOutputs(input, chunkKinds(0.toByte), 0 to input.length)(_.via(ZPipeline.hexEncode).runCollect)(
            Chunk.fromArray("00ff10abcd".toCharArray)
          ).map(wrong => assertTrue(wrong.isEmpty))
        }
      ),
      suite("Text Encoders")(
        test("iso_8859_1Encode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.iso_8859_1Decode,
            ZPipeline.iso_8859_1Encode,
            StandardCharsets.ISO_8859_1,
            stringGenerator = Gen.iso_8859_1
          )
        } @@ runOnlyIfSupporting(StandardCharsets.ISO_8859_1.name),
        test("usASCIIEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.usASCIIDecode,
            ZPipeline.usASCIIEncode,
            StandardCharsets.US_ASCII
          )
        } @@ runOnlyIfSupporting(StandardCharsets.US_ASCII.name),
        test("utf8Encode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf8Decode,
            ZPipeline.utf8Encode,
            StandardCharsets.UTF_8
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_8.name),
        test("utf8WithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf8Decode,
            ZPipeline.utf8WithBomEncode,
            StandardCharsets.UTF_8,
            BOM.Utf8
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_8.name),
        test("utf16BEEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf16BEDecode,
            ZPipeline.utf16BEEncode,
            StandardCharsets.UTF_16BE
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("utf16BEWithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf16BEDecode,
            ZPipeline.utf16BEWithBomEncode,
            StandardCharsets.UTF_16BE,
            BOM.Utf16BE
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("utf16LEEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf16LEDecode,
            ZPipeline.utf16LEEncode,
            StandardCharsets.UTF_16LE
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        test("utf16LEWithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf16LEDecode,
            ZPipeline.utf16LEWithBomEncode,
            StandardCharsets.UTF_16LE,
            BOM.Utf16LE
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16LE.name),
        test("utf16Encode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf16BEDecode,
            ZPipeline.utf16Encode,
            StandardCharsets.UTF_16BE,
            BOM.Utf16BE
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("utf16WithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf16BEDecode,
            ZPipeline.utf16WithBomEncode,
            StandardCharsets.UTF_16BE,
            BOM.Utf16BE
          )
        } @@ runOnlyIfSupporting(StandardCharsets.UTF_16BE.name),
        test("utf32BEEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf32BEDecode,
            ZPipeline.utf32BEEncode,
            CharsetUtf32BE
          )
        } @@ runOnlyIfSupporting("UTF-32BE"),
        test("utf32BEWithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf32BEDecode,
            ZPipeline.utf32BEWithBomEncode,
            CharsetUtf32BE,
            BOM.Utf32BE
          )
        } @@ runOnlyIfSupporting("UTF-32BE"),
        test("utf32LEEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf32LEDecode,
            ZPipeline.utf32LEEncode,
            CharsetUtf32LE
          )
        } @@ runOnlyIfSupporting("UTF-32LE"),
        test("utf32LEWithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf32LEDecode,
            ZPipeline.utf32LEWithBomEncode,
            CharsetUtf32LE,
            BOM.Utf32LE
          )
        } @@ runOnlyIfSupporting("UTF-32LE"),
        test("utf32Encode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf32BEDecode,
            ZPipeline.utf32Encode,
            CharsetUtf32BE
          )
        } @@ runOnlyIfSupporting("UTF-32"),
        test("utf32WithBomEncode") {
          testEncoderWithRandomStringUsing(
            ZPipeline.utf32BEDecode,
            ZPipeline.utf32WithBomEncode,
            CharsetUtf32BE,
            BOM.Utf32BE
          )
        } @@ runOnlyIfSupporting("UTF-32")
      )
    ) @@ nondeterministic
}
