/*
 * Copyright 2017-2024 John A. De Goes and the ZIO Contributors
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

import zio.internal.OneShot
import zio.stacktracer.TracingImplicits.disableAutoTrace

import java.io
import java.io.IOException
import java.net.{URI, URL}
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import scala.io.Codec
import scala.runtime.BoxedUnit

private[zio] trait ZIOPlatformSpecific[-R, +E, +A] { self: ZIO[R, E, A] =>

  /**
   * Starts this effect on a forked fiber and succeeds at once with a
   * `CompletableFuture` that completes with the effect's value, or completes
   * exceptionally with `squashTrace` of its cause. The forked fiber is a child
   * of the calling fiber, so it is interrupted when the calling fiber ends, and
   * the future then completes exceptionally with an `InterruptedException`, or
   * with the defect of a finalizer that dies. Cancelling the future does not
   * interrupt the effect. Available on the JVM and Scala Native.
   */
  def toCompletableFuture[A1 >: A](implicit
    ev: E IsSubtypeOfError Throwable,
    trace: Trace
  ): URIO[R, CompletableFuture[A1]] =
    toCompletableFutureWith(ev)

  /**
   * Like `toCompletableFuture`, but converts a typed failure to a `Throwable`
   * with `f`.
   */
  def toCompletableFutureWith[A1 >: A](f: E => Throwable)(implicit
    trace: Trace
  ): URIO[R, CompletableFuture[A1]] =
    ZIO.uninterruptibleMask { restore =>
      for {
        future <- ZIO.succeed(new CompletableFuture[A1])
        _ <- restore(self)
               .foldCause(
                 cause => future.completeExceptionally(cause.squashTraceWith(f)),
                 a => future.complete(a)
               )
               .fork
      } yield future
    }
}

private[zio] trait ZIOCompanionPlatformSpecific extends ZIOPlatformSpecificJVM {

  /**
   * Imports a synchronous effect that does blocking IO into a pure value.
   *
   * If the returned `ZIO` is interrupted, the blocked thread running the
   * synchronous effect will be interrupted via `Thread.interrupt`.
   *
   * Note that this adds significant overhead. For performance sensitive
   * applications consider using `attemptBlocking` or
   * `attemptBlockingCancelable`.
   *
   * On Scala.js it is the same as `attemptBlocking`, and no thread is
   * interrupted.
   */
  def attemptBlockingInterrupt[A](effect: => A)(implicit trace: Trace): Task[A] =
    ZIO.uninterruptibleMask { restore =>
      val begin = OneShot.make[Thread]
      val end   = OneShot.make[Object]

      /**
       * Interrupts the thread running the blocking effect using thread
       * interruption.
       *
       * This effect is run in the blocking threadpool because begin.get() and
       * end.tryGet() hard-block the thread.
       */
      def interruptThread(): UIO[Unit] =
        ZIO.succeedBlocking {
          val thread  = begin.get()
          var looping = !end.isSet
          var n       = 0L

          while (looping) {
            end.lock()
            try {
              // `end` cannot be set while we're here, so we can safely interrupt
              if (!end.isSet) thread.interrupt()
            } finally {
              end.unlock()
            }

            n += 1
            looping = end.tryGet(math.min(50, 2L * n)) eq null
          }
        }

      for {
        fiber <- ZIO.blocking {
                   begin.set(Thread.currentThread)

                   try {
                     Exit.succeed(effect)
                   } catch {
                     case _: InterruptedException =>
                       ZIO.interrupt
                     case t if nonFatal(t) =>
                       ZIO.fail(t)
                   } finally {
                     end.set(BoxedUnit.UNIT)
                     Thread.interrupted() // Clear interrupt status
                   }
                 }.forkDaemon
        a <- restore(fiber.await).exitWith {
               case Exit.Success(exit)       => exit
               case f: Exit.Failure[Nothing] => interruptThread() *> f
             }
      } yield a
    }

  /**
   * Reads the whole file at the given path into a `String`, on the blocking
   * executor, decoding it as UTF-8. On the JVM and Scala Native it fails with
   * an `IOException` when the file cannot be read or isn't valid UTF-8. On
   * Scala.js it needs Node.js: it reads the file with `fs.readFileSync`,
   * replaces invalid bytes with U+FFFD, and fails with a
   * `js.JavaScriptException` that wraps the error Node.js throws. It loads the
   * `fs` module with `require` when the method is called, before the effect
   * runs.
   */
  def readFile(path: => Path)(implicit trace: Trace, d: DummyImplicit): ZIO[Any, IOException, String] =
    readFile(path.toString)

  /**
   * Reads the whole file at the given path into a `String`, on the blocking
   * executor, decoding it as UTF-8. On the JVM and Scala Native it fails with
   * an `IOException` when the file cannot be read or isn't valid UTF-8. On
   * Scala.js it needs Node.js: it reads the file with `fs.readFileSync`,
   * replaces invalid bytes with U+FFFD, and fails with a
   * `js.JavaScriptException` that wraps the error Node.js throws. It loads the
   * `fs` module with `require` when the method is called, before the effect
   * runs.
   */
  def readFile(name: => String)(implicit trace: Trace): ZIO[Any, IOException, String] =
    ZIO.acquireReleaseWith(ZIO.attemptBlockingIO(scala.io.Source.fromFile(name)(Codec.UTF8)))(s =>
      ZIO.attemptBlocking(s.close()).orDie
    ) { s =>
      ZIO.attemptBlockingIO(s.mkString)
    }

  /**
   * Opens the file at `path` for reading and returns it as a `ZInputStream`.
   * The file is closed when the `Scope` closes. Fails with an `IOException`,
   * such as `java.io.FileNotFoundException`, when the file cannot be opened.
   */
  def readFileInputStream(
    path: => Path
  )(implicit trace: Trace, d: DummyImplicit): ZIO[Scope, IOException, ZInputStream] =
    readFileInputStream(path.toString)

  /**
   * Opens the file named `name` for reading and returns it as a `ZInputStream`.
   * The file is closed when the `Scope` closes. Fails with an `IOException`,
   * such as `java.io.FileNotFoundException`, when the file cannot be opened.
   */
  def readFileInputStream(
    name: => String
  )(implicit trace: Trace): ZIO[Scope, IOException, ZInputStream] =
    ZIO
      .acquireRelease(
        ZIO.attemptBlockingIO {
          val fis = new io.FileInputStream(name)
          (fis, ZInputStream.fromInputStream(fis))
        }
      )(tuple => ZIO.attemptBlocking(tuple._1.close()).orDie)
      .map(_._2)

  /**
   * Opens a connection to `url` and returns its content as a `ZInputStream`,
   * which is closed when the `Scope` closes. Fails with an `IOException` when
   * the connection cannot be opened.
   */
  def readURLInputStream(
    url: => URL
  )(implicit trace: Trace, d: DummyImplicit): ZIO[Scope, IOException, ZInputStream] =
    ZIO
      .acquireRelease(
        ZIO.attemptBlockingIO {
          val fis = url.openStream()
          (fis, ZInputStream.fromInputStream(fis))
        }
      )(tuple => ZIO.attemptBlocking(tuple._1.close()).orDie)
      .map(_._2)

  /**
   * Opens a connection to the URL written in `url` and returns its content as a
   * `ZInputStream`, which is closed when the `Scope` closes. Fails with an
   * `IOException` when the connection cannot be opened. A malformed URL string
   * makes the effect die with a `java.net.MalformedURLException` instead of
   * failing.
   */
  def readURLInputStream(
    url: => String
  )(implicit trace: Trace): ZIO[Scope, IOException, ZInputStream] =
    ZIO.succeed(new URL(url)).flatMap(readURLInputStream(_))

  /**
   * Opens `uri` for reading and returns its content as a `ZInputStream`, which
   * is closed when the `Scope` closes. An absolute URI is opened as a URL, and
   * fails with a `java.net.MalformedURLException` when no URL handler exists
   * for its scheme (such as `urn:`); a relative URI is opened as a file path.
   */
  def readURIInputStream(uri: => URI)(implicit trace: Trace): ZIO[Scope, IOException, ZInputStream] =
    for {
      uri        <- ZIO.succeed(uri)
      isAbsolute <- ZIO.attemptBlockingIO(uri.isAbsolute)
      is         <- if (isAbsolute) readURLInputStream(uri.toURL) else readFileInputStream(uri.toString)
    } yield is

  /**
   * Writes `content` to the file at the given path, on the blocking executor,
   * replacing what the file held and creating it when it does not exist. The
   * text is encoded as UTF-8. On the JVM and Scala Native it fails with an
   * `IOException` when the file cannot be written. On Scala.js it needs
   * Node.js: it writes the file with `fs.writeFileSync`, and fails with a
   * `js.JavaScriptException` that wraps the error Node.js throws. It loads the
   * `fs` module with `require` when the method is called, before the effect
   * runs.
   */
  def writeFile(path: => String, content: => String)(implicit trace: Trace): ZIO[Any, IOException, Unit] =
    ZIO.acquireReleaseWith(
      // Scala Native has no `FileWriter` constructor that takes a charset
      ZIO.attemptBlockingIO(new io.OutputStreamWriter(new io.FileOutputStream(path), StandardCharsets.UTF_8))
    )(f => ZIO.attemptBlocking(f.close()).orDie) { f =>
      ZIO.attemptBlockingIO(f.write(content))
    }

  /**
   * Writes `content` to the file at the given path, on the blocking executor,
   * replacing what the file held and creating it when it does not exist. The
   * text is encoded as UTF-8. On the JVM and Scala Native it fails with an
   * `IOException` when the file cannot be written. On Scala.js it needs
   * Node.js: it writes the file with `fs.writeFileSync`, and fails with a
   * `js.JavaScriptException` that wraps the error Node.js throws. It loads the
   * `fs` module with `require` when the method is called, before the effect
   * runs.
   */
  def writeFile(path: => Path, content: => String)(implicit
    trace: Trace,
    d: DummyImplicit
  ): ZIO[Any, IOException, Unit] =
    writeFile(path.toString, content)

  /**
   * Opens the file at `path` for writing, creating it or emptying it first, and
   * returns it as a `ZOutputStream`. The file is closed when the `Scope`
   * closes. Fails with an `IOException` when the file cannot be opened.
   */
  def writeFileOutputStream(
    path: => String
  )(implicit trace: Trace): ZIO[Scope, IOException, ZOutputStream] =
    ZIO
      .acquireRelease(
        ZIO.attemptBlockingIO {
          val fos = new io.FileOutputStream(path)
          (fos, ZOutputStream.fromOutputStream(fos))
        }
      )(tuple => ZIO.attemptBlocking(tuple._1.close()).orDie)
      .map(_._2)

  /**
   * Opens the file at `path` for writing, creating it or emptying it first, and
   * returns it as a `ZOutputStream`. The file is closed when the `Scope`
   * closes. Fails with an `IOException` when the file cannot be opened.
   */
  def writeFileOutputStream(
    path: => Path
  )(implicit trace: Trace, d: DummyImplicit): ZIO[Scope, IOException, ZOutputStream] =
    writeFileOutputStream(path.toString)

}
