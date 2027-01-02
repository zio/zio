---
id: dependency-memoization
title: "Layers Are Shared by Default"
sidebar_label: "Dependency Memoization"
---

import ThemedImage from '@theme/ThemedImage';

Layer memoization allows a layer to be created once and used multiple times in the dependency graph. So if we use the same layer value twice, e.g. `(a >>> b) ++ (a >>> c)`, then the `a` layer will be allocated only once.

<ThemedImage
  alt="Four cases and how many times layer a is built. myApp.provide(a, b, c), one provide call, which is one build: a is built once. (a.fresh >>> b) ++ (a.fresh >>> c), fresh used twice: a is built twice. ZIO.service[A].provide(a) twice, two provide calls, which are two builds: a is built twice. a.memoize, then provide(aLayer) twice inside ZIO.scoped: a is built once. Sharing is per build: a provide call builds each layer value once. Two calls are two builds. fresh also builds every layer inside it again. memoize builds a on first use and releases it when the scope closes."
  sources={{
    light: '/img/layer-build-sharing-light.svg',
    dark: '/img/layer-build-sharing-dark.svg',
  }}
/>

The diagram compares the four cases below by how many times the layer `a` is built. Sharing happens inside one build, and every `provide` call is one build.

## Layers are Memoized by Default When Providing Globally

One important feature of a ZIO application is that layers are shared by default, meaning that if the same layer is used twice, and if we provide the layer [globally](overriding-dependency-graph.md#global-environment) the layer will only be allocated a single time. For every layer in our dependency graph, there is only one instance of it that is shared between all the layers that depend on it.

Sharing is by layer value: every place that uses the same `val` gets one instance within one `provide` or `provideLayer` call. A layer defined with `def`, or created twice (for example, two separate `ZLayer.succeed(...)` calls), is a different value each time and is built once for each.

For example, assume we have the three `A`, `B`, and `C` services. The implementation of both `B` and `C` are dependent on the `A` service:

```scala mdoc:silent
import zio._

trait A
trait B
trait C

case class BLive(a: A) extends B
case class CLive(a: A) extends C

val a: ZLayer[Any, Nothing, A] =
  ZLayer(ZIO.succeed(new A {}).debug("initialized"))

val b: ZLayer[A, Nothing, B] =
  ZLayer {
    for {
      a <- ZIO.service[A]
    } yield BLive(a)
  }

val c: ZLayer[A, Nothing, C] =
  ZLayer {
    for {
      a <- ZIO.service[A]
    } yield CLive(a)
  }
```

Although both `b` and `c` layers require the `a` layer, the `a` layer is instantiated only once. It is shared with both `b` and `c`:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  val myApp: ZIO[B & C, Nothing, Unit] =
    for {
      _ <- ZIO.service[B]
      _ <- ZIO.service[C]
    } yield ()
    
  // alternative: myApp.provideLayer((a >>> b) ++ (a >>> c))
  def run = myApp.provide(a, b, c) 
}
// Output (the object name and hash differ on each run):
// initialized: MainApp$$anon$1@62c8b8d3
```

### How `provide` Shares a Layer

When we pass individual layers to `provide`, the [debug tree](automatic-layer-construction.md#zlayer-debugging) shows a shared layer under every layer that needs it. For example, `Spoon.live` appears under both `Chocolate.live` and `Flour.live`. The tree only describes who needs whom: `provide` builds a shared layer once.

## Acquiring a Fresh Version

If we don't want to share a module, we should create a fresh, non-shared version of it through `ZLayer#fresh`.

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  val myApp: ZIO[B & C, Nothing, Unit] =
    for {
      _ <- ZIO.service[B]
      _ <- ZIO.service[C]
    } yield ()

  def run = myApp.provideLayer((a.fresh >>> b) ++ (a.fresh >>> c))
}
// Output (the object names and hashes differ on each run):
// initialized: MainApp$$anon$1@7eb282da
// initialized: MainApp$$anon$1@6397a26a
```

`fresh` also builds every layer inside it again, not just the layer it is applied to. A shared layer is released after the last layer that uses it is released.

### Fresh Layers in `provide`

With `provide` and `ZLayer.make`, we write a fresh layer once, even when several layers use it. How often it is built then depends on its inputs:

- A fresh layer without inputs is built once for each layer that uses it, and once more if the app uses it directly. In `myApp.provide(a.fresh, b, c)`, `b` and `c` each get their own `A`.
- A fresh layer with inputs is built once, and the layers that use it share it.

Suppose `d` also produces an `A`, but needs an input that `in` provides. There are two ways to give `b` and `c` their own `A` from `d`:

- `myApp.provide((in >>> d).fresh, b, c)` turns `in` and `d` into one fresh layer without inputs. `in` is built twice too.
- `myApp.provideLayer(((in >>> d.fresh) >>> b) ++ ((in >>> d.fresh) >>> c))` wires the layers by hand. `in` is built once and shared.

## Layers Are Not Memoized When Providing Locally

Every `provide` call is a separate build, so two separate calls do not share a layer, even if both provide it [locally](overriding-dependency-graph.md#local-environment). Inside one call the layer is still shared.

In the following example, we provide the `A` layer in two separate calls, so ZIO builds it twice:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  val myApp: ZIO[Any, Nothing, Unit] =
    for {
      _ <- ZIO.service[A].provide(a) // providing locally
      _ <- ZIO.service[A].provide(a) // providing locally
    } yield ()

  def run = myApp
}
// The output (the hashes differ on each run):
// initialized: MainApp$$anon$1@cd60bde
// initialized: MainApp$$anon$1@a984546
```

## Manual Memoization

We can memoize the `A` layer manually using the `ZLayer#memoize` operator. It will return a scoped effect that, if evaluated, will return the lazily computed result of this layer:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  val myApp: ZIO[Any, Nothing, Unit] =
    ZIO.scoped {
      a.memoize.flatMap { aLayer =>
        for {
          _ <- ZIO.service[A].provide(aLayer)
          _ <- ZIO.service[A].provide(aLayer)
        } yield ()
      }
    }
    
  def run = myApp
}
// The output (the hash differs on each run):
// initialized: MainApp$$anon$1@2bfc2bcc
```

```scala mdoc:invisible:reset

```
