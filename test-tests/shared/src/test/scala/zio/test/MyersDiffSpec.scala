package zio.test

import zio.Chunk
import zio.test.Assertion._
import zio.test.internal.myers.{DiffResult, MyersDiff}

object MyersDiffSpec extends ZIOBaseSpec {

  def spec = suite("MyersDiffSpec")(
    test("diffing works for only additions both ways") {
      val original = ""
      val modified = "ADDITIONS"

      assert(MyersDiff.diffChars(original, modified).applyChanges(original))(equalTo(modified)) &&
      assert(MyersDiff.diffChars(original, modified).invert.applyChanges(modified))(equalTo(original))
    },
    test("diffing works for only deletions both ways") {
      val original = "DELETIONS"
      val modified = ""

      assert(MyersDiff.diffChars(original, modified).applyChanges(original))(equalTo(modified)) &&
      assert(MyersDiff.diffChars(original, modified).invert.applyChanges(modified))(equalTo(original))
    },
    test("diffing works for two empty strings both ways") {
      val original = ""
      val modified = ""

      assert(MyersDiff.diffChars(original, modified).applyChanges(original))(equalTo(modified)) &&
      assert(MyersDiff.diffChars(original, modified).invert.applyChanges(modified))(equalTo(original))
    },
    test("diffing works for Myers example both ways") {
      val original = "ABCABBA"
      val modified = "CBABAC"

      assert(MyersDiff.diffChars(original, modified).applyChanges(original))(equalTo(modified)) &&
      assert(MyersDiff.diffChars(original, modified).invert.applyChanges(modified))(equalTo(original))
    },
    test("diffing for Myers example produces a sane DiffResult") {
      val original = "ABCABBA"
      val modified = "CBABAC"

      import zio.test.internal.myers.Action._
      assertTrue(
        MyersDiff.diffChars(original, modified) ==
          DiffResult(
            Chunk(
              Delete("A"),
              Insert("C"),
              Keep("B"),
              Delete("C"),
              Keep("A"),
              Keep("B"),
              Delete("B"),
              Keep("A"),
              Insert("C")
            )
          )
      )
    },
    test("diffing lines keeps empty lines at the end") {
      import zio.test.internal.myers.Action._
      assertTrue(
        MyersDiff.diff("a\n", "a") == DiffResult(Chunk(Keep("a"), Delete(""))),
        MyersDiff.diff("a", "a\n\n") == DiffResult(Chunk(Keep("a"), Insert(""), Insert(""))),
        MyersDiff.diff("a\n", "a\n") == DiffResult(Chunk(Keep("a"), Keep("")))
      )
    },
    test("diffing long strings that differ at one place finds the difference") {
      import zio.test.internal.myers.Action._
      val same   = "a" * 20000
      val result = MyersDiff.diffChars(same + "b" + same, same + "c" + same)
      assertTrue(
        result.actions.filter { case Keep(_) => false; case _ => true } == Chunk(Delete("b"), Insert("c")),
        result.actions.length == 40002
      )
    },
    test("diffing long texts that differ at two distant places finds both differences") {
      import zio.test.internal.myers.Action._
      val original = Chunk.fromIterable(1 to 3000)
      val modified = original.updated(1, 0).updated(2998, 0)
      val changes  = MyersDiff.diff(original, modified).actions.filter { case Keep(_) => false; case _ => true }
      assertTrue(changes == Chunk(Delete(2), Insert(0), Delete(2999), Insert(0)))
    },
    test("diffing long strings without common parts replaces all of it") {
      val result = MyersDiff.diffChars("a" * 20000, "b" * 20000)
      assertTrue(
        result.applyChanges("a" * 20000) == "b" * 20000,
        result.actions.length == 40000
      )
    },
    test("diffing works for all random strings both ways") {
      check(Gen.string, Gen.string) { (original, modified) =>
        assert(MyersDiff.diffChars(original, modified).applyChanges(original))(equalTo(modified)) &&
        assert(MyersDiff.diffChars(original, modified).invert.applyChanges(modified))(equalTo(original))
      }
    }
  )
}
