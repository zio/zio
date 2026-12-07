package batchdebounce

import zio._
import zio.stream._

/**
 * Batches messages by their total size instead of by their count: a batch is
 * sent when adding the next message would take it over 10 bytes, or after 1
 * second.
 */
object WeightedExample extends ZIOAppDefault {

  final case class Message(text: String) { def size: Int = text.length }

  val messages: ZStream[Any, Nothing, Message] =
    Events.steps(
      (100.millis, Message("aaaa")),
      (100.millis, Message("bbbb")),
      (100.millis, Message("cccc")),
      (100.millis, Message("dd")),
      (100.millis, Message("eeeeeeee")),
      (100.millis, Message("ff"))
    )

  val upTo10Bytes: ZSink[Any, Nothing, Message, Message, Chunk[Message]] =
    ZSink.foldWeighted[Message, Chunk[Message]](Chunk.empty)((_, m) => m.size.toLong, 10)(_ :+ _)

  val run =
    for {
      timeline <- Timeline.make
      _ <- messages
             .aggregateAsyncWithin(upTo10Bytes, Schedule.spaced(1.second))
             .tap { batch =>
               timeline.log(s"batch of ${batch.map(_.size).sum} bytes: ${batch.map(_.text).mkString("[", ", ", "]")}")
             }
             .runDrain
    } yield ()
}
