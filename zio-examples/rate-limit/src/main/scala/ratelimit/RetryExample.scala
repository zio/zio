package ratelimit

import zio._

/**
 * Retries a call that the server rejects with "429 Too Many Requests". Each
 * attempt goes through the limiter again and waits for its own token.
 */
object RetryExample extends ZIOAppDefault {

  sealed trait ApiError
  object ApiError {
    case object TooManyRequests          extends ApiError
    final case class Failed(status: Int) extends ApiError
  }

  // The simulated server rejects the first two attempts.
  def callApi(timeline: Timeline, attempts: Ref[Int]): IO[ApiError, String] =
    for {
      n <- attempts.updateAndGet(_ + 1)
      _ <- timeline.log(s"attempt $n")
      _ <- ZIO.fail(ApiError.TooManyRequests).when(n < 3)
    } yield "200 OK"

  val retryOn429: Schedule[Any, ApiError, Any] =
    Schedule.exponential(100.millis).whileInput[ApiError](_ == ApiError.TooManyRequests) &&
      Schedule.recurs(5)

  val run =
    ZIO.scoped {
      for {
        timeline <- Timeline.make
        attempts <- Ref.make(0)
        limiter  <- RateLimiter.make(1, 500.millis)
        result   <- limiter(callApi(timeline, attempts)).retry(retryOn429)
        _        <- timeline.log(s"result: $result")
      } yield ()
    }
}
