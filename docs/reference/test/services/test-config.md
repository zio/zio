---
id: config
title: "TestConfig"
---

The `TestConfig` service provides access to default configuration settings used by ZIO Test:

1. Repeats — The number of times to repeat tests to ensure they are stable.
2. Retries — The number of times to retry flaky tests.
3. Samples — The number of sufficient samples to check for a random variable.
4. Shrinks — The maximum number of [shrinkings](../property-testing/shrinking.md) to minimize large failures.

The `testEnvironment` layer provides this service with the following settings, which are also the settings of the `TestConfig.default` layer:

```scala mdoc:compile-only
import zio.test._

TestConfig.live(
  repeats = 100,
  retries = 100,
  samples = 200,
  shrinks = 1000
)
```

So by default, the ZIO Test runner will run tests with this config. Regular users do not need access to this service unless they need to change or access configurations from the ZIO Test environment.

## Who Reads the Settings

Each setting is read by a different part of ZIO Test, and each has a test aspect that changes it for a test:

| Setting   | Read by                                                                                                 | Changed by                |
|-----------|---------------------------------------------------------------------------------------------------------|---------------------------|
| `repeats` | the [`nonFlaky`](../aspects/flaky-and-non-flaky-tests.md) aspect, for the number of repetitions         | `TestAspect.repeats(n)`   |
| `retries` | the [`flaky`](../aspects/flaky-and-non-flaky-tests.md) aspect, for the number of retries                | `TestAspect.retries(n)`   |
| `samples` | `check` and `checkPar`, for the number of samples drawn from the generators                             | `TestAspect.samples(n)`   |
| `shrinks` | `check` and its variants, for the maximum number of shrinkings of a failing sample                      | `TestAspect.shrinks(n)`   |

Changing a setting does not repeat, retry or sample anything on its own. For example, `TestAspect.repeats(5)` only sets the number of repetitions that `nonFlaky` reads, so it must be applied after `nonFlaky`, as in `test @@ nonFlaky @@ repeats(5)`. See the [configuring tests](../aspects/configuring-tests.md) page for more.

## The Check Aspect

`TestConfig` has a fifth setting, `checkAspect`, which is the aspect that `check` and its variants apply to each sample. By default it is the identity aspect. The `TestAspect.checks` aspect changes it for a test.

## Constructing the Service

The following layers and classes build a `TestConfig`:

- `TestConfig.default` provides the default settings: 100 repeats, 100 retries, 200 samples, 1000 shrinks and the identity `checkAspect`.
- `TestConfig.live(repeats, retries, samples, shrinks)` provides a `TestConfig` with the given settings, and `TestConfig.live(repeats, retries, samples, shrinks, checkAspect)` also sets the `checkAspect`.
- `TestConfig.TestV2` is the case class that these layers build, and the `testEnvironment` layer uses `TestConfig.TestV2(100, 100, 200, 1000, ZIOAspect.identity)`. The case class `TestConfig.Test`, which has no `checkAspect`, is deprecated since 2.1.8 in favor of `TestV2`.

## Reading the Settings

The accessors on the `TestConfig` object, `TestConfig.repeats`, `TestConfig.retries`, `TestConfig.samples`, `TestConfig.shrinks` and `TestConfig.checkAspect`, return the settings of the current test:

```scala mdoc:compile-only
import zio._
import zio.test._

for {
  repeats <- TestConfig.repeats
  retries <- TestConfig.retries
  samples <- TestConfig.samples
  shrinks <- TestConfig.shrinks
} yield assertTrue(
  repeats == 100,
  retries == 100,
  samples == 200,
  shrinks == 1000
)
```

The `testConfig` and `testConfigWith` accessors in the `zio.test` package return the current `TestConfig` service or run an effect with it, and `withTestConfig` and `withTestConfigScoped` replace the current service, either for one effect or until a scope closes.

