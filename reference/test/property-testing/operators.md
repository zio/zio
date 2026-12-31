# Operators

> ```scala
> import zio._
> import zio.test._
> ```

```scala
import zio._
import zio.test._
```

Generators are composed with operators, much like collections or effects. Every operator returns a new generator, so we can chain them. This page describes the operators of `Gen` in four groups: combining generators, transforming and filtering their values, concatenating generators, and controlling shrinking and size. The examples show a sample output; the values of a random generator change from run to run.

## Combining Generators

`Gen#zipWith` — Composes this generator with the specified generator to create a cartesian product of elements with the specified function:

```scala
Gen.elements("a", "b", "c").zipWith(Gen.elements("1", "2", "3"))(_ + _)
  .runCollectN(5)
```

`Gen#zip` — Composes this generator with the specified generator to create a cartesian product of elements.

```scala
Gen.elements("a", "b", "c").zip(Gen.elements("1", "2", "3"))
  .runCollectN(5)
(Gen.elements("a", "b", "c") <*> Gen.elements("1", "2", "3"))
  .runCollectN(5)
  
// Sample Output: List((a,3), (a,3), (c,3), (b,3), (c,2))
```

## Transforming and Filtering Values

`Gen#collect` — Maps the values produced by this generator with the specified partial function, discarding any values the partial function is not defined at:

```scala
Gen.int(-10, +10)
  .collect { case n if n % 2 == 0 => n }
  .runCollectN(5)
  .debug
```

`Gen#filter` — Filters the values produced by this generator, discarding any values that do not meet the specified predicate:

```scala
Gen.int(-10, +10).filter(_ % 2 == 0).runCollectN(5)
```

Using `filter` can reduce test performance, especially if many values must be discarded. It is recommended to use combinators such as `map` and `flatMap` to create generators of the desired values instead:

```scala
Gen.int(-5, 5).map(_ * 2).runCollectN(5)
```

The generator above produces the same even numbers, from `-10` to `10`, as the `filter` example, without discarding any value.

`Gen#filterNot` — The opposite of `filter`: it discards the values that meet the specified predicate:

```scala
Gen.int(-10, 10).filterNot(_ % 2 == 0).runCollectN(5)
```

`Gen#filterZIO` — Filters the values with an effectful predicate, which cannot fail:

```scala
Gen.int(-10, 10).filterZIO(n => ZIO.succeed(n > 0)).runCollectN(5)
```

`Gen#withFilter` — The same as `filter`. It lets us write a guard in a `for` comprehension:

```scala
val positives: Gen[Any, Int] =
  for {
    n <- Gen.int(-10, 10)
    if n > 0
  } yield n
```

`Gen#flatMap` — Uses each value of this generator to choose the next generator, so the second generator can depend on the first value. In this example, the first value is the length of the list:

```scala
val lists: Gen[Any, List[Int]] =
  Gen.int(1, 5).flatMap(n => Gen.listOfN(n)(Gen.int(0, 9)))
```

When a test fails, the shrinking process first tries to shrink the value of the outer generator and then the value of the inner generator.

`Gen#flatten` — Flattens a generator of generators into a generator of their values. It is `flatMap` with the identity function:

```scala
Gen.elements(Gen.const("a"), Gen.const("b")).flatten.runCollectN(5)
```

`Gen#mapZIO` — Maps the values of this generator with an effectful function, which cannot fail. The function is applied to the shrinks as well:

```scala
Gen.int(0, 10).mapZIO(n => ZIO.succeed(n * 10)).runCollectN(5)
```

## Concatenating Generators

`Gen#concat` and its alias `Gen#++` — Generate the values of this generator and then the values of the other generator. For two deterministic generators, the result is a deterministic generator of both sequences:

```scala
(Gen.fromIterable(List(1, 2, 3)) ++ Gen.fromIterable(List(10, 20))).runCollect
```

Two random generators give one value from each of them, as `Gen.int ++ Gen.int` generates two integers when we run it once. When `check` repeats a generator, it repeats the sequence:

```scala
Gen.fromIterable(List(1, 2, 3)).concat(Gen.fromIterable(List(10, 20))).runCollectN(7)
```

## Controlling Shrinking and Size

`Gen#noShrink` — Discards the shrinker of this generator, so a failing value is reported as it was generated. `Gen#reshrink` discards the shrinker and replaces it with a new one. See the [shrinking](shrinking.md) page for the details.

`Gen#resize` — Sets the size of the `Sized` service for this generator. The sized generators, such as `Gen.size`, `Gen.listOf` and `Gen.string`, read the size, which is 100 by default:

```scala
Gen.size.resize(42).runCollectN(3)
```
