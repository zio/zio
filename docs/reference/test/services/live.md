---
id: live
title: "Live"
---

The `Live` trait provides access to the _live_ environment from within the test environment for effects such as printing test results to the console or timing out tests where it is necessary to access the real environment. The live environment consists of the live `Clock`, `Console`, `System` and `Random` services; the other default services, such as the `ConfigProvider`, are kept as they are. The `Live` trait has one method, `provide`, which runs an effect with these four live services in place of the test services.

## Providing Live Environment 

### To the Entire Effect

The easiest way to access the _live_ environment is to use the `live` method with an effect that would otherwise access the test environment.

For example, within the test environment, when we use the `Clock.currentTime` function, it will not execute the live version of the `Clock` service, rather, it will run the test version of the `Clock`, which is instantiated with zero-state by default. Thus, the `Clock.currentTime` will return a `0L` value:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.Assertion._
import java.util.concurrent.TimeUnit

test("running clock methods in a test environment") {
  assertZIO(Clock.currentTime(TimeUnit.MILLISECONDS))(equalTo(0L)) 
}
```

To run the `Clock.currentTime` within the live environment, we should use the `Live.live` method:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.Assertion._

import java.util.concurrent.TimeUnit

test("live can access real environment") {
  for {
    live <- Live.live(Clock.currentTime(TimeUnit.MILLISECONDS))
  } yield assertTrue(live != 0L)
}
```

### To the Part of an Effect

The `withLive` method can be used to apply a transformation to an effect with the live environment while ensuring that the effect itself still runs with the test environment.

For example, assume we have a long-running task that is required to run within the test environment, and we want to timeout it before the assertion. To do this, we should run the timeout operation within the live environment:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}
import zio.test.Assertion._

val longRunningSUT =
  ZIO.attemptBlockingInterrupt {
    // ... 
    Thread.sleep(10000) // simulating a long-running blocking operation
    // ...
  }
  
test("withLive provides real environment to a single part of an effect") {
  assertZIO(Live.withLive(longRunningSUT)(_.timeout(3.seconds)))(anything)
}
```

The `live` and `withLive` methods that this page uses are also available in the `zio.test` package, so `import zio.test._` brings them into scope without the `Live.` prefix: `live(zio)` is the same as `Live.live(zio)`, and `withLive(zio)(f)` is the same as `Live.withLive(zio)(f)`. Both of them are built on `Live#provide`: `live(zio)` runs `zio` with the live services, and `withLive(zio)(f)` runs the transformation `f` with the live services while `zio` itself keeps running with the test services. We can also call `provide` directly on the `Live` service through the `liveWith` accessor:

```scala mdoc:compile-only
import zio._
import zio.test._
import java.util.concurrent.TimeUnit

for {
  real   <- liveWith(_.provide(Clock.currentTime(TimeUnit.MILLISECONDS)))
  test   <- Clock.currentTime(TimeUnit.MILLISECONDS)
  result <- withLive(ZIO.sleep(1.hour).as("slept"))(_.timeout(50.millis))
} yield assertTrue(real > 0L, test == 0L, result.isEmpty)
```

## Live Aspects

When the whole test, or a whole suite, needs a live service, we can use one of the following test aspects instead of wrapping each effect with `live`:

| Aspect                            | Description                                                                |
|-----------------------------------|----------------------------------------------------------------------------|
| `TestAspect.withLiveClock`        | Runs the tests with the live `Clock` service.                              |
| `TestAspect.withLiveConsole`      | Runs the tests with the live `Console` service.                            |
| `TestAspect.withLiveRandom`       | Runs the tests with the live `Random` service.                             |
| `TestAspect.withLiveSystem`       | Runs the tests with the live `System` service.                             |
| `TestAspect.withLiveEnvironment`  | Runs the tests with all four of the live services above.                   |

For example, with `withLiveClock`, `ZIO.sleep` really waits and `Clock.nanoTime` reads the real clock:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("sleeps for real") {
  for {
    before <- Clock.nanoTime
    _      <- ZIO.sleep(10.millis)
    after  <- Clock.nanoTime
  } yield assertTrue(after - before >= 10.millis.toNanos)
} @@ TestAspect.withLiveClock
```

These aspects replace only the default service of the effects in the test. The `TestClock`, `TestConsole`, `TestRandom` and `TestSystem` objects of the test stay in place. For example, under `withLiveClock` the calls of `TestClock.adjust`, `TestClock.setTime` and `TestClock.sleeps` still reach the `TestClock`, while `Clock.instant` and `ZIO.sleep` use the real clock.

Two more aspects change other parts of the runtime for the tests. The [aspects pages](../aspects/index.md) describe test aspects in general:

- `TestAspect.withConfigProvider(configProvider)` runs the tests with the given `ConfigProvider`.
- `TestAspect.silentLogging` runs each test with the default ZIO loggers removed, so the logs are not rendered to the standard output. The test logger still receives them, and `ZTestLogger.logOutput` returns them.

## Live Service Plumbing

The `testEnvironment` layer builds the `Live` service from the layer `liveEnvironment`, which provides the live `Clock`, `Console`, `System` and `Random`. To build a `Live` service on its own, we can use these members:

- `Live.default` is a layer that needs the four live services, builds a `Live` service from them and installs it as the current `Live` service while the layer's scope is open.
- `Live.Test(zenv)` is the implementation of `Live`. It holds the four live services in the `ZEnvironment` `zenv`, and its `provide` method replaces the default services of the same types with them and keeps the other default services.
- `withLive(live)(zio)` and `withLiveScoped(live)` in the `zio.test` package replace the `Live` service itself, either for one effect or until a scope closes. They are overloads of `withLive(zio)(f)` and should not be confused with it.

