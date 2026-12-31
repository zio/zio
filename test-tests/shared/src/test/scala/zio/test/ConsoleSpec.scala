package zio.test

import zio.Console._
import zio.test.Assertion._
import zio.test.TestAspect.{exceptJS, nonFlaky, silent}
import zio.test.TestConsole._
import zio.{Console, ZIO}

import java.util.concurrent.atomic.AtomicInteger

object ConsoleSpec extends ZIOBaseSpec {

  def spec =
    suite("ConsoleSpec")(
      test("outputs nothing") {
        for {
          output <- TestConsole.output
        } yield assert(output)(isEmpty)
      },
      test("writes to output") {
        for {
          _      <- print("First line")
          _      <- print("Second line")
          output <- TestConsole.output
        } yield assert(output)(equalTo(Vector("First line", "Second line")))
      },
      test("writes line to output") {
        for {
          _      <- printLine("First line")
          _      <- printLine("Second line")
          output <- TestConsole.output
        } yield assert(output)(equalTo(Vector("First line\n", "Second line\n")))
      },
      test("reads from input") {
        {
          for {
            testConsole <- ZIO.service[Console]
            input1      <- testConsole.readLine
            input2      <- testConsole.readLine
          } yield {
            assert(input1)(equalTo("Input 1")) &&
            assert(input2)(equalTo("Input 2"))
          }
        }.provideLayer(TestConsole.make(Data(List("Input 1", "Input 2"), Vector.empty)))
      },
      test("fails on empty input") {
        for {
          failed <- readLine.either
          message = failed.fold(_.getMessage, identity)
        } yield {
          assert(failed.isLeft)(isTrue) &&
          assert(message)(equalTo("There is no more input left to read"))
        }
      },
      test("feeds lines to input") {
        for {
          _      <- feedLines("Input 1", "Input 2")
          input1 <- readLine
          input2 <- readLine
        } yield {
          assert(input1)(equalTo("Input 1")) &&
          assert(input2)(equalTo("Input 2"))
        }
      },
      test("clears lines from input") {
        for {
          _      <- feedLines("Input 1", "Input 2")
          _      <- clearInput
          failed <- readLine.either
          message = failed.fold(_.getMessage, identity)
        } yield {
          assert(failed.isLeft)(isTrue) &&
          assert(message)(equalTo("There is no more input left to read"))
        }
      },
      test("clears lines from output") {
        for {
          _      <- print("First line")
          _      <- print("Second line")
          _      <- clearOutput
          output <- TestConsole.output
        } yield assert(output)(isEmpty)
      },
      test("output is empty at the start of repeating tests") {
        for {
          output <- TestConsole.output
          _      <- printLine("Input")
        } yield assert(output)(isEmpty)
      } @@ exceptJS(nonFlaky),
      test("print evaluates its value once in silent mode, as it doesn't echo it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.silent(print { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 1)
      },
      test("print evaluates its value twice in debug mode, as it echoes it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.debug(print { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 2)
      },
      test("printError evaluates its value once in silent mode, as it doesn't echo it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.silent(printError { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 1)
      },
      test("printError evaluates its value twice in debug mode, as it echoes it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.debug(printError { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 2)
      },
      test("printLine evaluates its value twice in silent mode, as it doesn't echo it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.silent(printLine { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 2)
      },
      test("printLine evaluates its value three times in debug mode, as it echoes it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.debug(printLine { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 3)
      },
      test("printLineError evaluates its value once in silent mode, as it doesn't echo it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.silent(printLineError { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 1)
      },
      test("printLineError evaluates its value twice in debug mode, as it echoes it") {
        val evaluations = new AtomicInteger(0)
        for {
          _     <- TestConsole.debug(printLineError { evaluations.incrementAndGet(); "" })
          count <- ZIO.succeed(evaluations.get)
        } yield assertTrue(count == 2)
      }
    ) @@ silent
}
