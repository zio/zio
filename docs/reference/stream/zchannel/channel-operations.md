---
id: channel-operations
title: "Channel Operations"
---

## Piping

The values from the output port of the first channel are passed to the input port of the second channel when we pipe a channel to another channel:

```scala mdoc:compile-only
import zio.stream._

(ZChannel.writeAll(1,2,3) >>> (ZChannel.read[Int] <*> ZChannel.read[Int])).runCollect.debug
// Output: (Chunk(),(1,2))
```

## Sequencing

In order to sequence channels, we can use the `ZChannel#flatMap` operator. When we use the `flatMap` operator, we have the ability to chain two channels together. After the first channel is finished, we can create a new channel based on the terminal value of the first channel:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel
  .fromZIO(
    Console.readLine("Please enter a number: ").map(_.toInt)
  )
  .flatMap {
    case n if n < 0 => ZChannel.fail("Number must not be negative")
    case n          => ZChannel.writeAll((0 to n): _*)
  }
  .runCollect
  .debug
// Sample Output:
// Please enter a number: 5
// (Chunk(0,1,2,3,4,5),())
```

## Concatenating

Suppose there is a channel that creates a new channel for each element of the outer channel and emits them to the output port. We can use `concatOut` to concatenate all the inner channels into a single channel:

```scala mdoc:compile-only
import zio.stream._

ZChannel
  .writeAll("a", "b", "c")
  .mapOut { l =>
    ZChannel.writeAll((1 to 3).map(i => s"$l$i"):_*) 
  }
  .concatOut
  .runCollect
  .debug
// Output: (Chunk(a1,a2,a3,b1,b2,b3,c1,c2,c3),())
```

We can do the same with `ZChannel.concatAll`:

```scala mdoc:compile-only
import zio.stream._

ZChannel
  .concatAll(
    ZChannel
      .writeAll("a", "b", "c")
      .mapOut { l =>
        ZChannel.writeAll((1 to 3).map(i => s"$l$i"): _*)
      }
  )
  .runCollect
  .debug
  
// Output: (Chunk(a1,a2,a3,b1,b2,b3,c1,c2,c3),())
```

## Zipping

We have two categories of `zip` operators. The sequential ones below run the second channel after the first one finishes. The parallel ones, `ZChannel#zipPar`, `ZChannel#zipParLeft` and `ZChannel#zipParRight`, run both channels at the same time and combine their done values the same way.

1. `zip`/`<*>` operator:

```scala mdoc:silent
import zio.stream._

val first = ZChannel.writeAll(1, 2, 3) *> ZChannel.succeed("Done!")
val second = ZChannel.writeAll(4, 5, 6) *> ZChannel.succeed("Bye!")

(first <*> second).runCollect.debug
// Output: (Chunk(1,2,3,4,5,6),(Done!,Bye!))
```

2. `zipRight`/`*>` operator:

```scala mdoc:compile-only
(first *> second).runCollect.debug
// Output: (Chunk(1,2,3,4,5,6),Bye!)
```

3. `zipLeft`/`<*` operator:

```scala mdoc:compile-only
(first <* second).runCollect.debug
// Output: (Chunk(1,2,3,4,5,6),Done!)
```

```scala mdoc:invisible:reset

```

## Mapping

### Mapping The Terminal Done Value (`OutDone`)

The ordinary `map` operator is used to map the done value of a channel:

```scala mdoc:compile-only
import zio.stream._

ZChannel.writeAll(1, 2, 3).map(_ => 5).runCollect.debug 
// (Chunk(1,2,3),5)
```

### Mapping The Done Value of The Input Port (`InDone`)

To map the done value of the input port, we use the `contramap` operator:

```scala mdoc:compile-only
import zio.stream._

(ZChannel.succeed("5") >>>
  ZChannel
    .readWith(
      (i: Int) => ZChannel.write(i),
      (_: Any) => ZChannel.unit,
      (d: Int) => ZChannel.succeed(d * 2)
    )
    .contramap[String](_.toInt)).runCollect.debug
// Output: (Chunk(),10)
```

### Mapping The Error Value of The Output Port (`OutErr`)

To map the failure value of a channel, we use the `mapError` operator:

```scala mdoc:compile-only
import zio._
import zio.stream._

val channel =
  ZChannel
    .fromZIO(Console.readLine("Please enter your name: "))
    .mapError(_.toString)
```

### Mapping The Output Elements of a Channel (`OutElem`)

To map the output elements of a channel, we use the `mapOut` operator:

```scala mdoc:compile-only
import zio.stream._

ZChannel.writeAll(1,2,3).mapOut(_ * 2).runCollect.debug
// Output: (Chunk(2,4,6),())
```

### Mapping The Input Elements of a Channel (`InElem`)

To map the input elements of a channel, we use the `contramapIn` operator:

```scala mdoc:compile-only
import zio.stream._

(ZChannel.write("123") >>> ZChannel.read[Int].contramapIn[String](_.toInt * 2)).runCollect.debug
// Output: (Chunk(),246)
```

### Mapping Output Elements With an Effect

`ZChannel#mapOutZIO` runs an effect for each output element, one element at a time. `ZChannel#mapOutZIOPar(n)` runs the effect on up to `n` elements at the same time and still writes the results in the order of the input elements. If the effect fails, the running effects are interrupted and the channel fails with that error. In the following example, later elements finish their effect sooner, but the output keeps the input order:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel
  .writeAll(1, 2, 3, 4, 5)
  .mapOutZIOPar(2)(i => ZIO.succeed(i * 10).delay((6 - i).millis))
  .runCollect
  .debug
// Output: (Chunk(10,20,30,40,50),())
```

`ZChannel#mapOutZIOParUnordered` is the same, but writes each result as soon as it is ready.

## Merging

Merge operators are used to merge multiple channels into a single channel. They are used to combine the output port of channels concurrently. Every time any of the channels produces a value, the output port of the resulting channel will produce a value.

Assume we have the following channel:

```scala mdoc:silent
import zio._
import zio.stream._

def iterate(
    from: Int,
    to: Int
): ZChannel[Any, Any, Any, Any, Nothing, Int, Unit] =
  if (from <= to)
    ZChannel.write(from) *>
      ZChannel.fromZIO(
        Random
          .nextLongBounded(1000)
          .flatMap(delay => ZIO.sleep(Duration.fromMillis(delay)))
      ) *> iterate(from + 1, to)
  else ZChannel.unit
```

Now let's merge some channels:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel
  .mergeAllUnbounded(
    ZChannel.writeAll(
      iterate(1, 3),
      iterate(4, 6),
      iterate(7, 9)
    )
  )
  .mapOutZIO(i => Console.print(i + " "))
  .runDrain
// Sample output: 1 4 7 8 2 3 5 6 9
```

`ZChannel.mergeAllUnbounded` is `ZChannel.mergeAll` with no limit on concurrency (`n = Int.MaxValue`): every inner channel written by the outer channel starts running at once, with the default output buffer of 16 elements. Use `ZChannel.mergeAll` with a finite `n` when the outer channel can write many inner channels.

We have another operator called `ZChannel.mergeAll`, which allows us to specify the buffer size, the concurrency level, and also the strategy for merging the channels.

Note that if we want to merge channels sequentially, we can use the `zip` or `flatMap` operators:

```scala mdoc:silent
import zio.stream._

(iterate(1, 3) <*> iterate(4, 6) <*> iterate(7, 9)).runCollect.debug
// Output: (Chunk(1,2,3,4,5,6,7,8,9),())
```

```scala mdoc:invisible:reset

```

## Collecting

1. `collectElements` collects all the elements of the channel along with its done value as a tuple and returns a new channel with a terminal value of that tuple:

```scala mdoc:compile-only
import zio.stream._

ZChannel.writeAll(1,2,3,4,5)
  .collectElements
  .runCollect
  .debug
// Output: (Chunk(),(Chunk(1,2,3,4,5),()))
```

2. `emitCollect` is like the `collectElements` operator, but it emits the result of the collection to the output port of the new channel:

```scala mdoc:compile-only
import zio.stream._

ZChannel.writeAll(1,2,3,4,5)
  .emitCollect
  .runCollect
  .debug
// Output: (Chunk((Chunk(1,2,3,4,5),())),())
```

## Converting

We can convert a channel to other data types using the `ZChannel#to*` methods:

- `ZChannel#toStream`
- `ZChannel#toPipeline`
- `ZChannel#toSink`
- `ZChannel#toPull`

`ZChannel.toQueue(queue)` and `ZChannel.toHub(hub)` go the other way: they create a channel that reads its input and offers each element to the given queue or hub, then offers the upstream `Exit` when upstream ends.

## concatMap

`concatMap` is a combination of two operators: mapping and concatenation. Using this operator, we can map every emitted element of a channel (outer channel) to a new channel (inner channels), and then concatenate all the inner channels into a single channel. The concatenation is done **sequentially**, so we use this operator when the order of the elements is important:

```scala mdoc:compile-only
import zio.stream._

ZChannel
  .writeAll("a", "b", "c")
  .concatMap { l =>
    def inner(from: Int, to: Int): ZChannel[Any, Any, Any, Any, Nothing, String, Unit] =
      if (from <= to) ZChannel.write(s"$l$from") *> inner(from + 1, to)
      else ZChannel.unit  
    inner(0, 5)
  }
  .runCollect
  .debug
// Output: (Chunk(a0,a1,a2,a3,a4,a5,b0,b1,b2,b3,b4,b5,c0,c1,c2,c3,c4,c5),())
```

In the above example, we create a new channel for every element of the outer channel. The new inner channel is responsible for emitting from zero to five with the label of the outer channel. When an inner channel is done, it moves to the next inner channel sequentially. There is a similar operator called `mergeMap` that works in parallel and doesn't preserve the order of the elements.

## mergeMap

`mergeMap` is a combination of two operators: mapping and merging. Using this operator, we can map every emitted element of a channel (outer channel) to a new channel (inner channel), and then run up to `n` inner channels at the same time (the first argument), merging their outputs into a single channel. `bufferSize` (the second argument) is the capacity of the output queue, and `MergeStrategy.BackPressure` waits for a running inner channel to finish before starting another when `n` are running. The order of the elements is not preserved, so we use this operator when the order is not important:

```scala mdoc:compile-only
import zio.stream._
import zio.stream.ZChannel._

ZChannel
  .writeAll("a", "b", "c")
  .mergeMap(8, 1, MergeStrategy.BackPressure) { l =>
    def inner(
        from: Int,
        to: Int
    ): ZChannel[Any, Any, Any, Any, Nothing, String, Unit] =
      if (from <= to) ZChannel.write(s"$l$from") *> inner(from + 1, to)
      else ZChannel.unit
    inner(0, 5)
  }
  .runCollect
  .debug
// Non-deterministic output: (Chunk(a0,a1,a2,b0,b1,b2,b3,c0,b4,c1,a3,c2,b5,a4,c3,c4,a5,c5),())
```

## collect

`collect` is a combination of two operations: filtering and mapping. Using this operator, we can filter the elements of a channel using a partial function, and then map the filtered elements:

```scala mdoc:compile-only
import zio.stream._

ZChannel
  .writeAll((1 to 10): _*)
  .collect { case i if i % 3 == 0 => i * 2 }
  .runCollect
  .debug
// Output: (Chunk(6,12,18),())
```

## Error Handling

`ZChannel#catchAll` switches to a fallback channel when the channel fails with a typed error. The elements written before the failure stay in the output, and the fallback channel continues from there:

```scala mdoc:compile-only
import zio.stream._

(ZChannel.writeAll(1, 2) *> ZChannel.fail("boom"))
  .catchAll(e => ZChannel.write(0) *> ZChannel.succeed(s"recovered from $e"))
  .runCollect
  .debug
// Output: (Chunk(1,2,0),recovered from boom)
```

`ZChannel#catchAll` and `ZChannel#orElse`, which ignores the error and switches to the given channel, handle typed errors only: a defect or an interruption is passed on unchanged. `ZChannel#catchAllCause` receives the full `Cause` instead.

## Resources

`ZChannel#ensuring` attaches a finalizer that runs once the channel has started, whether it succeeds, fails or is interrupted. `ZChannel#ensuringWith` passes the channel's `Exit` to the finalizer:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel
  .writeAll(1, 2, 3)
  .ensuring(ZIO.debug("finalizer"))
  .runCollect
  .debug
// Output:
// finalizer
// (Chunk(1,2,3),())
```

`ZChannel.acquireReleaseWith(acquire)(release)(use)` runs `acquire` uninterruptibly, continues as the channel that `use` creates from the acquired value, and runs `release` when that channel finishes, fails or is interrupted. If `acquire` fails, the channel fails with that error and `release` does not run:

```scala mdoc:compile-only
import zio._
import zio.stream._

ZChannel
  .acquireReleaseWith(ZIO.debug("open").as("file.txt"))(name => ZIO.debug(s"close $name")) { name =>
    ZChannel.writeAll(s"$name: line 1", s"$name: line 2")
  }
  .runCollect
  .debug
// Output:
// open
// close file.txt
// (Chunk(file.txt: line 1,file.txt: line 2),())
```
