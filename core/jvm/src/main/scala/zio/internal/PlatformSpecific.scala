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

package zio.internal

import zio.stacktracer.TracingImplicits.disableAutoTrace

import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.{Collections, Map => JMap, Set => JSet, WeakHashMap}

private[zio] trait PlatformSpecific {

  /**
   * Adds a shutdown hook that executes the specified action on shutdown.
   *
   * @see
   *   [[addShutdownHookScoped]]
   */
  final def addShutdownHook(action: () => Unit)(implicit unsafe: zio.Unsafe): Unit =
    addShutdownHookScoped(action)

  /**
   * Adds a shutdown hook that executes the specified action on shutdown.
   *
   * Returns a function that deregisters the shutdown hook when executed.
   */
  final def addShutdownHookScoped(action: () => Unit)(implicit unsafe: zio.Unsafe): () => Unit = {
    val thread = new Thread {
      override def run(): Unit = action()
    }
    java.lang.Runtime.getRuntime.addShutdownHook(thread)

    { () =>
      try java.lang.Runtime.getRuntime.removeShutdownHook(thread)
      catch {
        // Thrown when `removeShutdownHook` is called after the shutdown sequence has started
        case _: IllegalArgumentException => ()
      }
    }
  }

  /**
   * Adds a signal handler for the specified signal (e.g. "INFO"). This method
   * never fails even if adding the handler fails.
   */
  final def addSignalHandler(signal: String, action: () => Unit)(implicit unsafe: zio.Unsafe): Unit =
    Signal.handle(signal, _ => action())

  // Check the classpath to see if we're running in an unforked sbt environment.
  private val isUnforkedInSbt =
    Option(java.lang.System.getProperty("java.class.path")).getOrElse("").contains("/sbt-launch.jar")

  /**
   * Exits the application with the specified exit code.
   */
  final def exit(code: Int)(implicit unsafe: zio.Unsafe): Unit =
    // We do NOT want to exit if we're running in an unforked sbt environment.
    // as that will cause sbt to exit.
    if (!isUnforkedInSbt)
      java.lang.System.exit(code)

  /**
   * Returns the name of the thread group to which this thread belongs. This is
   * a side-effecting method.
   */
  final def getCurrentThreadGroup()(implicit unsafe: zio.Unsafe): String =
    Thread.currentThread.getThreadGroup.getName

  // Not `Runtime.version()`: Android doesn't have it.
  final val hasGreenThreads: Boolean =
    supportsGreenThreads(java.lang.System.getProperty("java.specification.version"))

  /**
   * Returns whether a JVM with this `java.specification.version` has virtual
   * threads. Since Java 9 that property is one whole number, such as `21`,
   * without the update and pre-release parts of `java.version`. It is `1.8` on
   * Java 8 and `0.9` on Android, which have no virtual threads.
   */
  private[internal] final def supportsGreenThreads(specificationVersion: String): Boolean =
    try specificationVersion.toInt >= 21
    catch { case _: NumberFormatException => false }

  /**
   * Returns whether the current platform is ScalaJS.
   */
  final val isJS = false

  /**
   * Returns whether the currently platform is the JVM.
   */
  final val isJVM = true

  /**
   * Returns whether the currently platform is Scala Native.
   */
  final val isNative = false

  final def newWeakHashMap[A, B]()(implicit unsafe: zio.Unsafe): JMap[A, B] =
    Collections.synchronizedMap(new WeakHashMap[A, B]())

  final def newConcurrentMap[A, B]()(implicit unsafe: zio.Unsafe): JMap[A, B] =
    new ConcurrentHashMap[A, B]()

  final def newConcurrentWeakSet[A]()(implicit unsafe: zio.Unsafe): JSet[A] =
    Collections.synchronizedSet(newWeakSet[A]())

  final def newWeakSet[A]()(implicit unsafe: zio.Unsafe): JSet[A] =
    Collections.newSetFromMap(new WeakHashMap[A, java.lang.Boolean]())

  final def newConcurrentSet[A]()(implicit unsafe: zio.Unsafe): JSet[A] =
    ConcurrentHashMap.newKeySet[A]()

  final def newConcurrentSet[A](initialCapacity: Int)(implicit unsafe: zio.Unsafe): JSet[A] =
    ConcurrentHashMap.newKeySet[A](initialCapacity)

  final def newWeakReference[A](value: A)(implicit unsafe: zio.Unsafe): () => A = {
    val ref = new WeakReference[A](value)

    () => ref.get()
  }
}
