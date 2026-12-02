---
id: "random"
title: "TestRandom"
description: "Supports deterministic testing of randomness using seed-based generation or predefined value feeding for reproducible property-based test scenarios."
keywords:
  - "TestRandom Service"
  - "Deterministic Testing"
  - "Seed-based Generation"
  - "Property Testing"
  - "Random Value Feeding"
  - "Reproducible Tests"
---

When working with randomness, testing might be hard because the inputs to the tested function change on every invocation. So our code behaves in a non-deterministic way.

Precisely because of this reason `ZIO` exposes `TestRandom` module which allows for fully deterministic testing of code that deals with Randomness. `TestRandom` can operate in two modes based on the needed use-case. It can generate a sequence of pseudo-random values using an initial seed with series of internal state transition or by feeding predefined random values.

## Initial Seed with Series of Internal State Transition

In the first mode, the `TestRandom` is a seeded pseudo-random number generator. It keeps its seed in a `Ref`, and each call such as `nextInt` describes a state transition that advances the seed, so these transitions are composed together through methods like `flatMap`. For most methods, such as `nextInt`, `nextLong`, `nextDouble` and `nextBoolean`, it returns the same values as a `scala.util.Random` that is created with the same seed. The exceptions are `nextLongBounded` and `nextLongBetween`, which return different values, and `nextGaussian`, which can differ in the last digit.

The random seed can be set using `setSeed` and `TestRandom` is guaranteed to return the same sequence of values for any given seed. This is useful for deterministically generating a sequence of pseudo-random values, and the generators of the property based testing functionality in ZIO Test draw their samples from it:

```scala mdoc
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
```

The three values in the example above are the same values that a `scala.util.Random` created with `new scala.util.Random(27)` returns from three calls to `nextLong()`.

## Feeding Predefined Random Values

In the second mode, `TestRandom` maintains an internal buffer of values that can be _fed_ with methods such as `feedInts` and then when random values of that type are generated they will first be taken from the buffer. This is useful for verifying that functions produce the expected output for a given sequence of _random_ inputs.

`TestRandom` will automatically take values from the buffer if a value of the appropriate type is available and otherwise generate a pseudo-random value, so there is nothing we need to do to switch between the two modes. Just generate random values as we normally would to get pseudo-random values, or feed in values of our own to get those values back.

```scala mdoc:compile-only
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
