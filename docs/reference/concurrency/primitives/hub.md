---
id: hub
title: "Hub"
description: "Asynchronous message hub that broadcasts every published value to all subscribers, with back-pressured, dropping, sliding and unbounded strategies."
keywords:
  - "Broadcast"
  - "Publish-Subscribe"
  - "Message Hub"
  - "Back-pressure"
  - "Fiber Coordination"
  - "ZStream Integration"
---

import ThemedImage from '@theme/ThemedImage';

A `Hub` is an asynchronous message hub. Publishers can publish messages to the hub and subscribers can subscribe to receive messages from the hub.

Unlike a `Queue`, where each value offered to the [Queue](./queue.md) can be taken by _one_ taker, each value published to a hub can be received by _all_ subscribers. Whereas a `Queue` represents the optimal solution to the problem of how to _distribute_ values, a `Hub` represents the optimal solution to the problem of how to _broadcast_ them.

<ThemedImage
  alt="The values 1, 2 and 3 go in and two fibers read. Left, Queue, distribute: the values go into the Queue with offer, and each value has one arrow out of the Queue to one taker; here taker 1 gets 1 and 3, and taker 2 gets 2. Right, Hub, broadcast: the values go into the Hub with publish, and each value has two arrows out of the Hub, one to each subscriber, so subscriber 1 and subscriber 2 each get 1, 2, 3. Which taker gets which value depends on who takes first; together they get each value once. The Hub keeps one copy of each value until every subscriber has taken it. Each subscriber gets only what is published after its subscribe."
  sources={{
    light: '/img/hub-vs-queue-light.svg',
    dark: '/img/hub-vs-queue-dark.svg',
  }}
/>

A `Queue` gives each value to one taker; a `Hub` gives every value to every subscriber.

```scala mdoc:invisible
import zio._
```

The fundamental operators on a `Hub` are `Hub#publish` and `Hub#subscribe`:

```scala
sealed abstract class Hub[A] extends Enqueue[A] {
  def publish(a: A): UIO[Boolean]
  def subscribe: ZIO[Scope, Nothing, Dequeue[A]]
}
```

The `publish` operator returns a `ZIO` effect that publishes a message of type `A` to the hub and succeeds with a value describing whether the message was successfully published to the hub.

The `subscribe` operator returns a scoped `ZIO` effect that subscribes to the hub and unsubscribes from the hub when the scope is closed. Within the scope we have access to a `Dequeue`, which is a `Queue` that can only be dequeued from, that allows us to take messages published to the hub.

For example, we can use a hub to broadcast a message to multiple subscribers like this:

```scala mdoc:silent
Hub.bounded[String](2).flatMap { hub =>
  ZIO.scoped {
    hub.subscribe.zip(hub.subscribe).flatMap { case (left, right) =>
      for {
        _ <- hub.publish("Hello from a hub!")
        _ <- left.take.flatMap(Console.printLine(_))
        _ <- right.take.flatMap(Console.printLine(_))
      } yield ()
    }
  }
}
```

A subscriber will only receive messages that are published to the hub while it is subscribed. A message published while the hub has no subscribers is not kept, and `Hub#publish` still returns `true`. So if we want to make sure that a particular message is received by a subscriber we must take care that the subscription has completed before publishing the message to the hub.

We can do this by publishing a message to the hub within the scope of the subscription as in the example above or by using other coordination mechanisms such as completing a `Promise`  when scope has been opened.

Of course, in many cases such as subscribing to receive real time data we may not care about this because we are happy to just pick up with the most recent messages after we have subscribed. But for testing and simple applications this can be an important point to keep in mind.

## Constructing Hubs

The most common way to create a hub is with `Hub.bounded`, which returns an effect that creates a new hub with the specified requested capacity:

```scala
object Hub {
  def bounded[A](requestedCapacity: => Int): UIO[Hub[A]]
}
```

For maximum efficiency you should create hubs with capacities that are powers of two. The capacity is used as given, without rounding. The effects returned by `Hub.bounded`, `Hub.dropping` and `Hub.sliding` die with an `IllegalArgumentException` when the capacity is less than 1.

Just like a bounded queue, a bounded hub applies back pressure to publishers when it is at capacity, so publishers will semantically block on calls to `publish` if the hub is full.

All subscribers of a hub share one buffer. A slot in that buffer is freed only after every current subscriber has read it, so the slowest subscriber decides when a bounded or dropping hub is full.

The advantage of the back pressure strategy is that it guarantees that all subscribers will receive all messages published to the hub while they are subscribed. However, it does create the risk that a slow subscriber will slow down the rate at which messages are published and received by other subscribers.

If you do not want this you can create a hub with `Hub.dropping`:

```scala
object Hub {
  def dropping[A](requestedCapacity: => Int): UIO[Hub[A]]
}
```

A dropping hub will simply drop values published to it if the hub is at capacity, returning `false` on calls to `publish` if the hub is full to signal that the value was not successfully published.

The advantage of the dropping strategy is that publishers can continue to publish new values so when there is space in the hub the newest values can be published to the hub. However, subscribers are no longer guaranteed to receive all values published to the hub and a slow subscriber can still prevent messages from being published to the hub and received by other subscribers.

You can also create a hub with `Hub.sliding`:

```scala
object Hub {
  def sliding[A](requestedCapacity: => Int): UIO[Hub[A]]
}
```

A sliding hub will drop the oldest value if a new value is published to it and the hub is at capacity, so publishing will always succeed immediately.

The advantage of the sliding strategy is that a slow subscriber cannot slow down that rate at which messages are published to the hub or received by other subscribers. However, it creates the risk that slow subscribers may not receive all messages published to the hub.

Finally, you can create a hub with `Hub.unbounded`:

```scala
object Hub {
  def unbounded[A]: UIO[Hub[A]]
}
```

An unbounded hub is never at capacity so publishing to an unbounded hub always immediately succeeds. Its `capacity` is `Int.MaxValue`.

The advantage of an unbounded hub is that it combines the guarantees that all subscribers will receive all messages published to the hub and that a slow subscriber will not slow down the rate at which messages are published and received by other subscribers. However, it does this at the cost of potentially growing without bound if messages are published to the hub more quickly than they are taken by the slowest subscriber.

<ThemedImage
  alt="Four rows showing the shared buffer of a hub with capacity 2 after the values 1 to 5 are published while one subscriber never reads. Bounded keeps 1 and 2 and the publisher waits with 3. Dropping keeps 1 and 2 and drops 3, 4 and 5. Sliding keeps 4 and 5 and pushes out 1, 2 and 3. Unbounded keeps all five."
  sources={{ light: '/img/hub-strategies-light.svg', dark: '/img/hub-strategies-dark.svg' }}
/>

Each strategy leaves a different set of values in the shared buffer when a subscriber stops reading.

In general you should prefer bounded, dropping, or sliding hubs for this reason. However, unbounded hubs can be useful in certain situations where you do not know exactly how many values will be published to the hub but are confident that it will not exceed a reasonable size or want to handle that concern at a higher level of your application.

## Operators On Hubs

In addition to `publish` and `subscribe`, many of the same operators that are available on queues are available on hubs.

We can publish multiple values to the hub with `Hub#publishAll`, which publishes them in order and returns the ones it did not publish:

```scala
sealed abstract class Hub[A] extends Enqueue[A] {
  def publishAll[A1 <: A](as: Iterable[A1]): UIO[Chunk[A1]]
}
```

Only a dropping hub returns messages: a bounded hub suspends the publisher until every message is published, and a sliding hub drops older messages to make room.

We can check the capacity of the hub as well as the number of messages currently in the hub using `Hub#size` and `Hub#capacity`:

```scala
sealed abstract class Hub[A] extends Enqueue[A] {
  def capacity: Int
  def size: UIO[Int]
}
```

Note that `capacity` returns an `Int` because the capacity is set at hub creation and never changes. In contrast, `size` returns a `ZIO` effect that determines the current size of the hub since the number of messages in the hub can change over time.

We can also shut down the hub, check whether it has been shut down, or await its shut down. Shutting down a hub will shut down all the queues associated with subscriptions to the hub, properly propagating the shut down signal:

```scala
sealed abstract class Hub[A] extends Enqueue[A] {
  def awaitShutdown: UIO[Unit]
  def isShutdown: UIO[Boolean]
  def shutdown: UIO[Unit]
}
```

After `Hub#shutdown`, publishers suspended by back pressure resume with `true`, fibers suspended in `take` on a subscription are interrupted, and later calls to `Hub#publish` and `Hub#size` are interrupted. `Hub#subscribe` on a hub that is shut down returns a subscription that is already shut down.

A subscription is a `Dequeue`, so it has the taking operators of a queue: `Dequeue#take`, `Dequeue#takeAll`, `Dequeue#takeUpTo`, `Dequeue#takeN`, `Dequeue#takeBetween`, `Dequeue#poll`, `Dequeue#size` and `Dequeue#isEmpty`. To take exactly three of the messages published after subscribing:

```scala mdoc:silent
val firstThree: UIO[Chunk[Int]] =
  Hub.bounded[Int](8).flatMap { hub =>
    ZIO.scoped {
      hub.subscribe.flatMap { subscription =>
        hub.publishAll(List(1, 2, 3, 4)) *> subscription.takeN(3)
      }
    }
  }
```

A `Hub` has the offering operators of a [`Queue`](queue.md): `Hub#offer` and `Hub#offerAll` are aliases of `Hub#publish` and `Hub#publishAll`. The taking operators (`take`, `takeAll`, `poll`, and so on) are on the `Dequeue` that `Hub#subscribe` returns, so if you know how to use a `Queue` you already know how to use a `Hub`.

In fact, a `Hub` can be viewed as a `Queue` that can only be written to:

```scala
sealed abstract class Hub[A] extends Enqueue[A]
```

Here the `Enqueue` type represents a queue that can only be enqueued. Enqueing to the queue publishes a value to the hub, shutting down the queue shuts down the hub, and so on.

This can be extremely useful because it allows us to use a `Hub` anywhere we are currently using a `Queue` that we only write to.

For example, say we are using `ZStream#runIntoQueue` to send all elements of a stream of financial transactions to a `Queue` for processing by a downstream consumer:

```scala
final class ZStream[-R, +E, +A] {
  def runIntoQueue(queue: => Enqueue[Take[E, A]]): ZIO[R, Nothing, Unit]
}
```

We would now like to have multiple downstream consumers process each of these transactions, for example to persist them and log them in addition to applying our business logic to them. With `Hub` this is easy, because a `Hub[A]` is an `Enqueue[A]`: we pass the hub where the queue was:

```scala mdoc:compile-only
import zio._
import zio.stream._

final case class Transaction(id: Long, amount: BigDecimal)

def publishTransactions(
  transactions: ZStream[Any, Nothing, Transaction],
  hub: Hub[Take[Nothing, Transaction]]
): UIO[Unit] =
  transactions.runIntoQueue(hub)
```

All of the elements from the transaction stream will now be published to the hub. We can now have multiple downstream consumers process elements from the financial transactions stream with the guarantee that all downstream consumers will see all transactions in the stream, changing the topology of our data flow from one-to-one to one-to-many with a single line change.

## Hubs And Streams

Hubs play extremely well with streams.

We can create a `ZStream` from a subscription to a hub using `ZStream.fromHub`:

```scala
object ZStream {
  def fromHub[A](
    hub: => Hub[A],
    maxChunkSize: => Int = DefaultChunkSize
  ): ZStream[Any, Nothing, A]
}
```

This will return a stream that subscribes to receive values from a hub and then emits every value published to the hub while the subscription is active. When the stream ends the subscriber will automatically be unsubscribed from the hub.

There is also `ZStream.fromHubScoped`, which returns the stream in the context of a scoped effect:

```scala
object ZStream {
  def fromHubScoped[A](
    hub: => Hub[A],
    maxChunkSize: => Int = DefaultChunkSize
  ): ZIO[Scope, Nothing, ZStream[Any, Nothing, A]]
}
```

The scoped effect here describes subscribing to receive messages from the hub while the stream describes taking messages from the hub. This can be useful when we need to ensure that a consumer has subscribed before a producer begins publishing values.

Here is an example of using it:

```scala mdoc:reset:invisible
import zio._
import zio.stream._
```

```scala mdoc:silent
for {
  promise <- Promise.make[Nothing, Unit]
  hub     <- Hub.bounded[String](2)
  scoped  = ZStream.fromHubScoped(hub).tap(_ => promise.succeed(()))
  stream   = ZStream.unwrapScoped(scoped)
  fiber   <- stream.take(2).runCollect.fork
  _       <- promise.await
  _       <- hub.publish("Hello")
  _       <- hub.publish("World")
  _       <- fiber.join
} yield ()
```

Notice that in this case we used a `Promise` to ensure that the subscription had completed before publishing to the hub. The scoped `ZIO` in the return type of `fromHubScoped` made it easy for us to signal when the subscription had occurred by using `tap` and completing the `Promise`.

Of course in many real applications we don't need this kind of sequencing and just want to subscribe to receive new messages. In this case we can use the `fromHub` operator to return a `ZStream` that will automatically handle subscribing and unsubscribing for us.

There is also a `fromHubWithShutdown` variant that shuts down the hub itself when the stream ends. This is useful when the stream represents your main application logic and you want to shut down other subscriptions to the hub when the stream ends.

There are also scoped and `Chunk` variants. The `Chunk` variants read a `Hub[Chunk[A]]` and emit the elements of each chunk. The full set of `ZStream` constructors that read from a hub:

| Constructor                              | Subscribes                          | Shuts the hub down when the stream ends |
| ---------------------------------------- | ----------------------------------- | --------------------------------------- |
| `ZStream.fromHub`                        | when the stream runs                | no                                      |
| `ZStream.fromHubScoped`                  | in the scope of the returned effect | no                                      |
| `ZStream.fromHubWithShutdown`            | when the stream runs                | yes                                     |
| `ZStream.fromHubScopedWithShutdown`      | in the scope of the returned effect | yes                                     |
| `ZStream.fromChunkHub`                   | when the stream runs                | no                                      |
| `ZStream.fromChunkHubScoped`             | in the scope of the returned effect | no                                      |
| `ZStream.fromChunkHubWithShutdown`       | when the stream runs                | yes                                     |
| `ZStream.fromChunkHubScopedWithShutdown` | in the scope of the returned effect | yes                                     |

In addition to being able to create streams from subscriptions to hubs, there are a variety of ways to send values emitted by streams to hubs to build more complex data flow graphs.

The simplest of these is `ZStream#toHub`, which constructs a new hub and publishes each element emitted by the stream to that hub:

```scala
final class ZStream[-R, +E, +A] {
  def toHub[E1 >: E, A1 >: A](
    capacity: => Int
  ): ZIO[R with Scope, Nothing, Hub[Take[E1, A1]]]
}
```

The hub will be constructed with the `Hub.bounded` constructor using the specified capacity, and it is shut down when the scope closes.

If you want to send values emitted by a stream to an existing hub or a hub created using one of the other hub constructors you can use `ZStream#runIntoHub`:

```scala
final class ZStream[-R, +E, +A] {
  def runIntoHub[E1 >: E, A1 >: A](
    hub: => Hub[Take[E1, A1]]
  ): ZIO[R, Nothing, Unit]
}
```

A failure of the stream is published to the hub as a failed `Take`, so `ZStream#runIntoHub` itself does not fail.

There is an `runIntoHubScoped` variant of this if you want to send values to the hub in the context of a `Scope`.

Here is the example above adapted to publish values from a stream to the hub:

```scala mdoc:silent
for {
  promise <- Promise.make[Nothing, Unit]
  hub     <- Hub.bounded[Take[Nothing, String]](2)
  scoped  = ZStream.fromHubScoped(hub).tap(_ => promise.succeed(()))
  stream   = ZStream.unwrapScoped(scoped).flattenTake
  fiber   <- stream.take(2).runCollect.fork
  _       <- promise.await
  _       <- ZStream("Hello", "World").runIntoHub(hub)
  _       <- fiber.join
} yield ()
```

Notice that we created a `Hub` of `Take` values this time. `Take` is an algebraic data type that represents the different potential results of pulling from a stream, including the stream emitting a chunk of values, failing with an error, or being done.

Here we automatically unwrapped the `Take` values using the `flattenTake` operator on `ZStream`. In other cases where the subscriber was not a `ZStream` the `Take` value would allow the subscriber to observe whether the stream had emitted a value, failed with an error, or ended, and handle it appropriately.

You can also create a sink that sends values to a hub with `ZSink.fromHub`:

```scala
object ZSink {
  def fromHub[I](hub: => Hub[I]): ZSink[Any, Nothing, I, Nothing, Unit]
}
```

The sink will publish each value sent to the sink to the specified hub. Again there is a `fromHubWithShutdown` variant that will shut down the hub when the stream ends.

Finally, `Hub` is used internally to provide a highly efficient implementation of the `broadcast` family of operators, including `ZStream#broadcast` and `ZStream#broadcastDynamic`:

```scala
final class ZStream[-R, +E, +A] {
  def broadcast(
    n: => Int,
    maximumLag: => Int
  ): ZIO[R with Scope, Nothing, Chunk[ZStream[Any, E, A]]]
  def broadcastDynamic(
    maximumLag: => Int
  ): ZIO[R with Scope, Nothing, ZStream[Any, E, A]]
}
```

The `ZStream#broadcast` operator generates the specified number of new streams and broadcasts each value from the original stream to each of the new streams. The `ZStream#broadcastDynamic` operator yields one stream subscribed to the broadcast. To subscribe several consumers at different times, use `ZStream#broadcastedQueuesDynamic`, whose inner effect subscribes a new queue each time it runs:

```scala
final class ZStream[-R, +E, +A] {
  def broadcastedQueuesDynamic(
    maximumLag: => Int
  ): ZIO[R with Scope, Nothing, ZIO[R with Scope, Nothing, Dequeue[Take[E, A]]]]
}
```

`ZStream#broadcastedQueues(n, maximumLag)` is the queue-level form of `ZStream#broadcast`: it returns `n` subscriptions of `Take` values instead of `n` streams. A subscription returned by either queue-level operator stops receiving values when it is shut down.

You don't have to do anything with `Hub` to take advantage of these operators other than enjoy their optimized implementation in terms of `Hub`.

With `broadcast` and other `ZStream` operators that model distributing values to different streams and combining values from different streams it is straightforward to build complex data flow graphs, all while being as performant as possible.
