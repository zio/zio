package parallellimit

import zio._
import zio.stream._

/**
 * Limits concurrency for items that arrive as a stream.
 */
object StreamExample extends ZIOAppDefault {

  val ids: List[Int] = (1 to 100).toList

  val run =
    for {
      ordered <- Probe.make
      users   <- ZStream.fromIterable(ids).mapZIOPar(5)(ordered.fetchUser).runCollect
      peak1   <- ordered.maxInFlight
      _       <- Console.printLine(s"mapZIOPar(5):          at most $peak1 calls at once")
      _       <- Console.printLine(s"  first results:       ${users.take(5).mkString(", ")}")

      unordered <- Probe.make
      users2    <- ZStream.fromIterable(ids).mapZIOParUnordered(5)(unordered.fetchUser).runCollect
      peak2     <- unordered.maxInFlight
      _         <- Console.printLine(s"mapZIOParUnordered(5): at most $peak2 calls at once")
      _         <- Console.printLine(s"  first results:       ${users2.take(5).mkString(", ")}")
    } yield ()
}
