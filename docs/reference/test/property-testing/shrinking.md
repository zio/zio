---
id: shrinking
title: "Shrinking"
---

In Property-Based Testing, we specify certain properties of a program, then we ask the testing framework to generate random test data to discover counterexamples. The existence of counterexamples shows that our function, which is under the test, is not correct. Unfortunately, in almost all cases, the first counterexample is not the minimal one, and they are fairly large or complex. So it is not a pretty good sample to describe why our test is failing.

Shrinking is a mechanism that tries to find the smallest counterexample, which is the root cause of the test failure. So it helps a developer to find out why the test is failing.

Finding the smallest failing case is somehow cumbersome and requires many attempts. As a developer, we do not need to do shrinking ourselves. Most generators in ZIO Test have built-in shrinkers, so when we test properties, in case of test failures, the ZIO Test attempts to reduce the counterexamples toward a simpler value. Each generator documents its own target: `Gen.int` shrinks toward `0`, `Gen.int(min, max)` toward `min`, `Gen.alphaChar` toward `'A'`, and `Gen.elements` and `Gen.oneOf` toward the first value. The generators `Gen.const`, `Gen.fromIterable` (without a shrinker), `Gen.fromZIO`, `Gen.fromRandom` and `Gen.uuid` do not shrink.

Let's write a `reverse` function with an incorrect implementation:

```scala mdoc:silent
def reverse[T](list: List[T]): List[T] =
  if (list.length > 6) list.reverse.dropRight(1) else list.reverse
```

We know that if we reverse a list twice, it should give us the original list, so let's check this property:

```scala mdoc:compile-only
import zio.test._

suite("ReverseSpec"){
  // ∀ xs. reverse(reverse(xs)) == xs
  test("reversing a list twice must give the original list")(
    check(Gen.listOf(Gen.int)) { list =>
      assertTrue(reverse(reverse(list)) == list)
    }
  )
}
```

The test renderer prints a report like the following after running the test. The generated values depend on the seed, so this is an example output, abridged to the first failure:

```
+ ReverseSpec
  - reversing a list twice must give the original list
    Test failed after 7 iterations with input: List(0, 0, 0, 0, 0, 0, 0)
    Original input before shrinking was: List(724856966, 1976458409, -940069360, -191508820, -291932258, 1296893186, 2010410723, 1134770522, 1260002835)
    ✗ There was a difference
      Expected
      List(0, 0, 0, 0, 0, 0, 0)
      Diff -expected +obtained
      List(
        6 = 0
      )
    reverse(reverse(list)) == list
    reverse(reverse(list)) = List(0, 0, 0, 0, 0, 0)
```

The initial failing input discovered by ZIO Test is `List(724856966, 1976458409, -940069360, -191508820, -291932258, 1296893186, 2010410723, 1134770522, 1260002835)`. The ZIO Test then tries to find the simplest counterexample which is `List(0, 0, 0, 0, 0, 0, 0)`. So the property still fails with the final shrunk value. The original input is a list of 9 somewhat useless numbers, while after shrinking, we have a list of 7 zero numbers, so we can find the cause of the failure faster.


## How Shrinking Searches

Every value that a generator produces is a `Sample`: the value itself plus a stream of its _shrinks_, which are simpler values, each with its own shrinks. So the shrinks of a value form a tree. A `check` function searches that tree like this:

1. It runs the property on generated values until one fails. It stops at the first failure and does not look at further samples.
2. It takes the shrinks of the failing value, in order, and looks for the first one that still fails the property.
3. If it finds one, that value becomes the new failing value, and the search repeats from step 2 with its shrinks. If none of the shrinks fails, the search ends.
4. It reports the last failing value that it found, together with the original input.

The search explores at most `shrinks + 1` values, where `shrinks` is a setting of [TestConfig](../services/test-config.md) whose default is 1000. When a property is an effect that fails with an error, the error counts as a failure and the input is shrunk. When the effect dies, the `check` function dies with that defect and does not shrink the input.

## Limiting Shrinking

The `TestAspect.shrinks(n)` aspect sets the maximum number of shrinking steps of the tests it is applied to. With `shrinks(0)`, a failing `check` reports the first failing sample, without any shrinking:

```scala mdoc:compile-only
import zio.test._

test("reversing a list twice must give the original list")(
  check(Gen.listOf(Gen.int)) { list =>
    assertTrue(reverse(reverse(list)) == list)
  }
) @@ TestAspect.shrinks(0)
```

The report then shows the original list, because there is no shrunk value (the output is abridged):

```
- reversing a list twice must give the original list
  Test failed after 7 iterations with input: List(724856966, 1976458409, -940069360, -191508820, -291932258, 1296893186, 2010410723, 1134770522, 1260002835)
  ✗ There was a difference
    Expected
    List(724856966, 1976458409, -940069360, -191508820, -291932258, 1296893186, 2010410723, 1134770522, 1260002835)
    Diff -expected +obtained
    ...
```

To turn shrinking off for one generator only, use `Gen#noShrink`. The generator then reports a failing value as it was generated:

```scala mdoc:compile-only
import zio.test._

test("a value is below 500")(
  check(Gen.int(0, 1000).noShrink) { n =>
    assertTrue(n < 500)
  }
)
```

This is an example output of the failing test. It does not contain an "Original input before shrinking" line, and the failing input is not the smallest one:

```
- a value is below 500
  Test failed after 1 iteration with input: 775
  ✗ 775 was not less than 500
  n < 500
  n = 775
```

Without `noShrink`, the same property shrinks toward `0` and reports `500`, the smallest failing value, with the original input `775`.

## Custom Shrinking

The `Gen#reshrink` operator discards the shrinker of a generator and replaces it with a function from a value to a new `Sample`. It is useful when shrinking a value is simpler than generating it. The `Sample` companion object has constructors for such functions:

| Constructor                           | Shrinks of the sample                                                                |
|---------------------------------------|--------------------------------------------------------------------------------------|
| `Sample.noShrink(a)`                  | none                                                                                 |
| `Sample.shrinkIntegral(smallest)(a)`  | halve the distance between `a` and `smallest`, for integral numbers                  |
| `Sample.shrinkFractional(smallest)(a)`| halve the distance between `a` and `smallest`, for fractional numbers                |
| `Sample.unfold(seed)(f)`              | build the value and its shrinks from a seed, with `f` returning the shrink seeds     |

For example, the first shrinks of `100` toward `0` are the numbers halfway between the two, and then closer and closer to `100`:

```scala mdoc:compile-only
import zio._
import zio.test._

Sample.shrinkIntegral(0)(100).shrink.map(_.value).runCollect.map(_.toList).debug
// Output: List(50, 75, 87, 93, 96, 98, 99)
```

A `Sample` can be transformed with `map`, `flatMap`, `zip` and `zipWith`, which also transform its shrinks. The `Gen#map` operator uses `Sample#map` for that reason: a mapped generator shrinks the underlying value and maps the result.

`Gen.int` shrinks toward `0`. This generator produces the same values, but it shrinks toward `10` instead:

```scala mdoc:compile-only
import zio.test._

val towardTen: Gen[Any, Int] =
  Gen.int.reshrink(Sample.shrinkIntegral(10))
```

`Gen.fromIterable` also takes an optional shrinker, a function from a value to a stream of its shrinks. The stream lists the candidates in order, and the search takes the first one that still fails. This generator shrinks a string by dropping its last character:

```scala mdoc:compile-only
import zio.stream._
import zio.test._

val words: Gen[Any, String] =
  Gen.fromIterable(
    List("hello world", "abc"),
    (s: String) => if (s.isEmpty) ZStream.empty else ZStream.succeed(s.dropRight(1))
  )

test("a word has less than five characters")(
  check(words) { s =>
    assertTrue(s.length < 5)
  }
)
```

This is the example output of the failing test. The search drops one character at a time and stops at `"hello"`, because its shrink, `"hell"`, passes:

```
- a word has less than five characters
  Test failed after 1 iteration with input: "hello"
  Original input before shrinking was: "hello world"
  ✗ 5 was not less than 5
  s.length < 5
  .length = 5
  s = "hello"
```
