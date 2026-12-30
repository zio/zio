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
 * A [[Cached]] is a possibly resourceful value that is loaded into memory, and
 * which can be refreshed either manually or automatically.
 *
 * Create one with `Cached.manual`, which refreshes only when you call
 * `refresh`, or `Cached.auto`, which also refreshes according to a `Schedule`.
 * The acquisition effect runs once when the `Cached` is created. When the
 * `Scope` that the `Cached` was created in closes, the resources of the current
 * value are released.
 *
 * {{{
 * val program: ZIO[Scope, Nothing, (Int, Int)] =
 *   for {
 *     counter <- Ref.make(0)
 *     cached  <- Cached.manual(counter.updateAndGet(_ + 1))
 *     first   <- cached.get
 *     _       <- cached.refresh
 *     second  <- cached.get
 *   } yield (first, second)
 * // (1,2)
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/resource/cached/ Cached]]
 */
sealed trait Cached[+Error, +Resource] {

  /**
   * Retrieves the current value stored in the cache. When the acquisition has
   * not succeeded yet, fails with its error. After a refresh fails, the value
   * from before that refresh is still returned.
   *
   * A later refresh releases the resources of the returned value, even if the
   * caller still uses it. So call `get` again for each use, rather than keeping
   * the value.
   */
  def get(implicit trace: Trace): IO[Error, Resource]

  /**
   * Refreshes the cache. This method will not return until either the refresh
   * is successful, or the refresh operation fails.
   *
   * The resources of the previous value are released once the new value is in
   * the cache, so for a moment the resources of both values are held. When the
   * refresh fails, `refresh` fails with the error and the previous value stays
   * in the cache, with its resources still held. Concurrent calls run one after
   * another. Interrupting `refresh` while the acquisition effect is running
   * takes effect once the refresh is done.
   *
   * When a finalizer of the previous value dies, `refresh` dies too, but the
   * new value is in the cache.
   */
  def refresh(implicit trace: Trace): IO[Error, Unit]
}

/** Constructors for [[Cached]] values. */
object Cached {

  /**
   * Creates a new [[Cached]] value that is automatically refreshed according to
   * the specified policy. Note that error retrying is not performed
   * automatically, so if you want to retry on errors, you should first apply
   * retry policies to the acquisition effect before passing it to this
   * constructor.
   *
   * The acquisition effect runs once when the `Cached` is created. The first
   * refresh happens after the first delay of the policy, and refreshing stops
   * when the `Scope` closes. A refresh that fails ends the automatic refreshing
   * (the previous value stays available through `get`), but a later call to
   * `refresh` still works. When a finalizer of a replaced value dies, its
   * defect is logged and the automatic refreshing goes on.
   *
   * {{{
   * val program: ZIO[Scope, Nothing, Int] =
   *   for {
   *     counter <- Ref.make(0)
   *     cached  <- Cached.auto(counter.updateAndGet(_ + 1), Schedule.recurs(2))
   *     _       <- ZIO.sleep(100.millis)
   *     value   <- cached.get
   *   } yield value
   * // 3
   * }}}
   */
  def auto[R, Error, Resource](acquire: ZIO[R, Error, Resource], policy: Schedule[Any, Any, Any])(implicit
    trace: Trace
  ): ZIO[R with Scope, Nothing, Cached[Error, Resource]] =
    for {
      manual <- makeManual(acquire)
      refresh = manual.refreshWith {
                  _.catchAllCause(ZIO.logErrorCause("Cached: could not release the previous value", _))
                }
      _ <- ZIO.acquireRelease(ZIO.interruptible(refresh.schedule(policy)).forkDaemon)(_.interrupt)
    } yield manual

  /**
   * Creates a new [[Cached]] value that must be manually refreshed by calling
   * the refresh method. Note that error retrying is not performed
   * automatically, so if you want to retry on errors, you should first apply
   * retry policies to the acquisition effect before passing it to this
   * constructor.
   *
   * The acquisition effect runs once when the `Cached` is created, with the
   * environment that the constructor was run with, and once more for each
   * `refresh`. When that first run fails, the constructor still succeeds, and
   * `get` fails with the error.
   *
   * When the acquisition effect needs a `Scope`, it gets one that is closed
   * when the value is replaced, or when the enclosing `Scope` closes.
   */
  def manual[R, Error, Resource](
    acquire: ZIO[R, Error, Resource]
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Cached[Error, Resource]] =
    makeManual(acquire)

  private def makeManual[R, Error, Resource](
    acquire: ZIO[R, Error, Resource]
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Manual[Error, Resource]] =
    ZIO.uninterruptible {
      for {
        env <- ZIO.environment[R]
        acquireNew = acquireEntry(
                       acquire.provideSomeEnvironment[Scope](valueScope => env.add[Scope](valueScope.get))
                     )
        first      <- acquireNew
        cacheScope <- ZIO.scopeWith(_.fork)
        entry      <- first.attachTo(cacheScope)
        current    <- Ref.make(entry)
        semaphore  <- Semaphore.make(1)
      } yield Manual(current, acquireNew, cacheScope, semaphore)
    }

  /**
   * The result of an acquisition, and the scope that holds its resources.
   */
  private final case class Entry[Error, Resource](result: Exit[Error, Resource], scope: Scope.Closeable) {
    def attachTo(parent: Scope)(implicit trace: Trace): UIO[Entry[Error, Resource]] =
      ScopedRef.attach(scope, parent).map(attached => copy(scope = attached))
  }

  /**
   * Runs `acquire` in a new scope. When it fails, the resources that it already
   * acquired are released.
   */
  private def acquireEntry[Error, Resource](
    acquire: ZIO[Scope, Error, Resource]
  )(implicit trace: Trace): UIO[Entry[Error, Resource]] =
    ZIO.uninterruptible {
      for {
        scope  <- Scope.make
        result <- scope.extend[Any](acquire).onError(cause => scope.close(Exit.failCause(cause))).exit
      } yield Entry(result, scope)
    }

  private final case class Manual[Error, Resource](
    current: Ref[Entry[Error, Resource]],
    acquireNew: UIO[Entry[Error, Resource]],
    cacheScope: Scope,
    semaphore: Semaphore
  ) extends Cached[Error, Resource] {
    def get(implicit trace: Trace): IO[Error, Resource] = current.get.flatMap(_.result)

    def refresh(implicit trace: Trace): IO[Error, Unit] =
      refreshWith(release => release)

    /**
     * Runs `onRelease(release)` once the new value is in the cache, where
     * `release` releases the resources of the previous value.
     */
    def refreshWith(onRelease: UIO[Unit] => UIO[Unit])(implicit trace: Trace): IO[Error, Unit] =
      semaphore.withPermit {
        ZIO.uninterruptible {
          acquireNew.flatMap { next =>
            next.result match {
              case _: Exit.Success[Resource] =>
                for {
                  entry    <- next.attachTo(cacheScope)
                  previous <- current.getAndSet(entry)
                  _        <- onRelease(previous.scope.close(Exit.unit))
                } yield ()
              case failure: Exit.Failure[Error] => failure
            }
          }
        }
      }
  }
}
