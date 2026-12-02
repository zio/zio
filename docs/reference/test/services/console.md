---
id: console
title: "TestConsole"
---

`TestConsole` allows testing of applications that interact with the console by modeling working with standard input and output as writing and reading to and from internal buffers:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.Assertion._

val consoleSuite = suite("ConsoleTest")(
  test("One can test output of console") {
    for {
      _              <- TestConsole.feedLines("Jimmy", "37")
      _              <- Console.printLine("What is your name?")
      name           <- Console.readLine
      _              <- Console.printLine("What is your age?")
      age            <- Console.readLine.map(_.toInt)
      questionVector <- TestConsole.output
      q1             = questionVector(0)
      q2             = questionVector(1)
    } yield {
      assertTrue(name == "Jimmy") &&
        assertTrue(age == 37) &&
        assertTrue(q1 == "What is your name?\n") &&
        assertTrue(q2 == "What is your age?\n")
    }
  }
)
```

The above code simulates an application that will ask for the name and age of the user. To test it we prefill buffers with answers with the call to `TestConsole.feedLines` method. Calls to `Console.readLine` will get the value from the buffers instead of interacting with the users keyboard.

Also, all output that our program produces by calling `Console.printLine` (and other printing methods) is being gathered and can be accessed with a call to `TestConsole.output`.

`TestConsole` provides a testable interface for programs interacting with the console by modeling input and output as reading from and writing to input and output buffers maintained by `TestConsole` and backed by a `Ref`.

All calls to `print` and `printLine` using the `TestConsole` will write the string to the output buffer and all calls to `readLine` will take a string from the input buffer. The calls to `printError` and `printLineError` write to a separate error buffer, which models the standard error stream.

To facilitate debugging, by default output will also be rendered to the live console: standard output for `print` and `printLine`, and standard error for `printError` and `printLineError`. We can enable or disable this for a scope using `debug`, `silent`, or the corresponding test aspects.

`TestConsole` has several methods to access and manipulate the content of these buffers including:
- **`feedLines`** to feed strings to the input buffer that will then be returned by calls to `readLine`.
- **`output`** to get the content of the output buffer from calls to `print` and `printLine`.
- **`outputErr`** to get the content of the error buffer from calls to `printError` and `printLineError`.
- **`clearInput`**, **`clearOutput`** and **`clearOutputErr`** to clear the respective buffers.

Together, these functions make it easy to test programs interacting with the console.

## Error Stream

The error buffer is separate from the output buffer. `TestConsole.clearOutput` clears only the output buffer and keeps the error buffer. `TestConsole` has no `clearOutputErr` accessor on its companion object, so we call the method of the service through `testConsoleWith`:

```scala mdoc:compile-only
import zio._
import zio.test._

for {
  _      <- Console.printLine("to stdout")
  _      <- Console.printLineError("to stderr")
  _      <- Console.printError("no newline")
  out    <- TestConsole.output
  err    <- TestConsole.outputErr
  _      <- TestConsole.clearOutput
  errAft <- TestConsole.outputErr
  _      <- testConsoleWith(_.clearOutputErr)
  errEnd <- TestConsole.outputErr
} yield assertTrue(
  out == Vector("to stdout\n"),
  err == Vector("to stderr\n", "no newline"),
  errAft == err,
  errEnd.isEmpty
)
```

The `printLine` and `printLineError` methods append a newline character to the string they write, while `print` and `printError` do not.

## Feeding Input

`TestConsole.feedLines` puts the lines at the front of the input buffer. The first line that we feed is the first one that `readLine` returns, and the lines are returned before any lines that were fed earlier and not read yet. When the input buffer is empty, `Console.readLine` fails with a `java.io.EOFException` whose message is `There is no more input left to read`:

```scala mdoc:compile-only
import zio._
import zio.test._

for {
  _     <- TestConsole.feedLines("a", "b")
  _     <- TestConsole.feedLines("c")
  lines <- ZIO.collectAll(List.fill(3)(Console.readLine))
  eof   <- Console.readLine.flip
} yield assertTrue(
  lines == List("c", "a", "b"),
  eof.isInstanceOf[java.io.EOFException],
  eof.getMessage == "There is no more input left to read"
)
```

## Debug and Silent Mode

In the test environment the `TestConsole` starts in debug mode, which also writes the output to the live console. `TestConsole.silent` runs an effect with the live output turned off, and `TestConsole.debug` runs an effect with it turned on. In both modes the output is written to the buffers:

```scala mdoc:compile-only
import zio._
import zio.test._

for {
  _   <- TestConsole.silent(Console.printLine("not echoed"))
  _   <- TestConsole.debug(Console.printLine("echoed"))
  out <- TestConsole.output
} yield assertTrue(out == Vector("not echoed\n", "echoed\n"))
```

When this test runs, only `echoed` is written to the terminal. To silence a whole test or a whole suite, we can use the [`TestAspect.silent`](../aspects/debugging-and-diagnostics.md#debugging) aspect, and `TestAspect.debug` turns the live output on for them.

## Console Output in the Test Report

The lines that a test writes with `printLine` and reads with `readLine` are recorded as an annotation of the test. When the test fails, the report shows them in a section named `Console IO Produced by Test`, even if the console was silent:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("report with console") {
  for {
    _ <- TestConsole.silent(Console.printLine("hello from test"))
    _ <- TestConsole.feedLines("Jimmy")
    n <- Console.readLine
  } yield assertTrue(n == "nobody")
}
```

The report of the failed test looks like this, where the path of the source file is shortened:

```
  - console docs / report with console
    ✗ "Jimmy" was not equal to "nobody"
    n == "nobody"
    n = "Jimmy"
    at P5.scala:51

              Console IO Produced by Test
    | hello from test
    | Jimmy
    ==============================================
```

The `print`, `printError` and `printLineError` calls are not part of the report; they are only in the buffers.

## Layers

The `testEnvironment` layer builds a `TestConsole` that starts with empty buffers in debug mode and installs it as the default `Console` service. To build one on its own, we can use these layers. `TestConsole.debug`, `TestConsole.silent` and `TestConsole.make` need the `Live` and `Annotations` services, and `TestConsole.any` needs only a `TestConsole`:

- `TestConsole.debug` starts with empty buffers and also writes the output to the live console.
- `TestConsole.silent` starts with empty buffers and writes the output only to the buffers.
- `TestConsole.make(data, debug = true)` starts from a `TestConsole.Data(input, output, errOutput)` of our choice, where `input` is the list of lines to read and `output` and `errOutput` are the initial buffers.
- `TestConsole.any` passes on the `TestConsole` that its input environment already has.

`TestConsole.save` returns an effect that restores the three buffers to their state at the save. The [`TestAspect.restoreTestConsole`](../aspects/restoring-state-of-test-services.md) aspect is built on this operation.
