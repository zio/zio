package zio

import zio.test.Assertion._
import zio.test._

object ChunkPackedBooleanSpec extends ZIOBaseSpec {

  // fromIterable, not elements, so that checkAll runs each value exactly once
  val genEndianness: Gen[Any, Chunk.BitChunk.Endianness] =
    Gen.fromIterable(List(Chunk.BitChunk.Endianness.BigEndian, Chunk.BitChunk.Endianness.LittleEndian))

  val genBoolChunk: Gen[Any, Chunk[Boolean]] =
    for {
      endianness   <- genEndianness
      booleanChunk <- Gen.listOf(Gen.boolean).map(Chunk.fromIterable)
      byteChunk    <- Gen.listOf(Gen.byte).map(Chunk.fromIterable).map(x => x.asBitsByte)
      intChunk     <- Gen.listOf(Gen.int).map(Chunk.fromIterable).map(x => x.asBitsInt(endianness))
      longChunk    <- Gen.listOf(Gen.long).map(Chunk.fromIterable).map(x => x.asBitsLong(endianness))
      oneOf        <- Gen.elements(booleanChunk, byteChunk, intChunk, longChunk)
    } yield oneOf

  val genInt: Gen[Any, Int] =
    Gen.small(Gen.const(_))

  def toBinaryString(bool: Boolean): String =
    if (bool) "1" else "0"

  def toBinaryString(byte: Byte): String =
    String.format("%8s", (byte.toInt & 0xff).toBinaryString).replace(' ', '0')

  def toBinaryString(int: Int): String =
    String.format("%32s", int.toBinaryString).replace(' ', '0')

  def toBinaryString(long: Long): String =
    String.format("%64s", long.toBinaryString).replace(' ', '0')

  def toBinaryString(bools: Chunk[Boolean], bits: Int, endianness: Chunk.BitChunk.Endianness): String =
    bools
      .sliding(bits, bits)
      .map(x => s"%${bits}s".format(x.map(toBinaryString).mkString).replace(' ', '0'))
      .map(x => if (endianness == Chunk.BitChunk.Endianness.BigEndian) x else x.reverse)
      .mkString

  // The same booleans in a plain array chunk, which packs them one by one
  def unpacked(bits: Chunk[Boolean]): Chunk[Boolean] =
    Chunk.fromArray(bits.toArray)

  def slices[A](chunk: Chunk[A]): Chunk[Chunk[A]] =
    for {
      from  <- Chunk.fromIterable(0 to chunk.length)
      until <- Chunk.fromIterable(from to chunk.length)
    } yield chunk.slice(from, until)

  def spec = suite("ChunkPackedBooleanSpec")(
    test("pack byte") {
      check(genBoolChunk, genInt, genInt) { (bls, drop, take) =>
        val bools    = bls.drop(drop).take(take)
        val actual   = bools.toPackedByte.map(toBinaryString).mkString
        val expected = toBinaryString(bools, bits = 8, Chunk.BitChunk.Endianness.BigEndian)
        assert(actual)(equalTo(expected))
      }
    },
    test("pack byte - BitChunkByte after drop") {
      // 0xFF, 0x00 = "11111111 00000000"
      // After drop(4).take(8), bits 4-11 = "11110000", packed = 0xF0
      val actual = Chunk(0xff.toByte, 0x00.toByte).asBitsByte.drop(4).take(8).toPackedByte.map(toBinaryString).mkString

      assert(actual)(equalTo("11110000"))
    },
    test("pack byte - BitChunkInt after drop") {
      // 0xF0000000 = "11110000 00000000 00000000 00000000"
      // After drop(4).take(8), bits 4-11 = "00000000"
      val actual =
        Chunk(0xf0000000)
          .asBitsInt(Chunk.BitChunk.Endianness.BigEndian)
          .drop(4)
          .take(8)
          .toPackedByte
          .map(toBinaryString)
          .mkString

      assert(actual)(equalTo("00000000"))
    },
    test("pack byte - BitChunkLong after drop") {
      // 0xFF00000000000000L = "11111111 00000000 ..."
      // After drop(8).take(8), bits 8-15 = "00000000"
      val actual =
        Chunk(0xff00000000000000L)
          .asBitsLong(Chunk.BitChunk.Endianness.BigEndian)
          .drop(8)
          .take(8)
          .toPackedByte
          .map(toBinaryString)
          .mkString

      assert(actual)(equalTo("00000000"))
    },
    test("pack int") {
      check(genBoolChunk, genEndianness, genInt, genInt) { (bls, endianness, drop, take) =>
        val bools    = bls.drop(drop).take(take)
        val actual   = bools.toPackedInt(endianness).map(toBinaryString).mkString
        val expected = toBinaryString(bools, bits = 32, endianness)
        assert(actual)(equalTo(expected))
      }
    },
    test("pack long") {
      check(genBoolChunk, genEndianness, genInt, genInt) { (bls, endianness, drop, take) =>
        val bools    = bls.drop(drop).take(take)
        val actual   = bools.toPackedLong(endianness).map(toBinaryString).mkString
        val expected = toBinaryString(bools, bits = 64, endianness)
        assert(actual)(equalTo(expected))
      }
    },
    test("pack byte - every slice") {
      val bits = Chunk[Byte](1, 2, 3, 4).asBitsByte
      assert(slices(bits).map(_.toPackedByte))(equalTo(slices(unpacked(bits)).map(_.toPackedByte)))
    },
    test("pack int - every slice") {
      checkAll(genEndianness, genEndianness) { (source, target) =>
        val bits = Chunk(1, 2).asBitsInt(source)
        assert(slices(bits).map(_.toPackedInt(target)))(equalTo(slices(unpacked(bits)).map(_.toPackedInt(target))))
      }
    },
    test("pack long - every slice") {
      checkAll(genEndianness, genEndianness) { (source, target) =>
        val bits = Chunk(1L, 2L).asBitsLong(source)
        assert(slices(bits).map(_.toPackedLong(target)))(equalTo(slices(unpacked(bits)).map(_.toPackedLong(target))))
      }
    },
    test("packing an unsliced bit chunk returns the underlying chunk") {
      val bits  = Chunk[Byte](1, 2).asBitsByte
      val ints  = Chunk(1, 2)
      val longs = Chunk(1L, 2L)
      val big   = Chunk.BitChunk.Endianness.BigEndian
      assertTrue(
        bits.toPackedByte eq bits.asInstanceOf[Chunk.BitChunkByte].bytes,
        ints.asBitsInt(big).toPackedInt(big) eq ints,
        longs.asBitsLong(big).toPackedLong(big) eq longs
      )
    },
    test("packing an unsliced bit chunk of 2^31 bits keeps every element") {
      // Doubling shares the elements, so these chunks need little memory
      def doubled[A](chunk: Chunk[A], times: Int): Chunk[A] =
        (1 to times).foldLeft(chunk)((acc, _) => acc ++ acc)

      val bytes = doubled(Chunk.fill(1 << 14)(1.toByte), 14)
      val ints  = doubled(Chunk.fill(1 << 14)(1), 12)
      val longs = doubled(Chunk.fill(1 << 14)(1L), 11)
      val big   = Chunk.BitChunk.Endianness.BigEndian
      // Not asBitsByte, which copies the bytes
      val packedBytes = Chunk.BitChunkByte(bytes, 0, bytes.length << 3).toPackedByte
      val packedInts  = ints.asBitsInt(big).toPackedInt(big)
      val packedLongs = longs.asBitsLong(big).toPackedLong(big)
      // Compares only the lengths, so that a failure does not render the chunks
      val lengths = List(packedBytes.length, packedInts.length, packedLongs.length)
      assertTrue(lengths == List(1 << 28, 1 << 26, 1 << 25))
    },
    suite("a packed chunk whose last element ends at bit 2^31")(
      // Doubling shares the elements, so these chunks need little memory.
      // Each test compares before `assertTrue`, so that a failure does not render the chunks.
      test("has the right last element") {
        val bytes = (1 to 14).foldLeft(Chunk.fill(1 << 14)(1.toByte))((acc, _) => acc ++ acc).drop(1)
        val ints  = Chunk.BitChunkByte(bytes, 0, bytes.length << 3).toPackedInt(Chunk.BitChunk.Endianness.BigEndian)
        val last  = ints((1 << 26) - 1)
        assertTrue(last == 0x010101)
      },
      test("keeps the elements of a slice without the first one") {
        val bytes  = (1 to 14).foldLeft(Chunk.fill(1 << 14)(1.toByte))((acc, _) => acc ++ acc).drop(1)
        val ints   = Chunk.BitChunkByte(bytes, 0, bytes.length << 3).toPackedInt(Chunk.BitChunk.Endianness.BigEndian)
        val slice  = ints.chunkIterator.sliceIterator(1, (1 << 26) - 1)
        val length = slice.length
        val first  = if (slice.hasNextAt(0)) slice.nextAt(0) else 0
        val last   = if (slice.hasNextAt((1 << 26) - 2)) slice.nextAt((1 << 26) - 2) else 0
        assertTrue(length == (1 << 26) - 1, first == 0x01010101, last == 0x010101)
      },
      test("keeps the elements of a slice without the last one") {
        // Starts at the second bit of the first byte
        val bytes  = (1 to 14).foldLeft(Chunk.fill(1 << 14)(1.toByte))((acc, _) => acc ++ acc)
        val packed = Chunk.BitChunkByte(bytes, 1, Int.MaxValue).toPackedByte
        val slice  = packed.chunkIterator.sliceIterator(0, (1 << 28) - 1)
        val length = slice.length
        val first  = slice.nextAt(0)
        val last   = slice.nextAt((1 << 28) - 2)
        assertTrue(length == (1 << 28) - 1, first == 2.toByte, last == 2.toByte)
      }
    ),
    test("every slice of a packed chunk keeps its elements") {
      val bools  = Chunk.fromIterable(Chunk[Byte](1, 2, 3, 4, 5).asBitsByte.toList)
      val big    = Chunk.BitChunk.Endianness.BigEndian
      val bytes  = slices(bools.toPackedByte)
      val ints   = slices(bools.toPackedInt(big))
      val sliced = bools.toPackedByte.chunkIterator.sliceIterator(1, Int.MaxValue)
      assertTrue(
        bytes.map(_.map(identity).toList) == bytes.map(_.toList),
        ints.map(_.map(identity).toList) == ints.map(_.toList),
        sliced.nextAt(0) == 2.toByte,
        sliced.hasNextAt(3),
        !sliced.hasNextAt(4)
      )
    },
    test("a slice of a packed chunk that starts past the end is empty") {
      val iterator = Chunk.fromIterable(Chunk[Byte](1, 2, 3, 4, 5).asBitsByte.toList).toPackedByte.chunkIterator
      // The bit index of 1 << 29 overflows to 0
      assertTrue(
        !iterator.sliceIterator(5, 5).hasNextAt(0),
        !iterator.sliceIterator(1 << 29, 5).hasNextAt(0),
        !iterator.sliceIterator(Int.MaxValue, 5).hasNextAt(0)
      )
    },
    test("a slice of a slice of bits does not overflow") {
      val bits     = Chunk[Byte](1, 2, 3, 4).asBitsByte.slice(8, 24)
      val expected = bits.toList.drop(8)
      val iterator = bits.chunkIterator.sliceIterator(8, Int.MaxValue)
      assertTrue(
        bits.slice(8, Int.MaxValue).size == 8,
        bits.slice(8, Int.MaxValue).toList == expected,
        iterator.hasNextAt(7),
        !iterator.hasNextAt(8)
      )
    },
    test("take and drop on a slice of bits limit n to the length") {
      val bits = Chunk[Byte](1, 2, 3, 4).asBitsByte.slice(8, 24)
      // Checks the sizes first, because toList on a wrong size can run out of memory
      val sizes = List(Int.MinValue, -1, 0, 16, 17, Int.MaxValue).map(n => (bits.take(n).size, bits.drop(n).size))
      assertTrue(sizes == List((0, 16), (0, 16), (0, 16), (16, 0), (16, 0), (16, 0))) &&
      assertTrue(
        bits.take(Int.MaxValue).toPackedByte == Chunk[Byte](2, 3),
        bits.drop(-1).toPackedByte == Chunk[Byte](2, 3)
      )
    },
    test("hashcode") {
      val actual = Chunk(false, true, false).toPackedByte.hashCode
      assert(actual)(anything)
    }
  )

}
