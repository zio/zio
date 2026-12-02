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
