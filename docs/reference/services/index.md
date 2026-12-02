---
id: "index"
title: "Introduction to ZIO's Built-in Services"
description: "Guide to ZIO's built-in services: Console, Clock, Random, and System with automatic environment management."
keywords:
  - "Built-in Services"
  - "Console Service"
  - "Clock Service"
  - "Random Service"
  - "System Service"
  - "Automatic Dependency Injection"
---

ZIO already provides four built-in services:

1. **[Console](console.md)** — Operations for reading/writing strings from/to the standard input, output, and error console.
2. **[Clock](clock.md)** — Contains some functionality related to time and scheduling.
3. **[Random](random.md)** — Provides utilities to generate random numbers.
4. **[System](system.md)** — Contains several useful functions related to system environments and properties.

All four follow the same design: a service trait, a companion object with a `Tag` and accessor methods, a `Live` implementation, and a synchronous `UnsafeAPI`. See [Anatomy of a Built-in Service](anatomy.md) for how that shared design works.

When we use these services, we don't provide them to our effects. ZIO keeps the four `Live` implementations in a fiber-local set of default services whose initial contents are `DefaultServices.live`, and every accessor, such as `Clock.currentDateTime`, reads its service from there. See [How These Services Reach Your Program](anatomy.md#how-these-services-reach-your-program) for the details.

```scala mdoc:compile-only
import zio._

import java.io.IOException

object MainApp extends ZIOAppDefault {
  val myApp: ZIO[Any, IOException, Unit] = 
    for {
      date <- Clock.currentDateTime
      _    <- ZIO.logInfo(s"Application started at $date")
      _    <- Console.print("Enter your name: ")
      name <- Console.readLine
      _    <- Console.printLine(s"Hello, $name!")
    } yield ()

  def run = myApp
}
```

`myApp` uses both `Clock` and `Console`, yet its type is `ZIO[Any, IOException, Unit]`: built-in services never appear in the environment type, because their accessors read them from the fiber's default services, not from the environment.

## Testing These Services

Each of these four services has a deterministic test double — `TestClock`, `TestConsole`, `TestRandom`, and `TestSystem` — that ZIO Test installs as the fiber's default service in place of the live implementations, behind the same trait, so code written against `Clock`, `Console`, `Random`, and `System` is testable without any changes. See [Testing These Services](../test/services/index.md) for how each test double works.

## See Also

- [Anatomy of a Built-in Service](anatomy.md) — The shared trait/companion/`Live`/`UnsafeAPI` design behind all four services.
- [Writing ZIO Services](../service-pattern/index.md) — Guide to ZIO Service Pattern: define maintainable services using interfaces and ZLayer for automatic dependency injection.
