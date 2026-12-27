package stmtutorial

import zio._
import zio.stm._

// Booking two seats next to each other: first with two Ref updates, then
// with two transactions combined into one.
object Step3TMap extends ZIOAppDefault {

  // With a Ref: each booking is one atomic step, but two bookings are two steps.
  def bookWithRef(seats: Ref[Map[String, String]], seat: String, customer: String): IO[SeatTaken, Unit] =
    seats.modify { current =>
      current.get(seat) match {
        case Some(owner) => (Left(SeatTaken(seat, owner)), current)
        case None        => (Right(()), current.updated(seat, customer))
      }
    }.absolve

  def bookPairWithRef(
    seats: Ref[Map[String, String]],
    first: String,
    second: String,
    customer: String
  ): IO[SeatTaken, Unit] =
    bookWithRef(seats, first, customer) *> bookWithRef(seats, second, customer)

  // With a TMap: each booking is a transaction, and so are two of them.
  def book(seats: TMap[String, String], seat: String, customer: String): STM[SeatTaken, Unit] =
    seats.get(seat).flatMap {
      case Some(owner) => STM.fail(SeatTaken(seat, owner))
      case None        => seats.put(seat, customer)
    }

  def bookPair(seats: TMap[String, String], first: String, second: String, customer: String): STM[SeatTaken, Unit] =
    book(seats, first, customer) *> book(seats, second, customer)

  val run =
    for {
      _        <- Console.printLine("With Ref:")
      refSeats <- Ref.make(Map.empty[String, String])
      r1       <- bookPairWithRef(refSeats, "A1", "A2", "ada").either
      _        <- Console.printLine(s"  ada books A1 and A2: $r1")
      r2       <- bookPairWithRef(refSeats, "A3", "A2", "bob").either
      _        <- Console.printLine(s"  bob books A3 and A2: $r2")
      refPlan  <- refSeats.get
      _        <- Console.printLine(s"  seats: ${Cinema.seatingPlan(refPlan)}")

      _     <- Console.printLine("With TMap:")
      seats <- TMap.empty[String, String].commit
      t1    <- bookPair(seats, "A1", "A2", "ada").commit.either
      _     <- Console.printLine(s"  ada books A1 and A2: $t1")
      t2    <- bookPair(seats, "A3", "A2", "bob").commit.either
      _     <- Console.printLine(s"  bob books A3 and A2: $t2")
      plan  <- seats.toMap.commit
      _     <- Console.printLine(s"  seats: ${Cinema.seatingPlan(plan)}")
    } yield ()
}
