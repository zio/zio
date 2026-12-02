---
id: index
title: "Introduction"
---

ZIO Test has out of the box test implementations for all built-in ZIO services, such as `Console`, `Clock`, `Random` and `System` through the following modules:
- [`TestConsole`](./console.md)
- [`TestClock`](./clock.md)
- [`TestRandom`](./random.md)
- [`TestSystem`](./system.md)

Stability is what we expect from tests, at least those we consider unit tests. Consecutive runs should yield the same results and take more or less the same amount of time.

External services, such as payment APIs, object storages, HTTP APIs, are the biggest source of complexity during testing. It is normal to hide these kinds of services behind an interface and provide test instances to regain control and determinism.

However, there is another source of complexity that comes from the local infrastructure that is also hard to control without building prior abstractions. Things like stdin/stdout, clocks, random generators, schedulers can make writing tests hard or even impossible.

Fortunately, ZIO keeps `Clock`, `Console`, `Random` and `System` as default services of each fiber, so a program can be run against different implementations of them. ZIO Test uses this to provide test implementations of mentioned infrastructure: `TestClock`, `TestConsole`, `TestRandom` and `TestSystem`.

The `testEnvironment` layer builds them. It installs the four test implementations as the default services of the fiber and adds four services of its own: [`Annotations`](../aspects/annotating-tests.md), [`Live`](./live.md), [`Sized`](./sized.md) and [`TestConfig`](./test-config.md). The type of these four services is called `TestEnvironment`, so `TestEnvironment` is `Annotations with Live with Sized with TestConfig`. The test doubles are not part of the type, because they replace the default services rather than being requested from the environment.

If we are using ZIO Test and extending `ZIOSpecDefault`, the `testEnvironment` layer is automatically provided to each of our tests, and every test gets its own fresh services: the clock starts at the epoch, the console buffers are empty, the random generator starts from the same seed, and no environment variables or system properties are set. Otherwise, the easiest way to use the test implementations in ZIO Test is by providing the `testEnvironment` layer to our program:

```scala mdoc:invisible:nest
import zio.Scope
import zio.test._
val myProgram: Spec[TestEnvironment, Nothing] =
  test("my suite")(assertTrue(true))
```

```scala mdoc:compile-only
myProgram.provide(testEnvironment)
```

Then all environmental effects, such as printing to the console or generating random numbers, will be implemented by the test services and will be fully testable. When we do need to access the "live" environment, for example to print debugging information to the console, we just use the `live` combinator along with the effect as we normally would. See the [Live](./live.md) page for more.

If we are only interested in one of the test implementations for our application, we can also access them a la carte through the layers of each module. Each test module requires some data on initialization, and each one has a layer that starts from the default data:

| Service       | Layers                                                                          | Requires                                  |
|---------------|---------------------------------------------------------------------------------|-------------------------------------------|
| `TestClock`   | `TestClock.default`, `TestClock.live(data)`                                     | `Live with Annotations`                   |
| `TestConsole` | `TestConsole.debug`, `TestConsole.silent`, `TestConsole.make(data, debug)`      | `Live with Annotations`                   |
| `TestRandom`  | `TestRandom.deterministic`, `TestRandom.random`, `TestRandom.make(data)`        | nothing (`random` requires a `Clock`)     |
| `TestSystem`  | `TestSystem.default`, `TestSystem.live(data)`                                   | nothing                                   |

Each of these layers installs its service as the default service of the same kind while the layer's scope is open. `TestClock` and `TestConsole` need `Live` and `Annotations` services, which `Live.default` and `Annotations.live` build, with `Live.default` on top of `liveEnvironment`, the layer of the live `Clock`, `Console`, `Random` and `System`:

```scala mdoc:invisible:nest
import zio.test._
val myProgram: Spec[TestConsole, Nothing] = test("my suite")(assertTrue(true))
```

```scala mdoc:compile-only
val testConsoleLayer =
  ((liveEnvironment >>> Live.default) ++ Annotations.live) >>>
    TestConsole.make(TestConsole.Data())

myProgram.provide(testConsoleLayer)
```

Finally, `TestRandom.makeTest` creates a `TestRandom.Test` object that implements the test interface directly. It does not install the object as the `Random` service, so we call its methods directly, or run an effect with it using `ZIO#withRandom`. This can be useful when we want to access some testing functionality without using the environment type:

```scala mdoc:compile-only
import zio._
import zio.test._

for {
  testRandom <- TestRandom.makeTest(TestRandom.DefaultData)
  n          <- testRandom.nextInt
  m          <- Random.nextInt.withRandom(testRandom)
} yield (n, m)
```

This can also be useful when we are creating a more complex environment to provide the implementation for test services that we mix in.
