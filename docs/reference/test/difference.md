---
id: zio-test-diff
title: "zio.test.diff.Diff"
sidebar_label: "zio.test.diff.Diff"
---

```scala mdoc:invisible
import zio.test.diff.Diff
```

When asserting two things are the same it's sometimes difficult to see the difference. Luckily there is a `zio.test.diff.Diff` type-class. The purpose this type class is to output the difference between two things.

The `Diff` type class is used by the smart assertion `assertTrue(actual == expected)`. When such an assertion fails and a `Diff` instance is available for the compared type, the report shows the difference. The classic assertion `assert(actual)(equalTo(expected))` does not use `Diff`.

ZIO Test provides instances for `String`, `Option`, `Map`, `Set`, `List`, `Vector`, `Seq`, `Chunk`, `NonEmptyChunk`, `Array`, `ArrayBuffer` and `ListBuffer`. Primitive values like `Int` and `Double` are compared with `==` and show no diff, and a single-line string comparison where either string has fewer than 20 characters is reported without a diff.

## Derive for case classes and algebraic data types

To _derive_ a type-class for a case class or a algebraic data type you can include the module `zio-test-magnolia` if it's not included already. Which includes `DeriveDiff` and `DeriveGen` as well.

To make it work you need to import the `DeriveDiff` object/trait:

```scala mdoc:silent
import zio.test.magnolia.DeriveDiff._
```

On Scala 3, a field whose type has no `Diff` instance and is not a case class or sealed trait, for example `java.time.Instant`, needs one more import, which brings the fallback instance into scope:

```scala
import zio.test.magnolia.DeriveDiff._
import zio.test.magnolia.DeriveDiff.given

import java.time.Instant

final case class Pet(name: String, born: Instant)
final case class Person(name: String, age: Int, pet: Pet)
```

Without the `given` import, the same assertion on Scala 3 fails with the plain message `... was not equal to ...` instead of a diff. On Scala 2 such fields are compared with `==` automatically, so the first import is enough. Note that `Diff` is declared as `Diff[-A]` on Scala 3 and is invariant on Scala 2.

An example of a difference output inside a test may look like this

```
     ✗ There was a difference
        Expected
        Person(
          name = "Bibi",
          nickname = Some("""Bibbo
          The
          Bibber
          Bobber"""),
          age = 300,
          pet = Pet(
            name = "The Beautiful Destroyer",
            hasBone = false,
            favoriteFoods = List("Alpha", "This is a wonderful way to live and die", "Potato", "Brucee Lee", "Potato", "Ziverge"),
            birthday = 2023-08-20T17:32:33.479852Z
          ),
          person = Some(Person(
            name = "Bibi",
            nickname = Some("""Bibbo
            The
            Bibber
            Bobber"""),
            age = 300,
            pet = Pet(
              name = "The Beautiful Destroyer",
              hasBone = false,
              favoriteFoods = List("Alpha", "This is a wonderful way to live and die", "Potato", "Brucee Lee", "Potato", "Ziverge"),
              birthday = 2023-08-20T17:32:33.479855Z
            ),
            person = None
          ))
        )
        Diff -expected +obtained
        Person(
          name = "Bibi" → "Boboo",
          nickname = Some(
            """Bibbo
            The
            Bibber
            Bobber""" → """Babbo
            The
            Bibber"""
          ),
          pet = Pet(
            name = "The Beautiful Destroyer" → "The Beautiful Crumb",
            favoriteFoods = List(
              1 = "This is a wonderful way to live and die" → "This is a wonderful \"way\" to dance and party",
              3 = "Brucee Lee",
              4 = "Potato",
              5 = "Ziverge"
            ),
            birthday = 2023-08-20T17:32:33.479852Z → -1000000000-01-01T00:00:00Z
          ),
          person = Some(
            Person(
              name = "Bibi" → "Boboo",
              nickname = Some(
                """Bibbo
                The
                Bibber
                Bobber""" → """Babbo
                The
                Bibber"""
              ),
              pet = Pet(
                name = "The Beautiful Destroyer" → "The Beautiful Crumb",
                favoriteFoods = List(
                  1 = "This is a wonderful way to live and die" → "This is a wonderful \"way\" to dance and party",
                  3 = "Brucee Lee",
                  4 = "Potato",
                  5 = "Ziverge"
                ),
                birthday = 2023-08-20T17:32:33.479855Z → -1000000000-01-01T00:00:00Z
              )
            )
          )
        )
      p1 == p2
      p1 = Person(
        name = "Boboo",
        nickname = Some("""Babbo
        The
        Bibber"""),
        age = 300,
        pet = Pet(
          name = "The Beautiful Crumb",
          hasBone = false,
          favoriteFoods = List("Alpha", "This is a wonderful \"way\" to dance and party", "Potato"),
          birthday = -1000000000-01-01T00:00:00Z
        ),
        person = Some(Person(
          name = "Boboo",
          nickname = Some("""Babbo
          The
          Bibber"""),
          age = 300,
          pet = Pet(
            name = "The Beautiful Crumb",
            hasBone = false,
            favoriteFoods = List("Alpha", "This is a wonderful \"way\" to dance and party", "Potato"),
            birthday = -1000000000-01-01T00:00:00Z
          ),
          person = None
        ))
      )
```

## Custom types

For more custom types you could provide type-class instances your self by implementing the `zio.test.diff.Diff` type-class.

```scala mdoc:silent
// somewhere defined in your domain package
case class Tags(values: List[String])

implicit val diffTags: Diff[Tags] = Diff[List[String]].contramap(_.values)
```

## Using Diff Directly

We can also use a `Diff` instance outside of an assertion. The `Diff#diff` method compares two values, the old one and the new one, and returns a `DiffResult`, and `Diff.render` renders the difference as a string. The `diffed` extension method of `Diff.DiffOps` calls `diff` on a value:

```scala mdoc:compile-only
import zio.test.diff.Diff._

val result = Tags(List("a", "b")) diffed Tags(List("a", "c"))

result.hasDiff
result.noDiff

Diff.render(Tags(List("a", "b")), Tags(List("a", "c")))
```

For these two values, `result` is `Nested(List,List((Some(0),Identical(a)), (Some(1),Different(b,c,None))))`, and `Diff.render` returns:

```text
List(
  1 = "b" → "c"
)
```

A `DiffResult` is one of `Identical`, `Different`, `Added`, `Removed` or `Nested`, which holds the results of the elements or fields of a value. `Diff.anyDiff` is a fallback instance that compares two values with `==`.

## Writing a Diff Instance

The simplest way to get an instance for a custom type is `contramap`, as in the `Tags` example above. For full control, we implement the `diff` method and return a `DiffResult`. A `Different` result can carry its own text in `customRender`:

```scala mdoc:compile-only
import zio.test.diff.{Diff, DiffResult}

final case class Money(cents: Long)

object Money {
  implicit val diff: Diff[Money] = new Diff[Money] {
    def diff(x: Money, y: Money): DiffResult =
      if (x == y) DiffResult.Identical(x)
      else DiffResult.Different(x, y, Some(s"${x.cents} cents -> ${y.cents} cents"))
  }
}
```

With this instance, a failing `assertTrue(Money(5) == Money(7))` reports:

```text
✗ There was a difference
  Expected
  Money(cents = 7)
  Diff -expected +obtained
  7 cents -> 5 cents
```

The `isLowPriority` method returns `true` for the fallback instances that only compare with `==`. A smart assertion does not show a diff that comes from a low-priority instance.

## Be wary of `LowPriDiff`

One thing to note that there is a trait `LowPriDiff` which is stacked on the companion object of `zio.test.diff.Diff`. There is lower priority type-class instance defined at `LowPriDiff` which is a fallback for `AnyVal`. It's defined as `implicit def anyValDiff[A <: AnyVal]: Diff[A] = anyDiff[A]`, so if some custom types mess up your diff, you might want to check on this topic. 
