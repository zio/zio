package zio

import zio.test._

/**
 * Each kind of `Chunk` has its own `chunkIterator` and `apply`. These tests
 * check that a slice has the same elements for all of them, however it is read.
 */
object ChunkKindsSpec extends ZIOBaseSpec {

  private val array = Chunk[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)

  // The same elements in many kinds of chunks
  private val kinds: Gen[Any, (String, Chunk[Byte])] =
    Gen.fromIterable(
      List(
        "array"         -> array,
        "slice"         -> Chunk[Byte](0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11).slice(1, 11),
        "concatenation" -> (Chunk[Byte](1, 2, 3, 4) ++ Chunk[Byte](5, 6, 7, 8, 9, 10)),
        "appended"      -> (Chunk[Byte](1, 2, 3, 4, 5, 6, 7, 8) :+ 9.toByte :+ 10.toByte),
        "prepended"     -> (1.toByte +: 2.toByte +: Chunk[Byte](3, 4, 5, 6, 7, 8, 9, 10)),
        "updated"       -> Chunk[Byte](1, 2, 0, 4, 5, 6, 7, 8, 9, 10).updated(2, 3.toByte),
        "vector"        -> Chunk.fromIterable(Vector[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10)),
        // The list of bits is not a bit chunk, so `toPackedByte` really packs it
        "packed" -> Chunk.fromIterable(array.asBitsByte.toList).toPackedByte
      )
    )

  private def readByChunkIterator[A](chunk: Chunk[A]): List[A] = {
    val iterator = chunk.chunkIterator
    val builder  = List.newBuilder[A]
    var index    = 0
    while (iterator.hasNextAt(index)) {
      builder += iterator.nextAt(index)
      index += 1
    }
    builder.result()
  }

  def spec =
    suite("ChunkKindsSpec")(
      test("every slice of every kind of chunk") {
        checkAll(kinds, Gen.fromIterable(0 to 10), Gen.fromIterable(0 to 10)) { case ((_, chunk), from, until) =>
          val slice    = chunk.slice(from, until)
          val expected = List[Byte](1, 2, 3, 4, 5, 6, 7, 8, 9, 10).slice(from, until)
          assertTrue(
            readByChunkIterator(slice) == expected,
            slice.indices.map(slice(_)).toList == expected,
            slice.iterator.toList == expected,
            slice.toArray[Byte].toList == expected
          )
        }
      },
      test("every slice of a chunk of bits") {
        checkAll(Gen.fromIterable(0 to 16), Gen.fromIterable(0 to 16)) { (from, until) =>
          // 1 is 00000001 and 6 is 00000110
          val slice = Chunk[Byte](1, 6).asBitsByte.slice(from, until)
          val expected = List(
            false, false, false, false, false, false, false, true, //
            false, false, false, false, false, true, true, false
          ).slice(from, until)
          assertTrue(
            readByChunkIterator(slice) == expected,
            slice.indices.map(slice(_)).toList == expected,
            slice.iterator.toList == expected,
            slice.toArray[Boolean].toList == expected
          )
        }
      }
    )
}
