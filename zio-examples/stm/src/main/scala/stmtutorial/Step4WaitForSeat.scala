package stmtutorial

import zio._
import zio.stm._

// Cy wants seat A1, which Ada has. Cy's fiber waits until A1 is free, without
// polling, and books it as soon as Ada cancels.
object Step4WaitForSeat extends ZIOAppDefault {

  def bookWhenFree(seats: TMap[String, String], seat: String, customer: String): USTM[Unit] =
    for {
      owner <- seats.get(seat)
      _     <- STM.check(owner.isEmpty)
      _     <- seats.put(seat, customer)
    } yield ()

  def cancel(seats: TMap[String, String], seat: String): USTM[Unit] =
    seats.delete(seat)

  val run =
    for {
      log    <- Log.make
      seats  <- TMap.make("A1" -> "ada").commit
      _      <- log("cy waits for A1")
      waiter <- (bookWhenFree(seats, "A1", "cy").commit *> log("cy booked A1")).fork
      _      <- ZIO.sleep(1.second)
      _      <- log("ada cancels A1")
      _      <- cancel(seats, "A1").commit
      _      <- waiter.join
      plan   <- seats.toMap.commit
      _      <- log(s"seats: ${Cinema.seatingPlan(plan)}")
    } yield ()
}
