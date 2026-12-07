package stmtutorial

import zio._
import zio.stm._

// The same five customers and the same booking, written as one transaction.
object Step2TRef extends ZIOAppDefault {

  def book(seats: TRef[Map[String, String]], seat: String, customer: String): STM[SeatTaken, Unit] =
    for {
      current <- seats.get
      _ <- current.get(seat) match {
             case Some(owner) => STM.fail(SeatTaken(seat, owner))
             case None        => STM.unit
           }
      _ <- seats.update(_.updated(seat, customer))
    } yield ()

  val run =
    for {
      seats <- TRef.make(Map.empty[String, String]).commit
      results <- ZIO.foreachPar(Cinema.customers) { customer =>
                   book(seats, "A1", customer).commit.either.map(customer -> _)
                 }
      _ <- ZIO.foreachDiscard(results) { case (customer, result) =>
             Console.printLine(s"$customer: $result")
           }
      plan <- seats.get.commit
      _    <- Console.printLine(s"seats: ${Cinema.seatingPlan(plan)}")
    } yield ()
}
