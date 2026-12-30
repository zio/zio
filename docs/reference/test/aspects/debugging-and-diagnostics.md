---
id: debugging-and-diagnostics
title: "Debugging and Diagnostics"
---


## Debugging
The `TestConsole` service has two modes debug and silent state. ZIO Test has two corresponding test aspects to switch the debug state on and off:

1. `TestAspect.debug` — When the `TestConsole` is in the debug state, the console output is rendered to the standard output in addition to being written to the output buffer. This is the default state of the `TestConsole`, so we do not need this aspect to see the output of our tests. It is useful to switch the debug state back on for tests inside a spec that has the `silent` aspect.

2. `TestAspect.silent` — This test aspect turns off the debug mode and turns on the silent mode. So the console output is only written to the output buffer and not rendered to the standard output.

## Diagnostics

The `diagnose` is an aspect that runs each test on a separate fiber and prints a fiber dump if the test fails or has not terminated within the specified duration.

The test keeps running after the dump, so a test that hangs still hangs. That is why we pair `diagnose` with [`timeout`](timing-out-tests.md), which ends the test:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("a slow test") {
  Live.live(ZIO.sleep(2.seconds)).as(assertCompletes)
} @@ TestAspect.diagnose(1.second) @@ TestAspect.timeout(5.seconds)
```

After one second, the test is still running, so the aspect prints the dump of the fibers of the test, and then the test finishes. The output is abridged: it has one dump for each fiber, and the fiber ids and times vary:

```

"zio-fiber-9" (1s 32ms) waiting on #11
	Status: Suspended((Interruption, CooperativeYielding, FiberRoots), ...)
	at ...

...

+ a slow test
1 tests passed. 0 tests failed. 0 tests ignored.

Executed in 2 s 303 ms
```
