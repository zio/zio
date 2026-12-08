---
id: refsynchronized
title: Ref.Synchronized
description: "Mutable reference supporting atomic and effectful updates for managing shared state concurrently."
keywords:
  - "Atomic Reference"
  - "Effectful Updates"
  - "Concurrent State Management"
  - "Actor Model Pattern"
  - "Synchronized Operations"
---

import ThemedImage from '@theme/ThemedImage';

`Ref.Synchronized[A]` models a **mutable reference** to a value of type `A` in which we can store **immutable** data, and update it atomically **and** effectfully.

:::note
Almost all of `Ref.Synchronized` operations are the same as `Ref`. We suggest reading [`Ref`](ref.md) at first if you are not familiar with `Ref`.
:::

Let's explain how we can update a shared state effectfully with `Ref.Synchronized`. `Ref.Synchronized#updateZIO`, `Ref.Synchronized#modifyZIO` and the other operations whose name ends in `ZIO` take an effectful function and run it to change the shared state. This is the main difference between `Ref.Synchronized` and `Ref`.

In the following example, we pass `updateEffect`, the description of an update operation, to `Ref.Synchronized#updateZIO`, so `Ref.Synchronized` updates the `ref` by running `updateEffect`:

```scala mdoc:silent
import zio._
for {
  ref <- Ref.Synchronized.make("current")
  updateEffect = ZIO.succeed("update")
  _ <- ref.updateZIO(_ => updateEffect)
  value <- ref.get
} yield assert(value == "update")
```

In real-world applications, there are cases where we want to run an effect, e.g. query a database, and then update the shared state. This is where `Ref.Synchronized` can help us to update the shared state in a more actor model fashion. We have a shared mutable state, and for every different command or message we want to execute our effect and update the state.

Updates run one at a time: each `Ref.Synchronized#updateZIO` waits for the update in progress to finish, effect included, so the updates never interleave and the state is consistent at the end. It also means that the effects inside concurrent updates do not run in parallel. Run slow work that does not need the current state before calling `Ref.Synchronized#updateZIO`.

In the following example, we send a `getAge` request to `api` for each user and add the result to the state. Even under `ZIO.foreachPar`, the `getAge` calls run one after another, because each one runs inside `Ref.Synchronized#updateZIO`:

```scala mdoc:invisible
val users: List[String] = List("a", "b")
object api {
  val ages: Map[String, Int] = Map("a" -> 20, "b" -> 30)

  def getAge(user: String): UIO[Int] = ZIO.succeed(ages(user))
}
```

```scala mdoc:silent
val meanAge =
  for {
    ref <- Ref.Synchronized.make(0)
    _ <- ZIO.foreachPar(users) { user =>
      ref.updateZIO(sumOfAges =>
        api.getAge(user).map(_ + sumOfAges)
      )
    }
    v <- ref.get
  } yield (v / users.length)
```

## How Updates Are Ordered

<ThemedImage
  alt="A Ref.Synchronized made with Ref.Synchronized.make(0), time going from left to right. Fiber A calls updateZIO and its effect runs. Fiber B calls updateZIO meanwhile and waits. Fiber C calls get while A's effect runs, and get returns 0 at once. A's effect ends and the value becomes 1; then it is B's turn. B's effect fails, so the value stays 1 and B fails with that error. get never waits; it returns the value from before the update in progress. set, setAsync and the pure update and modify also wait their turn. Updates take turns through a one-permit Semaphore."
  sources={{
    light: '/img/refsync-order-light.svg',
    dark: '/img/refsync-order-dark.svg',
  }}
/>

Updates run one at a time, and a failed update leaves the value unchanged, while `Ref.Synchronized#get` returns at once with the value from before the update in progress.

Because `Ref.Synchronized` runs its writes one at a time, its operations follow these rules:

- `Ref.Synchronized#set`, `Ref.Synchronized#setAsync` and the pure `update` and `modify` inherited from `Ref` also wait for the update in progress, and call their function exactly once.
- `Ref.Synchronized#get` does not wait: while an update is in progress, it returns the value from before that update. If the value is mutable, `Ref.Synchronized#get` can return it while an update changes it in place.
- When the effect of an update fails or is interrupted, the value is left unchanged, and `Ref.Synchronized#modifyZIO`, like every operation built on it, fails with the same error.

In the following example, the update fails, so the value stays at `0`:

```scala mdoc:silent
val unchanged: UIO[Int] =
  for {
    ref <- Ref.Synchronized.make(0)
    _   <- ref.updateZIO(_ => ZIO.fail("service unavailable")).ignore
    v   <- ref.get
  } yield v
```

## Operations

All the operations of [`Ref`](ref.md) are available on `Ref.Synchronized`. The effectful operations take a function that returns a `ZIO`, whose environment and error types become those of the operation:

| Operation                                      | What it does                                                                                                        |
| ---------------------------------------------- | ------------------------------------------------------------------------------------------------------------------- |
| `Ref.Synchronized#modifyZIO(f)`                | Runs `f` on the current value; `f` returns the result and the new value                                             |
| `Ref.Synchronized#updateZIO(f)`                | Replaces the value with the result of `f`                                                                           |
| `Ref.Synchronized#updateAndGetZIO(f)`          | Like `Ref.Synchronized#updateZIO`, returning the new value                                                          |
| `Ref.Synchronized#getAndUpdateZIO(f)`          | Like `Ref.Synchronized#updateZIO`, returning the previous value                                                     |
| `Ref.Synchronized#updateSomeZIO(pf)`           | Like `Ref.Synchronized#updateZIO` where `pf` is defined; leaves the value unchanged otherwise                       |
| `Ref.Synchronized#updateSomeAndGetZIO(pf)`     | Like `Ref.Synchronized#updateSomeZIO`, returning the new or unchanged value                                         |
| `Ref.Synchronized#getAndUpdateSomeZIO(pf)`     | Like `Ref.Synchronized#updateSomeZIO`, returning the previous value                                                 |
| `Ref.Synchronized#modifySomeZIO(default)(pf)`  | Like `Ref.Synchronized#modifyZIO` where `pf` is defined; otherwise returns `default` and leaves the value unchanged |

With `Ref.Synchronized#modifyZIO`, we can fetch a value with an effect, store it, and return it in one step. The second lookup of the same id below finds the name in the cache and runs no effect:

```scala mdoc:silent
def fetchName(id: Int): UIO[String] = ZIO.succeed(s"user-$id")

def nameOf(cache: Ref.Synchronized[Map[Int, String]], id: Int): UIO[String] =
  cache.modifyZIO { names =>
    names.get(id) match {
      case Some(name) => ZIO.succeed((name, names))
      case None       => fetchName(id).map(name => (name, names + (id -> name)))
    }
  }

val twice: UIO[(String, String)] =
  for {
    cache  <- Ref.Synchronized.make(Map.empty[Int, String])
    first  <- nameOf(cache, 1)
    second <- nameOf(cache, 1)
  } yield (first, second)
```

To create a `Ref.Synchronized` outside of a ZIO effect, `Ref.Synchronized.unsafe.make` takes an implicit `Unsafe`, like `Ref.unsafe.make`.

## See Also

- [Ref](./ref.md) — Ref is a purely functional description of a mutable reference, which can be used to manage shared state in concurrent applications.
- [Shared State Management](../../state-management/global-shared-state.md) — Manage global shared state in ZIO applications using Ref, enabling safe concurrent state sharing between fibers.
