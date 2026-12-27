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

## Next Steps

Now that you've got ZIO installed and running, the next step is to learn about the [`ZIO` data type](summary.md).
