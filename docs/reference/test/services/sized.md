---
id: sized
title: "Sized"
---

The `Sized` service enables the _Sized Generators_ to access the _size_ from the ZIO Test environment. The test environment provides a `Sized` service with a default size of `100`:

```scala mdoc:invisible
import zio._
import zio.test._
```

```scala mdoc:compile-only
trait Sized extends Serializable {
  def size(implicit trace: Trace): UIO[Int]
  def withSize[R, E, A](size: Int)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A]
  def withSizeGen[R, A](size: Int)(gen: Gen[R, A])(implicit trace: Trace): Gen[R, A]
}
```

The `Sized` service has three APIs:
1. `Sized.size`
2. `Sized.withSize`
3. `Sized.withSizeGen`

Let's go through each one:

## Operations

### size

To access the _size_ value from the environment, which is `100` by default, we can use the `Sized.size` API. In ZIO Test, it is used to enable the _sized generators_ access the _size_ from the environment:


```scala mdoc:compile-only
object Sized {
  def size(implicit trace: Trace): UIO[Int] = ???
}
```

For example, the `Gen.sized` generator has the following signature:

```scala mdoc:compile-only
object Gen {
  def sized[R, A](f: Int => Gen[R, A]): Gen[R, A] = ???
}
```

It applies the _size_ to the given function of type `Int => Gen[R, A]`. We should note that the `sized` generator obtains the `size` value from the environment internally.

In the following example, we are creating a sized generator, which generates integer values within the specified range. In this generator, the lower bound is bound to zero, and the upper bound is bound to the _size_ value, which is obtained from the ZIO environment:

```scala mdoc:silent:nest
import zio._
import zio.test._

val sizedInts: Gen[Any, Int] = 
  Gen.sized(Gen.int(0, _))
```

To generate some sample values, we can use `Gen#runCollectN` operator on that:

```scala mdoc:silent:nest
val samples: UIO[List[Int]] = 
  sizedInts.runCollectN(5).debug
```

### withSize

To change the default _size_ temporarily, we can use the `Sized.withSize`. It takes a `size` and a ZIO effect, and runs that effect bounded with the given `size`:

```scala mdoc:compile-only
object Sized {
  def withSize[R, E, A](size: Int)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] = ???
}
```

```scala mdoc:compile-only
import zio._
import zio.test._

val effect     : UIO[String] = ZIO.succeed("effect")
val sizedEffect: UIO[String] = Sized.withSize(10)(effect)
```

ZIO Test has a test aspect called [`TestAspect.size`](../aspects/sized.md) which is a helper method for this operation. This test aspect runs each test with the given _size_ value:

```scala mdoc:compile-only
import zio._
import zio.test._

object SizedSpec extends ZIOSpecDefault {
  def spec =
    suite("sized") {
      test("bounded int generator shouldn't cross its boundaries") {
        check(Gen.sized(Gen.int(0, _))) { n =>
          assertTrue(n >= 0 && n <= 200)
        }
      } @@ TestAspect.size(200)
    }
}
```

### withSizeGen

`Sized.withSizeGen` takes a `size` and a generator, and returns a generator that runs the given generator with that `size`. Unlike `withSize`, which sets the size for the whole effect it runs, `withSizeGen` sets the size only until the generator emits its first value. The previous size is restored as each value is emitted, so the later values of the generator see the previous size.

The following generator produces four values, and each of them reads the size from the environment. With `withSize`, all of the values see the size `5`, and with `withSizeGen`, only the first one does:

```scala mdoc:compile-only
import zio._
import zio.test._

val sizes: Gen[Any, Int] =
  Gen.fromIterable(List(1, 2, 3, 4)).flatMap(_ => Gen.sized(Gen.const(_)))

for {
  withSize    <- Sized.withSize(5)(sizes.runCollect)
  withSizeGen <- Sized.withSizeGen(5)(sizes).runCollect
  _           <- ZIO.debug(s"withSize:    $withSize")
  _           <- ZIO.debug(s"withSizeGen: $withSizeGen")
} yield ()
```

This prints the following output:

```
withSize:    List(5, 5, 5, 5)
withSizeGen: List(5, 100, 100, 100)
```

Because of this, `withSizeGen` does not replace `withSize` when every value of a generator should be bounded by the size.

## Constructors and Accessors

The `testEnvironment` layer builds a `Sized` service with the size `100` and makes it the current one. We can build one on our own with these layers:

- `Sized.default` provides a `Sized` service with the size `100`.
- `Sized.live(size)` provides a `Sized` service with the given size.

The `Sized.Test` class is the implementation of the service. It keeps the size in a `FiberRef`, so changing the size in one fiber does not change it in other fibers. The `sized` and `sizedWith` accessors in the `zio.test` package return the current `Sized` service or run an effect with it, and `withSized` and `withSizedScoped` replace the current service, either for one effect or until a scope closes.

