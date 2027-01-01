---
id: subscription-ref
title: "SubscriptionRef"
---

A `SubscriptionRef[A]` is a `Ref` that lets us subscribe to receive the current value along with all changes to that value. It lives in the `zio.stream` package:

```scala
import zio._
import zio.stream._

sealed trait SubscriptionRef[A] extends Ref.Synchronized[A] {
  def changes: ZStream[Any, Nothing, A]
}
```

We can use all the normal methods on `Ref.Synchronized` to `get`, `set`, or `modify` the current value.

The `changes` stream can be consumed to observe the current value as well as all changes to that value. Since `changes` is just a description of a stream, each time we run the stream we will observe the current value as of that point in time as well as all changes after that.

The `SubscriptionRef#changes` stream never ends on its own; use an operator such as `ZStream#take` or `ZStream#interruptWhen` to stop consuming. Every update publishes the value it writes, even if it equals the previous value (use `ZStream#changes`, as in `ref.changes.changes`, to skip consecutive repeats), and an update whose effect fails publishes nothing. Updates are applied one at a time, so all subscribers see them in the same order.

Each subscriber has an unbounded buffer: updates never wait for subscribers, so a subscriber that reads slower than the updates arrive keeps all unread values in memory. Use `ZStream#bufferSliding` or `ZStream#bufferDropping` (for example `ref.changes.bufferSliding(16)`) when only recent values matter.

To create a `SubscriptionRef` you can use the `SubscriptionRef.make` constructor, which makes a new `SubscriptionRef` with the specified initial value:

```scala
object SubscriptionRef {
  def make[A](a: => A): UIO[SubscriptionRef[A]]
}
```

A `SubscriptionRef` can be extremely useful to model some shared state where one or more observers must perform some action for all changes in that shared state. For example, in a functional reactive programming context the value of the `SubscriptionRef` might represent one part of the application state and each observer would need to update various user interface elements based on changes in that state.

To see how this works, let's create a simple example where a "server" repeatedly updates a value that is observed by multiple "clients".

```scala mdoc:invisible
import zio._
import zio.stream._
```

```scala mdoc
def server(ref: Ref[Long]): UIO[Nothing] =
  ref.update(_ + 1).forever
```

Notice that `server` just takes a `Ref` and does not need to know anything about `SubscriptionRef`. From its perspective it is just updating a value.

```scala mdoc
def client(changes: ZStream[Any, Nothing, Long]): UIO[Chunk[Long]] =
  for {
    n     <- Random.nextLongBetween(1, 200)
    chunk <- changes.take(n).runCollect
  } yield chunk
```

Similarly `client` just takes a `ZStream` of values and does not have to know anything about the source of these values. In this case we will simply observe a fixed number of values.

To wire everything together, we start the server, then start multiple instances of the client in parallel, and finally shut down the server when we are done. We also actually create the `SubscriptionRef` here.

```scala mdoc:compile-only
for {
  subscriptionRef <- SubscriptionRef.make(0L)
  server          <- server(subscriptionRef).fork
  chunks          <- ZIO.collectAllPar(List.fill(100)(client(subscriptionRef.changes)))
  _               <- server.interrupt
  _               <- ZIO.foreach(chunks)(chunk => Console.printLine(chunk))
} yield ()
```

This will ensure that each client observes the current value when it starts and all changes to the value after that.

Since the changes are just streams it is also easy to build much more complex programs using all the stream operators we are accustomed to. For example, we can transform these streams, filter them, or merge them with other streams.
