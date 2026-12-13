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

}
