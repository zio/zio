---
id: index
title: "Introduction To Property Testing"
---

## What is Property-Based Testing?

In property-based testing, instead of testing individual values and making assertions on the results, we rely on testing the properties of the system which is under the test.

To be more acquainted with property-based testing, let's look at how we can test a simple addition function. So assume we have a function `add` that adds two numbers:

```scala mdoc:silent
def add(a: Int, b: Int): Int = ???
```

in a typical test we start with some well-known values as test inputs and check if the function returns the expected values for each of the pair inputs:


|   Input   |  Expected Output  |
|:---------:|:-----------------:|
|  (0, 0)   |         0         |
|  (1, 0)   |         1         |
|  (0, 1)   |         1         |
|  (0, -1)  |        -1         |
|  (-1, 0)  |        -1         |
|    ...    |        ...        |


Now we can test all the inputs and make sure the `add` function returns the expected values:

```scala mdoc:compile-only
import zio.test._

object AdditionSpec extends ZIOSpecDefault {

  def add(a: Int, b: Int): Int = ???

  val testData = Seq(
    ((0, 0), 0),
    ((1, 0), 1),
    ((0, 1), 1),
    ((0, -1), -1),
    ((-1, 0), -1),
    ((1, 1), 2),
    ((1, -1), 0),
    ((-1, 1), 0)
  )

  def spec =
    test("test add function") {
      assertTrue {
        testData.forall { case ((a, b), expected) =>
          add(a, b) == expected
        }
      }
    }
}
```

This is not a very good approach because it is very hard to find a set of inputs that will cover all possible behaviors of the addition function.

Instead, in property-based testing, we extract the set of properties that our function must satisfy. So let's think about the `add` function and find out what properties it must satisfy:

```scala mdoc:invisible
import zio.test.assertTrue
val (a, b, c) = (0, 0, 0)
```

1. **Commutative Property**— It says that changing the order of addends does not change the result. So for all `a` and `b`, `add(a, b)` must be equal to `add(b, a)`:

```scala mdoc:compile-only
assertTrue(add(a, b) == add(b, a))
```

2. **Associative Property**— This says that changing the grouping of addends does not change the result. So for all `a`, `b` and `c`, the `add(add(a, b), c)` must be equal to `add(a, add(b, c))`:

```scala mdoc:compile-only
assertTrue(add(add(a, b), c) == add(a, add(b, c)))
```

3. **Identity Property**— For all `a`, `add(a, 0)` must be equal to `a`:

```scala mdoc:compile-only
assertTrue(add(a, 0) == a)
```

```scala mdoc:invisible:reset

```

These properties rule out whole classes of wrong implementations, but they do not prove that `add` is correct. For example, the bitwise OR `(a, b) => a | b` is commutative, is associative and has `0` as its identity, so it passes all three. A fourth property catches it: for all `a`, `add(a, 1)` must be equal to `a + 1`. So let's see how we can check these properties using the `Gen` data type:

```scala mdoc:compile-only
import zio.test._

object AdditionSpec extends ZIOSpecDefault {

  def add(a: Int, b: Int): Int = ???

  def spec = suite("Add Spec")(
    test("add is commutative") {
      check(Gen.int, Gen.int) { (a, b) =>
        assertTrue(add(a, b) == add(b, a))
      }
    },
    test("add is associative") {
      check(Gen.int, Gen.int, Gen.int) { (a, b, c) =>
        assertTrue(add(add(a, b), c) == add(a, add(b, c)))
      }
    },
    test("0 is the identity of add") {
      check(Gen.int) { a =>
        assertTrue(add(a, 0) == a)
      }
    },
    test("add(a, 1) is a + 1") {
      check(Gen.int) { a =>
        assertTrue(add(a, 1) == a + 1)
      }
    }
  )
}
```

## Moving From ScalaCheck

The `zio-test-scalacheck` module lets a project that already has [ScalaCheck](https://scalacheck.org/) generators and properties reuse them in ZIO Test instead of rewriting them. We add it to the build:

```scala
libraryDependencies += "dev.zio" %% "zio-test-scalacheck" % "@VERSION@" % Test
```

Importing `zio.test.scalacheck._` adds `toGenZIO` to a ScalaCheck `Gen`, which converts it to a ZIO Test `Gen`. The samples come from a seed of ZIO's `Random` service, so a failing test repeats with the same `TestRandom` seed. The converted generator does not shrink, and when the ScalaCheck generator yields no value, for example because a `suchThat` filter rejects every candidate, the test dies with `org.scalacheck.Gen.RetrievalError`:

```scala mdoc:compile-only
import org.scalacheck.{Gen => ScalaCheckGen}
import zio.test.{test, _}
import zio.test.scalacheck._

val email: ScalaCheckGen[String] =
  for {
    user <- ScalaCheckGen.alphaLowerStr.suchThat(_.nonEmpty)
    host <- ScalaCheckGen.oneOf("example.com", "example.org")
  } yield s"$user@$host"

test("every email has an @") {
  check(email.toGenZIO)(e => assertTrue(e.contains("@")))
}
```

The same import adds `Prop#assertZIO` and `Properties#assertZIO` to ScalaCheck's property types. It runs the check with ScalaCheck's own runner and parameters, not ZIO Test's `check` settings, and returns a `TestResult`. This helps with libraries that publish their laws as ScalaCheck properties. When a `Properties` fails, each failing property is reported by its name:

```scala mdoc:compile-only
import org.scalacheck.{Prop, Properties}
import zio.test.{test, _}
import zio.test.scalacheck._

object ListProperties extends Properties("List") {
  property("reverse twice") = Prop.forAll((xs: List[Int]) => xs.reverse.reverse == xs)
}

suite("ScalaCheck properties")(
  test("addition commutes") {
    Prop.forAll((n: Int, m: Int) => n + m == m + n).assertZIO()
  },
  test("list laws") {
    ListProperties.assertZIO()
  }
)
```
