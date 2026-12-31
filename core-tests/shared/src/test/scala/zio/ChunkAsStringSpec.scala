package zio

import zio.test.Assertion._
import zio.test._

import java.nio.charset.{Charset, StandardCharsets}

object ChunkAsStringSpec extends ZIOBaseSpec {

  def spec = suite("ChunkAsStringSpec")(
    test("bytes asString with charset") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromArray(str.getBytes(StandardCharsets.UTF_8))
        assert(chunk.asString(StandardCharsets.UTF_8))(equalTo(str))
      }
    },
    test("bytes asString without charset") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromArray(str.getBytes(Charset.defaultCharset()))
        assert(chunk.asString)(equalTo(str))
      }
    },
    test("chars asString") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromArray(str.toCharArray)
        assert(chunk.asString)(equalTo(str))
      }
    },
    suite("on sliced, prefix and concatenated chunks")(
      test("bytes asString with charset") {
        check(Gen.alphaNumericString, Gen.alphaNumericString, Gen.int(0, 5), Gen.int(0, 5)) { (s1, s2, d, t) =>
          val str    = s1 + s2
          val bytes  = str.getBytes(StandardCharsets.UTF_8)
          val sliced = bytes.drop(d).dropRight(t)
          val chunks = List(
            Chunk.fromArray(bytes).drop(d).dropRight(t),
            Chunk.fromArray(bytes).slice(d, bytes.length - t),
            Chunk.ByteArray(bytes, 0, (bytes.length - t).max(0)).drop(d),
            Chunk.fromArray(s1.getBytes(StandardCharsets.UTF_8)) ++ Chunk.fromArray(s2.getBytes(StandardCharsets.UTF_8))
          )
          val expected = List(sliced, sliced, sliced, bytes).map(new String(_, StandardCharsets.UTF_8))
          assert(chunks.map(_.asString(StandardCharsets.UTF_8)))(equalTo(expected))
        }
      },
      test("bytes asString without charset") {
        check(Gen.alphaNumericString, Gen.alphaNumericString, Gen.int(0, 5), Gen.int(0, 5)) { (s1, s2, d, t) =>
          val str    = s1 + s2
          val bytes  = str.getBytes(Charset.defaultCharset())
          val sliced = bytes.drop(d).dropRight(t)
          val chunks = List(
            Chunk.fromArray(bytes).drop(d).dropRight(t),
            Chunk.fromArray(bytes).take(bytes.length - t).drop(d),
            Chunk.ByteArray(bytes, 0, (bytes.length - t).max(0)),
            Chunk.fromArray(s1.getBytes(Charset.defaultCharset())) ++ Chunk.fromArray(
              s2.getBytes(Charset.defaultCharset())
            )
          )
          val expected = List(sliced, sliced, bytes.dropRight(t), bytes).map(new String(_, Charset.defaultCharset()))
          assert(chunks.map(_.asString))(equalTo(expected))
        }
      },
      test("chars asString") {
        check(Gen.alphaNumericString, Gen.alphaNumericString, Gen.int(0, 5), Gen.int(0, 5)) { (s1, s2, d, t) =>
          val str    = s1 + s2
          val chars  = str.toCharArray
          val sliced = new String(chars.drop(d).dropRight(t))
          val chunks = List(
            Chunk.fromArray(chars).drop(d).dropRight(t),
            Chunk.fromArray(chars).take(chars.length - t).drop(d),
            Chunk.CharArray(chars, 0, (chars.length - t).max(0)),
            Chunk.fromArray(s1.toCharArray) ++ Chunk.fromArray(s2.toCharArray)
          )
          val expected = List(sliced, sliced, new String(chars.dropRight(t)), str)
          assert(chunks.map(_.asString))(equalTo(expected))
        }
      }
    ),
    suite("on chunks whose array starts at a non-zero offset, and their slices")(
      test("bytes asString with charset") {
        check(prefixGen, Gen.alphaNumericString, Gen.alphaNumericString, Gen.int(0, 5), Gen.int(0, 5)) {
          (prefix, str, suffix, d, t) =>
            val chunk =
              Chunk.ByteArray((prefix + str + suffix).getBytes(StandardCharsets.UTF_8), prefix.length, str.length)
            val chunks = List(chunk, chunk.drop(d), chunk.take(str.length - t), chunk.slice(d, str.length - t))
            assert(chunks.map(_.asString(StandardCharsets.UTF_8)))(equalTo(expectedSlices(str, d, t)))
        }
      },
      test("bytes asString without charset") {
        check(prefixGen, Gen.alphaNumericString, Gen.alphaNumericString, Gen.int(0, 5), Gen.int(0, 5)) {
          (prefix, str, suffix, d, t) =>
            val chunk =
              Chunk.ByteArray((prefix + str + suffix).getBytes(Charset.defaultCharset()), prefix.length, str.length)
            val chunks = List(chunk, chunk.drop(d), chunk.take(str.length - t), chunk.slice(d, str.length - t))
            assert(chunks.map(_.asString))(equalTo(expectedSlices(str, d, t)))
        }
      },
      test("chars asString") {
        check(prefixGen, Gen.alphaNumericString, Gen.alphaNumericString, Gen.int(0, 5), Gen.int(0, 5)) {
          (prefix, str, suffix, d, t) =>
            val chunk  = Chunk.CharArray((prefix + str + suffix).toCharArray, prefix.length, str.length)
            val chunks = List(chunk, chunk.drop(d), chunk.take(str.length - t), chunk.slice(d, str.length - t))
            assert(chunks.map(_.asString))(equalTo(expectedSlices(str, d, t)))
        }
      },
      test("bytes asString with charset on an example") {
        val chunk = Chunk.ByteArray("abcdefgh".getBytes(StandardCharsets.UTF_8), 2, 4)
        assert(chunk.asString(StandardCharsets.UTF_8))(equalTo("cdef")) &&
        assert(chunk.drop(1).asString(StandardCharsets.UTF_8))(equalTo("def"))
      },
      test("chars asString on an example") {
        val chunk = Chunk.CharArray("abcdefgh".toCharArray, 2, 4)
        assert(chunk.asString)(equalTo("cdef")) &&
        assert(chunk.drop(1).asString)(equalTo("def"))
      }
    ),
    test("strings asString") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromIterable(List.fill(5)(str))
        assert(chunk.asString)(equalTo(str * 5))
      }
    },
    test("bytes asBase64String") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromArray(str.getBytes(StandardCharsets.UTF_8))
        assert(chunk.asBase64String)(
          equalTo(java.util.Base64.getEncoder.encodeToString(str.getBytes(StandardCharsets.UTF_8)))
        )
      }
    },
    test("chars asBase64String") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromArray(str.toCharArray)
        assert(chunk.asBase64String)(
          equalTo(java.util.Base64.getEncoder.encodeToString(str.getBytes(StandardCharsets.UTF_8)))
        )
      }
    },
    test("strings asBase64String") {
      check(Gen.alphaNumericString) { str =>
        val chunk = Chunk.fromIterable(List.fill(5)(str))
        assert(chunk.asBase64String)(
          equalTo(java.util.Base64.getEncoder.encodeToString((str * 5).getBytes(StandardCharsets.UTF_8)))
        )
      }
    }
  )

  /**
   * A non-empty prefix, so that the chunk built after it starts at a non-zero
   * offset of its array.
   */
  private val prefixGen: Gen[Any, String] =
    Gen.alphaNumericStringBounded(1, 10)

  /**
   * The strings expected, in order, from a chunk of `str`, the chunk without
   * its first `d` elements, the chunk without its last `t` elements, and the
   * chunk without both. The characters are alphanumeric, so one per byte.
   */
  private def expectedSlices(str: String, d: Int, t: Int): List[String] = {
    val end = (str.length - t).max(0)
    List(str, str.drop(d), str.take(end), str.slice(d, end))
  }

}
