package zio

import cats._
import cats.effect.{Fiber => CFiber, IO => CIO}

import scala.concurrent.ExecutionContext

object BenchmarkUtil extends Runtime[Any] { self =>
  val environment = Runtime.default.environment

  val fiberRefs = Runtime.default.fiberRefs

  val runtimeFlags = Runtime.default.runtimeFlags

  implicit val futureExecutionContext: ExecutionContext =
    ExecutionContext.global

  def repeat[R, E, A](n: Int)(zio: ZIO[R, E, A]): ZIO[R, E, A] =
    if (n <= 1) zio
    else zio *> repeat(n - 1)(zio)

  def verify(cond: Boolean)(message: => String): IO[AssertionError, Unit] =
    ZIO.when(!cond)(ZIO.fail(new AssertionError(message))).unit

  def catsForeach[A, B](as: List[A])(f: A => CIO[B]): CIO[List[B]] =
    Traverse[List].traverse(as)(f)

  def catsForeachDiscard[A, B](as: List[A])(f: A => CIO[B]): CIO[Unit] =
    Traverse[List].traverse_(as)(f)

  /**
   * Forks every effect and returns a fiber that joins them all, like
   * `ZIO.forkAll`. Join the result with `joinWithNever`: when a child fails,
   * the join fails with its error, so the benchmark fails instead of discarding
   * it. When a child is canceled, the join never completes.
   */
  def catsForkAll[A](as: Iterable[CIO[A]]): CIO[CFiber[CIO, Throwable, List[A]]] =
    Traverse[List].traverse(as.toList)(_.start).flatMap { fibers =>
      Traverse[List].traverse(fibers)(_.joinWithNever).start
    }

  def catsRepeat[A](n: Int)(io: CIO[A]): CIO[A] =
    if (n <= 1) io
    else io.flatMap(_ => catsRepeat(n - 1)(io))

  def unsafeRun[E, A](zio: ZIO[Any, E, A], fiberRootsEnabled: Boolean = true): A = {
    val rt = if (fiberRootsEnabled) self else NoFiberRootsRuntime
    Unsafe.unsafe(implicit unsafe => rt.unsafe.run(zio).getOrThrowFiberFailure())
  }

  override val unsafe = super.unsafe

  private object NoFiberRootsRuntime extends Runtime[Any] {
    val environment  = Runtime.default.environment
    val fiberRefs    = Runtime.default.fiberRefs
    val runtimeFlags = RuntimeFlags(RuntimeFlag.CooperativeYielding, RuntimeFlag.Interruption)
    // Must come last: `Runtime.UnsafeAPIV1`s constructor reads `fiberRefs`, so
    // initializing this first NPEs during class initialization and surfaces as
    // a `NoClassDefFoundError` at every use site.
    override val unsafe = super.unsafe
  }
}
