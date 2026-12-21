package stmtutorial

import zio._

// The error a booking fails with when someone else already has the seat.
final case class SeatTaken(seat: String, owner: String)

object Cinema {
  // The customers who try to book a seat at the same time.
  val customers: List[String] = List("ada", "bob", "cy", "dee", "eve")

  // Prints who owns which seat, sorted by seat, for example "A1: ada, A2: bob".
  def seatingPlan(seats: Map[String, String]): String =
    if (seats.isEmpty) "(no bookings)"
    else seats.toList.sorted.map { case (seat, owner) => s"$seat: $owner" }.mkString(", ")
}

// Prints messages with the time since the log was made, in tenths of a second.
final class Log private (start: Long) {

  // Prints right away, outside of ZIO. Only Section 6 calls it directly.
  def unsafePrint(message: String): Unit = {
    val tenths = (java.lang.System.nanoTime() - start) / 100000000L
    println(s"[${tenths / 10}.${tenths % 10}s] $message")
  }

  // Prints as a ZIO effect.
  def apply(message: String): UIO[Unit] =
    ZIO.succeed(unsafePrint(message))
}

object Log {
  val make: UIO[Log] = ZIO.succeed(new Log(java.lang.System.nanoTime()))
}
