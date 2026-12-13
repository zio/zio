# TestRandom

> Supports deterministic testing of randomness using seed-based generation or predefined value feeding for reproducible property-based test scenarios.

When working with randomness, testing might be hard because the inputs to the tested function change on every invocation. So our code behaves in a non-deterministic way.

Precisely because of this reason `ZIO` exposes `TestRandom` module which allows for fully deterministic testing of code that deals with Randomness. `TestRandom` can operate in two modes based on the needed use-case. It can generate a sequence of pseudo-random values using an initial seed with series of internal state transition or by feeding predefined random values.

## Initial Seed with Series of Internal State Transition

In the first mode, the `TestRandom` is a seeded pseudo-random number generator. It keeps its seed in a `Ref`, and each call such as `nextInt` describes a state transition that advances the seed, so these transitions are composed together through methods like `flatMap`. For most methods, such as `nextInt`, `nextLong`, `nextDouble` and `nextBoolean`, it returns the same values as a `scala.util.Random` that is created with the same seed. The exceptions are `nextLongBounded` and `nextLongBetween`, which return different values, and `nextGaussian`, which can differ in the last digit.

The random seed can be set using `setSeed` and `TestRandom` is guaranteed to return the same sequence of values for any given seed. This is useful for deterministically generating a sequence of pseudo-random values, and the generators of the property based testing functionality in ZIO Test draw their samples from it:

```scala
import zio._
import zio.test.{test, _}
import zio.test.Assertion._

test("Use setSeed to generate stable values") {
  for {
    _ <- TestRandom.setSeed(27)
    r1 <- Random.nextLong
    r2 <- Random.nextLong
    r3 <- Random.nextLong
  } yield
    assertTrue(
      List(r1, r2, r3) == List[Long](
        -4947896108136290151L,
        -5264020926839611059L,
        -9135922664019402287L
      )
    )
}
// res0: Spec[Any, Nothing] = Spec(
//   caseValue = LabeledCase(
//     label = "Use setSeed to generate stable values",
//     spec = Spec(
//       caseValue = TestCase(
//         test = FlatMap(
//           trace = "repl.MdocSession.MdocApp.res0(random.md:17)",
//           first = Stateful(
//             trace = "repl.MdocSession.MdocApp.res0(random.md:17)",
//             onState = zio.Promise$$$Lambda$20873/0x000077e8c3272888@22c7271a
//           ),
//           successK = zio.test.package$ZTest$$$Lambda$20874/0x000077e8c3273048@67c5ad26
//         ),
//         annotations = Map(zio.test.TestAnnotation@b4aaf9ee -> List(SourceLocation(random.md,17)))
//       )
//     )
//   )
// )
```

The three values in the example above are the same values that a `scala.util.Random` created with `new scala.util.Random(27)` returns from three calls to `nextLong()`.

### Reading and Setting the Seed

`TestRandom.getSeed` returns the current seed, which changes each time a pseudo-random value is generated. `TestRandom.setSeed` sets the seed to the lower 48 bits of the given value and leaves the buffers of fed values unchanged. Passing the seed that `getSeed` returned back to `setSeed` continues the same sequence of values:

```scala
import zio._
import zio.test._

for {
  _      <- TestRandom.setSeed(42)
  _      <- Random.nextInt
  seed   <- TestRandom.getSeed
  second <- Random.nextInt
  _      <- TestRandom.setSeed(seed)
  again  <- Random.nextInt
} yield assertTrue(second == again)
```

The one exception is `nextGaussian`: it generates its values in pairs and keeps the second one for the next call, and `setSeed` drops that value.

## Feeding Predefined Random Values

In the second mode, `TestRandom` maintains an internal buffer of values that can be _fed_ with methods such as `feedInts` and then when random values of that type are generated they will first be taken from the buffer. This is useful for verifying that functions produce the expected output for a given sequence of _random_ inputs.

`TestRandom` will automatically take values from the buffer if a value of the appropriate type is available and otherwise generate a pseudo-random value, so there is nothing we need to do to switch between the two modes. Just generate random values as we normally would to get pseudo-random values, or feed in values of our own to get those values back.

```scala
import zio._
import zio.test.{test, _}
import zio.test.Assertion._

test("One can provide its own list of ints") {
  for {
    _ <- TestRandom.feedInts(1, 9, 2, 8, 3, 7, 4, 6, 5)
    r1 <- Random.nextInt
    r2 <- Random.nextInt
    r3 <- Random.nextInt
    r4 <- Random.nextInt
    r5 <- Random.nextInt
    r6 <- Random.nextInt
    r7 <- Random.nextInt
    r8 <- Random.nextInt
    r9 <- Random.nextInt
  } yield assertTrue(
    List(1, 9, 2, 8, 3, 7, 4, 6, 5) == List(r1, r2, r3, r4, r5, r6, r7, r8, r9)
  )
}
```

We can also use methods like `clearInts` to clear the buffer of values of a given type, so we can fill the buffer with new values or go back to pseudo-random number generation.

## Feed and Clear Methods

`TestRandom` has a buffer for each type of random value. Each `feed*` method puts values at the front of the buffer of its type, and the methods that generate values of that type take them from the buffer in order, before they generate pseudo-random values. The `clear*` method empties the buffer:

| Type      | Feed                                | Clear           | Methods that take the values                                                                                    |
|-----------|-------------------------------------|-----------------|-----------------------------------------------------------------------------------------------------------------|
| `Boolean` | `feedBooleans(booleans: Boolean*)`  | `clearBooleans` | `nextBoolean`                                                                                                   |
| `Byte`    | `feedBytes(bytes: Chunk[Byte]*)`    | `clearBytes`    | `nextBytes(n)` takes up to `n` bytes from the buffer and generates the rest                                     |
| `Char`    | `feedChars(chars: Char*)`           | `clearChars`    | `nextPrintableChar`                                                                                             |
| `Double`  | `feedDoubles(doubles: Double*)`     | `clearDoubles`  | `nextDouble`, `nextDoubleBetween`, `nextGaussian`                                                               |
| `Float`   | `feedFloats(floats: Float*)`        | `clearFloats`   | `nextFloat`, `nextFloatBetween`                                                                                 |
| `Int`     | `feedInts(ints: Int*)`              | `clearInts`     | `nextInt`, `nextIntBounded`, `nextIntBetween`                                                                   |
| `Long`    | `feedLongs(longs: Long*)`           | `clearLongs`    | `nextLong`, `nextLongBounded`, `nextLongBetween`, and `nextUUID` when the buffer of UUIDs is empty (two longs)  |
| `String`  | `feedStrings(strings: String*)`     | `clearStrings`  | `nextString`                                                                                                    |
| `UUID`    | `feedUUIDs(UUIDs: UUID*)`           | `clearUUIDs`    | `nextUUID`                                                                                                      |

Feeding values to a buffer that already has some puts the new values before them. For example, after `feedInts(1)` and then `feedInts(2)`, the next call of `nextInt` returns `2`.

### Fed Values Are Returned Unchanged

`TestRandom` returns a fed value as it is, even if it is outside the range that the method asks for. For example, `nextIntBounded(5)` returns a fed `100`, and `nextString(10)` returns a fed string of any length. Taking a fed value does not advance the seed:

```scala
import zio._
import zio.test._

for {
  _ <- TestRandom.feedInts(100, -1)
  a <- Random.nextIntBounded(5)
  b <- Random.nextIntBetween(10, 20)
} yield assertTrue(a == 100, b == -1)
```

### Shuffle

`Random.shuffle` returns the elements of a collection in a pseudo-random order that is drawn from the seed. It does not read the buffer of integers, so feeding integers does not change its result:

```scala
import zio._
import zio.test._

for {
  _     <- TestRandom.setSeed(42)
  plain <- Random.shuffle(List(1, 2, 3, 4, 5))
  _     <- TestRandom.setSeed(42)
  _     <- TestRandom.feedInts(0, 0, 0, 0)
  fed   <- Random.shuffle(List(1, 2, 3, 4, 5))
} yield assertTrue(plain == fed)
```

## Layers

The `testEnvironment` layer builds a `TestRandom` from `TestRandom.DefaultData`, so every test starts from the same seed and with empty buffers, and installs it as the default `Random` service. To build one on its own, we can use these layers:

- `TestRandom.deterministic` builds a `TestRandom` from `TestRandom.DefaultData`, so it generates the same values on every run.
- `TestRandom.random` builds a `TestRandom` and sets its seed to the `nanoTime` of the `Clock` in its input, so each run generates different values. It needs a `Clock`.
- `TestRandom.make(data)` builds a `TestRandom` from a `TestRandom.Data(seed1, seed2)` of our choice, where the two integers are the upper and the lower half of the seed.
- `TestRandom.any` passes on the `TestRandom` that its input environment already has.

`TestRandom.save` returns an effect that restores the seed and the buffers to their state at the save. The [`TestAspect.restoreTestRandom`](../aspects/restoring-state-of-test-services.md) aspect is built on this operation.

The accessors on the `TestRandom` object, such as `TestRandom.feedInts` and `TestRandom.setSeed`, use the `TestRandom` of the current fiber. Outside a test, where `Random` is the live service, they die with a `java.lang.Error` that says the `TestRandom` could not be found.
