package zio.test

import zio.test.render.ConsoleRenderer
import zio.test.render.LogLine.Line

import scala.io.AnsiColor

object LogLineSpec extends ZIOBaseSpec {
  import zio.test.render.{error, fr}

  def spec = suite("LogLineSpec")(
    suite("Line#optimized")(
      test("merges adjacent fragments that have the same plain style") {
        val line = Line(Vector(fr("a"), fr("b"), error("c"), error("d"), fr("e")))
        assertTrue(line.optimized.fragments == Vector(fr("ab"), error("cd"), fr("e")))
      },
      test("keeps the text of adjacent equal bold, underlined and ANSI fragments") {
        val line = Line(
          Vector(
            fr("c").bold,
            fr("c").bold,
            error("d").underlined,
            error("d").underlined,
            fr("e").ansi(AnsiColor.MAGENTA),
            fr("e").ansi(AnsiColor.MAGENTA)
          )
        )
        assertTrue(
          line.optimized == line,
          ConsoleRenderer.renderToStringLines(line.toMessage) ==
            List(
              "\u001b[1mc\u001b[0m\u001b[1mc\u001b[0m" +
                "\u001b[4m\u001b[31md\u001b[0m\u001b[0m\u001b[4m\u001b[31md\u001b[0m\u001b[0m" +
                "\u001b[35me\u001b[0m\u001b[35me\u001b[0m"
            )
        )
      }
    )
  )
}
