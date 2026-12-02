package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: 3. A Bounded Queue and Back-Pressure
 *
 * sbt "runMain jobprocessor.Step3BoundedQueue"
 */
object Step3BoundedQueue extends ZIOAppDefault {

  def backPressure: UIO[Unit] =
    for {
      queue    <- Queue.bounded[Int](2)
      producer <- ZIO.foreachDiscard(1 to 4)(n => queue.offer(n) *> ZIO.debug(s"offered $n")).fork
      _        <- ZIO.sleep(200.millis)
      size     <- queue.size
      _        <- ZIO.debug(s"queue size: $size, producer is suspended")
      taken    <- queue.take
      _        <- ZIO.debug(s"took $taken")
      _        <- ZIO.sleep(200.millis)
      _        <- producer.interrupt
    } yield ()

  def otherStrategies: UIO[Unit] =
    for {
      dropping <- Queue.dropping[Int](1)
      first    <- dropping.offer(1)
      second   <- dropping.offer(2)
      kept     <- dropping.take
      _        <- ZIO.debug(s"dropping: offer(1) = $first, offer(2) = $second, queue keeps $kept")
      sliding  <- Queue.sliding[Int](1)
      first2   <- sliding.offer(1)
      second2  <- sliding.offer(2)
      kept2    <- sliding.take
      _        <- ZIO.debug(s"sliding: offer(1) = $first2, offer(2) = $second2, queue keeps $kept2")
    } yield ()

  def run: UIO[Unit] = backPressure *> otherStrategies
}
