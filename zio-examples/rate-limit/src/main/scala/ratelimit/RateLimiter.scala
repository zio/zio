package ratelimit

import zio._

/**
 * A rate limiter shared by every fiber that calls through it.
 *
 * It is a token bucket: a queue holds up to `calls` tokens, a background fiber
 * adds one token every `interval / calls`, and each call takes one token before
 * it starts.
 */
final class RateLimiter private (tokens: Queue[Unit]) {

  /** Waits for a token, then runs `call`. */
  def apply[R, E, A](call: ZIO[R, E, A]): ZIO[R, E, A] =
    tokens.take *> call
}

object RateLimiter {

  /**
   * Lets at most `calls` calls start at once, then one more every `interval /
   * calls`.
   */
  def make(calls: Int, interval: Duration): ZIO[Scope, Nothing, RateLimiter] =
    for {
      tokens <- Queue.dropping[Unit](calls)
      _      <- tokens.offerAll(List.fill(calls)(()))
      _      <- tokens.offer(()).repeat(Schedule.fixed(interval.dividedBy(calls.toLong))).forkScoped
      _      <- ZIO.addFinalizer(tokens.shutdown)
    } yield new RateLimiter(tokens)

  def layer(calls: Int, interval: Duration): ULayer[RateLimiter] =
    ZLayer.scoped(make(calls, interval))
}
