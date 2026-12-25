---
id: coding-agents
title: "Why ZIO Works Well With Coding Agents"
sidebar_label: "Coding Agents"
description: "ZIO puts dependencies and errors in the type, so the compiler catches a coding agent's mistakes before the code runs. One example, and how to set up your agent."
keywords:
  - "ZIO coding agents"
  - "AI coding agent"
  - "Claude Code"
  - "Cursor"
  - "Copilot"
  - "Codex"
---

import OnboardAgentButton from '@site/src/components/ui/OnboardAgentButton';

A coding agent such as Claude Code, Codex, Cursor or Copilot writes Scala quickly, but it can still forget a dependency or ignore an error. With ZIO, many of these mistakes do not compile. The type `ZIO[R, E, A]` states what an effect needs (`R`), how it can fail (`E`) and what it returns (`A`), so the compiler checks the agent's work before anything runs, and the agent can read the compiler's message and fix the code itself.

## A Mistake the Compiler Catches

Suppose we ask an agent for a program that looks up a user and sends them a welcome email. It writes two services, `UserRepo` and `Mailer`, each with a layer that builds it (see [Services and Layers](services-and-layers.md)):

```scala mdoc:silent
import zio._

final case class UserNotFound(id: Int)

trait UserRepo {
  def find(id: Int): IO[UserNotFound, String]
}

object UserRepo {
  val live: ULayer[UserRepo] = ZLayer.succeed(new UserRepo {
    def find(id: Int): IO[UserNotFound, String] =
      if (id == 1) ZIO.succeed("Ada") else ZIO.fail(UserNotFound(id))
  })
}

trait Mailer {
  def send(to: String, body: String): UIO[Unit]
}

object Mailer {
  val live: ULayer[Mailer] = ZLayer.succeed(new Mailer {
    def send(to: String, body: String): UIO[Unit] =
      Console.printLine(s"to $to: $body").orDie
  })
}
```

The `welcome` effect uses both services, so its type lists both of them as requirements:

```scala mdoc:silent
val welcome: ZIO[UserRepo with Mailer, UserNotFound, Unit] =
  for {
    name <- ZIO.serviceWithZIO[UserRepo](_.find(1))
    _    <- ZIO.serviceWithZIO[Mailer](_.send(name, "Welcome!"))
  } yield ()
```

When the agent wires the program together, it passes only one of the two layers to `ZIO#provide`:

```scala mdoc:fail:silent
welcome.provide(UserRepo.live)
```

The program does not compile. The compiler reports:

```text
──── ZLAYER ERROR ────────────────────────────────────────────────────

 Please provide a layer for the following type:

   1. Mailer

──────────────────────────────────────────────────────────────────────
```

The message names the missing piece. The agent adds `Mailer.live`, and the program compiles and prints `to Ada: Welcome!`:

```scala mdoc:compile-only
object Main extends ZIOAppDefault {
  def run = welcome.provide(UserRepo.live, Mailer.live)
}
```

Nothing runs until every requirement has a layer, so the mistake never reaches a test run or production. Errors work the same way: if the agent passes `welcome` where a `URIO` (an effect that cannot fail) is expected, the compiler reports that it found a `ZIO` with error type `UserNotFound`, and the agent has to handle that error, for example with `ZIO#catchAll` (see [Handling Errors](handling-errors.md)).

## Set Up Your Agent

The compiler catches mistakes after the agent writes the code; up-to-date documentation helps the agent get it right the first time. To copy a setup prompt for your agent, click this button (the same button is in the top bar of every page):

<OnboardAgentButton />

The prompt tells the agent to fetch [zio.dev/start.md](https://zio.dev/start.md) and follow it: the agent installs the ZIO skills and the ZIO documentation MCP server, and falls back to [zio.dev/llms.txt](https://zio.dev/llms.txt) when it cannot install them. If your project uses [ZIO HTTP](https://ziohttp.com) or [ZIO Blocks](https://zioblocks.com), the agent sets those up as well.

Then ask the agent to compile after every change (`sbt compile`, or `scala-cli compile .` for a Scala CLI project) and to fix whatever the compiler reports before it shows you the code.
