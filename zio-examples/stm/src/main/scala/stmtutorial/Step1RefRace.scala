package stmtutorial

import zio._

// Five customers try to book seat A1 at the same time. The booking reads the
// seats, checks that A1 is free, and then writes the new owner: two steps.
object Step1RefRace extends ZIOAppDefault {

  def book(seats: Ref[Map[String, String]], seat: String, customer: String): IO[SeatTaken, Unit] =
    for {
      current <- seats.get
      _ <- current.get(seat) match {
             case Some(owner) => ZIO.fail(SeatTaken(seat, owner))
             case None        => ZIO.unit
           }
      _ <- ZIO.yieldNow // let other fibers run between the check and the write
      _ <- seats.update(_.updated(seat, customer))
    } yield ()

  val run =
    for {
      seats <- Ref.make(Map.empty[String, String])
      results <- ZIO.foreachPar(Cinema.customers) { customer =>
                   book(seats, "A1", customer).either.map(customer -> _)
                 }
      _ <- ZIO.foreachDiscard(results) { case (customer, result) =>
             Console.printLine(s"$customer: $result")
           }
      plan <- seats.get
      _    <- Console.printLine(s"seats: ${Cinema.seatingPlan(plan)}")
    } yield ()
}
