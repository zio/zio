package zio.concurrent

import zio.stm.TRef
import zio._
import zio.stm.STM
import zio.stacktracer.TracingImplicits.disableAutoTrace

/**
 * An `MVar[A]` is a mutable location that is either empty or contains a value
 * of type `A`. It has two fundamental operations: `put` which fills an `MVar`
 * if it is empty and blocks otherwise, and `take` which empties an `MVar` if it
 * is full and blocks otherwise. They can be used in multiple different ways:
 *
 *   - As synchronized mutable variables,
 *   - As channels, with `take` and `put` as `receive` and `send`, and
 *   - As a binary semaphore `MVar[Unit]`, with `take` and `put` as `wait` and
 *     `signal`.
 *
 * They were introduced in the paper "Concurrent Haskell" by Simon Peyton Jones,
 * Andrew Gordon and Sigbjorn Finne.
 *
 * The blocking operations are STM transactions that retry until the `MVar` is
 * in the state they need. Fibers waiting on the same `MVar` are not guaranteed
 * to be served in the order they started waiting.
 *
 * {{{
 * import zio._
 *
 * val reply: UIO[String] =
 *   for {
 *     box   <- MVar.empty[String]
 *     _     <- box.put("pong").fork
 *     value <- box.take
 *   } yield value // pong
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/sync/mvar/ MVar]]
 */
final class MVar[A] private (private val content: TRef[Option[A]]) {

  /**
   * Checks whether the `MVar` is empty.
   *
   * Notice that the boolean value returned is just a snapshot of the state of
   * the `MVar`. By the time you get to react on its result, the `MVar` may have
   * been filled (or emptied) - so be extremely careful when using this
   * operation. Use `tryTake` instead if possible.
   */
  def isEmpty(implicit trace: Trace): UIO[Boolean] =
    content.get.map(_.isEmpty).commit

  /**
   * A slight variation on `update` that allows a value to be returned (`b`) in
   * addition to the modified value of the `MVar`. Waits until the `MVar` is
   * full.
   */
  def modify[B](f: A => (B, A))(implicit trace: Trace): UIO[B] =
    content.get.collect { case Some(a) =>
      val (b, newA) = f(a)
      (b, Some(newA))
    }.flatMap { case (b, newA) => content.set(newA) as b }.commit

  /**
   * Puts a value into an `MVar`. If the `MVar` is currently full, `put` will
   * wait until it becomes empty.
   */
  def put(x: A)(implicit trace: Trace): UIO[Unit] =
    (content.get.collect { case None => () } *> content.set(Some(x))).commit

  /**
   * Atomically reads the contents of an `MVar`, leaving it full. If the `MVar`
   * is currently empty, `read` will wait until it is full. When a `take` is
   * waiting too, it can empty the `MVar` first, so `read` does not always
   * receive the next `put`.
   */
  def read(implicit trace: Trace): UIO[A] =
    content.get.collect { case Some(x) => x }.commit

  /**
   * Takes a value from an `MVar`, puts a new value into the `MVar` and returns
   * the value taken, in one transaction. Waits until the `MVar` is full.
   */
  def swap(x: A)(implicit trace: Trace): UIO[A] =
    (for {
      ref <- content.get
      y <- ref match {
             case Some(y) => content.set(Some(x)) as y
             case None    => STM.retry
           }
    } yield y).commit

  /**
   * Returns the contents of the `MVar`. If the `MVar` is currently empty,
   * `take` will wait until it is full. After a `take`, the `MVar` is left
   * empty.
   */
  def take(implicit trace: Trace): UIO[A] =
    (content.get.collect { case Some(a) => a }.flatMap(a => content.set(None) as a)).commit

  /**
   * A non-blocking version of `put`. The `tryPut` function attempts to put the
   * value `x` into the `MVar`, returning `true` if it was successful, or
   * `false` otherwise.
   */
  def tryPut(x: A)(implicit trace: Trace): UIO[Boolean] =
    (content.get.flatMap {
      case _: Some[_] => STM.succeed(false)
      case None       => content.set(Some(x)) as true
    }).commit

  /**
   * A non-blocking version of `read`. The `tryRead` function returns
   * immediately, with `None` if the `MVar` was empty, or `Some(x)` if the
   * `MVar` was full with contents `x`.
   */
  def tryRead(implicit trace: Trace): UIO[Option[A]] =
    content.get.commit

  /**
   * A non-blocking version of `take`. The `tryTake` action returns immediately,
   * with `None` if the `MVar` was empty, or `Some(x)` if the `MVar` was full
   * with contents `x`. After `tryTake`, the `MVar` is left empty.
   */
  def tryTake(implicit trace: Trace): UIO[Option[A]] =
    (for {
      c <- content.get
      a <- c match {
             case Some(a) => content.set(None) *> STM.succeed(Some(a))
             case None    => STM.succeed(None)
           }
    } yield a).commit

  /**
   * Replaces the contents of an `MVar` with the result of `f(a)`. Waits until
   * the `MVar` is full.
   */
  def update(f: A => A)(implicit trace: Trace): UIO[Unit] =
    content.get.collect { case Some(a) => Some(f(a)) }.flatMap(content.set).commit
}

/** Constructors for [[MVar]]. */
object MVar {

  /** Creates an `MVar` which is initially empty. */
  def empty[A](implicit trace: Trace): UIO[MVar[A]] =
    TRef.make(Option.empty[A]).map(new MVar(_)).commit

  /** Creates an `MVar` which contains the supplied value. */
  def make[A](a: A)(implicit trace: Trace): UIO[MVar[A]] =
    TRef.make(Option(a)).map(new MVar(_)).commit
}
