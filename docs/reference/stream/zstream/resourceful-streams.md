---
id: resourceful-streams
title: "Resourceful Streams"
---

Most of the constructors of `ZStream` have a special variant to lift a scoped resource to a Stream (e.g. `ZStream.fromReaderScoped`). By using these constructors, we are creating streams that are resource-safe. They run the scoped effect when the stream starts and close its scope when the stream ends, so the finalizers the scoped effect registers (for example with `ZIO.fromAutoCloseable`) run then.

ZIO Stream also has `ZStream.acquireReleaseWith`, `ZStream.acquireReleaseExitWith` and `ZStream.finalizer` constructors, which are similar to `ZIO.acquireRelease`. They let us release resources and clean up when the stream ends.

## Acquire Release

We can provide `acquire` and `release` actions to `ZStream.acquireReleaseWith` to create a resourceful stream:

```scala
object ZStream {
  def acquireReleaseWith[R, E, A](
    acquire: => ZIO[R, E, A]
  )(
    release: A => URIO[R, Any]
  ): ZStream[R, E, A] = ???
}
```

Let's see an example of using an acquire release when reading a file. In this example, by providing `acquire` and `release` actions to `ZStream.acquireReleaseWith`, it gives us a scoped stream of `BufferedSource`. As this stream is scoped, we can convert that `BufferedSource` to a stream of its lines and then run it; the source is closed when the stream ends:

```scala mdoc:invisible
import zio._
import zio.stream._
import zio.Cause.Die
import zio.Console._
import scala.io.Source
import zio.stm.{STM, TQueue}
import java.io.{BufferedReader, FileReader, FileInputStream, IOException}
import java.nio.file.{Files, Path, Paths}
import java.nio.file.Path._
import java.net.URL
import java.lang.IllegalArgumentException
import scala.concurrent.TimeoutException
```

```scala mdoc:silent:nest
val lines: ZStream[Any, Throwable, String] =
  ZStream
    .acquireReleaseWith(
      ZIO.attempt(Source.fromFile("file.txt")) <* printLine("The file was opened.")
    )(x => ZIO.succeed(x.close()) <* printLine("The file was closed.").orDie)
    .flatMap { is =>
      ZStream.fromIterator(is.getLines())
    }
```

## Finalization

`ZStream.finalizer` creates a stream that emits a single `()` value and runs the finalizer when that stream ends:

```scala
object ZStream {
  def finalizer[R](
    finalizer: URIO[R, Any]
  ): ZStream[R, Nothing, Any] = ???
}
```

When we `flatMap` this stream into another stream, the finalizer runs after that inner stream finishes, whether it succeeds, fails or is interrupted. This is useful when we need to add a finalizer to an existing stream. Assume we need to clean up the temporary directory after our streaming application ends:

```scala mdoc:silent:nest
import zio.Console._

def application: ZStream[Any, IOException, Unit] = ZStream.fromZIO(printLine("Application Logic."))
def deleteDir(dir: Path): ZIO[Any, IOException, Unit] = printLine("Deleting file.")

val cleanup: UIO[Unit] =
  (deleteDir(Paths.get("tmp")) *>
    printLine("Temporary directory was deleted.")).orDie

val myApp: ZStream[Any, IOException, Unit] =
  ZStream.finalizer(cleanup).flatMap(_ => application)
```

`application.ensuring(cleanup)` does the same; both run the cleanup when the application ends, fails or is interrupted. Appending the finalizer with `application ++ ZStream.finalizer(cleanup)` behaves differently: the right side starts only after `application` ends successfully, so the cleanup does not run when `application` fails or is interrupted, and the stream emits one extra `()` element.

## Ensuring

We might want to run some code after the execution of the stream's finalization. To do so, we can use the `ZStream#ensuring` operator:

```scala mdoc:silent:nest
ZStream
  .finalizer(Console.printLine("Finalizing the stream").orDie)
  .ensuring(
    printLine("Doing some other works after stream's finalization").orDie
  )
  
// Output:
// Finalizing the stream
// Doing some other works after stream's finalization
```
