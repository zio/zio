---
id: ref
title: Ref
description: "Thread-safe atomic reference for managing immutable state in concurrent ZIO applications."
keywords:
  - "Atomic Reference"
  - "Concurrent State Management"
  - "Thread-Safe Operations"
  - "Immutable Data"
  - "Fiber Synchronization"
  - "Race Condition Prevention"
---

import ThemedImage from '@theme/ThemedImage';

`Ref[A]` models a **mutable reference** to a value of type `A` in which we can store **immutable** data. The two basic operations are `set`, which fills the `Ref` with a new value, and `get`, which retrieves its current content.

`Ref` provides us a way to functionally manage in-memory state. All operations on `Ref` are atomic and thread-safe, giving us a reliable foundation for synchronizing concurrent programs.

`Ref`:
- is purely functional and referentially transparent
- is concurrent-safe and lock-free
- updates and modifies atomically

## Concurrent Stateful Application
**`Ref` is the foundation for writing concurrent stateful applications**. Anytime we need to share information between [multiple fibers](../../fiber/index.md), and those fibers have to update the same information, they need to communicate through something that provides the guarantee of atomicity. Because `Ref` is **concurrent-safe**, we can share the same `Ref` among many fibers. All of which can update `Ref` concurrently, removing the worry of race conditions. Even if we had ten thousand fibers all updating the same `Ref`, as long as they are using atomic update and modify functions, we will have zero race conditions.


## Operations
Though `Ref` has many operations, here we will introduce the most common and important ones.

### make
`Ref` is never empty, it always contains something. We can create a `Ref` by providing the initial value to its `make` method, a constructor of the `Ref` data type. We should pass an **immutable value** of type `A` to the constructor, and it returns an `UIO[Ref[A]]` value:

```scala mdoc:invisible
import zio._
```

```scala
object Ref {
  def make[A](a: => A): UIO[Ref[A]]
}
```

The output is wrapped in `UIO`: creating a `Ref` is effectful. Whenever we `Ref.make`, `Ref#update`, or `Ref#modify` the `Ref`, we are performing an effectful operation.

`Ref.make(0)` is a description, not a `Ref`: each time it runs, it evaluates its argument and creates a new `Ref`. To share state, create the `Ref` once and pass it to every fiber that uses it. The values below are named `make…` for that reason.

Let's create some `Ref`s from immutable values:

```scala mdoc
val makeCounter = Ref.make(0)
val makeString  = Ref.make("initial")

sealed trait State
case object Active  extends State
case object Changed extends State
case object Closed  extends State

val makeState = Ref.make[State](Active)
```

The type parameter on `makeState` matters: without it, Scala infers `Ref[Active.type]`, a `Ref` that can never hold `Changed` or `Closed`. Give the type parameter whenever the initial value is a subtype of the type the `Ref` should hold.

> _**Warning**_:  
>
> A `Ref` makes replacing its value atomic. It cannot protect a value that code changes in place, so store **immutable data** in it. Otherwise, two fibers can change the same mutable object at the same time, and the atomic guarantees of `Ref` do not cover those changes.

The following snippet compiles, but any fiber that changes `init` in place bypasses the `Ref`:

```scala mdoc:nest
// Compiles, but in-place changes to init are not protected by the Ref
val init = collection.mutable.Seq(1,3,5)
val makeRef = Ref.make(init)
```

To correct this, we should change the `init` to be immutable:

```scala mdoc:nest
val init = Seq(1,3,5)
val makeRef = Ref.make(init)
```

### get
The `Ref#get` method returns the current value of the reference. Operations on a `Ref` cannot fail, so it returns a `UIO`:

```scala
sealed abstract class Ref[A] {
  def get: UIO[A]
}
```

As the `make` and `get` methods of `Ref` are effectful, we can chain them together with `flatMap`. In the following example, we create a `Ref` with `initial` value, and then we acquire the current state with the `get` method:

```scala mdoc:silent
Ref.make("initial")
   .flatMap(_.get)
   .flatMap(current => Console.printLine(s"current value of ref: $current"))
```

We can refactor this to use a for-comprehension rather than a series of `flatMap`s to increase readability:

```scala mdoc:silent
for {
  ref   <- Ref.make("initial")
  value <- ref.get
} yield assert(value == "initial")
```

Note that, there is no way to access the shared state outside the monadic operations.

### set
The `set` method atomically writes a new value to the `Ref`.

```scala mdoc:silent
for {
  ref   <- Ref.make("initial")
  _     <- ref.set("update")
  value <- ref.get
} yield assert(value == "update")
```

### update
With `Ref#update`, we can atomically update the state of `Ref` with a given **pure** function, that is, it needs to be deterministic and free of side effects. The function can run more than once for one call: when another fiber changed the value between the read and the write, `Ref#update` calls it again with the new value. Side effects in it would run again too; use [`Ref.Synchronized`](refsynchronized.md) for effectful updates. Its signature:

```scala
sealed abstract class Ref[A] {
  def update(f: A => A): UIO[Unit]
}
```

<ThemedImage
  alt="A Ref made with Ref.make(0); fibers A and B each call update(_ + 1), time going from left to right. A reads 0 and computes 1. B reads 0 and computes 1, then writes 1. A's write is refused because the value changed. A reads 1, computes 2 and writes 2. A's function ran twice, on 0 and then on 1, so keep it pure. With get then set instead, A would write 1 over B's 1, and one update would be lost."
  sources={{
    light: '/img/ref-update-retry-light.svg',
    dark: '/img/ref-update-retry-dark.svg',
  }}
/>

When fiber B writes between fiber A's read and write, `update` runs A's function again on the new value.

Assume we have a counter, we can increase its value with the `update` method:

```scala mdoc:silent:nest
val counterInitial = 0
for {
  counterRef <- Ref.make(counterInitial)
  _          <- counterRef.update(_ + 1)
  value <- counterRef.get
} yield assert(value == 1)
```

:::caution

`update` is not the composition of `get` and `set`. This composition is not concurrent-safe. Whenever we need to update our state, we should use the `update` operation which modifies its `Ref` atomically. 
:::

For example, the following snippet is not concurrent-safe:

```scala mdoc:compile-only
// Unsafe State Management
object UnsafeCountRequests extends ZIOAppDefault {

  def request(counter: Ref[Int]) = for {
    current <- counter.get
    _ <- counter.set(current + 1)
  } yield ()

  private val initial = 0
  private val myApp =
    for {
      ref <- Ref.make(initial)
      _ <- request(ref) zipPar request(ref)
      rn <- ref.get
      _ <- Console.printLine(s"total requests performed: $rn")
    } yield ()

  def run = myApp
}
```

The above snippet doesn't behave deterministically. This program sometimes prints `2` and sometimes prints `1`. We can fix it by using `update`:

```scala mdoc:compile-only
// Safe State Management
object CountRequests extends ZIOAppDefault {

  def request(counter: Ref[Int]): ZIO[Any, Nothing, Unit] = {
    for {
      _ <- counter.update(_ + 1)
      reqNumber <- counter.get
      _ <- Console.printLine(s"request number: $reqNumber").orDie
    } yield ()
  }

  private val initial = 0
  private val myApp =
    for {
      ref <- Ref.make(initial)
      _ <- request(ref) zipPar request(ref)
      rn <- ref.get
      _ <- Console.printLine(s"total requests performed: $rn").orDie
    } yield ()

  def run = myApp
}
```

Here is another use case of `update` to write a `repeat` combinator:

```scala mdoc:silent
def repeat[E, A](n: Int)(io: IO[E, A]): IO[E, Unit] =
  Ref.make(0).flatMap { iRef =>
    def loop: IO[E, Unit] = iRef.get.flatMap { i =>
      if (i < n)
        io *> iRef.update(_ + 1) *> loop
      else
        ZIO.unit
    }
    loop
  }
```

### modify
`Ref#modify` is a more powerful version of `Ref#update`. It atomically modifies `Ref` by the given function, and also computes a return value. The function that we pass to `Ref#modify` needs to be a pure function for the same reason: it can run more than once for one call. Its signature:

```scala
sealed abstract class Ref[A] {
  def modify[B](f: A => (B, A)): UIO[B]
}
```

Remember the `CountRequests` example. What if we want to log the number of each request inside the `request` function? Let's see what happens if we write that function with the composition of `Ref#update` and `Ref#get` methods:

```scala mdoc:silent:nest
// Unsafe in Concurrent Environment
def request(counter: Ref[Int]) = {
  for {
    _  <- counter.update(_ + 1)
    rn <- counter.get
    _  <- Console.printLine(s"request number received: $rn")
  } yield ()
}
```
What happens if, between running `update` and `get`, a second `update` occurs on another fiber? This would not behave deterministically in concurrent environments. So we need a way to perform a combination of **get, set, get** atomically. This is where `modify` comes in. Here we will edit `request` to use `modify`:

```scala mdoc:silent:nest
// Safe in Concurrent Environment
def request(counter: Ref[Int]) = {
  for {
    rn <- counter.modify(c => (c + 1, c + 1))
    _  <- Console.printLine(s"request number received: $rn")
  } yield ()
}
```

### Other Operations

Besides `Ref#get`, `Ref#set`, `Ref#update` and `Ref#modify`, a `Ref` has operations that return the value from before or after the change, update only the values a partial function is defined on, or skip the consistency guarantee of `Ref#set`. All of them are atomic:

| Operation                     | What it does                                                                                        |
| ----------------------------- | --------------------------------------------------------------------------------------------------- |
| `Ref#getAndSet(a)`            | Sets the value to `a` and returns the previous value                                                |
| `Ref#getAndUpdate(f)`         | Updates the value with `f` and returns the previous value                                           |
| `Ref#updateAndGet(f)`         | Updates the value with `f` and returns the new value                                                |
| `Ref#updateSome(pf)`          | Updates the value with `pf` where it is defined, and leaves it unchanged otherwise                  |
| `Ref#getAndUpdateSome(pf)`    | Like `Ref#updateSome`, returning the previous value                                                 |
| `Ref#updateSomeAndGet(pf)`    | Like `Ref#updateSome`, returning the new or unchanged value                                         |
| `Ref#modifySome(default)(pf)` | Like `Ref#modify` where `pf` is defined; otherwise returns `default` and leaves the value unchanged |
| `Ref#setAsync(a)`             | Sets the value without a guarantee of immediate consistency, at a lower cost than `Ref#set`         |

When the value has a `Numeric` instance, such as `Int`, `Long` or `BigDecimal`, there are also `Ref#incrementAndGet`, `Ref#decrementAndGet`, `Ref#addAndGet(delta)`, `Ref#getAndIncrement`, `Ref#getAndDecrement` and `Ref#getAndAdd(delta)`. With them, the safe `request` function above becomes:

```scala mdoc:silent:nest
def request(counter: Ref[Int]) = {
  for {
    rn <- counter.incrementAndGet
    _  <- Console.printLine(s"request number received: $rn")
  } yield ()
}
```

You rarely need to create a `Ref` outside of a ZIO effect. When you do, for example for a global value, `Ref.unsafe.make` creates one and needs an implicit `Unsafe`, which `Unsafe.unsafe` provides:

```scala mdoc:silent
val globalCounter: Ref[Int] =
  Unsafe.unsafe { implicit unsafe =>
    Ref.unsafe.make(0)
  }
```

Prefer `Ref.make` everywhere else.

## AtomicReference in Java 
For Java programmers, we can think of `Ref` as an `AtomicReference`. Java has a `java.util.concurrent.atomic` package which contains `AtomicReference`, `AtomicLong`, `AtomicBoolean` and so forth. `Ref` has roughly the same power, guarantees, and limitations as `AtomicReference`, but is higher-level and ZIO-friendly. 
 
## Ref vs. State Monad
Basically `Ref` allows us to have all the power of State Monad inside ZIO. State Monad lacks two important features that we use in real-life application development:

1. Concurrency Support
2. Error Handling

### Concurrency
State Monad is an effect system that only includes state. It allows us to do pure stateful computations. We can only get, set, and update (and related computations) state. State Monad updates its state with series of stateful computations sequentially, but **it can't be used to do async or concurrent computations**. `Ref`, in contrast, has great support for concurrent and async programming.

### Error Handling
In most real-life, stateful applications, we will involve some database IO and API calls and/or some concurrent and sync operations which can fail in different ways along the path of execution. So besides state management, we need a way to handle errors. The State Monad doesn't have the ability to model error management. We can combine State Monad and Either Monad with StateT monad transformer, but it imposes massive performance overhead. It doesn't buy us anything that we can't do with `Ref`. So it is an anti-pattern. In the ZIO model, errors are encoded in effects and `Ref` utilizes that. So, in addition to state management, we have the ability to handle errors without additional work.

## State Transformers

Those who live on the dark side of mutation sometimes have it easy; they can add state everywhere like it's Christmas. Behold:

```scala mdoc:silent
var idCounter = 0
def freshVar: String = {
  idCounter += 1
  s"var${idCounter}"
}
val v1 = freshVar
val v2 = freshVar
val v3 = freshVar
```

As functional programmers, we know better and have captured state mutation in the form of functions of type `S => (A, S)`. `Ref` provides such an encoding, with `S` being the type of the value, and `modify` embodying the state mutation function.

```scala mdoc:silent
Ref.make(0).flatMap { idCounter =>
  def freshVar: UIO[String] =
    idCounter.modify(cpt => (s"var${cpt + 1}", cpt + 1))

  for {
    v1 <- freshVar
    v2 <- freshVar
    v3 <- freshVar
  } yield ()
}
```

## Building more sophisticated concurrency primitives

`Ref` is low-level enough that it can serve as the foundation for other concurrency data types.

For example, semaphores are a classic abstract data type for controlling access to shared resources. They are defined as a triplet `S = (v, P, V)` where `v` is the number of units of the resource that are currently available, and `P` and `V` are operations that decrement and increment `v`, respectively. `P` will only complete when `v` is positive and must wait while it is 0.

With `Ref`, it's easy to implement such a semaphore! The only difficulty is in `P`, where we must fail and retry when either `v` is 0, or its value has changed between the moment we read it and the moment we try to update it. When the value has changed, `Ref#modify` must leave the current value `v0` in place, not write back the stale `v`. A naive implementation could look like:

```scala mdoc:silent
sealed trait S {
  def P: UIO[Unit]
  def V: UIO[Unit]
}

object S {
  def apply(v: Long): UIO[S] =
    Ref.make(v).map { vref =>
      new S {
        def V = vref.update(_ + 1).unit

        def P = (vref.get.flatMap { v =>
          if (v <= 0)
            ZIO.fail(())
          else
            vref.modify(v0 => if (v0 == v) (true, v - 1) else (false, v0)).flatMap {
              case false => ZIO.fail(())
              case true  => ZIO.unit
            }
        } <> P).unit
      }
    }
}
```

Let's rock these crocodile boots we found the other day at the market and test our semaphore at the night club, yee-haw:

```scala mdoc:silent
import zio.Console._

val party = for {
  dancefloor <- S(10)
  dancers <- ZIO.foreachPar(1 to 100) { i =>
    dancefloor.P *> Random.nextDouble.map(d => Duration.fromNanos((d * 1000000).round)).flatMap { d =>
      printLine(s"${i} checking my boots") *> ZIO.sleep(d) *> printLine(s"${i} dancing like it's 99")
    } *> dancefloor.V
  }
} yield ()
```

You should take a look at ZIO's own [`Semaphore`](semaphore.md): it does all this and more without wasting all those CPU cycles while waiting.

## Atomic Modify with Continuation

As discussed above, `Ref#modify` takes a **pure function** to atomically modify the state and compute a return value. While we shouldn't run effects inside `Ref#modify`, we can introduce a continuation—an effect that the runtime executes *after* the atomic modification:

```scala
ref.modify { state =>
  val doThisNext = someZIO
  val newState = computeNewState(state)
  (doThisNext, newState)  // "doThisNext" is the continuation
}.flatten  // flatten to execute the continuation
```

The type of `ref.modify { state => ... }` is an effect that produces another effect. Running this effect performs the atomic modification and returns the continuation effect. To execute the continuation, we must `flatten` the result.

**Important:** The continuation is **not** part of the atomic modification. The state modification completes before the continuation runs, and it doesn't depend on the continuation's result. If multiple fibers execute this pattern concurrently, their continuations may be interleaved, even though their state modifications are atomic.

If you need the continuation to be part of the atomic operation—ensuring no other fiber can modify the state between the modification and the continuation—use `Ref.Synchronized` instead. See [Ref.Synchronized](./refsynchronized.md) for more details.

## See Also

- [Global Shared State](../../state-management/global-shared-state.md) — Manage global shared state in ZIO applications using Ref, enabling safe concurrent state sharing between fibers.
- [Migrate from Cats Effect to ZIO](../../../guides/migrate/from-cats-effect.md) — step-by-step guide showing how `Ref.of[IO](v)` maps to `Ref.make(v)` and how the rest of the `Ref` API carries over unchanged.
