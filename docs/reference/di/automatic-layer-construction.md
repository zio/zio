---
id: automatic-layer-construction
title: "Automatic Layer Construction"
---

import ThemedImage from '@theme/ThemedImage';

ZIO also has an automatic layer construction facility, which takes care of building dependency graphs from the individual layers and building blocks. So instead of manually composing layers together to build the final layer, we can only provide individual layers to the ZIO application, and it will do the rest.

The automatic layer construction takes place at the _compile-time_, so if there is a problem in providing a layer, we will receive an error or warning message. The macro reports a missing layer, two layers for the same type, or a cycle between layers as a compile error, and an unused layer as a compile warning. So it helps us to diagnose the problem; see [Compile-Time Errors and Warnings](#compile-time-errors-and-warnings). Additionally, it has a way to print the dependency graph using built-in debug layers.

## Providing Individual Layers to a ZIO Application

When we provide individual layers using `ZIO#provide` or `ZIO#provideSome` (and `ZIO#provideSomeAuto` on Scala 3) to a ZIO application, the compiler will create the dependency graph automatically from the provided layers:

:::info
We have a [separate section](dependency-propagation.md) that describes different methods for providing layers to the ZIO application.
:::

Assume we have written the following services (`Cake`, `Chocolate`, `Flour`, and `Spoon`):

```scala mdoc:silent
import zio._

trait Cake

object Cake {
  val live: ZLayer[Chocolate & Flour, Nothing, Cake] =
    ZLayer.fromFunction((_: Chocolate, _: Flour) => new Cake {})
}

trait Spoon

object Spoon {
  val live: ULayer[Spoon] =
    ZLayer.succeed(new Spoon {})
}

trait Chocolate

object Chocolate {
  val live: ZLayer[Spoon, Nothing, Chocolate] =
    ZLayer.service[Spoon].project(_ => new Chocolate {})
}

trait Flour

object Flour {
  val live: ZLayer[Spoon, Nothing, Flour] =
    ZLayer.service[Spoon].project(_ => new Flour {})
}
```

The `Cake` service has the following dependency graph:

<ThemedImage
  alt="ZLayer.Debug.tree prints: Cake.live, with Chocolate.live and Flour.live under it, and Spoon.live under each of those. From the same layers, provide builds this graph: Spoon.live, built once and shared, goes to Chocolate.live and to Flour.live, and both go to Cake.live. The tree lists who needs whom, so Spoon.live appears twice; provide builds it once. Each arrow goes from a layer to the one that needs it. It is the same graph that ZLayer.Debug.mermaid draws."
  sources={{
    light: '/img/layer-sharing-light.svg',
    dark: '/img/layer-sharing-dark.svg',
  }}
/>

`Chocolate.live` and `Flour.live` both need `Spoon.live`, and `provide` builds it once and shares it, even though the [debug tree](#zlayer-debugging) lists it under each of them.

Now we can write an application that uses the `Cake` service as below:

```scala mdoc:silent
import zio._

import java.io.IOException

val myApp: ZIO[Cake, IOException, Unit] = for {
  cake <- ZIO.service[Cake]
  _    <- Console.printLine(s"Yay! I baked a cake with flour and chocolate: $cake")
} yield ()
```

The type of `myApp` indicates we should provide `Cake` to this ZIO application to run it. Let's give it that and see what happens:

```scala mdoc:fail:silent
object MainApp extends ZIOAppDefault {
  def run =
    myApp.provide(Cake.live)
}

// error:
// 
// ──── ZLAYER ERROR ────────────────────────────────────────────────────
// 
//  Please provide layers for the following 2 types:
// 
//    Required by Cake.live
//    1. Chocolate
//    2. Flour
//    
// ──────────────────────────────────────────────────────────────────────
```

Here are the errors that will be printed:

```
──── ZLAYER ERROR ────────────────────────────────────────────────────

 Please provide layers for the following 2 types:

   Required by Cake.live
   1. Chocolate
   2. Flour
   
──────────────────────────────────────────────────────────────────────
```

It says that we missed providing `Chocolate` and `Flour` layers. Now let's add these two missing layers:

```scala mdoc:fail:silent
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    myApp.provide(
      Cake.live,
      Chocolate.live,
      Flour.live
    )
}

// error:
// 
// ──── ZLAYER ERROR ────────────────────────────────────────────────────
// 
// Please provide a layer for the following type:
// 
// Required by Flour.live
// 1. Spoon
// 
// Required by Chocolate.live
// 1. Spoon
// 
// ──────────────────────────────────────────────────────────────────────
```

Again, the compiler asks us to provide another dependency called `Spoon`:

```
──── ZLAYER ERROR ────────────────────────────────────────────────────

Please provide a layer for the following type:

Required by Flour.live
1. Spoon

Required by Chocolate.live
1. Spoon

──────────────────────────────────────────────────────────────────────
```

Finally, our application compiles without any errors:

```scala mdoc
import zio._

object CakeApp extends ZIOAppDefault {
  def run =
    myApp.provide(
      Cake.live,
      Chocolate.live,
      Flour.live,
      Spoon.live  
    )
}
```

Note that the order of dependencies doesn't matter. We can provide them in any order.

Now, let's compare the automatic layer construction with the manual one:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  val layers: ULayer[Cake] =
      (((Spoon.live >>> Chocolate.live) ++ (Spoon.live >>> Flour.live)) >>> Cake.live)

  def run = myApp.provideLayer(layers)

}
```

```scala mdoc:invisible:reset
import zio._
import java.io.IOException
```

```scala mdoc:invisible:nest
trait Cake
object Cake {
  val live: ZLayer[Chocolate & Flour, Nothing, Cake] =
    ZLayer.fromFunction((_: Chocolate, _: Flour) => new Cake {})
}

trait Spoon
object Spoon {
  val live: ULayer[Spoon] = ZLayer.succeed(new Spoon {})
}

trait Chocolate
object Chocolate {
  val live: ZLayer[Spoon, Nothing, Chocolate] =
    ZLayer.service[Spoon].project(_ => new Chocolate {})
}

trait Flour
object Flour {
  val live: ZLayer[Spoon, Nothing, Flour] =
    ZLayer.service[Spoon].project(_ => new Flour {})
}

val myApp: ZIO[Cake, IOException, Unit] =
  ZIO.service[Cake].unit
```

## Compile-Time Errors and Warnings

`ZIO#provide`, `ZIO#provideSome` and `ZLayer.make` check the layers when the program is compiled. Each problem has its own message.

### Missing Layer

When a layer needs a type that no provided layer outputs, the macro reports a compile error that lists the missing type and the layers that require it. We saw this error in the `Cake` example above. When we use `provideSome`, the message also suggests adding the missing types to the remainder type:

```scala mdoc:fail:silent
import zio._

val app: ZIO[Any, Nothing, Cake] =
  ZIO.service[Cake].provideSome[Spoon](Cake.live, Flour.live)
```

The compiler reports:

```
──── ZLAYER ERROR ────────────────────────────────────────────────────

 Please provide a layer for the following type:

   Required by Cake.live
   1. Chocolate

 Alternatively, you may add them to the remainder type ascription:

   provideSome[Chocolate]

──────────────────────────────────────────────────────────────────────
```

### Ambiguous Layers

A required type must be produced by exactly one layer. If we provide two layers that output the same type, the macro cannot decide which one to use and reports a compile error:

```scala mdoc:fail:silent
import zio._

val anotherSpoon: ULayer[Spoon] = ZLayer.succeed(new Spoon {})

val app: ZIO[Any, Nothing, Cake] =
  ZIO.service[Cake].provide(
    Cake.live,
    Chocolate.live,
    Flour.live,
    Spoon.live,
    anotherSpoon
  )
```

The compiler reports:

```
──── ZLAYER ERROR ────────────────────────────────────────────────────

 Ambiguous layers! I cannot decide which to use.
 You have provided more than one layer for the following type:

   Spoon is provided by:
      1. Spoon.live
      2. anotherSpoon

──────────────────────────────────────────────────────────────────────
```

If two different services need two different implementations of the same type, we cannot pass both layers to `provide`. We compose these parts by hand instead, as in [An Example of Providing Different Implementations of the Same Service](examples.md#an-example-of-providing-different-implementations-of-the-same-service).

### Subtype Matching

The macro matches each required type with a layer whose output is that type or a subtype of it. A layer of type `ULayer[Chocolate]` satisfies a requirement for `Chocolate`, and so does a layer of type `ULayer[DarkChocolate]` when `DarkChocolate` extends `Chocolate`. If two provided layers match the same required type, the macro reports them as ambiguous.

### Circular Dependencies

If a layer requires another layer that in turn requires the first one, the macro reports a compile error that shows the cycle:

```scala mdoc:fail:silent
import zio._

trait X
trait Y

val x: ZLayer[Y, Nothing, X] = ZLayer.fromFunction((_: Y) => new X {})
val y: ZLayer[X, Nothing, Y] = ZLayer.fromFunction((_: X) => new Y {})

val app: ZIO[X, Nothing, Unit] = ZIO.unit

val program: ZIO[Any, Nothing, Unit] =
  app.provide(x, y)
```

The compiler reports:

```
──── ZLAYER ERROR ────────────────────────────────────────────────────

  Circular Dependency Detected

 A layer simultaneously requires and is required by another:

   ◉ x
   ╰─◉ y
     ╰─ ◉ x

──────────────────────────────────────────────────────────────────────
```

### Unused Layers

If we provide a layer that no other layer or the effect needs, the macro reports a compile warning that names the layer. The program still compiles:

```scala mdoc:compile-only
import zio._

trait Egg

val egg: ULayer[Egg] = ZLayer.succeed(new Egg {})

val app: ZIO[Any, Nothing, Cake] =
  ZIO.service[Cake].provide(
    Cake.live,
    Chocolate.live,
    Flour.live,
    Spoon.live,
    egg
  )
```

The compiler prints the following warning:

```
──── ZLAYER WARNING ──────────────────────────────────────────────────

 You have provided more than is required.
 You may remove the following layer:

   1. egg

──────────────────────────────────────────────────────────────────────
```

Two more warnings concern `ZIO#provideSome`. If the remainder type of `provideSome` is empty (for example `provideSome[Any]`), the macro says that `provideSome` is unnecessary and suggests `provide`:

```
──── ZLAYER WARNING ──────────────────────────────────────────────────

 You are using provideSome unnecessarily.
 The layer is fully satisfied.
 Simply use provide instead.

──────────────────────────────────────────────────────────────────────
```

If the remainder type names a type that neither the effect nor any provided layer needs, it lists that type:

```
──── ZLAYER WARNING ──────────────────────────────────────────────────

 You have provided more arguments to provideSome than is required.
 You may remove the following type:

   1. Egg

──────────────────────────────────────────────────────────────────────
```

The layers a program provides only for their side effects are never reported as unused; see [Layers That Run Only for Their Side Effects](#layers-that-run-only-for-their-side-effects).

### Layers Passed as Calls to Methods With By-Name Parameters (Scala 2)

On Scala 2, a layer argument that is a call to a method with by-name parameters, such as `logged(Spoon.live)` for `def logged(l: => ULayer[Spoon]): ULayer[Spoon]`, is rejected with a compile error that shows two rewrites. We can assign the result of the call to a `val` and pass the `val`, or change the by-name parameter to a function parameter (`l: () => ULayer[Spoon]`). Scala 3 has no such restriction.

## Layers That Run Only for Their Side Effects

Some layers exist only for their side effects, for example installing a logger or starting a background job. No other layer requires their output, so the macro would report them as unused. A layer whose output is `Unit` is different: it is always built and never reported as unused. `ZLayer#unit` turns any layer into such a layer, so to run a layer only for its side effects we pass `layer.unit` to `provide`:

```scala mdoc:compile-only
import zio._

trait Metrics

object Metrics {
  val live: ZLayer[Any, Nothing, Metrics] =
    ZLayer.fromZIO(ZIO.debug("Starting the metrics reporter").as(new Metrics {}))
}

val app: ZIO[Cake, Nothing, Unit] =
  ZIO.service[Cake].unit.provide(
    Cake.live,
    Chocolate.live,
    Flour.live,
    Spoon.live,
    Metrics.live.unit
  )
```

## Automatically Assembling Layers

1. **ZLayer.make[R]** — Using `ZLayer.make[R]`, we can provide a type `R` and then provide individual layers as arguments, it will automatically assemble these layers to create a layer of type `R`.

For example, we can create a `Cake` layer as below:

```scala mdoc:compile-only
import zio._

val cakeLayer: ZLayer[Any, Nothing, Cake] =
  ZLayer.make[Cake](
    Cake.live,
    Chocolate.live,
    Flour.live,
    Spoon.live
  )
```

We can also create a layer for intersections of services:

```scala mdoc:compile-only
import zio._

val chocolateAndFlourLayer: ZLayer[Any, Nothing, Chocolate & Flour] =
  ZLayer.make[Chocolate & Flour](
    Chocolate.live,
    Flour.live,
    Spoon.live
  )
```

2. **ZLayer.makeSome[R0, R]** — Automatically constructs a layer for the provided type `R`, leaving a remainder `R0`:

```scala mdoc:compile-only
import zio._

val cakeLayer: ZLayer[Spoon, Nothing, Cake] =
  ZLayer.makeSome[Spoon, Cake](
    Cake.live,
    Chocolate.live,
    Flour.live
  )
```

3. **ZLayer#runWith** — When a layer's output is `Unit`, for example a layer that starts a server, `layer.runWith(layers*)` wires the layer's requirements from the given layers, as `ZLayer.make` does, and returns an effect that builds the layer. The work of the layer happens while it is built. Its resources are released as soon as the build completes, and then those of the given layers:

```scala mdoc:compile-only
import zio._

val server: ZLayer[Cake, Nothing, Unit] =
  ZLayer.fromZIO(ZIO.service[Cake].flatMap(cake => ZIO.debug(s"Serving $cake")))

val program: ZIO[Any, Nothing, Unit] =
  server.runWith(
    Cake.live,
    Chocolate.live,
    Flour.live,
    Spoon.live
  )
```

## ZLayer Debugging

To debug ZLayer construction, we have two built-in layers, i.e., `ZLayer.Debug.tree` and `ZLayer.Debug.mermaid`.

Let's include the `ZLayer.Debug.tree` layer into the layer construction:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    myApp.provide(
      Cake.live,
      Chocolate.live,
      Flour.live,
      Spoon.live,
      ZLayer.Debug.tree
    )
}
```

The following debug messages will be generated by the compiler as a warning:

```
[warn]   ZLayer Wiring Graph
[warn]
[warn] ◉ Cake.live
[warn] ├─◑ Chocolate.live
[warn] │ ╰─◑ Spoon.live
[warn] ╰─◑ Flour.live
[warn]   ╰─◑ Spoon.live
[warn]
```

If we use the `ZLayer.Debug.mermaid` layer, it will generate the same graph followed by a `Mermaid Live Editor Link` line, with a link that opens the graph in the Mermaid live editor:

```
[warn]   ZLayer Wiring Graph
[warn]
[warn] ◉ Cake.live
[warn] ├─◑ Chocolate.live
[warn] │ ╰─◑ Spoon.live
[warn] ╰─◑ Flour.live
[warn]   ╰─◑ Spoon.live
[warn]
[warn] Mermaid Live Editor Link
[warn] https://mermaid-js.github.io/mermaid-live-editor/edit/#eyJjb2RlIjoiZ3JhcGggQlRcbkwwKFwiU3Bvb24ubGl2ZVwiKVxuTDAgLS0+IEwxKFwiQ2hvY29sYXRlLmxpdmVcIilcbkwwIC0tPiBMMihcIkZsb3VyLmxpdmVcIilcbkwxIC0tPiBMMyhcIkNha2UubGl2ZVwiKVxuTDIgLS0+IEwzIiwibWVybWFpZCI6ICJ7XCJ0aGVtZVwiOiBcImRlZmF1bHRcIn0ifQ==
```

The graph is reported as a compiler warning, so remove `ZLayer.Debug.tree` and `ZLayer.Debug.mermaid` before building with fatal warnings (`-Xfatal-warnings` on Scala 2, `-Werror` on Scala 3).
