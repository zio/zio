---
id: ignoring-tests
title: "Ignoring Tests"
---

To ignore running a test, we can use the `ignore` test aspect:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

test("an ignored test") {
  assertTrue(false)
} @@ TestAspect.ignore
```

An ignored test does not run, and the report counts it as ignored. If we ignore a part of a spec that acquires resources, such as one that `provideLayerShared` or `aroundAll` creates, the whole part is dropped without acquiring its resources, and its tests are not reported at all.

To fail all ignored tests, we can use the `success` test aspect:

```scala mdoc:compile-only
import zio._
import zio.test.{test, _}

suite("sample tests")(
  test("an ignored test") {
    assertTrue(false)
  } @@ TestAspect.ignore,
  test("another ignored test") {
    assertTrue(true)
  } @@ TestAspect.ignore
) @@ TestAspect.success 
```

The output shows that each ignored test fails (abridged: the stack frames are left out):

```
+ sample tests
  - an ignored test
    java.lang.RuntimeException: Test was ignored.
    ...
  - another ignored test
    java.lang.RuntimeException: Test was ignored.
    ...
0 tests passed. 2 tests failed. 0 tests ignored.
```

The `success` aspect only turns the tests that the aspects applied before it ignored into failures. So it must come after `ignore`, or after a [conditional aspect](conditional-aspects.md), in an `@@` chain. In `test @@ success @@ ignore`, the test is ignored after `success` has run, so it stays ignored.
