package zio.stream

import zio._
import zio.test._

/**
 * Each kind of `Chunk` has its own `chunkIterator` and `apply`. These tests
 * check that the sinks and the operators that read a chunk element by element
 * give the same result for all of them.
 *
 * A new test should depend on the last element, because a wrong iterator often
 * loses this one.
 */
object ZStreamChunkKindsSpec extends ZIOBaseSpec {

  private val array = Chunk[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)

  // The list of bits is not a bit chunk, so `toPackedByte` really packs it
  private def packed(bytes: Chunk[Byte]): Chunk[Byte] =
    Chunk.fromIterable(bytes.asBitsByte.toList).toPackedByte

  // The same elements in many kinds of chunks
  private val kinds: Gen[Any, (String, Chunk[Byte])] =
    Gen.fromIterable(
      List(
        "array"                  -> array,
        "slice"                  -> Chunk[Byte](0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11).slice(1, 11),
        "concatenation"          -> (Chunk[Byte](1, 2, 3, 4) ++ Chunk[Byte](5, 6, 7, 8, 9, 10)),
        "appended"               -> (Chunk[Byte](1, 2, 3, 4, 5, 6, 7, 8) :+ 9.toByte :+ 10.toByte),
        "prepended"              -> (1.toByte +: 2.toByte +: Chunk[Byte](3, 4, 5, 6, 7, 8, 9, 10)),
        "updated"                -> Chunk[Byte](1, 2, 0, 4, 5, 6, 7, 8, 9, 10).updated(2, 3.toByte),
        "vector"                 -> Chunk.fromIterable(Vector[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)),
        "packed"                 -> packed(array),
        "slice of slice"         -> Chunk[Byte](0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11).slice(1, 13).slice(1, 11),
        "slice of concatenation" -> (Chunk[Byte](0, 1, 2, 3, 4) ++ Chunk[Byte](5, 6, 7, 8, 9, 10, 11)).slice(1, 11),
        "slice of packed"        -> packed(Chunk[Byte](0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)).slice(1, 11)
      )
    )

  def spec =
    suite("ZStreamChunkKindsSpec")(
      // With `transduce`, the sink stops inside the chunk and runs again on the rest of it
      suite("sinks")(
        test("collectAllN") {
          checkAll(kinds) { case (_, chunk) =>
            val groups = ZStream.fromChunk(chunk).transduce(ZSink.collectAllN[Byte](4)).map(_.toList).runCollect
            groups.map(groups =>
              assertTrue(groups.toList == List[List[Byte]](List(1, 2, 3, 4), List(5, 6, 7, 8), List(9, 10)))
            )
          }
        },
        test("collectAllUntil") {
          checkAll(kinds) { case (_, chunk) =>
            val groups =
              ZStream.fromChunk(chunk).transduce(ZSink.collectAllUntil[Byte](_ % 4 == 0)).map(_.toList).runCollect
            groups.map(groups =>
              assertTrue(groups.toList == List[List[Byte]](List(1, 2, 3, 4), List(5, 6, 7, 8), List(9, 10)))
            )
          }
        },
        test("collectAllUntilZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val sink   = ZSink.collectAllUntilZIO((byte: Byte) => ZIO.succeed(byte % 4 == 0))
            val groups = ZStream.fromChunk(chunk).transduce(sink).map(_.toList).runCollect
            groups.map(groups =>
              assertTrue(groups.toList == List[List[Byte]](List(1, 2, 3, 4), List(5, 6, 7, 8), List(9, 10)))
            )
          }
        },
        test("collectAllWhile") {
          checkAll(kinds) { case (_, chunk) =>
            val sink = ZSink.collectAllWhile[Byte](_ < 4) <*> ZSink.collectAll[Byte]
            ZStream.fromChunk(chunk).run(sink).map { case (first, rest) =>
              assertTrue(first.toList == List[Byte](1, 2, 3), rest.toList == List[Byte](4, 5, 6, 7, 8, 9, 10))
            }
          }
        },
        test("collectAllWhileZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val sink = ZSink.collectAllWhileZIO((byte: Byte) => ZIO.succeed(byte < 4)) <*> ZSink.collectAll[Byte]
            ZStream.fromChunk(chunk).run(sink).map { case (first, rest) =>
              assertTrue(first.toList == List[Byte](1, 2, 3), rest.toList == List[Byte](4, 5, 6, 7, 8, 9, 10))
            }
          }
        },
        test("fold") {
          checkAll(kinds) { case (_, chunk) =>
            // Stops when the sum is 10 or more. The last group is empty.
            val sums = ZStream.fromChunk(chunk).transduce(ZSink.fold[Byte, Int](0)(_ < 10)(_ + _)).runCollect
            sums.map(sums => assertTrue(sums.toList == List(10, 11, 15, 19, 0)))
          }
        },
        test("foldZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val sink = ZSink.foldZIO[Any, Nothing, Byte, Int](0)(_ < 10)((sum, byte) => ZIO.succeed(sum + byte))
            val sums = ZStream.fromChunk(chunk).transduce(sink).runCollect
            sums.map(sums => assertTrue(sums.toList == List(10, 11, 15, 19, 0)))
          }
        },
        test("foldLeft") {
          checkAll(kinds) { case (_, chunk) =>
            val sink = ZSink.foldLeft[Byte, List[Byte]](Nil)((bytes, byte) => byte :: bytes)
            val last = ZStream.fromChunk(chunk).run(sink)
            last.map(bytes => assertTrue(bytes == List[Byte](10, 9, 8, 7, 6, 5, 4, 3, 2, 1)))
          }
        },
        test("foldLeftZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val sink = ZSink.foldLeftZIO((Nil: List[Byte]))((bytes, byte: Byte) => ZIO.succeed(byte :: bytes))
            val last = ZStream.fromChunk(chunk).run(sink)
            last.map(bytes => assertTrue(bytes == List[Byte](10, 9, 8, 7, 6, 5, 4, 3, 2, 1)))
          }
        },
        test("foldWeighted") {
          checkAll(kinds) { case (_, chunk) =>
            val sink =
              ZSink.foldWeighted[Byte, List[Byte]](Nil)((_, byte) => byte.toLong, 10)((bytes, byte) => byte :: bytes)
            val groups = ZStream.fromChunk(chunk).transduce(sink).runCollect
            groups.map { groups =>
              assertTrue(
                groups.toList == List[List[Byte]](
                  List(4, 3, 2, 1),
                  List(5),
                  List(6),
                  List(7),
                  List(8),
                  List(9),
                  List(10)
                )
              )
            }
          }
        },
        test("foreach") {
          checkAll(kinds) { case (_, chunk) =>
            for {
              ref  <- Ref.make[List[Byte]](Nil)
              _    <- ZStream.fromChunk(chunk).run(ZSink.foreach((byte: Byte) => ref.update(byte :: _)))
              seen <- ref.get
            } yield assertTrue(seen == List[Byte](10, 9, 8, 7, 6, 5, 4, 3, 2, 1))
          }
        },
        test("foreachWhile") {
          checkAll(kinds) { case (_, chunk) =>
            val sink = ZSink.foreachWhile((byte: Byte) => ZIO.succeed(byte < 4)) *> ZSink.collectAll[Byte]
            val rest = ZStream.fromChunk(chunk).run(sink)
            rest.map(rest => assertTrue(rest.toList == List[Byte](4, 5, 6, 7, 8, 9, 10)))
          }
        },
        test("foreachWhile that never stops") {
          checkAll(kinds) { case (_, chunk) =>
            for {
              ref  <- Ref.make[List[Byte]](Nil)
              _    <- ZStream.fromChunk(chunk).run(ZSink.foreachWhile((byte: Byte) => ref.update(byte :: _).as(true)))
              seen <- ref.get
            } yield assertTrue(seen == List[Byte](10, 9, 8, 7, 6, 5, 4, 3, 2, 1))
          }
        },
        test("dropWhile") {
          checkAll(kinds) { case (_, chunk) =>
            val rest = ZStream.fromChunk(chunk).run(ZSink.dropWhile[Byte](_ < 4) *> ZSink.collectAll[Byte])
            rest.map(rest => assertTrue(rest.toList == List[Byte](4, 5, 6, 7, 8, 9, 10)))
          }
        },
        test("splitWhere") {
          checkAll(kinds) { case (_, chunk) =>
            val sink   = ZSink.collectAll[Byte].splitWhere[Byte](_ % 4 == 0)
            val groups = ZStream.fromChunk(chunk).transduce(sink).map(_.toList).runCollect
            groups.map(groups =>
              assertTrue(groups.toList == List[List[Byte]](List(1, 2, 3), List(4, 5, 6, 7), List(8, 9, 10)))
            )
          }
        }
      ),
      suite("operators")(
        test("map") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).map(_ + 1).runCollect
            result.map(result => assertTrue(result.toList == List(2, 3, 4, 5, 6, 7, 8, 9, 10, 11)))
          }
        },
        test("mapZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).mapZIO(byte => ZIO.succeed(byte + 1)).runCollect
            result.map(result => assertTrue(result.toList == List(2, 3, 4, 5, 6, 7, 8, 9, 10, 11)))
          }
        },
        test("mapAccumZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result =
              ZStream.fromChunk(chunk).mapAccumZIO(0)((sum, byte) => ZIO.succeed((sum + byte, sum + byte))).runCollect
            result.map(result => assertTrue(result.toList == List(1, 3, 6, 10, 15, 21, 28, 36, 45, 55)))
          }
        },
        test("scan") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).scan(0)(_ + _).runCollect
            result.map(result => assertTrue(result.toList == List(0, 1, 3, 6, 10, 15, 21, 28, 36, 45, 55)))
          }
        },
        test("filter") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).filter(_ % 2 == 0).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](2, 4, 6, 8, 10)))
          }
        },
        test("filterZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).filterZIO(byte => ZIO.succeed(byte % 2 == 0)).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](2, 4, 6, 8, 10)))
          }
        },
        test("drop and take") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).drop(7).take(3).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](8, 9, 10)))
          }
        },
        test("dropWhile and takeWhile") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).dropWhile(_ < 8).takeWhile(_ < 11).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](8, 9, 10)))
          }
        },
        test("takeWhile") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).takeWhile(_ < 11).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
          }
        },
        test("rechunk") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).rechunk(4).chunks.map(_.toList).runCollect
            result.map(result =>
              assertTrue(result.toList == List[List[Byte]](List(1, 2, 3, 4), List(5, 6, 7, 8), List(9, 10)))
            )
          }
        },
        test("changes") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).changesWith((left, right) => left / 5 == right / 5).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 5, 10)))
          }
        },
        test("tap") {
          checkAll(kinds) { case (_, chunk) =>
            for {
              ref  <- Ref.make[List[Byte]](Nil)
              _    <- ZStream.fromChunk(chunk).tap(byte => ref.update(byte :: _)).runDrain
              seen <- ref.get
            } yield assertTrue(seen == List[Byte](10, 9, 8, 7, 6, 5, 4, 3, 2, 1))
          }
        },
        test("collectZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result =
              ZStream.fromChunk(chunk).collectZIO { case byte if byte % 2 == 0 => ZIO.succeed(byte) }.runCollect
            result.map(result => assertTrue(result.toList == List[Byte](2, 4, 6, 8, 10)))
          }
        },
        test("collectWhileZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result =
              ZStream.fromChunk(chunk).collectWhileZIO { case byte if byte < 11 => ZIO.succeed(byte) }.runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
          }
        },
        test("takeWhileZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).takeWhileZIO(byte => ZIO.succeed(byte < 11)).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
          }
        },
        test("takeUntilZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).takeUntilZIO(byte => ZIO.succeed(byte == 10)).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
          }
        },
        test("flatMap") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).flatMap(byte => ZStream.succeed(byte + 1)).runCollect
            result.map(result => assertTrue(result.toList == List(2, 3, 4, 5, 6, 7, 8, 9, 10, 11)))
          }
        },
        test("mapConcatZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).mapConcatZIO(byte => ZIO.succeed(List(byte + 1))).runCollect
            result.map(result => assertTrue(result.toList == List(2, 3, 4, 5, 6, 7, 8, 9, 10, 11)))
          }
        },
        test("groupAdjacentBy") {
          checkAll(kinds) { case (_, chunk) =>
            val result =
              ZStream.fromChunk(chunk).groupAdjacentBy(_ / 5).map { case (_, group) => group.toList }.runCollect
            result.map(result =>
              assertTrue(result.toList == List[List[Byte]](List(1, 2, 3, 4), List(5, 6, 7, 8, 9), List(10)))
            )
          }
        },
        test("changesWithZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result =
              ZStream.fromChunk(chunk).changesWithZIO((left, right) => ZIO.succeed(left / 5 == right / 5)).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 5, 10)))
          }
        },
        test("scanZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).scanZIO(0)((sum, byte) => ZIO.succeed(sum + byte)).runCollect
            result.map(result => assertTrue(result.toList == List(0, 1, 3, 6, 10, 15, 21, 28, 36, 45, 55)))
          }
        },
        test("scanReduce") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).scanReduce((sum, byte) => (sum + byte).toByte).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](1, 3, 6, 10, 15, 21, 28, 36, 45, 55)))
          }
        },
        test("zipWithPrevious") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).zipWithPrevious.drop(7).runCollect
            result.map { result =>
              assertTrue(result.toList == List[(Option[Byte], Byte)]((Some(7), 8), (Some(8), 9), (Some(9), 10)))
            }
          }
        },
        test("intersperse") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).intersperse(0.toByte).drop(14).runCollect
            result.map(result => assertTrue(result.toList == List[Byte](8, 0, 9, 0, 10)))
          }
        },
        test("zipWithNext") {
          checkAll(kinds) { case (_, chunk) =>
            val result = ZStream.fromChunk(chunk).zipWithNext.drop(7).runCollect
            result.map(result =>
              assertTrue(result.toList == List[(Byte, Option[Byte])]((8, Some(9)), (9, Some(10)), (10, None)))
            )
          }
        },
        test("runFoldZIO") {
          checkAll(kinds) { case (_, chunk) =>
            val sum = ZStream.fromChunk(chunk).runFoldZIO(0)((sum, byte) => ZIO.succeed(sum + byte))
            sum.map(sum => assertTrue(sum == 55))
          }
        }
      )
    )
}
