# Batch and Debounce Stream Events

> Group stream events into batches by size or time with groupedWithin, and act only after events stop arriving with debounce.

A stream of events, such as clicks, log lines or sensor readings, rarely suits the system that receives it. A database wants a few large writes, not thousands of small ones. A search box wants one request when the user stops typing, not one per key. In this guide we handle both cases with two `ZStream` operators: `ZStream#groupedWithin(n, d)` collects events into batches that are sent when they reach `n` events or when `d` passes, whichever comes first, and `ZStream#debounce(d)` passes on an event only after `d` goes by without a newer one.

| You want to                                                       | Use                                    |
| ----------------------------------------------------------------- | -------------------------------------- |
| Send events in batches of a fixed size                            | `ZStream#grouped(n)`                   |
| Send events in batches, but never hold one for longer than a time | `ZStream#groupedWithin(n, d)`          |
| Batch by total size (such as bytes) instead of by count           | `ZStream#aggregateAsyncWithin(sink, schedule)` |
| Act on the last event once the events stop arriving               | `ZStream#debounce(d)`                  |

## The Problem

Suppose a service receives events and stores each one in a database. The first attempt writes every event as soon as it arrives:

```scala
import zio._
import zio.stream._

final case class Event(id: Int)

def insertRow(event: Event): UIO[Unit] = ZIO.sleep(20.millis)

def events: ZStream[Any, Nothing, Event] = ZStream.fromIterable((1 to 1000).map(Event(_)))

val store: UIO[Unit] = events.mapZIO(insertRow).runDrain
```

Every write pays the full cost of a round trip to the database, so 1000 events pay that cost 1000 times. A database can usually take 100 rows in one call for little more than the price of one row. The obvious fix is to group the events first, but a group of a fixed size has its own problem: when events arrive slowly, the last events of a group wait until enough newer events arrive to fill it.

The rest of this guide fixes this, and then turns to the opposite need: ignoring a burst of events and acting once on the last one. Every program below is a simulation that prints the time at which each event and batch arrives, so no database is needed. A `Timeline` (a small helper in the example project) prints that time in milliseconds since the program started. Times vary by a few tens of milliseconds from run to run, and the first stream in a program starts a little later than the others.

## Prerequisites

Add ZIO and ZIO Streams to your build:

```scala
// ZIO core: Clock, Schedule and the effects that run in each batch
libraryDependencies += "dev.zio" %% "zio"         % "2.1.27"
// ZIO Streams: grouped, groupedWithin and debounce
libraryDependencies += "dev.zio" %% "zio-streams" % "2.1.27"
```

We assume you can build and run a simple `ZStream`. The [ZStream reference](../../reference/stream/zstream/index.md) covers that, and [Streams Are Chunked by Default](../../reference/stream/zstream/streams-are-chunked-by-default.md) explains the chunks that matter in the debounce section.

## Batching by Size with grouped

`ZStream#grouped(n)` collects the elements of a stream into `Chunk`s of `n` elements. Each `Chunk` is one batch:

```scala
import zio._
import zio.stream._

val batches: ZStream[Any, Nothing, Chunk[Int]] =
  ZStream.range(1, 8).grouped(3)
```

Running `batches` with `runCollect` gives `Chunk(Chunk(1, 2, 3), Chunk(4, 5, 6), Chunk(7))`. The last batch is shorter than `n` when the stream ends before it fills up. That is fine when the stream is finite and fast. It is a problem when events arrive slowly, because a batch is sent only when it is full or when the stream ends. The program below sends events 1 to 4 at 300-millisecond intervals, and then the stream stays open for 3 seconds without sending anything. The batch size is 3:

```
  461 ms  event 1 arrives
  780 ms  event 2 arrives
 1081 ms  event 3 arrives
 1086 ms  batch sent: [1, 2, 3]
 1387 ms  event 4 arrives
 4407 ms  batch sent: [4]
 4421 ms  stream ended
```

Event 4 arrives at 1387 ms, but its batch goes out at 4407 ms, when the stream ends. If the stream never ended, event 4 would wait for two more events. For a live stream of events, we need a time limit as well.

<details>
<summary>GroupedExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/GroupedExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Groups a slow stream into batches of 3 with `grouped`. Events 1 to 3 arrive
 * 300 ms apart, event 4 arrives next, and then the stream stays open for 3
 * seconds without sending anything. The batch holding event 4 is not sent until
 * the stream ends.
 */
object GroupedExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      events    = Events.every(300.millis, 4) ++ ZStream.fromZIO(ZIO.sleep(3.seconds)).drain
      _ <- events
             .tap(n => timeline.log(s"event $n arrives"))
             .grouped(3)
             .tap(batch => timeline.log(s"batch sent: ${batch.mkString("[", ", ", "]")}"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()
}
```

</details>

## Batching by Size or Time with groupedWithin

`ZStream#groupedWithin(n, d)` ends a batch when it holds `n` events, or when `d` passes, whichever comes first. The reference page [groupedWithin](../../reference/stream/zstream/operations.md#groupedwithin) gives the one-line description; here we measure what it does:

```scala
import zio._
import zio.stream._

def events: ZStream[Any, Nothing, Int] = ZStream.range(1, 100)

val batches: ZStream[Any, Nothing, Chunk[Int]] =
  events.groupedWithin(4, 1.second)
```

### The Size Trigger and the Time Trigger

First, a burst: 10 events arrive 20 milliseconds apart, and the limits are 4 events or 1 second. The size limit is reached long before the second is over:

```
A burst: 10 events, 20 ms apart
  133 ms  event 1 arrives
  158 ms  event 2 arrives
  180 ms  event 3 arrives
  202 ms  event 4 arrives
  224 ms  event 5 arrives
  233 ms  batch sent: [1, 2, 3, 4]
  250 ms  event 6 arrives
  272 ms  event 7 arrives
  294 ms  event 8 arrives
  299 ms  batch sent: [5, 6, 7, 8]
  315 ms  event 9 arrives
  337 ms  event 10 arrives
  343 ms  batch sent: [9, 10]
  352 ms  stream ended
```

Every batch has 4 events, and each is sent as soon as it is full. The last batch holds the 2 events that are left. It is sent at 343 ms, right after event 10, which is the end of the stream: a partial batch is not held back when the stream ends.

Next, a trickle: 6 events arrive 400 milliseconds apart, with the same limits. Now a second passes before 4 events can arrive, so the time limit decides:

```
A trickle: 6 events, 400 ms apart
  402 ms  event 1 arrives
  804 ms  event 2 arrives
 1010 ms  batch sent: [1, 2]
 1205 ms  event 3 arrives
 1611 ms  event 4 arrives
 2012 ms  event 5 arrives
 2014 ms  batch sent: [3, 4]
 2415 ms  event 6 arrives
 2418 ms  batch sent: [5, 6]
 2420 ms  stream ended
```

The batches hold 2 events each. The first two are sent about one second after the one before, not when they fill, and the last is sent when the stream ends, at 2418 ms. Compare this with the `ZStream#grouped` program above, where event 4 waits 3 seconds: here every event goes out within about a second of its arrival.

<details>
<summary>GroupedWithinExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/GroupedWithinExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Shows both triggers of `groupedWithin(4, 1.second)`: a fast burst that fills
 * batches by size, and a trickle where the timer ends each batch.
 */
object GroupedWithinExample extends ZIOAppDefault {

  def show(label: String, events: ZStream[Any, Nothing, Int]): UIO[Unit] =
    for {
      _        <- Console.printLine(label).orDie
      timeline <- Timeline.make
      _ <- events
             .tap(n => timeline.log(s"event $n arrives"))
             .groupedWithin(4, 1.second)
             .tap(batch => timeline.log(s"batch sent: ${batch.mkString("[", ", ", "]")}"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()

  val run =
    show("A burst: 10 events, 20 ms apart", Events.every(20.millis, 10)) *>
      show("A trickle: 6 events, 400 ms apart", Events.every(400.millis, 6))
}
```

</details>

### When the Timer Starts and Empty Batches

The timer does not start at the first event of a batch. It starts when the stream starts, and it starts again each time a batch is sent. In the trickle above, the first batch goes out at 1010 ms, one second after the stream starts, even though its first event arrives at 402 ms. The second batch goes out at 2014 ms, one second after the first.

What happens when the timer runs out while no event is waiting? The next program uses a limit of 10 events or 1 second. Events 1 and 2 arrive 1.5 seconds after the start, then nothing arrives for 3.5 seconds, then event 3 arrives and the stream ends:

```
 1655 ms  event 1 arrives
 1684 ms  batch sent: [1]
 1720 ms  event 2 arrives
 2688 ms  batch sent: [2]
 5221 ms  event 3 arrives
 5224 ms  batch sent: [3]
 5239 ms  stream ended
```

This run shows three facts:

- **No empty batch is sent.** During the quiet time before event 1, and between 2688 ms and 5221 ms, the timer runs out several times and nothing is sent.
- **An element that arrives after the timer ran out is sent at once, as a batch of its own.** Event 1 and event 3 both arrive late and are sent within a few tens of milliseconds.
- **The timer then starts again from the batch that was sent.** Event 2 arrives at 1720 ms, 36 milliseconds after batch `[1]`, so it waits for the next full second.

A longer `d` gives fewer, fuller batches and a longer delay; a shorter `d` gives more, smaller batches and a shorter delay.

<details>
<summary>TimerExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/TimerExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Measures the edge cases of `groupedWithin(10, 1.second)`: when the timer
 * starts, whether a batch is ever empty, and what happens to a partial batch
 * when the stream ends.
 *
 * Events 1 and 2 arrive 1.5 seconds after the start, then nothing arrives for
 * 3.5 seconds, then event 3 arrives and the stream ends.
 */
object TimerExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      _ <- Events
             .steps[Int]((1500.millis, 1), (50.millis, 2), (3500.millis, 3))
             .tap(n => timeline.log(s"event $n arrives"))
             .groupedWithin(10, 1.second)
             .tap(batch => timeline.log(s"batch sent: ${batch.mkString("[", ", ", "]")}"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()
}
```

</details>

## Writing Each Batch in One Call

A batch is a `Chunk` of events, so `ZStream#mapZIO` over the batches runs one effect per batch. This is the fix for the problem we started with: one database call for each batch instead of one for each event:

```scala
import zio._
import zio.stream._

final case class Event(id: Int)

def insertBatch(batch: Chunk[Event]): UIO[Unit] = ZIO.sleep(400.millis)

def events: ZStream[Any, Nothing, Event] = ZStream.fromIterable((1 to 1000).map(Event(_)))

val store: UIO[Unit] =
  events
    .groupedWithin(100, 500.millis)
    .mapZIO(insertBatch)
    .runDrain
```

Choose the batch size from what the receiver accepts in one call, such as the maximum rows in an `INSERT` or the maximum messages in one request. Choose the time from how long an event may wait before it is stored.

The stream does not keep reading while a write runs. The next program groups 20 events, 50 milliseconds apart, into batches of 5, and each write takes 400 milliseconds:

```
  205 ms  event 1 arrives
  273 ms  event 2 arrives
  324 ms  event 3 arrives
  376 ms  event 4 arrives
  428 ms  event 5 arrives
  453 ms  write starts: 5 rows (1 to 5)
  480 ms  event 6 arrives
  531 ms  event 7 arrives
  583 ms  event 8 arrives
  635 ms  event 9 arrives
  687 ms  event 10 arrives
  739 ms  event 11 arrives
  854 ms  write done
  857 ms  write starts: 5 rows (6 to 10)
  909 ms  event 12 arrives
  961 ms  event 13 arrives
 1013 ms  event 14 arrives
 1064 ms  event 15 arrives
 1116 ms  event 16 arrives
 1258 ms  write done
 1261 ms  write starts: 5 rows (11 to 15)
 1312 ms  event 17 arrives
 1363 ms  event 18 arrives
 1414 ms  event 19 arrives
 1466 ms  event 20 arrives
 1661 ms  write done
 1664 ms  write starts: 5 rows (16 to 20)
 2064 ms  write done
```

While the first write runs, events 6 to 11 arrive and the batch of events 6 to 10 is ready. Then the stream stops reading: no event arrives between 739 ms and 909 ms, and event 12 arrives only after the first write is done. The events would take one second to arrive, but the last write finishes at 2064 ms, because the writes are slower than the events. When the writes cannot keep up, the source feels it as back-pressure. If that is too slow, make the batches larger.

<details>
<summary>WriteBatchesExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/WriteBatchesExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Writes each batch of events to a simulated database with one call. A write
 * takes 400 ms, and the events arrive every 50 ms, faster than the writes can
 * keep up with. The log shows what the stream does while a write runs.
 */
object WriteBatchesExample extends ZIOAppDefault {

  final case class Event(id: Int)

  def writeBatch(timeline: Timeline, batch: Chunk[Event]): UIO[Unit] =
    timeline.log(s"write starts: ${batch.size} rows (${batch.head.id} to ${batch.last.id})") *>
      ZIO.sleep(400.millis) *>
      timeline.log("write done")

  val run =
    for {
      timeline <- Timeline.make
      _ <- Events
             .every(50.millis, 20)
             .tap(n => timeline.log(s"event $n arrives"))
             .map(Event(_))
             .groupedWithin(5, 500.millis)
             .mapZIO(writeBatch(timeline, _))
             .runDrain
    } yield ()
}
```

</details>

## Acting After a Quiet Period with debounce

Sometimes the goal is not to keep every event but to act on the last one of a burst. A search box should search for "zio stream", not for each of the ten texts the user passes through while typing. `ZStream#debounce(d)` holds each element for `d`. If a newer element arrives within `d`, the new one replaces the held one, and the wait starts again. The [Debouncing](../../reference/stream/zstream/operations.md#debouncing) reference section describes the operator in one paragraph:

```scala
import zio._
import zio.stream._

def keystrokes: ZStream[Any, Nothing, String] = ZStream("z", "zi", "zio")

def search(text: String): UIO[Unit] = ZIO.unit

val searches: UIO[Unit] =
  keystrokes
    .debounce(500.millis)
    .mapZIO(search)
    .runDrain
```

In the next program, the user types "zio", pauses for 900 milliseconds, and types "zio stream". The text after each key is an event, and a search starts after 500 milliseconds without typing:

```
  184 ms  typed:    z
  357 ms  typed:    zi
  508 ms  typed:    zio
 1013 ms  search:   zio
 1410 ms  typed:    zio s
 1562 ms  typed:    zio st
 1714 ms  typed:    zio str
 1865 ms  typed:    zio stre
 2017 ms  typed:    zio strea
 2169 ms  typed:    zio stream
 2671 ms  search:   zio stream
 2686 ms  stream ended
```

There are two searches, each 500 milliseconds after the last key of its burst. The texts "z" and "zi" are replaced, because the next key comes within 500 milliseconds. The search for "zio" starts at 1013 ms, because the 900-millisecond pause is longer than 500 milliseconds. The last event is not emitted at once when the stream ends: "zio stream" waits for its quiet period too, and comes out at 2671 ms.

:::warning
`ZStream#debounce` drops the events it replaces. Use it only when the last event of a burst is all you need. When every event must be processed, use `ZStream#groupedWithin`.
:::

<details>
<summary>DebounceExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/DebounceExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Shows `debounce(500.millis)` on a user typing "zio", pausing for 900 ms, and
 * then typing "stream". A search starts only after 500 ms without typing.
 */
object DebounceExample extends ZIOAppDefault {

  val typing: ZStream[Any, Nothing, String] =
    Events.steps(
      (100.millis, "z"),
      (150.millis, "zi"),
      (150.millis, "zio"),
      (900.millis, "zio s"),
      (150.millis, "zio st"),
      (150.millis, "zio str"),
      (150.millis, "zio stre"),
      (150.millis, "zio strea"),
      (150.millis, "zio stream")
    )

  val run =
    for {
      timeline <- Timeline.make
      _ <- typing
             .tap(text => timeline.log(s"typed:    $text"))
             .debounce(500.millis)
             .tap(text => timeline.log(s"search:   $text"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()
}
```

</details>

## Debouncing Elements in the Same Chunk

`ZStream#debounce` looks at chunks, not at single elements. Elements that arrive in the same chunk count as one burst, and only the last one of the chunk is held. A stream often delivers several elements in one chunk, for example when it reads a file or a network buffer, so this matters when the events are far apart in time but share a chunk.

The next program sends 6 events 700 milliseconds apart, which is longer than the quiet period of 500 milliseconds, so none of them should be dropped. First each event is a chunk of its own, then the stream is regrouped into chunks of 3 with `ZStream#rechunk(3)`, which waits until it has 3 events:

```
One event per chunk:
  781 ms  event 1 arrives
 1297 ms  debounce emits 1
 1486 ms  event 2 arrives
 1990 ms  debounce emits 2
 2188 ms  event 3 arrives
 2690 ms  debounce emits 3
 2889 ms  event 4 arrives
 3392 ms  debounce emits 4
 3591 ms  event 5 arrives
 4094 ms  debounce emits 5
 4293 ms  event 6 arrives
 4795 ms  debounce emits 6
Chunks of 3 events (rechunk(3)):
 2107 ms  event 1 arrives
 2109 ms  event 2 arrives
 2109 ms  event 3 arrives
 2613 ms  debounce emits 3
 4213 ms  event 4 arrives
 4214 ms  event 5 arrives
 4215 ms  event 6 arrives
 4716 ms  debounce emits 6
```

With one event per chunk, all 6 events come out. With chunks of 3, only 3 and 6 come out, the last element of each chunk. Events 1 and 2 arrive at the same moment as event 3, so they count as part of its burst.

To debounce by time, make every event its own chunk before `ZStream#debounce`. A `ZStream#rechunk(1)` in front of `ZStream#debounce` does that:

```scala
import zio._
import zio.stream._

def events: ZStream[Any, Nothing, Int] = ZStream.range(1, 100)

val debounced: ZStream[Any, Nothing, Int] =
  events.rechunk(1).debounce(500.millis)
```

`ZStream#rechunk(1)` cannot restore the time between events that arrived together in one chunk. It only stops `ZStream#debounce` from treating events that arrive later as part of a chunk they were never in.

<details>
<summary>ChunkRuleExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/ChunkRuleExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Shows the chunk rule of `debounce`: elements that arrive in one chunk count
 * as one burst, so only the last element of the chunk is held. Six events
 * arrive 700 ms apart, which is longer than the quiet period of 500 ms. When
 * each event is its own chunk, every event comes out. When the stream is
 * regrouped into chunks of 3, only the last event of each chunk does.
 */
object ChunkRuleExample extends ZIOAppDefault {

  def show(label: String, events: ZStream[Any, Nothing, Int]): UIO[Unit] =
    for {
      _        <- Console.printLine(label).orDie
      timeline <- Timeline.make
      _ <- events
             .tap(n => timeline.log(s"event $n arrives"))
             .debounce(500.millis)
             .tap(n => timeline.log(s"debounce emits $n"))
             .runDrain
    } yield ()

  val events: ZStream[Any, Nothing, Int] = Events.every(700.millis, 6)

  val run =
    show("One event per chunk:", events) *>
      show("Chunks of 3 events (rechunk(3)):", events.rechunk(3))
}
```

</details>

## Choosing Between debounce, throttle and groupedWithin

The three operators all change when events leave a stream, but they answer different questions. The program below runs each of them on the same events: a burst of 4 events 100 milliseconds apart (`a1` to `a4`), 1.5 seconds of quiet, and a second burst of 2 events (`b1` and `b2`):

```
events.debounce(500.millis)
  989 ms  a4
 2588 ms  b2
events.throttleShape(1, 500.millis)(_.size.toLong)
  113 ms  a1
  717 ms  a2
 1319 ms  a3
 1921 ms  a4
 3422 ms  b1
 4023 ms  b2
events.groupedWithin(10, 1.second)
 1042 ms  [a1, a2, a3, a4]
 2035 ms  [b1, b2]
```

`ZStream#debounce` keeps the last event of each burst and drops the rest. `ZStream#throttleShape` keeps every event but delays them, so that no two leave less than 500 milliseconds apart. `ZStream#groupedWithin` keeps every event and sends them together.

| Operator                      | What it does                                                  | Keeps                          | Use it to                                        |
| ----------------------------- | ------------------------------------------------------------- | ------------------------------ | ------------------------------------------------ |
| `ZStream#debounce(d)`         | Waits until `d` passes without a newer event                  | Only the last event of a burst | Search as the user types, save after edits stop  |
| `ZStream#throttleShape(n, d)` | Spaces events out so that at most `n` leave in each `d`       | Every event, delayed           | Stay under the rate limit of an external service |
| `ZStream#groupedWithin(n, d)` | Collects events until there are `n` of them or `d` passes | Every event, in batches        | Write many events in one call                    |

[Limit the Rate of Calls to an External Service](rate-limit-calls.md) covers `ZStream#throttleShape` and the `rechunk(1)` it needs, in the same way as this guide covers `ZStream#debounce`.

<details>
<summary>CompareExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/CompareExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Runs `debounce`, `throttleShape` and `groupedWithin` on the same events: a
 * burst of 4 events 100 ms apart, 1.5 seconds of quiet, and a second burst of 2
 * events.
 */
object CompareExample extends ZIOAppDefault {

  val events: ZStream[Any, Nothing, String] =
    Events.steps(
      (100.millis, "a1"),
      (100.millis, "a2"),
      (100.millis, "a3"),
      (100.millis, "a4"),
      (1500.millis, "b1"),
      (100.millis, "b2")
    )

  def show[A](label: String, f: ZStream[Any, Nothing, String] => ZStream[Any, Nothing, A]): UIO[Unit] =
    for {
      _        <- Console.printLine(label).orDie
      timeline <- Timeline.make
      _        <- f(events).tap(a => timeline.log(a.toString)).runDrain
    } yield ()

  val run =
    show("events.debounce(500.millis)", _.debounce(500.millis)) *>
      show("events.throttleShape(1, 500.millis)(_.size.toLong)", _.throttleShape(1, 500.millis)(_.size.toLong)) *>
      show("events.groupedWithin(10, 1.second)", _.groupedWithin(10, 1.second).map(_.mkString("[", ", ", "]")))
}
```

</details>

## Batching by Weight

Sometimes the limit is not a count of events but a total size, such as bytes in one request. `ZStream#groupedWithin(n, d)` is `ZStream#aggregateAsyncWithin` with a sink that collects `n` elements and a schedule that fires every `d`. We can give `ZStream#aggregateAsyncWithin` another [sink](../../reference/stream/zsink/index.md) to change the size rule. `ZSink.foldWeighted(z)(costFn, max)(f)` folds elements into a value until the total cost reaches `max`:

```scala
import zio._
import zio.stream._

final case class Message(text: String) {
  def size: Int = text.length
}

def messages: ZStream[Any, Nothing, Message] =
  ZStream(Message("hello"), Message("world"))

val upTo10Bytes: ZSink[Any, Nothing, Message, Message, Chunk[Message]] =
  ZSink.foldWeighted[Message, Chunk[Message]](Chunk.empty)((_, m) => m.size.toLong, 10)(_ :+ _)

val batches: ZStream[Any, Nothing, Chunk[Message]] =
  messages.aggregateAsyncWithin(upTo10Bytes, Schedule.spaced(1.second))
```

The sink here starts a new batch when the next message would take the total over 10 bytes. The program below sends six messages of 4, 4, 4, 2, 8 and 2 bytes:

```
  439 ms  batch of 8 bytes: [aaaa, bbbb]
  598 ms  batch of 6 bytes: [cccc, dd]
  700 ms  batch of 10 bytes: [eeeeeeee, ff]
```

The first batch holds two messages and not three, because the third would bring the total to 12. The last batch is sent when the stream ends, and the one-second limit does not matter in this run.

<details>
<summary>WeightedExample.scala</summary>

```scala title="zio-examples/batch-debounce/src/main/scala/batchdebounce/WeightedExample.scala" showLineNumbers
package batchdebounce

import zio._
import zio.stream._

/**
 * Batches messages by their total size instead of by their count: a batch is
 * sent when adding the next message would take it over 10 bytes, or after 1
 * second.
 */
object WeightedExample extends ZIOAppDefault {

  final case class Message(text: String) { def size: Int = text.length }

  val messages: ZStream[Any, Nothing, Message] =
    Events.steps(
      (100.millis, Message("aaaa")),
      (100.millis, Message("bbbb")),
      (100.millis, Message("cccc")),
      (100.millis, Message("dd")),
      (100.millis, Message("eeeeeeee")),
      (100.millis, Message("ff"))
    )

  val upTo10Bytes: ZSink[Any, Nothing, Message, Message, Chunk[Message]] =
    ZSink.foldWeighted[Message, Chunk[Message]](Chunk.empty)((_, m) => m.size.toLong, 10)(_ :+ _)

  val run =
    for {
      timeline <- Timeline.make
      _ <- messages
             .aggregateAsyncWithin(upTo10Bytes, Schedule.spaced(1.second))
             .tap { batch =>
               timeline.log(s"batch of ${batch.map(_.size).sum} bytes: ${batch.map(_.text).mkString("[", ", ", "]")}")
             }
             .runDrain
    } yield ()
}
```

</details>

## Running the Examples

The companion source files for this guide live in the `zio-examples/batch-debounce` directory of the ZIO repository. Clone the repository and run any program with sbt:

```bash
git clone https://github.com/zio/zio.git
cd zio/zio-examples/batch-debounce
sbt "runMain batchdebounce.GroupedWithinExample"
```

The other programs are `GroupedExample`, `TimerExample`, `WriteBatchesExample`, `DebounceExample`, `ChunkRuleExample`, `CompareExample` and `WeightedExample`. All of them live in the `batchdebounce` package, next to the `Events.scala` and `Timeline.scala` helpers.

## Going Further

- The [Grouping](../../reference/stream/zstream/operations.md#grouping) and [Aggregation](../../reference/stream/zstream/operations.md#aggregation) sections of the stream reference list the other ways to group and aggregate a stream.
- [Process a Large File with ZIO Streams](../tutorials/process-a-large-file-with-zio-streams.md) uses `ZStream#groupedWithin` on a file read as a stream.
- [Limit the Rate of Calls to an External Service](rate-limit-calls.md) covers throttling.
- The [ZSink reference](../../reference/stream/zsink/index.md) lists the sinks that you can pass to `ZStream#aggregateAsyncWithin`.
