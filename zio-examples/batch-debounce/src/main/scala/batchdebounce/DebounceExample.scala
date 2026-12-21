package batchdebounce

import zio._
import zio.stream._

/**
 * Shows `debounce(500.millis)` on a user typing "zio", pausing for 900 ms, and
 * then typing "stream". A search starts only after 500 ms without typing.
 */
object DebounceExample extends ZIOAppDefault {

  val typing: ZStream[Any, Nothing, String] =
    Events.steps(
      (100.millis, "z"),
      (150.millis, "zi"),
      (150.millis, "zio"),
      (900.millis, "zio s"),
      (150.millis, "zio st"),
      (150.millis, "zio str"),
      (150.millis, "zio stre"),
      (150.millis, "zio strea"),
      (150.millis, "zio stream")
    )

  val run =
    for {
      timeline <- Timeline.make
      _ <- typing
             .tap(text => timeline.log(s"typed:    $text"))
             .debounce(500.millis)
             .tap(text => timeline.log(s"search:   $text"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()
}
