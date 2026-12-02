---
id: non-deterministic-test-data
title: "Non-deterministic Test Data"
---

The random process of the `TestRandom` is said to be deterministic since, with the initial seed, we can generate a sequence of predictable numbers. So with the same initial seed, it will generate the same sequence of numbers.

By default, the initial seed of the `TestRandom` is fixed. In addition, the `repeat` test aspect, like `nonFlaky`, restores the state of the test services, including the `TestRandom`, after each run. So repeating a generator more and more results in the same sequence:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

test("pseudo-random number generator with fixed initial seed") {
  check(Gen.int(0, 100)) { n =>
    ZIO.attempt(n).debug.map(_ => assertTrue(true))
  }
} @@
  samples(5) @@
  after(Console.printLine("----").orDie) @@
  repeat(Schedule.recurs(1))
```

Regardless of how many times we repeat this test, the output would be the same. The annotation `repeated: 2` is the count that `repeat` reports for a schedule with one repeat (`Schedule.recurs(1)`):

```
99
51
81
48
51
----
99
51
81
48
51
----
+ pseudo-random number generator with fixed initial seed - repeated: 2
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 696 ms
```

The `nondeterministic` test aspect, will change the seed of the pseudo-random generator before each test repetition:

```scala mdoc:compile-only
import zio._
import zio.test.{ test, _ }
import zio.test.TestAspect._

test("pseudo-random number generator with random initial seed on each repetition") {
  check(Gen.int(0, 100)) { n =>
    ZIO.attempt(n).debug.map(_ => assertTrue(true))
  }
} @@
  nondeterministic @@
  samples(5) @@
  after(Console.printLine("----").orDie) @@
  repeat(Schedule.recurs(1))
```

Here is an example output. The numbers differ on every run of the spec, and the two repetitions draw different sequences:

```
6
16
0
5
94
----
48
10
46
60
0
----
+ pseudo-random number generator with random initial seed on each repetition - repeated: 2
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 952 ms
```

## Fixing the Seed

The `setSeed` test aspect sets the seed of the `TestRandom` to a given value before each test. Tests that use the same seed draw the same sequence of numbers:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.TestAspect._

test("a test with a chosen seed") {
  check(Gen.int(0, 100)) { n =>
    ZIO.debug(n).as(assertTrue(true))
  }
} @@ setSeed(42L) @@ samples(3)
```

Every run of this test prints the same three numbers:

```
15
59
4
+ a test with a chosen seed
1 tests passed. 0 tests failed. 0 tests ignored.
```
