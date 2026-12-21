---
id: sharing-layers-within-the-same-file
title: "Sharing Layers within the Same File"
---

import ThemedImage from '@theme/ThemedImage';

The `Spec` data type has a mechanism to share layers within all tests in a suite. Instead of acquiring and releasing dependencies for each test, we can share the layer within all tests of a given suite. The suite acquires that layer once and shares that between all tests. When the execution of all tests in that suite is finished, the layer will be released. To share a layer between all the tests of the suite it is applied to, we can use one of the provide methods ending with `Shared`:
- `provideShared`
- `provideSomeShared`
- `provideLayerShared`
- `provideSomeLayerShared`

<ThemedImage
  alt="In suite(test1, test2).provide(dbLayer), each test gets its own instance of the layer: test1 uses Db 1 and test2 uses Db 2. In suite(test1, test2).provideShared(dbLayer), the suite builds one instance, Db 1, and both tests use it; it is released after the last test. provideShared on an outer suite shares one instance with every suite and test inside it. On a single test, provideShared builds the layer for that test, the same as provide. To share one instance between spec files, use bootstrap; see Sharing Layers Between Multiple Files."
  sources={{
    light: '/img/test-layer-lifetime-light.svg',
    dark: '/img/test-layer-lifetime-dark.svg',
  }}
/>

`provide` builds the layer for each test; `provideShared` builds it once for the suite and releases it after the last test.

The methods differ in how they build the layer and what environment they leave:

| Method                         | Description                                                                                                                                                   |
|--------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `provideShared(layers*)`       | Wires the layers together at compile time, builds the whole environment of the spec once, and shares it between all tests. Returns a `Spec[Any, E]`. |
| `provideSomeShared[R0](layers*)` | Wires the layers at compile time and builds part of the environment, leaving `R0`.                                                                          |
| `provideLayerShared(layer)`    | Shares one layer that you have already built by hand with `++` and `>>>`.                                                                                     |
| `provideSomeLayerShared[R0](layer)` | Shares one layer for part of the environment, leaving `R0`.                                                                                              |

```scala
{
  test("test1")(???) +
    test("test2")(???)
}.provideShared(sharedLayer)

suite("suite1")(
  test("test1")(???),
  test("test2")(???)
).provideShared(sharedLayer)

suite("all suites")(
  suite("suite1")(
    test("test1")(???),
  ),
  suite("suite2")(
    test("test1")(???),
    test("test2")(???),
    test("test3")(???)
  )
).provideShared(sharedLayer)
```

To demonstrate this, let's try an example. In this example, instead of using the built-in features of the ZIO Test, we want to write our own basic solution to count the number of times tests are executed.

First, we need a counter service like the below:

```scala mdoc:silent
import zio._

case class Counter(value: Ref[Int]) {
  def inc: UIO[Unit] = value.update(_ + 1)
  def get: UIO[Int] = value.get
}

object Counter {
  val layer =
    ZLayer.scoped(
      ZIO.acquireRelease(
        Ref.make(0).map(Counter(_)) <* ZIO.debug("Counter initialized!")
      )(c => c.get.debug("Number of tests executed"))
    )
  def inc = ZIO.service[Counter].flatMap(_.inc)
}
```

We use this service to count the number of times the tests are executed, by calling the `Counter.inc` operator after each test:

```scala mdoc:compile-only
import zio._
import zio.test._

object MySpecs extends ZIOSpecDefault {
  def spec = {
    suite("Spec1")(
      test("test1") {
        assertTrue(true)
      } @@ TestAspect.after(Counter.inc),
      test("test2") { assertTrue(true)
      } @@ TestAspect.after(Counter.inc)
    ) +
      suite("Spec2") {
        test("test1") {
          assertTrue(true)
        } @@ TestAspect.after(Counter.inc)
      }
  }.provideShared(Counter.layer)
}
```

If we execute all tests, we will see an output like this:

```
Counter initialized!
+ Spec1
  + test2
  + test1
+ Spec2
  + test1
Number of tests executed: 3
3 tests passed. 0 tests failed. 0 tests ignored.
```

In the above example, the `Counter.layer` is shared between all tests, and only acquired and released once.
