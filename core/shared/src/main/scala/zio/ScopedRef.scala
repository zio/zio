/*
 * Copyright 2022-2024 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package zio

/**
 * A [[ScopedRef]] is a reference whose value is associated with resources,
 * which must be released properly. You can both get the current value of any
 * [[ScopedRef]], as well as set it to a new value (which may require new
 * resources). The reference itself takes care of properly releasing resources
 * for the old value whenever a new value is obtained.
 *
 * The resources of the current value are released when the `Scope` that the
 * [[ScopedRef]] was created in closes. When a `set` ends after that, the
 * resources of its value are released at once.
 *
 * {{{
 * def connect(name: String): ZIO[Scope, Nothing, String] =
 *   ZIO.acquireRelease(ZIO.debug(s"open \$name").as(name))(_ => ZIO.debug(s"close \$name"))
 *
 * val program: ZIO[Scope, Nothing, String] =
 *   for {
 *     ref <- ScopedRef.fromAcquire(connect("a"))
 *     _   <- ref.set(connect("b"))
 *     v   <- ref.get
 *   } yield v
 * // prints "open a", "close a", "open b"; the result is "b"
 * // "close b" is printed when the Scope closes
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/resource/scopedref/ ScopedRef]]
 */
sealed trait ScopedRef[A] {

  /**
   * Sets the value of this reference to the specified resourcefully-created
   * value. Any resources associated with the old value will be released.
   *
   * This method will not return until the old resources are released and either
   * the reference is successfully changed to the new value or the attempt to
   * acquire a new value fails.
   *
   * The old resources are released before the acquisition of the new value
   * starts. When the acquisition fails, `set` fails with the error and the
   * reference holds no value: the old value's resources are already released,
   * so [[ScopedRef#get]] dies until a later `set` succeeds. Concurrent calls
   * run one after another. The acquisition runs uninterruptibly, so
   * interrupting `set` takes effect after it finishes; the reference then holds
   * the new value.
   */
  def set[R, E](acquire: ZIO[R with Scope, E, A])(implicit trace: Trace): ZIO[R, E, Unit]

  /**
   * The same as [[ScopedRef#set]], but performs the set asynchronously,
   * ignoring failures. It runs `set` in a daemon fiber and returns without
   * waiting for it.
   */
  def setAsync[R, E](acquire: ZIO[R with Scope, E, A])(implicit trace: Trace): ZIO[R, Nothing, Unit] =
    set[R, E](acquire).forkDaemon.unit

  /**
   * Retrieves the current value of the reference. It does not wait for a `set`
   * that is in progress: it returns the value from before that `set`.
   *
   * After a `set` whose acquisition failed, the reference holds no value, and
   * `get` dies with an `IllegalStateException`, whose cause is the failure of
   * that `set`, until a later `set` succeeds.
   */
  def get(implicit trace: Trace): UIO[A]
}

/** Constructors for [[ScopedRef]] values. */
object ScopedRef {

  /**
   * Creates a new [[ScopedRef]] from the specified value. This method should
   * not be used for values whose creation require the acquisition of resources.
   * The value is evaluated when the effect runs.
   */
  def make[A](a: => A): ZIO[Scope, Nothing, ScopedRef[A]] = fromAcquire[Any, Nothing, A](ZIO.succeed(a))

  /**
   * Creates a new [[ScopedRef]] from an effect that resourcefully produces a
   * value. The acquisition runs uninterruptibly. Its resources are released
   * when the reference is set to another value, or when the enclosing `Scope`
   * closes. When the acquisition fails, its resources are released and the
   * effect fails with the error.
   */
  def fromAcquire[R, E, A](acquire: ZIO[R, E, A])(implicit trace: Trace): ZIO[R with Scope, E, ScopedRef[A]] =
    ZIO.uninterruptible {
      for {
        refScope <- ZIO.scopeWith(_.forkWith(ExecutionStrategy.Sequential))
        newScope <- refScope.fork
        a <-
          acquire.provideSomeEnvironment[R](_.add[Scope](newScope)).onError(cause => refScope.close(Exit.fail(cause)))
        ref  <- Ref.make[(Scope.Closeable, Either[Cause[Any], A])]((newScope, Right(a)))
        lock <- Semaphore.make(1)
      } yield Synch(refScope, ref, lock)
    }

  /**
   * The state is the scope of the current value, and either the value itself or
   * the cause of the failed `set` that released it. The lock makes calls to
   * `set` run one after another.
   *
   * The scope of each value is a child of `refScope`, which closes with the
   * scope that the reference was created in. A child of a closed scope is
   * closed too, so a value that is acquired too late is released at once.
   */
  private final case class Synch[A](
    refScope: Scope,
    ref: Ref[(Scope.Closeable, Either[Cause[Any], A])],
    lock: Semaphore
  ) extends ScopedRef[A] {
    final def get(implicit trace: Trace): UIO[A] =
      ref.get.flatMap {
        case (_, Right(a)) => Exit.succeed(a)
        case (_, Left(cause)) =>
          ZIO.die(
            new IllegalStateException(
              "ScopedRef has no value: the last set failed after the previous value was released",
              FiberFailure(cause)
            )
          )
      }

    final def set[R, E](acquire: ZIO[R with Scope, E, A])(implicit trace: Trace): ZIO[R, E, Unit] =
      lock.withPermit {
        // The new state is stored before interruption can take effect, so that
        // the reference never keeps a value that was already released
        ZIO.uninterruptible {
          for {
            state    <- ref.get
            oldScope  = state._1
            newScope <- refScope.fork
            exit     <- (oldScope.close(Exit.unit) *> newScope.extend[R](acquire)).exit
            _ <- exit match {
                   case Exit.Failure(cause) =>
                     // Stored first: closing dies if a finalizer of the failed acquisition dies
                     ref.set(oldScope -> Left(cause)) *> newScope.close(Exit.unit)
                   case Exit.Success(a) => ref.set(newScope -> Right(a))
                 }
          } yield exit.unit
        }
      }.flatten
  }
}
