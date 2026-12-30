---
id: getting-started
title: "Getting Started with ZIO"
sidebar_label: "Getting Started"
slug: "getting-started"
description: "Get started with ZIO, a powerful functional effect system for Scala that enables asynchronous, concurrent, and parallel programming."
keywords:
  - "ZIO Getting Started"
  - "Scala Functional Programming"
  - "Effect System"
  - "Asynchronous Programming"
  - "Concurrent Programming"
  - "Scala CLI"
  - "REPL"
  - "Compiler Options"
---

This page takes you from an empty directory to a running ZIO program. The pages that follow in this section explain each idea the program uses.

## Installation

ZIO runs on Java 17 or later and supports Scala 2.12, 2.13 and 3.9 or later. To use it, add the `zio` artifact to your `build.sbt` file:

```scala mdoc:passthrough
println(s"""```scala""")
println(s"""// ZIO core: effects, fibers, layers, and concurrency primitives""")
println(s"""libraryDependencies += "dev.zio" %% "zio" % "${zio.BuildInfo.version.split('+').head}"""")
println(s"""```""")
```

ZIO publishes more artifacts for streaming, testing and other needs. [Modules](modules.md) lists them all.

## Create a Project

An sbt project needs a `build.sbt` file at its root and the Scala sources under `src/main/scala`. A minimal `build.sbt` for a ZIO application looks like this:

```scala mdoc:passthrough
println(s"""```scala""")
println(s"""scalaVersion := "${zio.BuildInfo.scalaVersion}"""")
println(s"""""")
println(s"""// ZIO core: effects, fibers, layers, and concurrency primitives""")
println(s"""libraryDependencies += "dev.zio" %% "zio" % "${zio.BuildInfo.version.split('+').head}"""")
println(s"""```""")
```

Next, we write the program in `src/main/scala/MyApp.scala`. It asks for the user's name and greets them:

```scala mdoc:compile-only
import zio._
import zio.Console._

object MyApp extends ZIOAppDefault {

  def run = myAppLogic

  val myAppLogic =
    for {
      _    <- printLine("Hello! What is your name?")
      name <- readLine
      _    <- printLine(s"Hello, ${name}, welcome to ZIO!")
    } yield ()
}
```

Finally, we run it from the project directory:

```bash
sbt run
```

sbt compiles the project, finds `MyApp` and runs it. If you prefer to work in an IDE, the tutorials for [IntelliJ IDEA](../guides/tutorials/running-our-first-zio-project-with-intellij-idea.md) and [VS Code](../guides/tutorials/run-our-first-zio-project-with-vscode.md) walk through the same steps there, and the [Hello World quickstart](../guides/quickstarts/hello-world.md) is a ready-made project you can clone.

## How the Program Runs

`ZIOAppDefault` gives `MyApp` a `main` method, so sbt, an IDE or the `java` command can start it. The only thing we write is `run`: the effect that describes the whole program. `myAppLogic` does nothing when it is defined; it is a description that runs only when `main` hands it to the ZIO runtime.

The effect returned by `run` may fail with any error, and it may succeed with any value. When the program ends, the outcome decides the exit code of the process:

| Outcome of `run`                  | What happens                                     | Exit code |
| --------------------------------- | ------------------------------------------------ | --------- |
| Succeeds with any value           | The program ends                                 | 0         |
| Fails with an error or a defect   | The runtime logs the full cause of the failure   | 1         |
| Calls `ZIOApp#exit(code)`         | The process exits at once, skipping finalizers   | `code`    |

`ZIOApp#exit` has no effect inside an sbt `run` that is not forked. On the JVM, when the user presses Ctrl+C, the runtime interrupts `run`, waits for its finalizers to finish and then exits. [Running Effects](running-effects.md) covers `ZIOAppDefault` in more detail, and shows how to run effects from code that has no ZIO entry point, such as an existing application or framework, with a `Runtime`.

## Console

ZIO provides a [Console](../reference/services/console.md) service for interacting with the console.

If you need to print text to the console, you can use `Console.print` and `Console.printLine`:

```scala mdoc:compile-only
import zio._

// Print without trailing line break
Console.print("Hello World")

// Print string and include trailing line break
Console.printLine("Hello World")
```

If you need to read input from the console, you can use `Console.readLine`:

```scala mdoc:compile-only
import zio._

val echo = Console.readLine.flatMap(line => Console.printLine(line))
```

## Run a Single File with Scala CLI

If you want to try ZIO without a build file, [Scala CLI](https://scala-cli.virtuslab.org) runs one file and downloads its dependencies. To run the `MyApp` program from above, we add a `using dep` directive as the first line of `MyApp.scala`:

```scala mdoc:passthrough
println(s"""```scala""")
println(s"""//> using dep dev.zio::zio:${zio.BuildInfo.version.split('+').head}""")
println(s"""```""")
```

Then we run the file:

```bash
scala-cli run MyApp.scala
```

Scala CLI picks a Scala version for us. To pick one ourselves, we add another directive, for example `//> using scala 2.13`.

## Try ZIO in the REPL

A REPL lets us type an expression and see its value at once. To start one with ZIO on the classpath, run this in any directory:

```scala mdoc:passthrough
println(s"""```bash""")
println(s"""scala-cli repl --dep dev.zio::zio:${zio.BuildInfo.version.split('+').head}""")
println(s"""```""")
```

Inside an sbt project that depends on ZIO, `sbt console` starts the same kind of REPL.

An effect is a description, so typing it into the REPL prints the description and does not run it. To run an effect and see its result, we hand it to the runtime, as [Running Effects](running-effects.md) explains:

```scala mdoc:compile-only
import zio._

val effect = ZIO.succeed(21 * 2)

Unsafe.unsafe { implicit unsafe =>
  Runtime.default.unsafe.run(effect).getOrThrowFiberFailure()
}
```

The REPL prints `val res0: Int = 42`. `Runtime#unsafe.run` blocks until the effect ends, so an effect that never ends leaves the REPL stuck. Ctrl+C is not a clean way out: the Scala 2.13 REPL exits, and the Scala 3 REPL kills the threads that run the effect without interrupting its fiber, so the fiber's finalizers do not run. Instead we start the effect with `Runtime#unsafe.runToFuture`, which returns at once, and cancel it when we are done:

```scala mdoc:compile-only
import zio._

val ticking = ZIO.debug("tick").repeat(Schedule.spaced(1.second))

val running = Unsafe.unsafe { implicit unsafe =>
  Runtime.default.unsafe.runToFuture(ticking)
}

running.cancel()
```

The effect prints `tick` once a second until `CancelableFuture#cancel` interrupts its fiber. ZIO interrupts the fiber as it does everywhere else, so `ZIO#onInterrupt` handlers and other finalizers run, and the REPL stays usable.

## Recommended Compiler Options

An effect that we create and never use does nothing, and by default the compiler does not complain. In this program the first `ZIO.debug` is a statement whose value is thrown away, and `log` returns an effect from a method that is declared to return `Unit`. It compiles without a warning, and it prints only `second`:

```scala mdoc:compile-only
import zio._

object Mistakes extends ZIOAppDefault {
  def log(message: String): Unit =
    ZIO.debug(message)

  def run = {
    ZIO.debug("first")
    ZIO.debug("second")
  }
}
```

Two compiler options turn these mistakes into warnings:

| Option                | It warns when                                          | Warning                                          |
| --------------------- | ------------------------------------------------------ | ------------------------------------------------ |
| `-Wnonunit-statement` | an effect is used as a statement                       | `unused value of type zio.UIO[Unit]`             |
| `-Wvalue-discard`     | an effect is returned where a `Unit` is expected       | `discarded non-Unit value of type zio.UIO[Unit]` |

To enable them in an sbt build, we add them to `scalacOptions` in `build.sbt`:

```scala
scalacOptions ++= Seq("-Wnonunit-statement", "-Wvalue-discard")
```

In a Scala CLI file, we use a `using options` directive instead:

```scala
//> using options -Wnonunit-statement -Wvalue-discard
```

To make the build fail on a warning, for example in CI, we also add `-Xfatal-warnings`.

Both options need Scala 2.13 or 3. The Scala 2.12 compiler rejects them with `bad option`; on 2.12 the option `-Ywarn-value-discard` catches the second mistake only. The FAQ entry [Why Did an Effect in My Code Never Run?](../faq.md#why-did-an-effect-in-my-code-never-run) shows the same mistake in a larger program.

## Next Steps

Now that you've got ZIO installed and running, the next step is to learn about the [`ZIO` data type](summary.md).
