package stmtutorial

import zio._
import zio.stm._

// A small booking service. Its transactions are private building blocks.
// Each public method combines some of them, commits the result as one
// transaction, and logs after the commit.
final class BookingService private (seats: TMap[String, String], log: Log) {

  private def bookTx(seat: String, customer: String): STM[SeatTaken, Unit] =
    seats.get(seat).flatMap {
      case Some(owner) => STM.fail(SeatTaken(seat, owner))
      case None        => seats.put(seat, customer)
    }

  private def bookPairTx(first: String, second: String, customer: String): STM[SeatTaken, (String, String)] =
    bookTx(first, customer) *> bookTx(second, customer).as((first, second))

  private def waitUntilFreeTx(seat: String): USTM[Unit] =
    seats.get(seat).flatMap(owner => STM.check(owner.isEmpty))

  // Books one seat, or fails with SeatTaken.
  def book(seat: String, customer: String): IO[SeatTaken, Unit] =
    bookTx(seat, customer).commit *> log(s"$customer booked $seat")

  // Books the first pair of seats, or else the second pair. Both seats of a pair, or neither.
  def bookPair(first: (String, String), second: (String, String), customer: String): IO[SeatTaken, Unit] =
    (bookPairTx(first._1, first._2, customer) orElse bookPairTx(second._1, second._2, customer)).commit.flatMap {
      case (a, b) => log(s"$customer booked $a and $b")
    }

  // Waits until the seat is free, then books it.
  def bookWhenFree(seat: String, customer: String): UIO[Unit] =
    (waitUntilFreeTx(seat) *> seats.put(seat, customer)).commit *> log(s"$customer booked $seat")

  def cancel(seat: String): UIO[Unit] =
    seats.delete(seat).commit *> log(s"$seat is free again")

  def seatingPlan: UIO[String] =
    seats.toMap.commit.map(Cinema.seatingPlan)
}

object BookingService {
  def make(log: Log): UIO[BookingService] =
    TMap.empty[String, String].commit.map(new BookingService(_, log))
}

object CompleteExample extends ZIOAppDefault {

  def report(log: Log, customer: String)(error: SeatTaken): UIO[Unit] =
    log(s"$customer got no seats: ${error.seat} belongs to ${error.owner}")

  val run =
    for {
      log     <- Log.make
      service <- BookingService.make(log)

      // Pairs of seats: both or neither, with an alternative.
      _ <- service.bookPair(("A1", "A2"), ("B1", "B2"), "ada").catchAll(report(log, "ada"))
      _ <- service.bookPair(("A2", "A3"), ("B1", "B2"), "bob").catchAll(report(log, "bob"))
      _ <- service.bookPair(("A2", "A3"), ("B1", "B2"), "cy").catchAll(report(log, "cy"))

      // Dee waits for A1 in the background.
      _      <- log("dee waits for A1")
      waiter <- service.bookWhenFree("A1", "dee").fork

      // Three customers race for A4. Exactly one of them gets it.
      results <- ZIO.foreachPar(List("eve", "fay", "gus"))(customer => service.book("A4", customer).either)
      _       <- log(s"${results.count(_.isRight)} of 3 customers got A4")

      // Ada gives back A1 a second later, and Dee gets it.
      _ <- ZIO.sleep(1.second)
      _ <- service.cancel("A1")
      _ <- waiter.join

      plan <- service.seatingPlan
      _    <- log(s"seats: $plan")
    } yield ()
}
