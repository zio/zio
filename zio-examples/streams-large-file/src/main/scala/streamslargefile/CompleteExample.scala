//> using scala 2.13.18
//> using dep dev.zio::zio:2.1.25
//> using dep dev.zio::zio-streams:2.1.25
// Run from this folder:  scala-cli run CompleteExample.scala
// Or from zio-examples/streams-large-file:  sbt "runMain streamslargefile.CompleteExample"

package streamslargefile

import zio._
import zio.stream._

import java.nio.file.{Files, Path}

/**
 * Tutorial: Process a Large File with ZIO Streams
 *
 * Generates a CSV file of orders, then reads it back as a stream, parses it,
 * totals it, enriches it with bounded parallelism, groups it into batches and
 * writes a summary file. Memory use does not depend on the size of the file.
 */
object CompleteExample extends ZIOAppDefault {

  final case class Order(id: Long, customer: String, cents: Long)
  final case class EnrichedOrder(order: Order, region: String)
  final case class Totals(count: Long, cents: Long)

  val orderCount = 5000

  // Writes `n` order lines (every 1000th one is malformed) with a sink
  def generate(path: Path, n: Int): Task[Long] =
    ZStream
      .range(1, n + 1)
      .map { i =>
        if (i % 1000 == 0) s"order-$i,oops\n"
        else s"$i,customer-${i % 50},${(i * 37) % 10000}\n"
      }
      .via(ZPipeline.utf8Encode)
      .run(ZSink.fromPath(path))

  // Turns one line into an Order, or hands the bad line back
  def parse(line: String): Either[String, Order] =
    line.split(",") match {
      case Array(id, customer, cents) =>
        (id.toLongOption, cents.toLongOption) match {
          case (Some(i), Some(c)) => Right(Order(i, customer, c))
          case _                  => Left(line)
        }
      case _ => Left(line)
    }

  // Read bytes, decode them, split them into lines
  def lines(path: Path): ZStream[Any, Throwable, String] =
    ZStream
      .fromPath(path)
      .via(ZPipeline.utf8Decode >>> ZPipeline.splitLines)

  // Parse every line; skip the bad ones and count them
  def orders(path: Path, bad: Ref[Long]): ZStream[Any, Throwable, Order] =
    lines(path).mapZIO { line =>
      parse(line) match {
        case Right(order) => ZIO.some(order)
        case Left(_)      => bad.update(_ + 1).as(None)
      }
    }.collectSome

  // Stands in for a call to another service; the delay differs per order
  def enrich(order: Order): UIO[EnrichedOrder] =
    ZIO
      .sleep((order.id % 5 + 1).millis)
      .as(EnrichedOrder(order, if (order.customer.hashCode % 2 == 0) "north" else "south"))

  def run =
    ZIO.scoped {
      for {
        dir <- ZIO.acquireRelease(ZIO.attempt(Files.createTempDirectory("orders")))(d =>
                 ZIO.attempt {
                   Files.list(d).forEach(p => Files.delete(p))
                   Files.delete(d)
                 }.orDie
               )
        input   = dir.resolve("orders.csv")
        summary = dir.resolve("summary.csv")

        // 1. Generate the input file
        written <- generate(input, orderCount)
        _       <- Console.printLine(s"1. wrote $written bytes to the input file")

        // 2-3. Read, decode, split, parse; count bad lines
        bad   <- Ref.make(0L)
        first <- lines(input).take(3).runCollect
        _     <- Console.printLine(s"2. first lines: ${first.mkString(" | ")}")

        // 4. Aggregate with a sink: only the Totals value stays in memory
        totals  <- orders(input, bad).run(ZSink.foldLeft(Totals(0, 0))((t, o) => Totals(t.count + 1, t.cents + o.cents)))
        skipped <- bad.get
        _       <- Console.printLine(s"4. totals: $totals, skipped bad lines: $skipped")

        // 5. Bounded parallelism: ordered and unordered
        ordered   <- orders(input, bad).mapZIOPar(8)(enrich).map(_.order.id).take(12).runCollect
        _         <- Console.printLine(s"5. mapZIOPar(8) order:          ${ordered.mkString(",")}")
        unordered <- orders(input, bad).mapZIOParUnordered(8)(enrich).map(_.order.id).take(12).runCollect
        _         <- Console.printLine(s"5. mapZIOParUnordered(8) order: ${unordered.mkString(",")}")

        // 6-7. Batch, summarise, write the summary file
        bytes <- orders(input, bad)
                   .mapZIOPar(8)(enrich)
                   .groupedWithin(500, 5.seconds)
                   .zipWithIndex
                   .map { case (batch, index) =>
                     s"batch-$index,${batch.size},${batch.map(_.order.cents).sum}\n"
                   }
                   .via(ZPipeline.utf8Encode)
                   .run(ZSink.fromPath(summary))
        _    <- Console.printLine(s"7. wrote $bytes bytes to the summary file")
        rows <- ZIO.attempt(Files.readAllLines(summary))
        _ <- Console.printLine(
               s"7. summary has ${rows.size} rows, first: ${rows.get(0)}, last: ${rows.get(rows.size - 1)}"
             )
      } yield ()
    }
}
