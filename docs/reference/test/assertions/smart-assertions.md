---
id: smart-assertions
title: "Smart Assertions"
description: "Smart Assertions enable simple assertions for ordinary values and ZIO effects using the assertTrue macro function with operators and nested value support."
keywords:
  - "Smart Assertions"
  - "assertTrue Macro"
  - "Assertion Operators"
  - "Nested Value Testing"
  - "Custom Assertions"
  - "ZIO Effects"
---

The smart assertion is a simple way to assert both _ordinary values_ and _ZIO effects_. It uses the `assertTrue` function, which uses macro under the hood.

## Asserting Ordinary Values

In the following example, we assert simple ordinary values using the `assertTrue` method:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("sum"){
  assertTrue(1 + 1 == 2)
}
```

We can assert multiple assertions inside a single `assertTrue`:

```scala mdoc:compile-only
import zio.test._

test("multiple assertions"){
  assertTrue(
    true,
    1 + 1 == 2,
    Some(1 + 1) == Some(2)
  )
}
```

## Asserting ZIO effects

The `assertTrue` method can also be used to assert [ZIO effects](../../core/zio/zio.md):

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("updating ref") {
  for {
    r <- Ref.make(0)
    _ <- r.update(_ + 1)
    v <- r.get
  } yield assertTrue(v == 1)
}
```

Using `assertTrue` with for-comprehension style, we can think of testing as these three steps:

1. **Set up the test** — In this section we should setup the system under test (e.g. `Ref.make(0)`).
2. **Running the test** — Then we run the test scenario according to the test specification. (e.g `ref.update(_ + 1)`)
3. **Making assertions about the test** - Finally, we should assert the result with the right expectations (e.g. `assertTrue(v == 1)`)

## Assertion Operators

Each `assertTrue` returns a `TestResult`, so they have the same operators as `TestResult`. Here are some of the useful operators:

1. **`&&`** - This is the logical and operator to make sure that both assertions are true:

```scala mdoc:compile-only
import zio.test._

test("&&") {
  check(Gen.int <*> Gen.int) { case (x: Int, y: Int) =>
    assertTrue(x + y == y + x) && assertTrue(x * y == y * x)
  }
}
```

2. **`||`** - This is the logical or operator to make sure that at least one of the assertions is true. When the left assertion is true, the right one is not evaluated:

```scala mdoc:compile-only
import zio.test._

suite("||")(
  test("false || true") {
    assertTrue(false) || assertTrue(true) // this will pass
  },
  test("true || false") {
    assertTrue(true) || assertTrue(false) // this will pass
  },
  test("true || true") {
    assertTrue(true) || assertTrue(true) // this will pass
  },
  test("false || false") {
    assertTrue(false) || assertTrue(false) // this will fail
  },
)
```

3. **`!`** - This is the logical not operator to negate the assertion:

```scala mdoc:compile-only
import zio.test._

suite("unary !") (
    test("negate true") {
        !assertTrue(true) // this will fail
    },
    test("negate false") {
        !assertTrue(false) // this will pass
    }
)
```

4. **implies** - This is the logical implies operator to make sure that the first assertion implies the second assertion. It is equivalent to `!p || q` which is a conditional statement of the form "if p, then q" where p and q are propositions. The `==>` operator is an alias for `implies`.

```scala mdoc:compile-only
import zio.test._

suite("implies") (
  test("true implies true")(
    assertTrue(true) implies assertTrue(true) // this will pass
  ),
  test("true implies false")(
    assertTrue(true) implies assertTrue(false) // this will fail
  ),
  test("false implies true")(
    assertTrue(false) implies assertTrue(true) // this will pass
  ),
  test("false implies false")(
    assertTrue(false) implies assertTrue(false) // this will pass
  ),
)
```

The `implies` assertion is true if either the p is false or when both p and q are true:

| P     | Q     | P implies Q |
|-------|-------|-------------|
| true  | true  | true        |
| true  | false | false       |
| false | true  | true        |
| false | false | true        |

5. **iff** - This is the logical iff operator to make sure that the first assertion is true if and only if the second assertion is true. It is equivalent to `(p implies q) && (q implies p)`. The `<==>` operator is an alias for `iff`.

```scala mdoc:compile-only
import zio.test._

suite("iff") (
  test("true iff true")(
    assertTrue(true) iff assertTrue(true) // this will pass
  ),
  test("true iff false")(
    assertTrue(true) iff assertTrue(false) // this will fail
  ),
  test("false iff true")(
    assertTrue(false) iff assertTrue(true) // this will fail
  ),
  test("false iff false")(
    assertTrue(false) iff assertTrue(false) // this will pass
  )
)
```

Here is the truth table for the iff operator:

| P     | Q     | P iff Q |
|-------|-------|---------|
| true  | true  | true    |
| true  | false | false   |
| false | true  | false   |
| false | false | true    |

6. **`??`** - We can add a custom message to the assertion using the `??` operator. This will be useful when assertion fails, and we want to provide more information about the failure:

```scala mdoc:compile-only
import zio.test._

assertTrue(1 + 1 == 3) ?? "1 + 1 should be equal to 2"
```

The `label` method does the same as `??`, so `assertTrue(1 + 1 == 3).label("1 + 1 should be equal to 2")` is equivalent. The label becomes part of the failure report, and it does not change whether the result succeeds. A `TestResult` also has the `isSuccess` and `isFailure` methods, which return a `Boolean`.

### Combining Several Results

To combine more than two results, we can use `TestResult.allSuccesses`, which succeeds when all of the results succeed, and `TestResult.anySuccesses`, which succeeds when at least one succeeds. Both accept either several `TestResult` arguments or an `Iterable` of them. For an empty `Iterable`, `allSuccesses` succeeds and `anySuccesses` fails:

```scala mdoc:compile-only
import zio.test._

test("all of them") {
  TestResult.allSuccesses(
    assertTrue(1 + 1 == 2),
    assertTrue("a" + "b" == "ab"),
    assertTrue(2 * 2 == 4)
  )
}

test("at least one of them") {
  TestResult.anySuccesses(
    assertTrue(1 + 1 == 3),
    assertTrue(2 * 2 == 4)
  )
}
```

When the test body is an effect, we can combine two effects that produce a `TestResult` with the `&&` and `||` operators of `ZIO`. They run the first effect, then the second one, even when the first result already decides the outcome, and combine the two results with the logical operator:

```scala mdoc:compile-only
import zio.{UIO, ZIO}
import zio.test._

test("both checks hold") {
  val first: UIO[TestResult]  = ZIO.succeed(assertTrue(1 + 1 == 2))
  val second: UIO[TestResult] = ZIO.succeed(assertTrue("a" + "b" == "ab"))
  first && second
}
```

A `TestResult` can also be used as a step of a for-comprehension over `ZIO`, because `TestResult.liftTestResultToZIO` converts it to an effect. A successful result lets the for-comprehension go on. A failing result stops the effect: the test reports it as an assertion failure, and the later steps do not run:

```scala mdoc:compile-only
import zio.ZIO
import zio.test._

test("results as steps") {
  for {
    n <- ZIO.succeed(4)
    _ <- assertTrue(n > 0) // the test stops here when this fails
  } yield assertTrue(n % 2 == 0) && assertTrue(n < 10)
}
```

## Asserting Nested Values

There are several operators designed specifically for use within the `assertTrue` macro, enhancing the ease and readability of assertions. These operators, intended exclusively for the `assertTrue` macro, leverage the `TestLens[A]` type, a marker type that lets us write extension methods which look into a value of type `A`.

We use the `is` extension method inside the `assertTrue` macro to convert the given value to a `TestLens`. Now no matter how deeply nested the value is, we can access the underlying values using extension method defined for `TestLens` values.

:::caution
The `is` method and the `TestLens` extension methods exist only for the `assertTrue` macro, which rewrites them while compiling. Calling `is` anywhere else, for example in a plain `val` outside `assertTrue`, throws an exception saying that the method can only be called inside of `assertTrue`.
:::

### Testing Optional Values

There are two operators for testing optional values:

1. **`TestLens#some`** - This operator is used to peek into the `Some` value:

```scala mdoc:compile-only
import zio.test._

test("optional value is some(42)") {
  val sut: Option[Int] = Some(40 + 2)
  assertTrue(sut.is(_.some) == 42)
}
```

2. **`TestLens#anything`** - This operator returns `true` as long as the steps before it succeeded, whatever the value is. Used alone, `sut.is(_.anything)` always passes, even for `None`. To assert that the value is a `Some`, put `anything` after `some`. If the value is `None`, the `some` step fails and so does the assertion:

```scala mdoc:compile-only
import zio.test._

test("optional value is some") {
  val sut: Option[Int] = Some(42)
  assertTrue(sut.is(_.some.anything))
}
```

### Testing Either Values

1. **`TestLens#right`** - This operator is used to peek into the `Right` value:

```scala mdoc:compile-only
import zio.test._

test("TestLens#right") {
  val sut: Either[Error, Int] = Right(40 + 2)
  assertTrue(sut.is(_.right) == 42)
}
```

2. **`TestLens#left`** - This operator is used to peek into the `Left` value:

```scala mdoc:compile-only
import zio.test._

case class Error(errorMessage: String)

test("TestLens#left") {
  val sut: Either[Error, Int] = Left(Error("Boom!"))
  assertTrue(sut.is(_.left).errorMessage == "Boom!")
}
```

3. **`TestLens#anything`** - As with `Option`, `anything` alone always passes. To assert that the value is a `Right`, use `_.right.anything`, which fails for a `Left`:

```scala mdoc:compile-only
import zio.test._

test("TestLens#anything") {
  val sut: Either[Error, Int] = Right(42)
  assertTrue(sut.is(_.right.anything))
}
```

### Testing Try Values

There are two operators for testing `scala.util.Try` values. `TestLens#success` peeks into the `Success` value, and `TestLens#failure` peeks into the `Throwable` of a `Failure`. Each one fails the assertion if the `Try` is the other case:

```scala mdoc:compile-only
import scala.util.{Failure, Success, Try}
import zio.test._

test("Try lenses") {
  val ok: Try[Int]  = Success(42)
  val bad: Try[Int] = Failure(new RuntimeException("Boom!"))
  assertTrue(
    ok.is(_.success) == 42,
    bad.is(_.failure).getMessage == "Boom!"
  )
}
```

### Testing Exit Values

1. **`TestLens#success`** - This operator transforms the [`Exit`](../../core/exit.md) value to its success type `A` if it is a `Exit.Success`, otherwise it will fail. So this can be used for asserting the success value of the `Exit`:

```scala mdoc:compile-only
import zio.Exit
import zio.test._

test("TestLens#success") {
  val sut: Exit[Error, Int] = Exit.succeed(42)
  assertTrue(sut.is(_.success) == 42)
}
```

2. **`TestLens#failure`** - This operator transforms the `Exit` value to the error of type `E` of the first `Fail` in its cause. If the exit is a success, or a failure whose cause holds only defects or interruptions, the assertion fails. So this can be used for asserting the typed error of the `Exit`:

```scala mdoc:compile-only
import zio.Exit
import zio.test._

case class Error(errorMessage: String)

test("TestLens#failure") {
  val sut: Exit[Error, Int] = Exit.fail(Error("Boom!"))
  assertTrue(sut.is(_.failure).errorMessage == "Boom!")
}
```

3. **`TestLens#die`** - This operator transforms the `Exit` value to the `Throwable` of the first defect (`Cause.Die`) in its cause. If the exit holds no defect, the assertion fails. So this can be used for asserting the defect of the `Exit`:

```scala mdoc:compile-only
import zio.Exit
import zio.test._

test("TestLens#die") {
  val sut: Exit[Error, Int] = Exit.die(new RuntimeException("Boom!"))
  assertTrue(sut.is(_.die).getMessage == "Boom!")
}
```

4. **`TestLens#cause`** - This operator transforms the `Exit` value to its underlying [`Cause`](../../core/cause.md) value if it is an `Exit.Failure`, otherwise (for an `Exit.Success`) it will fail. So this can be used for asserting the cause of the `Exit`. We give the `Exit` an explicit type, so that the compiler knows both its error and its success type:

```scala mdoc:compile-only
import zio.{Cause, Exit}
import zio.test._

test("TestLens#cause") {
  val exit: Exit[String, Int] = Exit.failCause(Cause.fail("Boom!"))
  assertTrue(exit.is(_.cause) == Cause.fail("Boom!"))
}
```

5. **`TestLens#interrupted`** - This operator succeeds with `true` if the `Exit` is a failure whose cause contains an interruption, otherwise the assertion fails. So this can be used for asserting that an effect was interrupted:

```scala mdoc:compile-only
import zio.{durationInt, ZIO}
import zio.test._

test("TestLens#interrupted") {
  for {
    exit <- ZIO.sleep(5.seconds).fork.flatMap(_.interrupt)
  } yield assertTrue(exit.is(_.interrupted))
}
```

### Testing Cause Values

A [`Cause`](../../core/cause.md) has three lenses. `TestLens#failure` gives the error of the first `Fail`, `TestLens#die` gives the `Throwable` of the first `Die`, and `TestLens#interrupted` succeeds with `true` if the cause contains an interruption. As with the lenses of `Exit`, the assertion fails when the cause holds no such case:

```scala mdoc:compile-only
import zio.{Cause, FiberId}
import zio.test._

test("Cause lenses") {
  val failure: Cause[String]     = Cause.fail("Boom!")
  val defect: Cause[String]      = Cause.die(new RuntimeException("Oops"))
  val interrupted: Cause[String] = Cause.interrupt(FiberId.None)
  assertTrue(
    failure.is(_.failure) == "Boom!",
    defect.is(_.die).getMessage == "Oops",
    interrupted.is(_.interrupted)
  )
}
```

### Testing Subtypes

`TestLens#subtype` transforms a value to the given subtype if it is an instance of it, and fails the assertion otherwise. It works for a value of any type, for example a case of a sealed trait:

```scala mdoc:compile-only
import zio.test._

sealed trait CustomError
case class Explosion(blastRadius: Int) extends CustomError
case class Melting(degrees: Double)    extends CustomError

test("TestLens#subtype") {
  val error: CustomError = Melting(100)
  assertTrue(error.is(_.subtype[Melting]).degrees > 10)
}
```

The `TestLens#anything` operator also works on a value of any type. It returns `true` as long as the steps before it succeeded, so `value.is(_.right.some.anything)` asserts that the value is a `Right` that holds a `Some`.

## Pattern Matching

A `match` on an ordinary value works inside `assertTrue`, and the assertion passes when the matching case returns `true`. The macro does not look inside a `match`, so `is` cannot be used anywhere in it: not on the value that we match on, not in a guard, and not in the body of a case. There, it throws a `SmartAssertionExtensionError`, which says that the method can only be called inside of `assertTrue`. Compare the value, or use `TestLens#subtype` or a [custom assertion](#custom-assertions):

```scala mdoc:compile-only
import zio.test._

sealed trait Failure
case object NotFound extends Failure
case object Timeout  extends Failure

test("pattern matching") {
  val result: Either[Failure, String] = Left(NotFound)
  assertTrue(
    // Not supported: result.is(_.left) match { case NotFound => true; case Timeout => false }
    result.is(_.left) == NotFound,
    result match {
      case Left(NotFound) => true
      case _              => false
    }
  )
}
```

## Deeply Nested Values

Sometimes we need to test values with more than one level of nesting. There is no difference in the way we test nested values:

```scala mdoc:compile-only
import zio.test._

test("assertion of multiple nested values (TestLens#right.some)") {
  val sut: Either[Error, Option[Int]] = Right(Some(40 + 2))
  assertTrue(sut.is(_.right.some) == 42)
}
```

## Custom Assertions

Using `CustomAssertion` we can create our own custom assertions for use in `assertTrue`. We can define custom assertions using the `CustomAssertion.make` method. This method takes a function from the type `A` to `Either[String, B]`. The function is total: it has to return a result for every value of `A`. It returns `Right[B]` to continue the assertion with the value `B`, and `Left[String]` to make the assertion fail with the given message. When we write the function as a pattern-matching block, we end it with a catch-all case, as in the example below.

Here is an example of a custom assertion for a sealed trait and case classes:

```scala mdoc:compile-only
import zio.test._

// Define the sealed trait and case classes
sealed trait Book
case class Novel(pageCount: Int) extends Book
case class Comic(illustrations: Int) extends Book
case class Textbook(subject: String) extends Book

// Custom assertion for Book
val subject =
  CustomAssertion.make[Book] {
    case Textbook(subject) => Right(subject)
    case other => Left(s"Expected $other to be Textbook")
  }

// Usage
suite("custom assertions")(
  test("subject assertion") {
    val book: Option[Book] = Some(Textbook("Mathematics"))
    assertTrue(book.is(_.some.custom(subject)) == "Mathematics")
  }
)
```

In the above example, we define a custom assertion for the `Book` sealed trait. The custom assertion `subject` is defined to extract the `subject` from the `Textbook` case class. So then we can assert the `subject` of the `Textbook` case class.

## How the Arguments Are Evaluated

`assertTrue` checks every expression it receives, including the ones after a `false` expression. In the following test, both `check` calls run, and the test fails because of the first one:

```scala mdoc:compile-only
import zio.test._

test("every expression is evaluated") {
  def check(name: String, ok: Boolean): Boolean = {
    println(s"evaluated $name")
    ok
  }
  assertTrue(check("first", false), check("second", true))
}
```

The output shows `evaluated first` and then `evaluated second`, before the report of the failed assertion. If an expression throws an exception, the exception does not escape the test: `assertTrue` turns it into a failed result, which reports the exception. For example, `assertTrue(1 / zero == 1)`, where `zero` is `0`, fails with a `java.lang.ArithmeticException: / by zero`.

The `||` operator is different: as in plain Scala, its right side is not evaluated when its left side is true. So we can put a guard on the left side, and the right side runs only when it is safe:

```scala mdoc:compile-only
import zio.test._

test("the name is missing or short") {
  val name: String = null
  assertTrue(name == null || name.length < 10) // this will pass
}
```

The `&&` operator evaluates both of its sides, even when the left one is false, so that the report can show every failure. With `val name: String = null`, `assertTrue(name != null && name.length < 10)` fails and reports two problems: the `false` left side and the `NullPointerException` of the right side.

## More Examples

The `assertTrue` macro is designed to make it easy to write assertions in a more readable way. Most test cases can be written as when we're comparing ordinary values in Scala. However, we have a [`SmartAssertionSpec`](https://github.com/zio/zio/blob/series/2.x/test-tests/shared/src/test/scala/zio/test/SmartAssertionSpec.scala) which is a collection of examples to demonstrate the power of the `assertTrue` macro.

## See Also

- [Built-in Assertions](built-in-assertions.md) — Comprehensive reference guide to ZIO Test's built-in assertion functions organized by type for testing values and effects.
- [Classic Assertions](classic-assertions.md) — Traditional assertion methods using assert and assertZIO functions for composing assertions to test values and ZIO effects in ZIO Test.
