---
id: index
title: "Introduction to ZIO Test Assertions"
description: "ZIO Test Assertions framework for composing assertions using logical operations and nested assertions to test values and effects."
keywords:
  - "Test Assertions"
  - "Assertion Composition"
  - "Logical Operations"
  - "Nested Assertions"
  - "Built-in Assertions"
  - "ZIO Effects"
---

Assertions are used to make sure that the assumptions on computations are exactly what we expect them to be. They are _executable checks_ for a property that must be true in our code. Also, they can be seen as a _specification of a program_ and facilitate understanding of programs.

An `Assertion[A]` is a statement that can be used to assert the predicate of type `A => Boolean`. It is a piece of code that checks whether a value of type `A` satisfies some condition. If the condition is satisfied, the assertion passes; otherwise, it fails. We can think of the `Assertion[A]` as a function from `A` to `Boolean`:

```scala
// Simplified: the implicit `sourceLocation` parameters are omitted.
final case class Assertion[-A](arrow: TestArrow[A, Boolean]) {
  def test(value: A): Boolean = ???
  def run(value: => A): TestResult = ???
}
```

`Assertion` has a companion object with lots of predefined assertions that can be used to test values of different types. For example, the `Assertion.equalTo` takes a value of type `A` and returns an assertion that checks whether the value is equal to the given value:

```scala mdoc:compile-only
import zio.test._
import zio.test.Assertion

def sut = 40 + 2
val assertion: Assertion[Int] = Assertion.equalTo(42)
assertion.test(sut) // true
```

:::note
Behind the scenes, the `Assertion` type uses a `TestArrow` type to represent the function from `A` to `Boolean`. For example, instead of using a predefined `equalTo` assertion, we can create our assertion directly from a `TestArrow`:

```scala mdoc:compile-only
import zio.test._

def sut = 40 + 2
val assertion: Assertion[Int] = Assertion(TestArrow.fromFunction(_ == 42))
assertion.test(sut) // true
```

Please note that the `TestArrow` is the fundamental building block of assertions specially the complex ones. Usually, as the end user, we do not require interacting with `TestArrow` directly. But it is good to know that it is there and how it works. We will see more about `TestArrow` in the note at the end of the [Composable Nested Assertions](#composable-nested-assertions) section.
:::


## Built-in Assertions

The companion object of `Assertion` provides a comprehensive set of predefined assertions that can be used to test values of different types. We have a separate page for introducing the [built-in assertions](built-in-assertions.md) in ZIO Test.

## Logical Operations

As a proposition, assertions compose using logical conjunction and disjunction and can be negated:

```scala mdoc:silent
import zio.test._

val greaterThanZero: Assertion[Int] = Assertion.isPositive
val lessThanFive   : Assertion[Int] = Assertion.isLessThan(5)
val equalTo10      : Assertion[Int] = Assertion.equalTo(10)

val assertion: Assertion[Int] = greaterThanZero && lessThanFive || !equalTo10
```

After composing them, we can run it on any expression:

```scala mdoc:compile-only
import zio._

val result: TestResult = assertion.run(10)
```

An `Assertion` has a few more methods that are useful when composing and debugging assertions:

- `negate` negates an assertion. It is the same as the `!` operator.
- `label` (or its alias `??`) attaches a message to an assertion. The message is part of the failure report, and it does not change whether the assertion passes.
- `render` returns a description of the assertion, built from the names and arguments of the assertions that were combined. The label does not appear in it.

```scala mdoc:compile-only
val notEqualTo10: Assertion[Int] = equalTo10.negate // the same as !equalTo10
val positive: Assertion[Int]     = greaterThanZero.label("the value must be positive")
val positive2: Assertion[Int]    = greaterThanZero ?? "the value must be positive"

println(assertion.render)
// ((isPositive && isLessThan(5)) || not(equalTo(10)))
```

## Composable Nested Assertions

Besides the logical operators, we can also combine assertions like the following to have assertions on more complex types like `Option[Int]`:

```scala mdoc:compile-only
val assertion: Assertion[Option[Int]] = Assertion.isSome(Assertion.equalTo(5))

test("optional value is some(5)") {
  assert(Some(1 + 4))(assertion)
}
```

This nested assertion will pass only if the given value is `Some(5)`.

We can also combine assertions on more complex types like `Either[Int, Option[Int]]`:

```scala mdoc:compile-only
import zio.test._
import zio.test.Assertion.{isRight, isSome, equalTo}

test("either value is right(Some(5))") {
  assert(Right(Some(1 + 4)))(isRight(isSome(equalTo(5))))
}
```

Here we're checking deeply nested values inside an `Either` and `Option`. Because `Assertion`s compose this is not a problem. All layers are being peeled off tested for the condition until the final value is reached.

Here the expression `Right(Some(1 + 4))` is of type `Either[Any, Option[Int]]` and our assertion `isRight(isSome(equalTo(5)))` is of type `Assertion[Either[Any, Option[Int]]]`

:::note
Under the hood, the above assertion uses the `>>>` operator of `TestArrow` to make the composition of two assertions sequentially:

```scala mdoc:invisible:reset

```

```scala mdoc:compile-only
import zio.test._
import zio.test.Assertion

def isRight[A]: TestArrow[Either[Any, A], A] =
  TestArrow.fromFunction(_.toOption.get)

def isSome[A]: TestArrow[Option[A], A] =
  TestArrow.fromFunction(_.get)

def equalTo[A, B](expected: B): TestArrow[B, Boolean] =
  TestArrow.fromFunction((actual: B) => actual == expected)

val assertion: Assertion[Either[Any, Option[Int]]] = {
  val arrow: TestArrow[Either[Any, Option[Int]], Boolean] =
    isRight >>>        // Either[Any, Option[Int]] => Option[Int]
      isSome[Int] >>>  // Option[Int] => Int
      equalTo(5)       // Int => Boolean
  Assertion(arrow)
}
```

By composing an arrow of `TestArrow[Either[Any, Option[Int]], Option[Int]]` and `TestArrow[Option[Int], Boolean]` and `TestArrow[Int, Boolean]` we can create an arrow of `TestArrow[Either[Any, Option[Int]], Boolean]`. Using this technique, we can compose more arrows to create more and more complex assertions.

We can see that `TestArrow` has the same analogy as [`ZLayer`](../../contextual/zlayer.md). We are dealing with generalization of functions and composition of functions in a pure and declarative fashion, which is called "arrow" in functional programming. In other words, with `TestArrow`, we have reified the concept of a function and its composition, which allows us to manipulate functions as first-class values.

One of the benefits of reification of assertions into "arrows" is that we can write macros to generate assertions from pure Scala code. This is how the smart assertions work in ZIO Test.
:::

## Testing using Assertions

We have two types of methods for writing test assertions:
1. **[Classic Assertions](classic-assertions.md)**— This one is the classic way of asserting ordinary values (`assert`) and ZIO effects (`assertZIO`) without using macros.
2. **[Smart Assertions](smart-assertions.md)**— This is a unified syntax for asserting both ordinary values and ZIO effects using the `assertTrue` macro.

## Assertions That Always Succeed or Fail

Sometimes a test has no value to check: it only needs to prove that the code reached a certain point, or that it never did. ZIO Test has three methods for these cases:

- `assertCompletes` is a `TestResult` that always succeeds. We use it as the result of a test that passes when the code before it finishes without a failure.
- `assertCompletesZIO` is the effectful version: a `UIO[TestResult]` that succeeds with a successful result.
- `assertNever(message)` is a `TestResult` that always fails, and the failure report shows the given message. We use it in a branch that the test should never reach.

```scala mdoc:compile-only
import zio.{Ref, ZIO}
import zio.test._

test("the program runs to the end") {
  for {
    ref <- Ref.make(0)
    _   <- ref.update(_ + 1)
  } yield assertCompletes
}

test("the effect completes") {
  ZIO.logInfo("done") *> assertCompletesZIO
}

test("the second case is never reached") {
  ZIO.succeed(42).flatMap {
    case 42    => assertCompletesZIO
    case other => ZIO.succeed(assertNever(s"unexpected value $other"))
  }
}
```

If the second test took the last branch, the report would show the message that we passed to `assertNever`. For example, with `ZIO.succeed(7)` instead of `ZIO.succeed(42)`, the report reads:

```bash
+ never
  - the second case is never reached
    ✗ true was not equal to false
    unexpected value 7
    <CODE>
    input = true
    at NeverSpec.scala:26
```

The output comes from a spec named `NeverSpec` with a suite named `never`.
