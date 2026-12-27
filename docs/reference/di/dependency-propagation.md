---
id: dependency-propagation
title: "Dependency Propagation"
---

import ThemedImage from '@theme/ThemedImage';

When we write an application, our application has a lot of dependencies. We need a way to provide implementations and to feed and propagate all dependencies throughout the whole application. We can solve the propagation problem by using _ZIO environment_.

During the development of an application, we don't care about implementations. Incrementally, when we use various effects with different requirements on their environment, all parts of our application compose together, and at the end of the day we have a ZIO effect which requires some services as an environment. Before we run this effect, for example as the `run` of a `ZIOAppDefault`, we provide implementations of these services.

ZIO has some facilities for doing this. `ZIO#provideEnvironment` is the core operation: it feeds a `ZEnvironment[R]` to an effect that requires `R`. The other `provide*` methods build that environment from layers.

Notice that the act of `provide`ing an effect with its environment, eliminates the environment dependency in the resulting effect type, represented by type `Any` of the resulting environment.

<ThemedImage
  alt="Pick a ZIO provide method by what you have. Start from the question: which do you have? Layers for every service: provide. Layers for some services, leaving the rest in the type: provideSome. One layer that builds everything: provideLayer. A ready ZEnvironment: provideEnvironment. Three one-line notes sit under the picture."
  sources={{
    light: '/img/provide-method-choice-light.svg',
    dark: '/img/provide-method-choice-dark.svg',
  }}
/>

Pick the method by what you already have: layers for every service, some layers, one layer, or a ready environment.

## Using `ZIO#provideEnvironment` Method

The `ZIO#provideEnvironment` takes an instance of `ZEnvironment[R]` and provides it to the `ZIO` effect which eliminates its dependency on `R`:

```scala
trait ZIO[-R, +E, +A] {
  def provideEnvironment(r: => ZEnvironment[R])(implicit trace: Trace): IO[E, A]
}
```

This is similar to dependency injection, and the `provide*` function can be thought of as _inject_.

```scala mdoc:invisible:reset
import zio._
```

Assume we have the following services:

```scala mdoc:silent:nest
trait EmailService {
  def send(email: String, content: String): UIO[Unit]
}

object EmailService {
  def send(email: String, content: String) = ZIO.serviceWithZIO[EmailService](_.send(email, content))
}
```

Let's write a simple program using `EmailService` service:

```scala mdoc:silent:nest
val app: ZIO[EmailService, Nothing, Unit] = EmailService.send("john@doe.com", "Hello John!")
```

We can `provide` implementation of `EmailService` service into the `app` effect:

```scala mdoc:silent:nest
val emailService = new EmailService {
  override def send(email: String, content: String): UIO[Unit] = ???
}

val effect = app.provideEnvironment(ZEnvironment(emailService))
```

Most of the time, we don't use `ZIO#provideEnvironment` directly to provide our services; instead, we use `ZLayer` to construct the dependency graph of our application, then we use `ZIO#provide`, `ZIO#provideSome`, `ZIO#provideLayer` and `ZIO#provideSomeLayer` (and `ZIO#provideSomeAuto` on Scala 3) to propagate dependencies into the environment of our ZIO effect.

## Using `ZIO#provide` Method

Unlike `ZIO#provideEnvironment`, which takes a `ZEnvironment[R]`, `ZIO#provide` takes the layers the effect needs, in any order, wires them into one layer at compile time, and returns an effect that needs nothing.

<ThemedImage
  alt="An app needs two services, Foo and Bar, so its effect type is ZIO of Foo and Bar. The provide call, given FooLive.layer and BarLive.layer, removes both services, and the effect type becomes ZIO of Any, which needs nothing. Only the requirement changes; the effect's body does not."
  sources={{
    light: '/img/provide-removes-requirements-light.svg',
    dark: '/img/provide-removes-requirements-dark.svg',
  }}
/>

The diagram shows the effect before and after `provide`: the body stays the same, and only the requirement changes.

Assume we have written this piece of program that requires `Foo` and `Bar` services:

```scala mdoc:silent:nest
trait Foo {
  def foo(): UIO[String]
}

object Foo {
  def foo(): ZIO[Foo, Nothing, String] = ZIO.serviceWithZIO[Foo](_.foo())
}

case class FooLive() extends Foo {
  override def foo(): UIO[String] = ZIO.succeed("foo")
}

object FooLive {
  val layer: ULayer[Foo] = ZLayer.succeed(FooLive())
}

trait Bar {
  def bar(): UIO[Int]
}

object Bar {
  def bar(): ZIO[Bar, Nothing, Int] = ZIO.serviceWithZIO[Bar](_.bar())
}

case class BarLive() extends Bar {
  override def bar(): UIO[Int] = ZIO.succeed(1)
}

object BarLive {
  val layer: ULayer[Bar] = ZLayer.succeed(BarLive())
}

val myApp: ZIO[Foo & Bar, Nothing, Unit] = for {
  foo  <- Foo.foo()
  bar  <- Bar.bar()
  _    <- ZIO.debug(s"foo: $foo, bar: $bar")
} yield ()
```

We provide implementations of `Foo`, `Bar` services to the `myApp` effect by using `ZIO#provide` method:

```scala mdoc:silent:nest
val mainEffect: ZIO[Any, Nothing, Unit] = 
  myApp.provide(FooLive.layer, BarLive.layer)
```

As we see, the type of our effect converted from `ZIO[Foo & Bar, Nothing, Unit]` which requires two services to `ZIO[Any, Nothing, Unit]` effect which doesn't require any services.

## Using `ZIO#provideSome` Method

Sometimes we have written a program, and we don't want to provide all its requirements. In these cases, we can use `ZIO#provideSome` to partially apply some layers to the `ZIO` effect.

In the previous example, if we just want to provide the `Foo`, we should use `ZIO#provideSome`:

```scala mdoc:compile-only
val mainEffectSome: ZIO[Bar, Nothing, Unit] = 
  myApp.provideSome[Bar](FooLive.layer)
```

:::caution
Pass the part of the environment you do not provide as the type argument, here `Bar`. On Scala 3, `ZIO#provideSomeAuto` infers it.
:::

## Using `ZIO#provideSomeAuto` Method

In Scala 3 enhanced version of `ZIO#provideSome` is introduced. The `ZIO#provideSomeAuto` method automatically infers the remaining type of the effect.

```scala
val mainEffectSomeAuto =
  myApp.provideSomeAuto(FooLive.layer) // No need to provide `Bar` anywhere
```

## Using `ZIO#provideLayer` Method

`ZIO#provideLayer` takes one layer that outputs everything the effect needs. It builds the layer and provides its output to the effect. We compose the layer by hand, so the compiler does not check the graph for us as it does for `ZIO#provide`:

```scala mdoc:compile-only
val mainEffectLayer: ZIO[Any, Nothing, Unit] =
  myApp.provideLayer(FooLive.layer ++ BarLive.layer)
```

## Using `ZIO#provideSomeLayer` Method

`ZIO#provideSomeLayer[R0]` provides part of the environment with one layer and leaves the remainder `R0` in the environment of the resulting effect:

```scala mdoc:compile-only
val mainEffectSomeLayer: ZIO[Bar, Nothing, Unit] =
  myApp.provideSomeLayer[Bar](FooLive.layer)
```

## Using `ZIO#provideSomeEnvironment` Method

`ZIO#provideSomeEnvironment[R0]` takes a function from the `ZEnvironment[R0]` that the resulting effect will require to the `ZEnvironment[R]` that the original effect needs. It is useful for adding to, or changing, the environment without a layer:

```scala mdoc:compile-only
val mainEffectSomeEnv: ZIO[Bar, Nothing, Unit] =
  myApp.provideSomeEnvironment[Bar](_.add[Foo](FooLive()))
```

## Providing With a Layer Directly

A layer can also be applied to an effect directly. `layer(effect)` provides the services that the layer outputs and keeps the layer's own requirements in the environment of the result:

```scala mdoc:compile-only
val mainEffectApply: ZIO[Bar, Nothing, Unit] =
  FooLive.layer(myApp)
```
