---
id: creating-channels
title: "Creating Channels"
---

`ZChannel` has several constructors and also built-in channels, where suitable to create more complex channels.

Without further ado, let's learn them one by one:

## `ZChannel.succeed`

Creates a channel that succeeds with a given done value, e.g. `ZChannel.succeed(42)`:

```scala mdoc:silent
import zio.stream._

val channel: ZChannel[Any, Any, Any, Any, Nothing, Nothing, Int] = 
  ZChannel.succeed(42)
```

This channel doesn't produce any data but succeeds with a done value of type `Int`. Let's try to `runCollect` this channel and see what happens:

```scala mdoc:compile-only
channel.runCollect.debug

// Output: 
//   (Chunk(),42)
```

```scala mdoc:invisible:reset

```

The output of the `runCollect` operation is a tuple of two elements: the first is a chunk of data that the channel produced, and the second is the done value. Because this channel doesn't produce any data, the first element is an empty chunk, but it has a 42 as the done value in the second element.

## `ZChannel.fail`

Creates a channel that fails with a given error, e.g. `ZChannel.fail(new Exception("error"))`:

```scala mdoc:compile-only
import java.io.IOException
import zio.stream._

val channel: ZChannel[Any, Any, Any, Any, Exception, Nothing, Nothing] = 
  ZChannel.fail(new Exception("error"))
```

## `ZChannel.write*`

Create a channel that writes given elements to the output port:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel.write(1).runCollect.debug
// Output: (Chunk(1),()) 

ZChannel.writeAll(1, 2, 3).runCollect.debug
// Output: (Chunk(1,2,3),()) 

ZChannel.writeChunk(Chunk(1, 2, 3)).runCollect.debug
// Output: (Chunk(1,2,3),()) 
```

## `ZChannel.read*`

Creates a channel that reads one element from the input port and returns it as its done value. `ZChannel.read` fails with `None` when upstream finishes or fails instead of writing an element.

Let's start with the simplest read operation, `ZChannel.read`:

```scala mdoc:compile-only
import zio.stream._

val read: ZChannel[Any, Any, Int, Any, None.type, Nothing, Int] = 
  ZChannel.read[Int]  
```

To test this channel, we can create a writer channel and then pipe that to the reader channel:

```scala mdoc:compile-only
import zio.stream._

val read = ZChannel.read[Int] 

(ZChannel.write(1) >>> read).runCollect.debug
// Output: (Chunk(),1)
```

In the above example, the writer channel writes the value 1 to the output port, and the reader channel reads the value from the input port and then returns it as a done value.

If we compose multiple read operations, we can read more values from the input port:

```scala mdoc:compile-only
import zio.stream._

val read = ZChannel.read[Int] 

(ZChannel.writeAll(1, 2, 3) >>> (read *> read)).runCollect.debug
// Output: (Chunk(),2) 

(ZChannel.writeAll(1, 2, 3) >>> (read *> read *> read)).runCollect.debug
// Output: (Chunk(),3) 
```

If we read more values than upstream writes, the extra read fails with `None`:

```scala mdoc:compile-only
import zio.stream._

val read = ZChannel.read[Int]

(ZChannel.write(1) >>> (read *> read)).runCollect.either.debug
// Output: Left(None)
```

`ZChannel.readOrFail(e)` is like `ZChannel.read`, but fails with `e` instead of `None` when upstream finishes or fails:

```scala mdoc:compile-only
import zio.stream._

val read = ZChannel.readOrFail[String, Int]("no more input")

(ZChannel.write(1) >>> (read *> read)).runCollect.either.debug
// Output: Left(no more input)
```

Another useful read operation is `ZChannel.readWith`. Using this operator, after reading a value from the input port, instead of returning it as a done value, we have the ability to pass the input value to another channel. It takes three functions: `in` receives the next element, `error` receives a typed upstream error, and `done` receives the upstream done value. A defect or an interruption from upstream makes the channel fail with that cause; `ZChannel.readWithCause` hands the whole `Cause` to its handler instead.

The following channel reads each element, writes it doubled, and calls itself again to read the next one:

```scala mdoc:compile-only
import zio.stream._

lazy val doubler: ZChannel[Any, String, Int, Any, String, Int, Any] =
  ZChannel.readWith(
    (n: Int) => ZChannel.write(n * 2) *> doubler,
    (err: String) => ZChannel.fail(err),
    (done: Any) => ZChannel.succeed(done)
  )

(ZChannel.writeAll(1, 2, 3) >>> doubler).runCollect.debug
// Output: (Chunk(2,4,6),())
```

The [Composing Channels](composing-channels.md) page builds more channels this way.

## `ZChannel.fromZIO`

Creates a channel that runs a ZIO effect and succeeds with its result, or fails with its error. The channel writes no output:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel.fromZIO(ZIO.succeed(42)).runCollect.debug
// Output: (Chunk(),42)
```

## `ZChannel.unwrap` and `ZChannel.unwrapScoped`

`ZChannel.unwrap` runs an effect that produces a channel and then continues as that channel. If the effect fails, the channel fails with its error:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel
  .unwrap(ZIO.succeed(3).map(n => ZChannel.writeAll((1 to n): _*)))
  .runCollect
  .debug
// Output: (Chunk(1,2,3),())
```

`ZChannel.unwrapScoped` does the same with a scoped effect: it runs the effect in a new scope and closes that scope when the produced channel finishes. In the following example, the resource is released when the inner channel finishes, before `runCollect` returns:

```scala mdoc:compile-only
import zio._
import zio.stream._

val resource: ZIO[Scope, Nothing, String] =
  ZIO.acquireRelease(ZIO.debug("acquire").as("resource"))(_ => ZIO.debug("release"))

ZChannel
  .unwrapScoped[Any](resource.map(r => ZChannel.write(r)))
  .runCollect
  .debug
// Output:
// acquire
// release
// (Chunk(resource),())
```

## `ZChannel.scoped`

Creates a channel that runs a scoped effect in a new scope, writes its result as the only output element, and closes the scope when the channel is closed:

```scala mdoc:compile-only
import zio._
import zio.stream._

val resource: ZIO[Scope, Nothing, String] =
  ZIO.acquireRelease(ZIO.debug("acquire").as("resource"))(_ => ZIO.debug("release"))

ZChannel.scoped[Any](resource).runCollect.debug
// Output:
// acquire
// release
// (Chunk(resource),())
```

If the effect fails, the scope is closed and the channel fails with that error.

## `ZChannel.suspend`

Creates a channel lazily: the channel is built each time it runs, not when `ZChannel.suspend` is called. This matters when building the channel reads mutable state, such as an iterator. In the following example, each run creates a fresh iterator, so both runs write all three elements:

```scala mdoc:compile-only
import zio.stream._

def fromIterator(it: => Iterator[Int]): ZChannel[Any, Any, Any, Any, Nothing, Int, Unit] =
  ZChannel.suspend {
    val iterator = it
    def loop: ZChannel[Any, Any, Any, Any, Nothing, Int, Unit] =
      if (iterator.hasNext) ZChannel.write(iterator.next()) *> loop
      else ZChannel.unit
    loop
  }

val numbers = fromIterator(Iterator(1, 2, 3))

numbers.runCollect.debug *> numbers.runCollect.debug
// Output:
// (Chunk(1,2,3),())
// (Chunk(1,2,3),())
```
