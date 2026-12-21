---
id: built-in-generators
title: "Built-in Generators"
description: "Comprehensive reference for ZIO Test property-based test generators including primitives, collections, functions, and ZIO effects."
keywords:
  - "Built-in Generators"
  - "Property Testing Generators"
  - "Primitive Generators"
  - "Collection Generators"
  - "Function Generators"
  - "ZIO Effect Generators"
  - "Sized Generators"
---

In the companion object of the `Gen` data type, there are tons of generators for various data types.

## Primitive Types Generators

ZIO Test provides generators for primitive types such as `Gen.int`, `Gen.string`, `Gen.boolean`, `Gen.float`, `Gen.double`, `Gen.byte`, `Gen.long`, `Gen.char`, and `Gen.short`. `Gen.float` and `Gen.double` generate values from `0.0` (inclusive) to `1.0` (exclusive). `Gen.bigInt` and `Gen.bigDecimal` have no variant without bounds: they take a minimum and a maximum, `Gen.bigInt(min, max)`.

Let's create an `Int` generator:

```scala mdoc:silent:nest
import zio._
import zio.test._

val intGen: Gen[Any, Int] = Gen.int
```

### Bounded Generators

Most numeric generators have a variant that takes a minimum and a maximum. The values are between `min` and `max`, both inclusive, except for `Gen.double`, whose maximum is exclusive. The generators shrink toward `min`. They die with an `IllegalArgumentException` when `min` is greater than `max`:

| Type                   | Without bounds                    | With bounds                                      |
|------------------------|-----------------------------------|--------------------------------------------------|
| `Int`                  | `Gen.int`                         | `Gen.int(min, max)`                              |
| `Long`                 | `Gen.long`                        | `Gen.long(min, max)`                             |
| `Short`                | `Gen.short`                       | `Gen.short(min, max)`                            |
| `Byte`                 | `Gen.byte`                        | `Gen.byte(min, max)`                             |
| `Char`                 | `Gen.char`                        | `Gen.char(min, max)`                             |
| `Double`               | `Gen.double` (`0.0` to `1.0`)     | `Gen.double(min, max)` (`max` is exclusive)      |
| `BigInt`               | none                              | `Gen.bigInt(min, max)`                           |
| `BigDecimal`           | none                              | `Gen.bigDecimal(min, max)`                       |
| `java.math.BigInteger` | none                              | `Gen.bigIntegerJava(min, max)`                   |
| `java.math.BigDecimal` | none                              | `Gen.bigDecimalJava(min, max)`                   |

The values of `Gen.bigDecimal(min, max)` are `min` plus a multiple of the smallest step that the scale of `max - min` allows. For `min = 0.25` and `max = 1.5`, the difference `1.25` has two decimal places, so the values are `0.25`, `0.26`, ..., `1.50`.

```scala mdoc:compile-only
val dice: Gen[Any, Int]            = Gen.int(1, 6)
val timestamps: Gen[Any, Long]     = Gen.long(0L, 1700000000L)
val prices: Gen[Any, BigDecimal]   = Gen.bigDecimal(BigDecimal("0.25"), BigDecimal("1.5"))
```

Two more generators of common types are `Gen.uuid`, a generator of random `java.util.UUID` values that does not shrink, and `Gen.currency`, a generator of the currencies that `java.util.Currency` lists as available.

## Character Generators

In addition to `Gen.char`, ZIO Test offers a variety of specialized character generators:

* `Gen.alphaChar` — e.g. `Z, z, A, t, o, e, K, E, y, N`
* `Gen.alphaNumericChar` — e.g. `b, O, X, B, 4, M, k, 9, a, p`
* `Gen.asciiChar` — e.g. `, >, , , , 2, k, , , `
* `Gen.unicodeChar` — e.g. `了, , 옷, 嗀, , 뮲, ﹓, 癮, , ᜣ`
* `Gen.numericChar` — e.g. `1, 0, 1, 5, 6, 9, 4, 4, 5, 2`
* `Gen.printableChar` — e.g. `H, J, (, Q, n, g, 4, G, 9, l`
* `Gen.whitespaceChars` — e.g. `, ,  , , ,  ,  ,  ,  , `
* `Gen.hexChar` — e.g. `3, F, b, 5, 9, e, 2, 8, b, e`
* `Gen.hexCharLower` — e.g. `f, c, 4, 4, c, 2, 5, 4, f, 3`
* `Gen.hexCharUpper` — e.g. `4, 8, 9, 8, C, 9, F, A, E, C`

## String Generators

Besides the primitive string generator, `Gen.string`, ZIO Test also provides the following specialized generators:

`Gen.stringBounded` — A generator of strings whose size falls within the specified bounds:

```scala mdoc:compile-only
Gen.stringBounded(1, 5)(Gen.alphaChar)
  .runCollectN(10)
  .debug
// Sample Output: List(b, YJXzY, Aro, y, WMPbj, Abxt, kJep, LKN, kUtr, xJ)
```

`Gen.stringN` — A generator of strings of fixed size:

```scala mdoc:compile-only
Gen.stringN(5)(Gen.alphaChar)
  .runCollectN(10)
  .debug
// Sample Output: List(BuywQ, tXCEy, twZli, ffLwI, BPEbz, OKYTi, xeDJW, iDUVn, cuMCr, keQAA)
```

* `Gen.string1` — A generator of strings of at least one character.
* `Gen.alphaNumericString` — A generator of alphanumeric strings.
* `Gen.alphaNumericStringBounded` — A generator of alphanumeric strings whose size falls within the specified bounds.
* `Gen.iso_8859_1` — A generator of strings that can be encoded in the ISO-8859-1 character set.
* `Gen.asciiString` — A generator of strings of US-ASCII characters.

## Generating Fixed Values

`Gen.const` — A constant generator of the specified value.

```scala mdoc:compile-only
Gen.const(true).runCollectN(5)
// Output: List(true, true, true, true, true)
```

`Gen.constSample` — A constant generator of the specified sample:

```scala mdoc:compile-only
 Gen.constSample(Sample.noShrink(false)).runCollectN(5)
// Output: List(false, false, false, false, false)
```

* `Gen.unit` — A constant generator of the unit value.

* `Gen.throwable` — A generator of throwables.

`Gen.empty` is a generator that produces no values, like a generator of an empty stream, `Gen(ZStream.empty)`. `check`, `checkN` and `checkPar` with a generator that produces no values never complete: they log a warning after five seconds, and the test keeps running. `checkAll` with such a generator passes, because it has no values to check. The same happens with a generator that discards all of its values, for example `Gen.int.filter(_ => false)`.

## Generating from Fixed Values

`Gen.elements` — Constructs a non-deterministic generator that only generates randomly from the fixed values:

```scala mdoc:compile-only
import java.time._

Gen.elements(
  DayOfWeek.MONDAY,
  DayOfWeek.TUESDAY,
  DayOfWeek.WEDNESDAY,
  DayOfWeek.THURSDAY,
  DayOfWeek.FRIDAY,
  DayOfWeek.SATURDAY,
  DayOfWeek.SUNDAY
).runCollectN(3).debug
// Sample Output: List(WEDNESDAY, THURSDAY, SUNDAY)
```

`Gen.fromIterable` — Constructs a deterministic generator that only generates the specified fixed values:

```scala mdoc:compile-only
Gen.fromIterable(List("red", "green", "blue"))
  .runCollectN(10)
  .debug
// Output: List(red, green, blue, red, green, blue, red, green, blue, red)
```

## Collection Generators

ZIO Test has generators for collection data types such as _sets_, _lists_, _vectors_, _chunks_, and _maps_. These data types share similar APIs, with four variants for each collection:

| Collection | Sized                   | Sized, non-empty         | Bounded size                             | Fixed size                  |
|------------|-------------------------|--------------------------|------------------------------------------|-----------------------------|
| `List`     | `Gen.listOf(g)`         | `Gen.listOf1(g)`         | `Gen.listOfBounded(min, max)(g)`         | `Gen.listOfN(n)(g)`         |
| `Chunk`    | `Gen.chunkOf(g)`        | `Gen.chunkOf1(g)`        | `Gen.chunkOfBounded(min, max)(g)`        | `Gen.chunkOfN(n)(g)`        |
| `Vector`   | `Gen.vectorOf(g)`       | `Gen.vectorOf1(g)`       | `Gen.vectorOfBounded(min, max)(g)`       | `Gen.vectorOfN(n)(g)`       |
| `Set`      | `Gen.setOf(g)`          | `Gen.setOf1(g)`          | `Gen.setOfBounded(min, max)(g)`          | `Gen.setOfN(n)(g)`          |
| `Map`      | `Gen.mapOf(key, value)` | `Gen.mapOf1(key, value)` | `Gen.mapOfBounded(min, max)(key, value)` | `Gen.mapOfN(n)(key, value)` |

* The sized generators draw the size of the collection like `Gen.small` does, so most collections are short, and shrink toward the empty collection. The non-empty variants shrink toward a collection of one element. `Gen.chunkOf1` generates a `NonEmptyChunk` and `Gen.listOf1` generates a `::`.
* The bounded generators generate collections whose size is between `min` and `max`, both inclusive. The size shrinks toward `min`.
* The fixed size generators generate collections of exactly `n` elements. For lists, chunks and vectors, a size of zero or less gives empty collections.
* A set or a map cannot contain a duplicate, so `Gen.setOfN` and `Gen.mapOfN` discard a draw that repeats an element or a key. The generator of the elements or of the keys must be able to produce at least `n` distinct values.

The following example illustrates how the generators of sets work:

```scala mdoc:compile-only
// A sized generator of sets
Gen.setOf(Gen.alphaChar)
// Sample Output: Set(Y, M, c), Set(), Set(g, x, Q), Set(s), Set(f, J, b, R)

// A sized generator of non-empty sets
Gen.setOf1(Gen.alphaChar)  
// Sample Output: Set(Y), Set(L, S), Set(i), Set(H), Set(r, Z, z)

// A generator of sets whose size falls within the specified bounds.
Gen.setOfBounded(1, 3)(Gen.alphaChar)
// Sample Output: Set(Q), Set(q, J), Set(V, t, h), Set(c), Set(X, O)

// A generator of sets of the specified size.
Gen.setOfN(2)(Gen.alphaChar)
// Sample Output: Set(J, u), Set(u, p), Set(i, m), Set(b, N), Set(B, Z)
```

## Bounded Generator

The `Gen.bounded` constructor is a generator whose size falls within the specified bounds:

```scala mdoc:compile-only
Gen.bounded(2, 5)(Gen.stringN(_)(Gen.alphaChar))
  .runCollectN(5)
// Sample Output: List(jU, tqwQ, VBTlQ, lH, JAH)
```

## Suspended Generator

The `Gen.suspend` constructs a generator lazily. This is useful to avoid infinite recursion when creating generators that refer to themselves.

## Unfold Generator

The `unfoldGen` takes the initial state and depending on the previous state, it determines what will be the next generated value. The length of the list is drawn like the size of `Gen.listOf`. The `unfoldGenN(n)(s)(f)` variant generates lists of exactly `n` elements:

```scala
def unfoldGen[R, S, A](s: S)(f: S => Gen[R, (S, A)]): Gen[R, List[A]]
```

Assume we want to test the built-in scala stack (`scala.collection.mutable.Stack`). One way to do that is to create an acceptable series of push and pop commands, and then check that the stack doesn't throw any exception by executing these commands:

```scala mdoc:silent
sealed trait Command
case object Pop                    extends Command
final case class Push(value: Char) extends Command

val genPop:  Gen[Any, Command]    = Gen.const(Pop)
def genPush: Gen[Any, Command] = Gen.alphaChar.map(Push)

val genCommands: Gen[Any, List[Command]] =
  Gen.unfoldGen(0) { n =>
    if (n <= 0)
      genPush.map(command => (n + 1, command))
    else
      Gen.oneOf(
        genPop.map(command => (n - 1, command)),
        genPush.map(command => (n + 1, command))
      )
  }
```

We are now ready to test the generated list of commands:

```scala mdoc:compile-only
import zio.test.{ test, _ }

test("unfoldGen") {
  check(genCommands) { commands =>
    val stack = scala.collection.mutable.Stack.empty[Char]
    commands.foreach {
      case Pop => stack.pop()
      case Push(value) => stack.push(value)
    }
    assertCompletes
  }
}
```

## From a ZIO Effect

`Gen.fromZIO`

```scala mdoc:compile-only
val gen: Gen[Any, Int] = Gen.fromZIO(Random.nextInt) 
```

`Gen.fromZIOSample`

```scala mdoc:compile-only
val gen: Gen[Any, Int] =
  Gen.fromZIOSample(
    Random.nextInt.map(Sample.shrinkIntegral(0))
  )
```

## From a Random Effect

`Gen.fromRandom` — Constructs a generator from a function that uses randomness:

```scala mdoc:compile-only
val gen: Gen[Any, Int] = Gen.fromRandom(_.nextInt) 
```

`Gen.fromRandomSample` — Constructs a generator from a function that uses randomness to produce a sample:

```scala mdoc:compile-only
val gen: Gen[Any, Int] =
  Gen.fromRandomSample(
    _.nextIntBounded(20).map(Sample.shrinkIntegral(0))
  )
```

## Uniform and Non-uniform Generators

`Gen.uniform` — A generator of uniformly distributed doubles from `0.0` (inclusive) to `1.0` (exclusive).

`Gen.weighted` — A generator which chooses one of the given generators according to their weights. For example, the following generator generates `true` about 90% of the time and `false` about 10% of the time:

```scala mdoc:compile-only
val trueFalse = Gen.weighted((Gen.const(true), 9), (Gen.const(false), 1))
trueFalse.runCollectN(10).debug
// Sample Output: List(true, true, false, true, false, true, true, true, true, true)
```

`Gen.exponential` — A generator of exponentially distributed doubles with mean `1`:

```scala mdoc:compile-only
Gen.exponential.map(x => math.round(x * 100) / 100.0)
  .runCollectN(10)
  .debug
// Sample Output: List(0.22, 3.02, 1.96, 1.13, 0.81, 0.92, 1.7, 1.47, 1.55, 0.46)
```

## Generating Date/Time Types

| Date/Time Types            | Generators           | Bounded variant                |
|----------------------------|----------------------|--------------------------------|
| `java.time.DayOfWeek`      | `Gen.dayOfWeek`      |                                |
| `java.time.Month`          | `Gen.month`          |                                |
| `java.time.Year`           | `Gen.year`           | `Gen.year(min, max)`           |
| `java.time.Instant`        | `Gen.instant`        | `Gen.instant(min, max)`        |
| `java.time.MonthDay`       | `Gen.monthDay`       |                                |
| `java.time.YearMonth`      | `Gen.yearMonth`      | `Gen.yearMonth(min, max)`      |
| `java.time.ZoneId`         | `Gen.zoneId`         |                                |
| `java.time.ZoneOffset`     | `Gen.zoneOffset`     |                                |
| `java.time.ZonedDateTime`  | `Gen.zonedDateTime`  | `Gen.zonedDateTime(min, max)`  |
| `java.time.OffsetTime`     | `Gen.offsetTime`     |                                |
| `java.time.OffsetDateTime` | `Gen.offsetDateTime` | `Gen.offsetDateTime(min, max)` |
| `java.time.Period`         | `Gen.period`         |                                |
| `java.time.LocalDate`      | `Gen.localDate`      | `Gen.localDate(min, max)`      |
| `java.time.LocalDateTime`  | `Gen.localDateTime`  | `Gen.localDateTime(min, max)`  |
| `java.time.LocalTime`      | `Gen.localTime`      | `Gen.localTime(min, max)`      |
| `zio.Duration`             | `Gen.finiteDuration` | `Gen.finiteDuration(min, max)` |

The bounded variants generate values between `min` and `max`, both inclusive, and shrink toward `min`. The exceptions are `Gen.zonedDateTime(min, max)` and `Gen.offsetDateTime(min, max)`: the bounds apply to the local date-time, and the zone or the offset is drawn separately, ignoring the zone or the offset of `min` and `max`. So a generated value can be earlier than `min` or later than `max` when we compare the two as instants.

```scala mdoc:compile-only
import java.time.LocalDate

val holidays: Gen[Any, LocalDate] =
  Gen.localDate(LocalDate.of(2025, 12, 20), LocalDate.of(2026, 1, 5))
```

## Function Generators

To test some properties, we need to generate functions. There are two types of function generators:

`Gen.function` — It takes a generator of type `B` and produces a generator of functions from `A` to `B`:

```scala
def function[R, A, B](gen: Gen[R, B]): Gen[R, A => B]
```

Two `A` values will be considered to be equal, and thus will be guaranteed to generate the same `B` value, if they have the same
`hashCode`.

`Gen.functionWith` — It takes a generator of type `B` and also a hash function for `A` values, and produces a generator of functions from `A` to `B`:

```scala
def functionWith[R, A, B](gen: Gen[R, B])(hash: A => Int): Gen[R, A => B]
```

Two `A` values will be considered to be equal, and thus will be guaranteed to generate the same `B` value, if they have the same hash. This is useful when `A` does not implement `hashCode` in a way that is consistent with equality.

Accordingly, ZIO Test provides a variety of function generators for `Function2`, `Function3`, ..., and also the `PartialFunction`:

* `Gen.function2` — Gen[R, C] => Gen[R, (A, B) => C]
* `Gen.function3` — Gen[R, D] => Gen[R, (A, B, C) => D]
* `Gen.function4` — Gen[R, E] => Gen[R, (A, B, C, D) => E]
* `Gen.functionWith2` — Gen[R, C] => ((A, B) => Int) => Gen[R, (A, B) => C]
* `Gen.functionWith3` — Gen[R, D] => ((A, B, C) => Int) => Gen[R, (A, B, C) => D]
* `Gen.functionWith4` — Gen[R, E] => ((A, B, C, D) => Int) => Gen[R, (A, B, C, D) => E]
* `Gen.partialFunction` — Gen[R, B] => Gen[R, PartialFunction[A, B]]
* `Gen.partialFunctionWith` — Gen[R, B] => (A => Int) => Gen[R, PartialFunction[A, B]]

Let's write a test for `ZIO.foldLeft` operator. This operator has the following signature:

```scala
def foldLeft[R, E, S, A](in: => Iterable[A])(zero: => S)(f: (S, A) => ZIO[R, E, S]): ZIO[R, E, S]
```

We want to test the following property:

```scala
∀ (in, zero, f) => ZIO.foldLeft(in)(zero)((s, a) => ZIO.succeed(f(s, a))) == ZIO.succeed(in.foldLeft(zero)(f))
```

To test this property, we have an input of type `(Int, Int) => Int`. So we need a Function2 generator of integers:

```scala mdoc:silent
val func2: Gen[Any, (Int, Int) => Int] = Gen.function2(Gen.int)
```

Now we can test this property:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("ZIO.foldLeft should have the same result with List.foldLeft") {
  check(Gen.listOf(Gen.int), Gen.int, func2) { case (in, zero, f) =>
    assertZIO(
      ZIO.foldLeft(in)(zero)((s, a) => ZIO.attempt(f(s, a)))
    )(Assertion.equalTo(
      in.foldLeft(zero)((s, a) => f(s, a)))
    )
  }
}
```

## Generating ZIO Values

Successful effects (`Gen.successes`):

```scala mdoc:compile-only
val gen: Gen[Any, UIO[Int]] = Gen.successes(Gen.int(-10, 10))
```

Failed effects (`Gen.failures`):

```scala mdoc:compile-only
val gen: Gen[Any, IO[String, Nothing]] = Gen.failures(Gen.string)
```

Died effects (`Gen.died`):

```scala mdoc:compile-only
val gen: Gen[Any, UIO[Nothing]] = Gen.died(Gen.throwable)
```

Cause values (`Gen.causes`):

```scala mdoc:compile-only
val causes: Gen[Any, Cause[String]] = 
  Gen.causes(Gen.string, Gen.throwable)
```

Chained effects (`Gen.chained`, `Gen.chainedN`): `Gen.chainedN(n)(gen)` generates one effect of `gen` when `n` is 1 or more, so it does not chain several effects, and it dies with an `UnsupportedOperationException` when `n` is 0 or negative. `Gen.chained(gen)` takes `n` from `Gen.small`, which can be 0.

Let's see some example of chained ZIO effects:

```scala mdoc:compile-only
import zio._
val effect1 = ZIO.succeed(2).flatMap(x => ZIO.succeed(x * 2))
val effect2 = ZIO.succeed(1) *> ZIO.succeed(2)
```

By using `Gen.chained` or `Gen.chainedN` generator, we can create generators of chained effects:

```scala mdoc:compile-only
val chained : Gen[Any, ZIO[Any, Nothing, Int]] = 
  Gen.chained(Gen.successes(Gen.int))
  
val chainedN: Gen[Any, ZIO[Any, Nothing, Int]] = 
  Gen.chainedN(5)(Gen.successes(Gen.int))
```

Concurrent effects (`Gen.concurrent`): A generator of the specified effect raced with `ZIO.never`. When the effect succeeds, the generated effect has the same result. When the effect fails or dies, the generated effect never completes.

```scala mdoc:compile-only
val random  : Gen[Any, UIO[Int]] = Gen.successes(Gen.int).flatMap(Gen.concurrent)
val constant: Gen[Any, UIO[Int]]    = Gen.concurrent(ZIO.succeed(3))
```

Parallel effects (`Gen.parallel`): A generator of the specified effect run in parallel with an effect that succeeds with `()`. The generated effect keeps the result of the specified effect, including its failure.

```scala mdoc:compile-only
val random: Gen[Any, UIO[String]] =
  Gen.successes(Gen.string).flatMap(Gen.parallel)
  
val constant: Gen[Any, UIO[String]] =
  Gen.parallel(ZIO.succeed("Hello"))
```

## Generating Compound Types

tuples — We can combine generators using for-comprehension syntax and tuples:

```scala mdoc:compile-only
val tuples: Gen[Any, (Int, Double)] =
  for {
    a <- Gen.int
    b <- Gen.double
  } yield (a, b)
```

`Gen.oneOf` — It takes variable number of generators and select one of them:

```scala mdoc:compile-only
sealed trait Color
case object Red extends Color
case object Blue extends Color
case object Green extends Color

Gen.oneOf(Gen.const(Red), Gen.const(Blue), Gen.const(Green))
// Sample Output: Green, Green, Red, Green, Red
```

`Gen.option` — A generator of _optional_ values:

```scala mdoc:compile-only
val intOptions: Gen[Any, Option[Int]] = Gen.option(Gen.int)
val someInts:   Gen[Any, Option[Int]] = Gen.some(Gen.int)
val nons:       Gen[Any, Option[Nothing]]     = Gen.none
```

`Gen.either` — A generator of _either_ values:

```scala mdoc:compile-only
val char: Gen[Any, Either[Char, Char]] =
  Gen.either(Gen.numericChar, Gen.alphaChar)
```

`Gen.collectAll` — Composes the specified generators into a generator of lists, with one value from each generator, in order. For deterministic generators, the result is the _cartesian product_ of their values:

```scala mdoc:compile-only
val gen: ZIO[Any, Nothing, List[List[Int]]] =
  Gen.collectAll(
    List(
      Gen.fromIterable(List(1, 2)),
      Gen.fromIterable(List(3)),
      Gen.fromIterable(List(4, 5))
    )
  ).runCollect
// Output:
// List(
//  List(1, 3, 4),
//  List(1, 3, 5),
//  List(2, 3, 4),
//  List(2, 3, 5)
//)
```

`Gen.concatAll` — Combines the specified deterministic generators to return a new deterministic generator that generates all the values generated by the specified generators:

```scala mdoc:compile-only
val gen: ZIO[Any, Nothing, List[Int]] =
  Gen.concatAll(
    List(
      Gen.fromIterable(List(1, 2)),
      Gen.fromIterable(List(3)),
      Gen.fromIterable(List(4, 5))
    )
  ).runCollect
// Output: List(1, 2, 3, 4, 5)
```

## Sized Generators

`Gen.sized` — A sized generator takes a function from `Int` to `Gen[R, A]` and creates a generator by applying a size to that function:

```scala mdoc:compile-only
Sized.withSize(5)(
  Gen.sized(Gen.int(0, _)).runCollectN(10)
).debug
// Sample Output: List(4, 3, 0, 0, 5, 3, 0, 5, 4, 0)
```

`Gen.size` — A generator of the current size of the `Sized` service, which is 100 by default:

```scala mdoc:compile-only
Sized.withSize(100)(
  Gen.size.runCollectN(5)
).debug
// Output: List(100, 100, 100, 100, 100)
```

There are also three sized generators, named _small_, _medium_ and _large_. Each draws a size between `min` (0 by default) and the current size, and passes it to a function that creates a generator. `Gen.small` and `Gen.medium` draw the size from an exponential distribution and `Gen.large` from a uniform distribution. With the default size of 100, the mean sizes are about 4, 10 and 50. The collection generators, such as `Gen.listOf`, and `Gen.string` use `Gen.small`:

`Gen.small` — The sizes are strongly concentrated towards the lower end of the range, but a few larger sizes are generated as well:

```scala mdoc:compile-only
Sized.withSize(1000)(
  Gen.small(Gen.const(_)).runCollectN(10)
).debug
// Sample Output: List(6, 7, 20, 9, 11, 102, 4, 4, 19, 107)
```

`Gen.medium` — Most sizes are towards the lower end of the range, but some larger sizes are generated as well:

```scala mdoc:compile-only
Sized.withSize(1000)(
  Gen.medium(Gen.const(_)).runCollectN(10)
).debug
// Sample Output: List(6, 11, 71, 72, 1, 141, 36, 79, 1, 35)
```

`Gen.large` — Every size in the range has the same probability, so many larger sizes are generated:

```scala mdoc:compile-only
Sized.withSize(1000)(
  Gen.large(Gen.const(_)).runCollectN(10)
).debug
// Sample Output: List(467, 803, 54, 75, 474, 972, 903, 310, 268, 107)
```

## Deriving Generators

Writing a generator for every case class and sealed trait of a domain model by hand is repetitive. The `zio-test-magnolia` module, which we add as described on the [installation](../installation.md) page, derives them. `DeriveGen[A]` returns the generator of `A` values:

```scala
import zio.test._
import zio.test.magnolia.DeriveGen

final case class Point(x: Double, y: Double)

val genPoint: Gen[Any, Point] = DeriveGen[Point]

sealed trait Color
case object Red   extends Color
case object Green extends Color
case object Blue  extends Color

val genColor: Gen[Any, Color] = DeriveGen[Color]

// genPoint.runCollectN(2).debug
// Sample Output: List(Point(0.9499481035663394,0.13125094718594), Point(0.676698213883326,0.8387869263733965))
// genColor.runCollectN(5).debug
// Sample Output: List(Blue, Green, Red, Blue, Red)
```

`DeriveGen` has instances for `Boolean`, `Byte`, `Char`, `Short`, `Int`, `Long`, `Float`, `Double`, `Unit`, `String`, `UUID`, `Instant`, `LocalDate`, `LocalDateTime`, `LocalTime`, `BigDecimal`, `Option`, `Either`, functions, partial functions, tuples, and the `List`, `Vector`, `Seq`, `Set`, `Iterable`, `Chunk` and `Map` collections. It derives the instance of a case class or a sealed trait whose fields and subtypes have instances.

* A derived generator for a case class generates each field with the instance of the field and shrinks the fields with their own generators.
* A derived generator for a sealed trait picks one of its subtypes with the same probability. On Scala 2, it picks among the case classes and case objects at the leaves of the hierarchy. On Scala 3, it picks among the direct subtypes, so a nested sealed trait counts as one subtype. For a sealed trait `Shape` with a nested sealed trait `Polygon`, which has the case classes `Triangle` and `Square`, and a case class `Circle`, each of the three leaves has the probability `1/3` on Scala 2, while on Scala 3 `Circle` and `Polygon` have the probability `1/2`.

### Custom Instances

To use a type that is neither a case class nor a sealed trait, we give it an implicit `DeriveGen` with `DeriveGen.instance`, which takes a generator. The derived generators of the case classes and sealed traits that contain the type use it:

```scala
import zio.test._
import zio.test.magnolia.DeriveGen

final class Email(val address: String)

implicit val deriveEmail: DeriveGen[Email] =
  DeriveGen.instance(
    Gen.alphaNumericStringBounded(1, 8).map(name => new Email(name + "@example.com"))
  )

final case class Account(id: Long, email: Email)

val genAccount: Gen[Any, Account] = DeriveGen[Account]
```

### Union Types in Scala 3

On Scala 3, `DeriveGen.unionType` derives the instance of a union type. We pass the union as a type alias, and every member type needs an instance. Each value comes from one member type, picked with the same probability:

```scala
// Scala 3 only
import zio.test._
import zio.test.magnolia.DeriveGen

type StringOrInt = String | Int

given DeriveGen[StringOrInt] = DeriveGen.unionType[StringOrInt]

val genStringOrInt: Gen[Any, StringOrInt] = DeriveGen[StringOrInt]
```

On Scala 3, the module has no instances for `BigInt`, `java.math.BigInteger` and `java.math.BigDecimal`.

## Generators for Refined Types

The `zio-test-refined` module, for the JVM and Scala.js, has generators for the types of the [refined](https://github.com/fthomas/refined) library. We add it next to `zio-test-magnolia`, which it builds on:

```scala
libraryDependencies += "dev.zio" %% "zio-test-refined" % "@VERSION@" % Test
```

Its instances come in two families, each split into objects that we import from:

| Import                         | Covers                                                                                                                                      |
| ------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------- |
| `zio.test.refined.types.all._` | The type aliases of `eu.timepit.refined.types`, such as `PosInt`, `NonEmptyString`, `PortNumber` and `HexString`                            |
| `zio.test.refined.all._`       | Refined predicates applied to a base type, such as `Int Refined Greater[10]`, `String Refined StartsWith[S]` and `List[A] Refined NonEmpty` |

Instead of `all`, each family has one object per group, such as `zio.test.refined.types.numeric` or `zio.test.refined.collection`. The groups are char, digit, net, numeric, string and time under `zio.test.refined.types`, and boolean, char, collection, generic, numeric and string under `zio.test.refined`. Every type has a plain generator, such as `posIntGen` or `nonEmptyStringGen`, and an implicit `DeriveGen` instance, so the case classes that contain refined fields derive their generators:

```scala mdoc:compile-only
import eu.timepit.refined.types.numeric.PosInt
import eu.timepit.refined.types.string.NonEmptyString
import zio.test.{test, _}
import zio.test.magnolia.DeriveGen
import zio.test.refined.types.all._

final case class Order(quantity: PosInt, note: NonEmptyString)

val genOrder: Gen[Any, Order] = DeriveGen[Order]

test("quantities are positive") {
  check(posIntGen)(n => assertTrue(n.value > 0))
}
```

The generators for `Greater[N]` on whole numbers draw from `N` up to the largest value, both inclusive, so they can produce `N` itself, which does not satisfy `Greater[N]`. On Scala 3, implicit search does not find the instances for a literal bound such as `Int Refined Greater[10]`; call the generator, such as `intGreaterThanGen[10]`, directly there.
