package stmtutorial

import zio._
import zio.stm._

// A transaction can run more than once before it commits. A side effect
// inside it runs every time; an effect after `commit` runs once.
object Step6AfterCommit extends ZIOAppDefault {

  def bookWhenFree(seats: TMap[String, String], seat: String, customer: String, log: Log): USTM[Unit] =
    for {
      owner <- seats.get(seat)
      _     <- STM.succeed(log.unsafePrint(s"$customer checks $seat")) // a side effect: do not do this
      _     <- STM.check(owner.isEmpty)
      _     <- seats.put(seat, customer)
    } yield ()

  val run =
    for {
      log    <- Log.make
      seats  <- TMap.make("A1" -> "ada").commit
      waiter <- (bookWhenFree(seats, "A1", "cy", log).commit *> log("cy booked A1")).fork
      _      <- ZIO.sleep(1.second)
      _      <- log("ada cancels A1")
      _      <- Step4WaitForSeat.cancel(seats, "A1").commit
      _      <- waiter.join
    } yield ()
}
