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
      test("evaluates the argument once") {
        def count(f: (=> Any) => ZIO[Any, Any, Unit]) =
          ZIO.suspendSucceed {
            var evaluated = 0
            TestConsole.debug(f { evaluated += 1; evaluated }).as(evaluated)
          }

        for {
          counts <- ZIO.foreach(
                      List[(=> Any) => ZIO[Any, Any, Unit]](
                        value => print(value),
                        value => printLine(value),
                        value => printError(value),
                        value => printLineError(value)
                      )
                    )(count(_))
          output      <- TestConsole.output
          errorOutput <- TestConsole.outputErr
        } yield assert(counts)(equalTo(List(1, 1, 1, 1))) &&
          assert(output)(equalTo(Vector("1", "1\n"))) &&
          assert(errorOutput)(equalTo(Vector("1", "1\n")))
      },
      test("writes null") {
        for {
          _           <- print(null) *> printLine(null)
          _           <- printError(null) *> printLineError(null)
          output      <- TestConsole.output
          errorOutput <- TestConsole.outputErr
        } yield assert(output)(equalTo(Vector("null", "null\n"))) &&
          assert(errorOutput)(equalTo(Vector("null", "null\n")))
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
      test("print doesn't echo its value in silent mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.silent(print(value))
        } yield assertTrue(value.count.get == 1)
      },
      test("print echoes its value in debug mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.debug(print(value))
        } yield assertTrue(value.count.get == 2)
      },
      test("printError doesn't echo its value in silent mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.silent(printError(value))
        } yield assertTrue(value.count.get == 1)
      },
      test("printError echoes its value in debug mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.debug(printError(value))
        } yield assertTrue(value.count.get == 2)
      },
      test("printLine doesn't echo its value in silent mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.silent(printLine(value))
        } yield assertTrue(value.count.get == 2)
      },
      test("printLine echoes its value in debug mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.debug(printLine(value))
        } yield assertTrue(value.count.get == 3)
      },
      test("printLineError doesn't echo its value in silent mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.silent(printLineError(value))
        } yield assertTrue(value.count.get == 1)
      },
      test("printLineError echoes its value in debug mode") {
        val value = new CountsToString
        for {
          _ <- TestConsole.debug(printLineError(value))
        } yield assertTrue(value.count.get == 2)
      }
    ) @@ silent

  // `TestConsole` turns a value into text to record it, and once more to echo it.
  final class CountsToString {
    val count = new AtomicInteger(0)

    override def toString: String = {
      count.incrementAndGet()
      ""
    }
  }
}
