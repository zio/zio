---
id: zooming-in-on-nested-values
title: "Zooming In on Nested Values"
description: "Navigate into Option and Either values nested in ZIO effects using some, unsome, someOrFail, someOrElse, none, left, unleft, right, and unright, and wrap the error with asSomeError, asLeftError, and asRightError."
keywords:
  - "some"
  - "unsome"
  - "someOrFail"
  - "someOrElse"
  - "none"
  - "asSomeError"
  - "left"
  - "unleft"
  - "right"
  - "unright"
  - "asLeftError"
  - "asRightError"
  - "Option"
  - "Either"
  - "nested values"
---

## Option

We can extract a value from a Some using `ZIO#some` and then we can unsome it again using `ZIO#unsome`:

```scala
ZIO.attempt(Option("something")) // ZIO[Any, Throwable, Option[String]]
  .some                          // ZIO[Any, Option[Throwable], String]
  .unsome                        // ZIO[Any, Throwable, Option[String]]
```

When an empty `Option` has a meaning of its own, these operators unwrap the value and say what happens on `None`:

| Operator                    | On `Some(a)`       | On `None`                              |
| --------------------------- | ------------------ | -------------------------------------- |
| `ZIO#someOrFail(e)`         | Succeeds with `a`. | Fails with `e`.                        |
| `ZIO#someOrFailException`   | Succeeds with `a`. | Fails with a `NoSuchElementException`. |
| `ZIO#someOrElse(default)`   | Succeeds with `a`. | Succeeds with `default`.               |
| `ZIO#someOrElseZIO(effect)` | Succeeds with `a`. | Runs `effect`.                         |
| `ZIO#none`                  | Fails with `None`. | Succeeds with `()`.                    |

`ZIO#someOrFailException` needs an error type that `NoSuchElementException` fits into, such as `Throwable`. `ZIO#none` wraps an original failure `e` in `Some(e)`, so its error type is `Option[E]`, like that of `ZIO#some`.

In the following example, a user lookup that may find nothing is turned into an effect that fails, two that fall back to another user, and one that expects no user:

```scala mdoc:compile-only
import zio._

final case class User(name: String)

def findUser(id: Int): ZIO[Any, String, Option[User]] = ZIO.succeed(None)

val user: ZIO[Any, String, User] =
  findUser(1).someOrFail("user 1 not found")

val orGuest: ZIO[Any, String, User] =
  findUser(1).someOrElse(User("guest"))

val orFallback: ZIO[Any, String, User] =
  findUser(1).someOrElseZIO(findUser(2).someOrFail("no fallback user"))

val noUser: ZIO[Any, Option[String], Unit] =
  findUser(1).none
```

`ZIO#asSomeError` goes the other way: it wraps the error of an effect in `Some`, so that the effect fits next to the result of `ZIO#some` in the same `for` comprehension, and `ZIO#unsome` then turns the result back into an `Option`. The [`Option`](../../core/zio/zio.md#option) section of the `ZIO` page shows this pattern.

## Either

With `Either` ZIO values, we can zoom in or out on the left or right side of an `Either`, as well as we can do the inverse and zoom out:

```scala mdoc:compile-only
import zio._

val eitherEffect: ZIO[Any, Exception, Either[String, Int]] = ???

eitherEffect // ZIO[Any, Exception, Either[String, Int]]
  .left      // ZIO[Any, Either[Exception, Int], String]
  .unleft    // ZIO[Any, Exception, Either[String, Int]]

eitherEffect // ZIO[Any, Exception, Either[String, Int]]
  .right     // ZIO[Any, Either[String, Exception], Int]
  .unright   // ZIO[Any, Exception, Either[String, Int]]
```

`ZIO#asLeftError` and `ZIO#asRightError` wrap the error of an effect in `Left` or `Right`, so that the effect fits next to the result of `ZIO#left` or `ZIO#right`, in the same way as `ZIO#asSomeError` does for `ZIO#some`:

```scala mdoc:compile-only
import zio._

val eitherEffect: ZIO[Any, Exception, Either[String, Int]] = ???
val other: ZIO[Any, Exception, Int]                       = ???

eitherEffect.left *> other.asLeftError   // ZIO[Any, Either[Exception, Int], Int]
eitherEffect.right *> other.asRightError // ZIO[Any, Either[String, Exception], Int]
```

