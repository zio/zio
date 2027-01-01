package zio.stream

import zio._
import zio.stream.encoding.EncodingException
import zio.test.Assertion.{dies, equalTo, fails, hasMessage, isEmpty}
import zio.test._

import java.nio.charset.Charset
import scala.io.Source

object ZPipelineSpec extends ZIOBaseSpec {
  def spec =
    suite("ZPipelineSpec")(
      suite("groupAdjacentBy")(
        test("groups elements across chunks") {
          ZStream
            .fromChunks(Chunk(10, 20), Chunk(30, 11, 21), Chunk(19, 42, 62, 13), Chunk(54, 32), Chunk(92))
            .via(ZPipeline.groupAdjacentBy(i => i.toString.last))
            .map(_._2)
            .runCollect
            .map(res =>
              assert(res)(
                equalTo(
                  Chunk(
                    NonEmptyChunk(10, 20, 30),
                    NonEmptyChunk(11, 21),
                    NonEmptyChunk(19),
                    NonEmptyChunk(42, 62),
                    NonEmptyChunk(13),
                    NonEmptyChunk(54),
                    NonEmptyChunk(32, 92)
                  )
                )
              )
            )
        }
      ),
      suite("utf8Encode")(
        test("encode chunks") {
          ZStream
            .fromChunks(Chunk.single("1"), Chunk.single("2"))
            .via(ZPipeline.utf8Encode)
            .runCollect
            .map(res => assert(res)(equalTo(Chunk[Byte](49, 50))))
        }
      ),
      suite("encodeStringWith")(
        test("doesn't cause OOM errors on large inputs") {
          for {
            bytes <- Random.RandomLive.nextString(12 * 1024 * 1024).map(_.getBytes)
            stream = ZStream.fromIterable(bytes)
            pipeline = ZPipeline.decodeStringWith(Charset.forName("UTF-8")) >>>
                         ZPipeline.splitOn("\n") >>>
                         ZPipeline.map[String, String](_.concat("\n")) >>>
                         ZPipeline.encodeStringWith(Charset.forName("UTF-8"))
            pipelined = stream.rechunk(1024).via(pipeline)
            out      <- pipelined.runCollect
          } yield assertTrue(out.dropRight(1).sameElements(bytes))
        }
      ) @@ TestAspect.jvmOnly,
      suite("splitLines")(
        test("preserves data")(
          check(weirdStringGenForSplitLines) { lines =>
            val data = lines.mkString("\n")

            ZStream
              .fromChunk(Chunk(data))
              .via(ZPipeline.splitLines)
              .runCollect
              .map(res => assert(res.mkString("\n"))(equalTo(data)))
          }
        ),
        test("preserves data in chunks") {
          check(weirdStringGenForSplitLines) { xs =>
            val data = Chunk.fromIterable(xs.sliding(2, 2).toList.map(_.mkString("\n")))
            testSplitLines(Seq(data))
          }
        },
        test("handles leftovers") {
          testSplitLines(Seq(Chunk("abc\nbc")))
        },
        test("handles leftovers 2") {
          testSplitLines(Seq(Chunk("aa", "bb"), Chunk("\nbbc\n", "ddb", "bd"), Chunk("abc", "\n"), Chunk("abc")))
        },
        test("aggregates chunks") {
          testSplitLines(Seq(Chunk("abc", "\n", "bc", "\n", "bcd", "bcd")))
        },
        test("single newline edgecase") {
          testSplitLines(Seq(Chunk("\n")))
        },
        test("no newlines in data") {
          testSplitLines(Seq(Chunk("abc", "abc", "abc")))
        },
        test("\\r\\n on the boundary") {
          testSplitLines(Seq(Chunk("abc\r", "\nabc")))
        },
        test("keeps a carriage return at the end of the stream") {
          for {
            ended  <- ZStream("a\nb\r").via(ZPipeline.splitLines).runCollect
            alone  <- ZStream("\r").via(ZPipeline.splitLines).runCollect
            failed <- (ZStream("b\r") ++ ZStream.fail("boom")).via(ZPipeline.splitLines).either.runCollect
          } yield assertTrue(
            ended == Chunk("a", "b\r"),
            alone == Chunk("\r"),
            failed == Chunk(Right("b\r"), Left("boom"))
          )
        },
        test("issue #6360") {
          ZStream.fromChunk(Chunk("AAAAABBBB#\r\r\r\n", "test")).via(ZPipeline.splitLines).runCollect.map { res =>
            assertTrue(res == Chunk("AAAAABBBB#\r\r", "test"))
          }
        }
      ),
      suite("mapAccum")(
        test("carries the state across chunks") {
          check(Gen.chunkOf(Gen.chunkOf(Gen.int))) { chunks =>
            for {
              result <- ZStream
                          .fromChunks(chunks: _*)
                          .via(ZPipeline.mapAccum(0L)((sum: Long, i: Int) => (sum + i, sum + i)))
                          .runCollect
            } yield assertTrue(result == chunks.flatten.mapAccum(0L)((sum, i) => (sum + i, sum + i))._2)
          }
        },
        test("evaluates the initial state once per run") {
          for {
            evaluated <- ZIO.succeed(new java.util.concurrent.atomic.AtomicInteger(0))
            pipeline   = ZPipeline.mapAccum[Int, Int, Int]({ evaluated.incrementAndGet(); 10 })((s, i) => (s + i, s + i))
            first     <- ZStream(1, 2).via(pipeline).runCollect
            second    <- ZStream(3).via(pipeline).runCollect
            count     <- ZIO.succeed(evaluated.get)
          } yield assertTrue(first == Chunk(11, 13), second == Chunk(13), count == 2)
        },
        test("dies when the function throws") {
          val boom = new RuntimeException("boom")
          for {
            exit <- ZStream(1, 2, 3).via(ZPipeline.mapAccum(0)((_: Int, _: Int) => throw boom)).runCollect.exit
          } yield assertTrue(exit.causeOption.flatMap(_.dieOption).contains(boom))
        }
      ),
      suite("scan")(
        test("emits the initial state, then each running result, across chunks") {
          check(Gen.chunkOf(Gen.chunkOf(Gen.int))) { chunks =>
            for {
              result <-
                ZStream.fromChunks(chunks: _*).via(ZPipeline.scan(0L)((sum: Long, i: Int) => sum + i)).runCollect
            } yield assertTrue(result == chunks.flatten.scanLeft(0L)(_ + _))
          }
        },
        test("evaluates the initial state once per run") {
          for {
            evaluated <- ZIO.succeed(new java.util.concurrent.atomic.AtomicInteger(0))
            pipeline =
              ZPipeline.scan[Int, Int]({ evaluated.incrementAndGet(); 10 })(_ + _)
            first  <- ZStream(1, 2).via(pipeline).runCollect
            second <- ZStream(3).via(pipeline).runCollect
            count  <- ZIO.succeed(evaluated.get)
          } yield assertTrue(first == Chunk(10, 11, 13), second == Chunk(10, 13), count == 2)
        }
      ),
      suite("scanZIO")(
        test("evaluates the initial state once per run") {
          for {
            evaluated <- ZIO.succeed(new java.util.concurrent.atomic.AtomicInteger(0))
            stream =
              ZStream(10, 20).via(ZPipeline.scanZIO(evaluated.incrementAndGet())((s, i: Int) => ZIO.succeed(s + i)))
            first  <- stream.runCollect
            second <- stream.runCollect
            count  <- ZIO.succeed(evaluated.get)
          } yield assertTrue(first == Chunk(1, 11, 31), second == Chunk(2, 12, 32), count == 2)
        },
        test("runs the function once per element") {
          for {
            calls  <- Ref.make(0)
            stream  = ZStream(1, 2, 3).via(ZPipeline.scanZIO(0)((s, i: Int) => calls.update(_ + 1).as(s + i)))
            first  <- stream.runCollect
            second <- stream.runCollect
            count  <- calls.get
          } yield assertTrue(first == Chunk(0, 1, 3, 6), second == first, count == 6)
        }
      ),
      test("zipWithIndex") {
        check(Gen.chunkOf(Gen.chunkOf(Gen.int))) { chunks =>
          for {
            result <- ZStream.fromChunks(chunks: _*).via(ZPipeline.zipWithIndex[Int]).runCollect
          } yield assertTrue(result == chunks.flatten.zipWithIndex.map { case (a, i) => (a, i.toLong) })
        }
      },
      suite("mapChunksZIO")(
        test("maps chunks with effect") {
          val pipeline = ZPipeline.mapChunksZIO[Any, Nothing, Int, String] { chunk =>
            ZIO.succeed(chunk.map(_.toString.reverse))
          }
          assertZIO(
            pipeline(ZStream(12, 23, 34)).runCollect
          )(equalTo(Chunk("21", "32", "43")))
        }
      ),
      suite("splitOn")(
        test("preserves data")(check(Gen.chunkOf(Gen.string.filter(!_.contains("|")).filter(_.nonEmpty))) { lines =>
          val data     = lines.mkString("|")
          val pipeline = ZPipeline.splitOn("|")
          assertZIO(pipeline(ZStream.fromChunks(Chunk.single(data))).runCollect)(equalTo(lines))
        }),
        test("handles leftovers") {
          val pipeline = ZPipeline.splitOn("\n")
          assertZIO(pipeline(ZStream.fromChunks(Chunk("ab", "c\nb"), Chunk("c"))).runCollect)(
            equalTo(Chunk("abc", "bc"))
          )
        },
        test("works") {
          assertZIO(
            ZStream("abc", "delimiter", "bc", "delimiter", "bcd", "bcd")
              .via(ZPipeline.splitOn("delimiter"))
              .runCollect
          )(equalTo(Chunk("abc", "bc", "bcdbcd")))
        },
        test("single newline edgecase") {
          assertZIO(
            ZStream("test").via(ZPipeline.splitOn("test")).runCollect
          )(equalTo(Chunk("")))
        },
        test("no delimiter in data") {
          assertZIO(
            ZStream("abc", "abc", "abc").via(ZPipeline.splitOn("hello")).runCollect
          )(equalTo(Chunk("abcabcabc")))
        },
        test("delimiter on the boundary") {
          assertZIO(
            ZStream("abc<", ">abc").via(ZPipeline.splitOn("<>")).runCollect
          )(equalTo(Chunk("abc", "abc")))
        },
        test("evaluates the delimiter once per run") {
          val count    = new java.util.concurrent.atomic.AtomicInteger(0)
          val pipeline = ZPipeline.splitOn { count.incrementAndGet(); "<>" }
          val stream   = ZStream.fromChunks(Chunk("a<>b<", ">c"), Chunk("<>d"))
          for {
            r1 <- stream.via(pipeline).runCollect
            n1 <- ZIO.succeed(count.get)
            r2 <- stream.via(pipeline).runCollect
            n2 <- ZIO.succeed(count.get)
          } yield assertTrue(r1 == Chunk("a", "b", "c", "d"), r2 == r1, n1 == 1, n2 == 2)
        },
        test("splitOnChunk evaluates the delimiter once per run") {
          val count    = new java.util.concurrent.atomic.AtomicInteger(0)
          val pipeline = ZPipeline.splitOnChunk { count.incrementAndGet(); Chunk(0) }
          val stream   = ZStream.fromChunks(Chunk(1, 0, 2, 0), Chunk(3, 0, 4))
          for {
            r1 <- stream.via(pipeline).chunks.runCollect
            n1 <- ZIO.succeed(count.get)
            r2 <- stream.via(pipeline).chunks.runCollect
            n2 <- ZIO.succeed(count.get)
          } yield assertTrue(r1 == Chunk(Chunk(1), Chunk(2), Chunk(3), Chunk(4)), r2 == r1, n1 == 1, n2 == 2)
        },
        test("does not evaluate the delimiter on an empty stream") {
          val count = new java.util.concurrent.atomic.AtomicInteger(0)
          for {
            r <- ZStream.empty.via(ZPipeline.splitOn { count.incrementAndGet(); "<>" }).runCollect
          } yield assertTrue(r.isEmpty, count.get == 0)
        },
        test("splitOnChunk evaluates the delimiter once on a stream of empty chunks") {
          val count  = new java.util.concurrent.atomic.AtomicInteger(0)
          val stream = ZStream.fromChannel(ZChannel.write(Chunk.empty[Int]) *> ZChannel.write(Chunk.empty[Int]))
          for {
            r <- stream.via(ZPipeline.splitOnChunk { count.incrementAndGet(); Chunk(0) }).runCollect
          } yield assertTrue(r.isEmpty, count.get == 1)
        },
        test("evaluates the delimiter once on a stream of empty strings") {
          val count = new java.util.concurrent.atomic.AtomicInteger(0)
          for {
            r <- ZStream("", "").via(ZPipeline.splitOn { count.incrementAndGet(); "<>" }).runCollect
          } yield assertTrue(r.isEmpty, count.get == 1)
        }
      ),
      suite("take")(
        test("it takes the correct number of elements") {
          assertZIO(
            ZStream(1, 2, 3, 4, 5).via(ZPipeline.take(3)).runCollect
          )(equalTo(Chunk(1, 2, 3)))
        },
        test("it takes all elements if n is larger than the ZStream") {
          assertZIO(
            ZStream(1, 2, 3, 4, 5).via(ZPipeline.take(100)).runCollect
          )(equalTo(Chunk(1, 2, 3, 4, 5)))
        }
      ),
      test("mapError")(
        assertZIO(
          ZStream(1, 2, 3)
            .via(
              ZPipeline
                .fromChannel(ZChannel.fail("failed"))
                .mapError(_ + "!!!")
            )
            .runCollect
            .exit
        )(fails(equalTo("failed!!!")))
      ),
      test("mapErrorZIO")(
        assertZIO(
          ZStream(1, 2, 3)
            .via(
              ZPipeline
                .fromChannel(ZChannel.fail("failed"))
                .mapErrorZIO(v => ZIO.succeed(v + "!!!"))
            )
            .runCollect
            .exit
        )(fails(equalTo("failed!!!")))
      ),
      suite("sample")(
        test("Works with empty input") {
          for {
            result <- ZStream.empty.via(ZPipeline.sample(0.5d)).run(ZSink.collectAll)
          } yield assert(result)(equalTo(Chunk.empty[Any]))
        },
        test("Keeps everything when passed 1.0d") {
          val range = 1.to(10000)
          val chunk = Chunk.fromIterable(range)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.sample(1.0d))
                        .run(ZSink.collectAll)
          } yield assert(result)(equalTo(chunk))
        },
        test("Keeps nothing when passed 0.0d") {
          val range = 1.to(10000)
          val chunk = Chunk.fromIterable(range)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.sample(0.0d))
                        .run(ZSink.collectAll)
          } yield assert(result)(equalTo(Chunk.empty[Int]))
        },
        test("Keeps about half when passed 0.5d") {
          val range = 1.to(10000)
          val chunk = Chunk.fromIterable(range)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.sample(0.5d))
                        .run(ZSink.collectAll)
          } yield assert(result.size)(equalTo(5062))
        },
        test("Keeps about a quarter when passed 0.25d") {
          val range = 1.to(10000)
          val chunk = Chunk.fromIterable(range)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.sample(0.25d))
                        .run(ZSink.collectAll)
          } yield assert(result.size)(equalTo(2543))
        },
        test("Keeps order and values intact") {
          val range = 1.to(100)
          val chunk = Chunk.fromIterable(range)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.sample(0.05d))
                        .run(ZSink.collectAll)
          } yield assert(result)(equalTo(Chunk(3, 5, 10, 36, 54, 60, 80)))
        }
      ),
      suite("hex")(
        test("Empty input encodes to empty output") {
          for {
            result <- ZStream.empty.via(ZPipeline.hexEncode).run(ZSink.collectAll[Char])
          } yield assert(result)(equalTo(Chunk.empty[Char]))
        },
        test("Hex for Byte 0 is 0x00") {
          testHexEncode(0.toByte, "00")
        },
        test("Hex for Byte 1 is 0x01") {
          testHexEncode(1.toByte, "01")
        },
        test("Hex for Byte 127 is 0x7f") {
          testHexEncode(127.toByte, "7f")
        },
        test("Hex for Byte -128 is 0x80") {
          testHexEncode(-128.toByte, "80")
        },
        test("Hex for Byte -1 is 0xff") {
          testHexEncode(-1.toByte, "ff")
        },
        test("Byte for hex 0x00 is 0") {
          testHexDecode("00", 0.toByte)
        },
        test("Byte for hex 0x01 is 1") {
          testHexDecode("01", 1.toByte)
        },
        test("Byte for hex 0x7f is 127") {
          testHexDecode("7f", 127.toByte)
        },
        test("Byte for hex 0x80 is -128") {
          testHexDecode("80", -128.toByte)
        },
        test("Byte for hex 0xff is -1") {
          testHexDecode("ff", -1.toByte)
        },
        test("Empty input decodes to empty output") {
          for {
            result <- ZStream.empty.via(ZPipeline.hexDecode).run(ZSink.collectAll[Byte])
          } yield assert(result)(equalTo(Chunk.empty[Byte]))
        },
        test("Odd number of hex digits causes error on decode") {
          for {
            result <-
              ZStream
                .fromIterable("abc")
                .via(ZPipeline.hexDecode)
                .run(ZSink.collectAll[Byte])
                .exit
          } yield assert(result)(fails(equalTo(EncodingException("Extra input at end after last fully encoded byte"))))
        },
        test("Non hex digit causes error on decode") {
          for {
            result <-
              ZStream
                .fromIterable("ag")
                .via(ZPipeline.hexDecode)
                .run(ZSink.collectAll[Byte])
                .exit
          } yield assert(result)(fails(equalTo(EncodingException("Not a valid hex digit: 'g'"))))
        },
        test("Digit pairs split across chunks are decoded") {
          ZStream
            .fromChunks(Chunk('a'), Chunk('b', 'C'), Chunk('d', '0', '1'), Chunk('f'), Chunk('F'))
            .via(ZPipeline.hexDecode)
            .runCollect
            .map(result => assertTrue(result == Chunk(0xab.toByte, 0xcd.toByte, 0x01.toByte, 0xff.toByte)))
        },
        test("A chunk with a non-hex digit emits none of its bytes") {
          ZStream
            .fromChunks(Chunk('a', 'b'), Chunk('c', 'd', 'e', 'g'))
            .via(ZPipeline.hexDecode)
            .either
            .runCollect
            .map { result =>
              assertTrue(
                result == Chunk(Right(0xab.toByte), Left(EncodingException("Not a valid hex digit: 'g'")))
              )
            }
        },
        test("The first non-hex digit of a pair is reported") {
          for {
            result <- ZStream.fromChunks(Chunk('x'), Chunk('y')).via(ZPipeline.hexDecode).runCollect.exit
          } yield assert(result)(fails(equalTo(EncodingException("Not a valid hex digit: 'x'"))))
        },
        test("A trailing odd character is reported as extra input even if it is not a hex digit") {
          for {
            result <- ZStream.fromChunks(Chunk('a', 'b', 'g')).via(ZPipeline.hexDecode).runCollect.exit
          } yield assert(result)(fails(equalTo(EncodingException("Extra input at end after last fully encoded byte"))))
        },
        test("Round-trips random bytes") {
          check(Gen.chunkOf(Gen.byte), Gen.int(1, 64)) { (bytes, chunkSize) =>
            ZStream
              .fromChunk(bytes)
              .rechunk(chunkSize)
              .via(ZPipeline.hexEncode)
              .rechunk(chunkSize + 1)
              .via(ZPipeline.hexDecode)
              .runCollect
              .map(result => assertTrue(result == bytes))
          }
        },
        test("An empty chunk does not end the decoding") {
          ZStream
            .fromChunks(Chunk('a', 'b'), Chunk(' '), Chunk('c', 'd'))
            .filter(_ != ' ')
            .via(ZPipeline.hexDecode)
            .runCollect
            .map(result => assertTrue(result == Chunk(0xab.toByte, 0xcd.toByte)))
        },
        test("A digit left over from the previous chunk is kept across an empty chunk") {
          ZStream
            .fromChunks(Chunk('a'), Chunk(' '), Chunk('b'))
            .filter(_ != ' ')
            .via(ZPipeline.hexDecode)
            .runCollect
            .map(result => assertTrue(result == Chunk(0xab.toByte)))
        },
        test("hexEncode emits one chunk per input chunk and one at the end") {
          ZStream
            .fromChunks(Chunk(0x01.toByte, 0xab.toByte), Chunk(0xff.toByte))
            .via(ZPipeline.hexEncode)
            .chunks
            .runCollect
            .map(result => assertTrue(result == Chunk(Chunk('0', '1', 'a', 'b'), Chunk('f', 'f'), Chunk.empty)))
        }
      ),
      test("fromFunction") {
        ZStream
          .range(0, 20, 5)
          .via {
            ZPipeline.fromFunction { (strm: ZStream[Any, Any, Int]) =>
              strm.map(_ + 1)
            }
          }
          .runCollect
          .map(assert(_)(equalTo(Chunk.range(1, 21))))
      },
      suite("mapEitherChunk")(
        test("with empty chunk") {
          val chunk = Chunk.empty[Int]
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapEitherChunked(i => Right(i)))
                        .run(ZSink.collectAll)
          } yield assert(result)(isEmpty)
        },
        test("with a 1 element chunk - Right") {
          val chunk = Chunk(1)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapEitherChunked(i => Right(i)))
                        .run(ZSink.collectAll)
          } yield assert(result)(equalTo(Chunk(1)))
        },
        test("with a 1 element chunk - Left") {
          val chunk = Chunk(1)
          for {
            collector <- Queue.unbounded[Int]
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapEitherChunked(i => Left(i)))
                        .run(ZSink.fromQueue(collector))
                        .exit
            collected <- collector.takeAll
          } yield assert(result)(fails(equalTo(1))) && assert(collected)(isEmpty)
        },
        test("Keeps order and values intact") {
          val range = 1.to(10)
          val chunk = Chunk.fromIterable(range)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapEitherChunked(i => Right(i)))
                        .run(ZSink.collectAll)
          } yield assert(result)(equalTo(Chunk(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
        },
        test("stop at the first Left") {
          val range = 1.to(10)
          val chunk = Chunk.fromIterable(range)
          for {
            collector <- Queue.unbounded[Int]
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapEitherChunked(i => if (i == 5) Left(i) else Right(i)))
                        .run(ZSink.fromQueue(collector))
                        .exit
            collected <- collector.takeAll
          } yield assert(result)(fails(equalTo(5))) && assert(collected)(equalTo(Chunk(1, 2, 3, 4)))
        },
        test("stops at a Left holding null") {
          for {
            collector <- Queue.unbounded[Int]
            result <- ZStream
                        .fromChunk(Chunk(1, 2, 3))
                        .via(ZPipeline.mapEitherChunked(i => if (i == 2) Left(null: String) else Right(i)))
                        .run(ZSink.fromQueue(collector))
                        .exit
            collected <- collector.takeAll
          } yield assert(result)(fails(Assertion.isNull)) && assert(collected)(equalTo(Chunk(1)))
        },
        test("stops at a Left in a later chunk, after an empty chunk") {
          val stream = ZStream.fromChannel(ZChannel.writeAll(Chunk(1, 2), Chunk.empty, Chunk(3, 4)))
          for {
            collector <- Queue.unbounded[Int]
            result <- stream
                        .via(ZPipeline.mapEitherChunked(i => if (i == 3) Left(null: String) else Right(i)))
                        .run(ZSink.fromQueue(collector))
                        .exit
            collected <- collector.takeAll
          } yield assert(result)(fails(Assertion.isNull)) && assert(collected)(equalTo(Chunk(1, 2)))
        }
      ),
      suite("mapChunksEither")(
        test("with empty chunk - Right") {
          val chunk = Chunk.empty[Int]
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapChunksEither(chunk => Right(chunk)))
                        .run(ZSink.collectAll)
          } yield assert(result)(isEmpty)
        },
        test("with empty chunk - Left") {
          val chunk = Chunk.empty[Int]
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapChunksEither(chunk => Left(chunk)))
                        .run(ZSink.collectAll)
          } yield assert(result)(isEmpty)
        },
        test("fails with the err in the Left") {
          val chunk = Chunk.range(0, 10)
          for {
            collector <- Queue.unbounded[Int]
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapChunksEither(_ => Left("this is an error")))
                        .run(ZSink.fromQueue(collector))
                        .exit
            collected <- collector.takeAll
          } yield assert(result)(fails(equalTo("this is an error"))) && assert(collected)(isEmpty)
        },
        test("returns the chunk in the Right") {
          val chunk = Chunk.range(1, 11)
          for {
            result <- ZStream
                        .fromChunk(chunk)
                        .via(ZPipeline.mapChunksEither(chunk => Right(chunk.map(_ * 10))))
                        .run(ZSink.collectAll)
          } yield assert(result)(equalTo(Chunk(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)))
        }
      ),
      suite("changesWith")(
        test("keeps every element of a chunk backed by a Vector") {
          val chunk = Chunk.fromIterable(Vector(1, 2, 3, 3, 4, 5, 6, 7))
          assertZIO(ZStream.fromChunk(chunk).via(ZPipeline.changesWith[Nothing, Int](_ == _)).runCollect)(
            equalTo(Chunk(1, 2, 3, 4, 5, 6, 7))
          )
        },
        test("keeps a null that follows a boxed number") {
          // From an array: `Chunk(1, 1, null, 2)` would already hold `0` instead of `null`.
          val chunk = Chunk.fromArray(Array[Integer](1, 1, null, 2))
          assertZIO(
            ZStream.fromChunk(chunk).via(ZPipeline.changesWith[Nothing, Integer](_ == _)).runCollect.map(_.toList)
          )(
            equalTo(List[Integer](1, null, 2))
          )
        },
        test("compares each element with its input predecessor after a repeated element") {
          assertZIO(
            ZStream
              .fromChunk(Chunk(1, 2, 3, 4, 10))
              .via(ZPipeline.changesWith[Nothing, Int]((a, b) => b - a <= 1))
              .runCollect
          )(equalTo(Chunk(1, 10)))
        },
        test("passes an upstream failure on") {
          (ZStream(1) ++ ZStream.fail("boom"))
            .via(ZPipeline.changesWith[String, Int](_ == _))
            .either
            .runCollect
            .map(result => assertTrue(result == Chunk(Right(1), Left("boom"))))
        },
        test("emits the first element, also after an empty chunk") {
          assertZIO(
            ZStream
              .fromChannel(ZChannel.writeAll(Chunk.empty, Chunk(1, 2), Chunk(3)))
              .via(ZPipeline.changesWith[Nothing, Int]((_, _) => true))
              .runCollect
          )(equalTo(Chunk(1)))
        },
        test("compares each element with its input predecessor across chunks") {
          assertZIO(
            ZStream
              .fromChunks(Chunk(10, 30), Chunk(20, 25), Chunk(5))
              .via(ZPipeline.changesWith[Nothing, Int]((prev, cur) => cur < prev))
              .runCollect
          )(equalTo(Chunk(10, 30, 25)))
        },
        test("writes one chunk per input chunk") {
          assertZIO(
            ZStream
              .fromChannel(ZChannel.writeAll(Chunk(1, 1, 2), Chunk.empty, Chunk(2, 2), Chunk(2, 3)))
              .via(ZPipeline.changes[Nothing, Int])
              .chunks
              .runCollect
          )(equalTo(Chunk(Chunk(1, 2), Chunk.empty, Chunk.empty, Chunk(3))))
        },
        test("drops a repeated element at any position of a chunk") {
          assertZIO(
            ZStream
              .fromChannel(ZChannel.writeAll(Chunk(1, 2, 3), Chunk(3, 4, 5), Chunk(6, 6, 7), Chunk(8, 9, 9)))
              .via(ZPipeline.changes[Nothing, Int])
              .chunks
              .runCollect
          )(equalTo(Chunk(Chunk(1, 2, 3), Chunk(4, 5), Chunk(6, 7), Chunk(8, 9))))
        },
        test("handles null elements") {
          assertZIO(
            ZStream[String](null, null, "a", null).via(ZPipeline.changes[Nothing, String]).runCollect
          )(equalTo(Chunk[String](null, "a", null)))
        }
      ),
      suite("changesWithZIO")(
        test("keeps every element of a chunk backed by a Vector") {
          val chunk = Chunk.fromIterable(Vector(1, 2, 3, 3, 4, 5, 6, 7))
          assertZIO(
            ZStream
              .fromChunk(chunk)
              .via(ZPipeline.changesWithZIO[Any, Nothing, Int]((a, b) => ZIO.succeed(a == b)))
              .runCollect
          )(
            equalTo(Chunk(1, 2, 3, 4, 5, 6, 7))
          )
        },
        test("keeps a null that follows a boxed number") {
          // From an array: `Chunk(1, 1, null, 2)` would already hold `0` instead of `null`.
          val chunk = Chunk.fromArray(Array[Integer](1, 1, null, 2))
          assertZIO(
            ZStream
              .fromChunk(chunk)
              .via(ZPipeline.changesWithZIO[Any, Nothing, Integer]((a, b) => ZIO.succeed(a == b)))
              .runCollect
              .map(_.toList)
          )(
            equalTo(List[Integer](1, null, 2))
          )
        },
        test("compares each element with its input predecessor after a repeated element") {
          val chunk = Chunk(1, 2, 3, 4, 10)
          for {
            exits   <- ZStream.fromChunk(chunk).changesWithZIO((a, b) => Exit.succeed(b - a <= 1)).runCollect
            effects <- ZStream.fromChunk(chunk).changesWithZIO((a, b) => ZIO.succeed(b - a <= 1)).runCollect
          } yield assertTrue(exits == Chunk(1, 10), effects == Chunk(1, 10))
        },
        test("passes an upstream failure on") {
          (ZStream(1) ++ ZStream.fail("boom"))
            .via(ZPipeline.changesWithZIO[Any, String, Int]((a, b) => ZIO.succeed(a == b)))
            .either
            .runCollect
            .map(result => assertTrue(result == Chunk(Right(1), Left("boom"))))
        },
        test("a defect of the function has a stack trace") {
          for {
            exit <- ZStream(1, 2).changesWithZIO((_, _) => throw new RuntimeException("boom")).runDrain.exit
          } yield assertTrue(exit.causeOption.exists(_.trace.stackTrace.nonEmpty))
        },
        test("is stack safe on a large chunk when the function returns exits") {
          assertZIO(
            ZStream
              .fromChunk(Chunk.fromIterable(0 until 100000))
              .via(ZPipeline.changesWithZIO[Any, Nothing, Int]((prev, cur) => Exit.succeed(cur % 2 == prev % 2)))
              .runCount
          )(equalTo(100000L))
        },
        test("emits the first element, also after an empty chunk") {
          assertZIO(
            ZStream
              .fromChannel(ZChannel.writeAll(Chunk.empty, Chunk(1, 2), Chunk(3)))
              .via(ZPipeline.changesWithZIO[Any, Nothing, Int]((_, _) => ZIO.succeed(true)))
              .runCollect
          )(equalTo(Chunk(1)))
        },
        test("compares each element with its input predecessor across chunks") {
          assertZIO(
            ZStream
              .fromChunks(Chunk(10, 30), Chunk(20, 25), Chunk(5))
              .via(ZPipeline.changesWithZIO[Any, Nothing, Int]((prev, cur) => ZIO.succeed(cur < prev)))
              .runCollect
          )(equalTo(Chunk(10, 30, 25)))
        },
        test("writes one chunk per input chunk") {
          assertZIO(
            ZStream
              .fromChannel(ZChannel.writeAll(Chunk(1, 1, 2), Chunk.empty, Chunk(2, 2), Chunk(2, 3)))
              .via(ZPipeline.changesWithZIO[Any, Nothing, Int]((l, r) => ZIO.succeed(l == r)))
              .chunks
              .runCollect
          )(equalTo(Chunk(Chunk(1, 2), Chunk.empty, Chunk.empty, Chunk(3))))
        },
        test("does not compare the first element") {
          for {
            calls <- Ref.make(Chunk.empty[(Int, Int)])
            res <- ZStream
                     .fromChunks(Chunk(1), Chunk(2, 2))
                     .via(ZPipeline.changesWithZIO[Any, Nothing, Int]((l, r) => calls.update(_ :+ (l -> r)).as(l == r)))
                     .runCollect
            compared <- calls.get
          } yield assert(res)(equalTo(Chunk(1, 2))) && assert(compared)(equalTo(Chunk(1 -> 2, 2 -> 2)))
        },
        test("handles null elements") {
          // `effectful` returns `ZIO.succeed`, which is not an `Exit`, so it runs the comparisons in `flatMap`
          // rather than in the loop.
          val pure      = ZPipeline.changesWithZIO[Any, Nothing, String]((l, r) => Exit.succeed(l == r))
          val effectful = ZPipeline.changesWithZIO[Any, Nothing, String]((l, r) => ZIO.succeed(l == r))
          val stream    = ZStream.fromChunks(Chunk[String](null, null), Chunk.empty, Chunk[String]("a", null, null))
          for {
            fromExits   <- stream.via(pure).runCollect
            fromEffects <- stream.via(effectful).runCollect
          } yield assert(fromExits)(equalTo(Chunk[String](null, "a", null))) &&
            assert(fromEffects)(equalTo(Chunk[String](null, "a", null)))
        },
        test("emits nothing from a chunk whose comparison fails") {
          for {
            seen <- Ref.make(Chunk.empty[Int])
            exit <- ZStream
                      .fromChunks(Chunk(1, 2), Chunk(3, 4, 5))
                      .via(
                        ZPipeline.changesWithZIO[Any, String, Int]((_, r) =>
                          if (r == 4) ZIO.fail("boom") else ZIO.succeed(false)
                        )
                      )
                      .runForeach(i => seen.update(_ :+ i))
                      .exit
            res <- seen.get
          } yield assert(exit)(fails(equalTo("boom"))) && assert(res)(equalTo(Chunk(1, 2)))
        }
      ),
      suite("tap")(
        test("keeps a null that follows a boxed number") {
          val chunk = Chunk.fromArray(Array[Integer](1, null))
          for {
            result <- ZStream.fromChunk(chunk).via(ZPipeline.tap[Any, Nothing, Integer](_ => ZIO.unit)).runCollect
          } yield assertTrue(result.toList == List[Integer](1, null))
        },
        test("keeps the chunk structure, including empty chunks") {
          for {
            seen <- Ref.make(Chunk.empty[Int])
            res <- ZStream
                     .fromChannel(ZChannel.writeAll(Chunk(1, 2), Chunk.empty, Chunk(3)))
                     .via(ZPipeline.tap[Any, Nothing, Int](i => seen.update(_ :+ i)))
                     .chunks
                     .runCollect
            tapped <- seen.get
          } yield assert(res)(equalTo(Chunk(Chunk(1, 2), Chunk.empty, Chunk(3)))) &&
            assert(tapped)(equalTo(Chunk(1, 2, 3)))
        },
        test("emits nothing from a chunk whose effect fails") {
          for {
            tapped <- Ref.make(Chunk.empty[Int])
            seen   <- Ref.make(Chunk.empty[Int])
            exit <-
              ZStream
                .fromChunks(Chunk(1), Chunk(2, 3, 4))
                .via(ZPipeline.tap[Any, String, Int](i => if (i == 3) ZIO.fail("boom") else tapped.update(_ :+ i)))
                .runForeach(i => seen.update(_ :+ i))
                .exit
            t <- tapped.get
            s <- seen.get
          } yield assert(exit)(fails(equalTo("boom"))) && assert(t)(equalTo(Chunk(1, 2))) &&
            assert(s)(equalTo(Chunk(1)))
        }
      ),
      suite("collectWhileZIO")(
        test("emits one chunk per element until the partial function is not defined") {
          assertZIO(
            ZStream
              .fromChunks(Chunk(2, 4), Chunk(6, 7, 8))
              .via(ZPipeline.collectWhileZIO[Any, Nothing, Int, Int] { case i if i % 2 == 0 => ZIO.succeed(i * 10) })
              .chunks
              .runCollect
          )(equalTo(Chunk(Chunk(20), Chunk(40), Chunk(60))))
        },
        test("evaluates the guard once per element") {
          val evaluations = new java.util.concurrent.atomic.AtomicInteger(0)
          ZStream
            .fromChunks(Chunk(2, 4), Chunk(5, 6))
            .via(ZPipeline.collectWhileZIO[Any, Nothing, Int, Int] {
              case i if { evaluations.incrementAndGet(); i % 2 == 0 } => ZIO.succeed(i)
            })
            .runCollect
            .map(res => assert(res)(equalTo(Chunk(2, 4))) && assert(evaluations.get)(equalTo(3)))
        },
        test("dies when the partial function throws") {
          for {
            seen <- Ref.make(Chunk.empty[Int])
            exit <- ZStream
                      .fromChunks(Chunk(1, 2, 3))
                      .via(ZPipeline.collectWhileZIO[Any, Nothing, Int, Int] {
                        case i if { if (i == 2) throw new RuntimeException("boom"); true } => ZIO.succeed(i)
                      })
                      .runForeach(i => seen.update(_ :+ i))
                      .exit
            res <- seen.get
          } yield assert(exit)(dies(hasMessage(equalTo("boom")))) && assert(res)(equalTo(Chunk(1)))
        }
      )
    )

  val weirdStringGenForSplitLines: Gen[Any, Chunk[String]] = Gen
    .chunkOf(Gen.string(Gen.printableChar).map(_.filterNot(c => c == '\n' || c == '\r')))
    .map(l => if (l.nonEmpty && l.last == "") l ++ List("a") else l)

  def testSplitLines(input: Seq[Chunk[String]]): ZIO[Any, Nothing, TestResult] = {
    val str      = input.flatMap(_.mkString).mkString
    val expected = Chunk.fromIterable(Source.fromString(str).getLines().toList)
    ZStream.fromChunks(input: _*).via(ZPipeline.splitLines).runCollect.map { res =>
      assertTrue(res == expected)
    }
  }

  def testHexDecode(s: String, b: Byte): ZIO[Any, EncodingException, TestResult] =
    ZStream
      .fromIterable(s)
      .via(ZPipeline.hexDecode)
      .run(ZSink.head)
      .map(v => assertTrue(v.get == b))

  def testHexEncode(b: Byte, s: String): ZIO[Any, Nothing, TestResult] =
    ZStream(b).via(ZPipeline.hexEncode).run(ZSink.collectAll).map { cs =>
      val t = new String(cs.toArray)
      assertTrue(t == s)
    }
}
