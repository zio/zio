---
id: "best-practices"
slug: "best-practices"
title: "Best Practices"
sidebar_label: "Best Practices"
description: "Common ZIO mistakes for readers coming from imperative Scala or ScalaTest: discarded effects and assertions, compiler options that catch them, creating shared state once, and forking from an interruptible region."
keywords:
  - "Best Practices"
  - "Discarded Effect"
  - "TestResult"
  - "assertTrue"
  - "Wnonunit-statement"
  - "Compiler Options"
  - "Common Mistakes"
---

Coming from imperative Scala, or from a test framework such as ScalaTest, the most surprising ZIO rule is this one: a `ZIO` value and a `TestResult` value do nothing on their own. They are descriptions of work and of a check. A block returns only its last expression, and every expression before it is evaluated and then discarded. Nothing runs, and nothing is checked, unless the value is combined with the rest of the program.

That is why the same mistake shows up in application code and in tests:

```scala mdoc:compile-only
import zio._

object DroppedEffectApp extends ZIOAppDefault {
  def run = {
    ZIO.debug("this line never prints")
    ZIO.debug("this line prints")
  }
}
```

The [FAQ](faq.md#why-did-an-effect-in-my-code-never-run) covers this case. The sections below collect the related caveats, and the compiler options that turn most of them into compile errors.

## Combine Effects Instead of Sequencing Statements

Two effects written one after another in a block are not two steps of a program. The first one is a description that the block throws away. Combine effects with `ZIO#*>`, or write them as steps of a `for` comprehension, so that each effect is part of the value that the runtime eventually runs:

```scala mdoc:compile-only
import zio._

object CombinedEffectApp extends ZIOAppDefault {
  def run =
    for {
      _ <- ZIO.debug("this line prints")
      _ <- ZIO.debug("this line also prints")
    } yield ()
}
```

## Combine Assertions Instead of Sequencing Them

An assertion such as `assertTrue` returns a `TestResult` value. It does not fail the test by itself, the way a ScalaTest assertion throws. Only the `TestResult` that the test body returns decides the outcome, so sequencing assertions discards every result except the last one:

```scala mdoc:compile-only
import zio.test._

test("only the last assertion counts here") {
  assertTrue(1 + 1 == 2)
  assertTrue("a" + "b" == "ab")
}
```

In this test the first result is discarded. The test passes or fails on the second assertion alone, and a failing first assertion goes unreported. [Smart Assertions](reference/test/assertions/smart-assertions.md) documents the ways to combine results. The three that cover most tests are:

1. Pass several expressions to one `assertTrue` call.
2. Combine `TestResult` values with `&&` (and `||`, `!`, `implies` and `iff` where they fit).
3. Run effectful steps in a `for` comprehension and return the final assertion, as in the test below. A `TestResult` used as a step stops the comprehension when it fails.

```scala mdoc:compile-only
import zio.Ref
import zio.test._

test("update then check") {
  for {
    ref   <- Ref.make(0)
    _     <- ref.update(_ + 1)
    value <- ref.get
  } yield assertTrue(value == 1) && assertTrue(value > 0)
}
```

## Suggested Compiler Options

The compiler can catch a discarded effect or a discarded `TestResult`, but only with the right option. The option that reports an unused statement value is `-Wnonunit-statement`. It reports a value such as `zio.UIO[Unit]` or `TestResult` that a block computes and throws away, in application code and in tests alike. Pair it with the option that turns warnings into errors for your Scala version, so that a discarded value fails the build instead of scrolling past in a log:

```scala
// Scala 2.13
scalacOptions ++= Seq("-Wnonunit-statement", "-Xfatal-warnings")

// Scala 3
scalacOptions ++= Seq("-Wnonunit-statement", "-Werror")
```

For a build that cross-compiles, select the fatal-warning flag by version:

```scala
scalacOptions ++= {
  if (scalaVersion.value.startsWith("3.")) Seq("-Wnonunit-statement", "-Werror")
  else if (scalaVersion.value.startsWith("2.13")) Seq("-Wnonunit-statement", "-Xfatal-warnings")
  else Seq("-Ywarn-value-discard", "-Xfatal-warnings") // Scala 2.12: subset only, see below
}
```

Two related options are not enough on their own. `-Ywarn-value-discard` on Scala 2 and `-Wvalue-discard` on Scala 3 report a non-`Unit` value only where `Unit` is expected, for example the last expression of a block that returns `Unit`. They do not report an intermediate statement in a block that returns a `ZIO` or a `TestResult`, which is exactly where a dropped effect or a dropped assertion hides. Scala 2.12 has no `-Wnonunit-statement` option at all, the compiler rejects it as a bad option, so on 2.12 `-Ywarn-value-discard` with `-Xfatal-warnings` catches only that subset and the rest is left to the habits in the sections above.

`-Wnonunit-statement` also reports other values discarded in statement position, such as the result of a pure collection operation whose result nobody uses. In a codebase that has never enabled it, turning it on can surface many such warnings at once. Enabling it early, before those statements accumulate, keeps the fix small.

## Create Shared State Once

`Ref.make` is an effect, and every run of that effect allocates a new `Ref`. Code that creates the `Ref` wherever it needs one therefore talks to a different cell each time, and updates made through one run are invisible to the next:

```scala mdoc:compile-only
import zio._

def newCounterEachTime: UIO[Ref[Int]] = Ref.make(0)

val incrementsAreLost: UIO[Int] =
  for {
    first  <- newCounterEachTime
    _      <- first.update(_ + 1)
    second <- newCounterEachTime
    total  <- second.get
  } yield total // always 0: `second` is a different Ref from `first`
```

Create the `Ref` once, outside the section that repeats or retries, and pass it to the code that uses it. The pattern is the same one used for services: build the value once and share it, for example through a layer. [Global Shared State Using Ref](reference/state-management/global-shared-state.md) shows `Ref` used this way, and [Dependency Memoization](reference/di/dependency-memoization.md) covers creating a shared value once for a layer graph.

## Fork From an Interruptible Region

A forked fiber inherits the interruptibility of the region it was forked from. Resource acquisition runs uninterruptibly, so a fiber forked inside the acquire step of `ZIO.acquireRelease` or a bracket-style combinator starts life uninterruptible, and interrupting it hangs instead of stopping it. Fork the worker before entering the uninterruptible region, or make the forked effect interruptible explicitly with `restore` from `ZIO.uninterruptibleMask` or with `ZIO#interruptible`. [Interruptible and Uninterruptible Regions](reference/fiber/interruption/interruptible-regions.md#interruptibility-is-inherited-by-forked-fibers) and [Forking](reference/fiber/forking.md) give the rules and runnable examples.

## See Also

- [FAQ](faq.md) — short answers to common surprises, including effects that never run, timeouts that fire late and programs that hang.
- [Smart Assertions](reference/test/assertions/smart-assertions.md) — combining `TestResult` values and asserting on effectful programs.
- [Classic Assertions](reference/test/assertions/classic-assertions.md) — the `assert` and `assertZIO` forms and how their results compose.
- [Common Pitfalls](reference/fiber/interruption/common-pitfalls.md) — interruption behaviours that surprise people, such as timeouts inside uninterruptible regions.
- [Unsafe](reference/core/unsafe.md#best-practices) — when to run an effect with `Unsafe`, and why not to run one effect inside another.
