package stmtutorial

import zio._
import zio.stm._

// Alternatives: when the first transaction fails or retries, orElse throws
// away its writes and runs the second one instead.
object Step5OrElse extends ZIOAppDefault {

  import Step3TMap.{book, bookPair}
  import Step4WaitForSeat.bookWhenFree

  val run =
    for {
      seats <- TMap.make("A1" -> "ada", "A2" -> "bob").commit

      r1 <- (book(seats, "A1", "cy") orElse book(seats, "B1", "cy")).commit.either
      _  <- Console.printLine(s"cy wants A1, else B1: $r1")

      r2 <- (bookPair(seats, "A3", "A2", "dee") orElse bookPair(seats, "B2", "B3", "dee")).commit.either
      _  <- Console.printLine(s"dee wants A3 and A2, else B2 and B3: $r2")

      r3 <- (bookWhenFree(seats, "A1", "eve") orElse book(seats, "B4", "eve")).commit.either
      _  <- Console.printLine(s"eve waits for A1, else takes B4: $r3")

      r4 <- (book(seats, "A1", "fay") orElse book(seats, "A2", "fay")).commit.either
      _  <- Console.printLine(s"fay wants A1, else A2: $r4")

      plan <- seats.toMap.commit
      _    <- Console.printLine(s"seats: ${Cinema.seatingPlan(plan)}")
    } yield ()
}
