---
id: thub
title: "THub"
description: "Transactional message hub for STM: publish to subscribers with Hub back-pressure strategies and scoped subscriptions."
keywords:
  - "Publish Subscribe"
  - "Transactional Message Hub"
  - "Back-Pressure Strategies"
  - "Scoped Subscription"
---

A `THub` is a transactional message hub. Publishers can publish messages to the hub and subscribers can subscribe to take messages from the hub.

A `THub` is an asynchronous message hub like `Hub` but it can participate in STM transactions. APIs are almost identical, but they are in the `STM` world rather than the `ZIO` world.

The fundamental operators on a `THub` are `publish` and `subscribe`:

```scala
sealed abstract class THub[A] extends TEnqueue[A] {
  def publish(a: A): USTM[Boolean]
  def subscribe: USTM[TDequeue[A]]
}
```

`THub.bounded`, `THub.dropping`, `THub.sliding` and `THub.unbounded` create hubs with the same back-pressure strategies as [`Hub`](../concurrency/primitives/hub.md). `THub#publishAll` publishes several messages in one transaction.

## Subscribing in a Scope

`THub#subscribe` returns a subscription, a `TDequeue`, that sees only the messages published after it was created. A subscription stays open until the subscriber shuts it down, and until then a bounded hub keeps the messages it has not taken. `THub#subscribeScoped` commits the subscription right away and shuts it down when the `Scope` closes, so the subscriber cannot forget:

```scala mdoc:silent
import zio._
import zio.stm._

val firstMessage: UIO[String] =
  for {
    hub     <- THub.bounded[String](16).commit
    message <- ZIO.scoped {
                 for {
                   inbox <- hub.subscribeScoped
                   _     <- hub.publish("hello").commit
                   first <- inbox.take.commit
                 } yield first
               }
  } yield message
```

A subscription has the type `TDequeue`, the consumer side of a transactional queue, which takes and peeks at messages and can also report its size and capacity and be shut down. A `THub` itself is a `TEnqueue`, the producer side, which offers messages and can also report its size and capacity and be shut down; `publish` and `publishAll` are the hub's names for `offer` and `offerAll`. See [Producer and Consumer Views](tqueue.md#producer-and-consumer-views) on the `TQueue` page.
