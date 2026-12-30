---
id: tmap
title: "TMap"
description: "Mutable key-value map for STM transactions: put, merge, delete, look up, transform, search and take bindings atomically."
keywords:
  - "STM Collections"
  - "Transactional Map"
  - "Key-Value Operations"
  - "Map Transformation"
  - "Transactional Work Pool"
---

A `TMap[K, V]` is a mutable map that can participate in transactions in STM.

## Create a TMap

Creating an empty `TMap`:

```scala mdoc:silent
import zio._
import zio.stm._

val emptyTMap: STM[Nothing, TMap[String, Int]] = TMap.empty[String, Int]
```

Or creating a `TMap` with specified values:

```scala mdoc:silent
import zio._
import zio.stm._

val specifiedValuesTMap: STM[Nothing, TMap[String, Int]] = TMap.make(("a", 1), ("b", 2), ("c", 3))
```

Alternatively, you can create a `TMap` by providing a collection of tuple values:

```scala mdoc:silent
import zio._
import zio.stm._

val iterableTMap: STM[Nothing, TMap[String, Int]] = TMap.fromIterable(List(("a", 1), ("b", 2), ("c", 3)))
```

## Put a key-value pair to a TMap

New key-value pair can be added to the map in the following way:

```scala mdoc:silent
import zio._
import zio.stm._

val putElem: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2))
  _    <- tMap.put("c", 3)
} yield tMap).commit
```

Another way of adding an entry in the map is by using `merge`:

```scala mdoc:silent
import zio._
import zio.stm._

val mergeElem: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.merge("c", 4)((x, y) => x * y)
} yield tMap).commit
```

If the key is not present in the map it behaves as a simple `put` method. It merges the existing value with the new one using the provided function otherwise.

## Remove an element from a TMap

The simplest way to remove a key-value pair from `TMap` is using `delete` method that takes key:

```scala mdoc:silent
import zio._
import zio.stm._

val deleteElem: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.delete("b")
} yield tMap).commit
```

Also, it is possible to remove every key-value pairs that satisfy provided predicate:

```scala mdoc:silent
import zio._
import zio.stm._

val removedEvenValues: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3), ("d", 4))
  _    <- tMap.removeIf((_, v) => v % 2 == 0)
} yield tMap).commit
```

Or you can keep all key-value pairs that match predicate function:

```scala mdoc:silent
import zio._
import zio.stm._

val retainedEvenValues: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3), ("d", 4))
  _    <- tMap.retainIf((_, v) => v % 2 == 0)
} yield tMap).commit
```

Note that `retainIf` and `removeIf` play the role that `filter` and `filterNot` play on an immutable collection. The reason for naming them differently was to emphasize a distinction in their nature. Namely, both `retainIf` and `removeIf` are destructive - calling them can modify the collection.

## Retrieve the value from a TMap

Value associated with the key can be obtained as follows: 

```scala mdoc:silent
import zio._
import zio.stm._

val elemGet: UIO[Option[Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  elem <- tMap.get("c")
} yield elem).commit
```

Alternatively, you can provide a default value if entry by key is not present in the map:

```scala mdoc:silent
import zio._
import zio.stm._

val elemGetOrElse: UIO[Int] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  elem <- tMap.getOrElse("d", 4)
} yield elem).commit
```

## Transform entries of a TMap

The transform function `(K, V) => (K, V)` allows computing a new value for every entry in the map: 

```scala mdoc:silent
import zio._
import zio.stm._

val transformTMap: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.transform((k, v) => k -> v * v)
} yield tMap).commit
```

Note that it is possible to shrink a `TMap`:

```scala mdoc:silent
import zio._
import zio.stm._

val shrinkTMap: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.transform((_, v) => "d" -> v)
} yield tMap).commit
```

The entries can be mapped effectfully via `transformSTM`:

```scala mdoc:silent
import zio._
import zio.stm._

val transformSTMTMap: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.transformSTM((k, v) => STM.succeed(k -> v * v))
} yield tMap).commit
```

The `transformValues` function `V => V` allows computing a new value for every value in the map: 

```scala mdoc:silent
import zio._
import zio.stm._

val transformValuesTMap: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.transformValues(v => v * v)
} yield tMap).commit
```

The values can be mapped effectfully via `transformValuesSTM`:

```scala mdoc:silent
import zio._
import zio.stm._

val transformValuesMTMap: UIO[TMap[String, Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  _    <- tMap.transformValuesSTM(v => STM.succeed(v * v))
} yield tMap).commit
```

Note that both `transform` and `transformValues` play the role that `map` and `mapValues` play on an immutable collection. The reason for naming them differently was to emphasize a distinction in their nature. Namely, both `transform` and `transformValues` are destructive - calling them can modify the collection.

Folds the bindings of a `TMap` into one value, starting from the specified zero and combining with the specified function:

```scala mdoc:silent
import zio._
import zio.stm._

val foldTMap: UIO[Int] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  sum  <- tMap.fold(0) { case (acc, (_, v)) => acc + v }
} yield sum).commit
```

The elements can be folded effectfully via `foldSTM`:

```scala mdoc:silent
import zio._
import zio.stm._

val foldSTMTMap: UIO[Int] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  sum  <- tMap.foldSTM(0) { case (acc, (_, v)) => STM.succeed(acc + v) }
} yield sum).commit
```

## Perform effects for TMap key-value pairs

`foreach` is used for performing an STM effect for each key-value pair in the map:

```scala mdoc:silent
import zio._
import zio.stm._

val foreachTMap = (for {
  tMap   <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  tQueue <- TQueue.unbounded[String]
  _      <- tMap.foreach((k, v) => tQueue.offer(s"$k -> $v").unit)
} yield tMap).commit
```

## Check TMap membership

Checking whether a key is present in a `TMap`:

```scala mdoc:silent
import zio._
import zio.stm._

val tMapContainsValue: UIO[Boolean] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  res  <- tMap.contains("a")
} yield res).commit
```

## Convert TMap to a List

List of tuples can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tMapTuplesList: UIO[List[(String, Int)]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  list <- tMap.toList
} yield list).commit
```

List of keys can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tMapKeysList: UIO[List[String]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  list <- tMap.keys
} yield list).commit
```

List of values can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tMapValuesList: UIO[List[Int]] = (for {
  tMap <- TMap.make(("a", 1), ("b", 2), ("c", 3))
  list <- tMap.values
} yield list).commit
```

`TMap#toMap` and `TMap#toChunk` copy all the bindings out as a `Map` or as a `Chunk` of pairs.

## Search, Take and Update Many Bindings

The operations above work on one key at a time or on the whole map. `TMap` also has methods that find, remove or update the bindings that match a condition.

To commit the examples in this section and print their results, we use a small helper:

```scala mdoc:silent
def runSTM[E, A](stm: STM[E, A]): A =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(stm.commit).getOrThrowFiberFailure()
  }
```

### Searching

`TMap#find` applies a partial function to the first binding at which it is defined and returns the result in an `Option`, and `TMap#findAll` returns the results for every such binding:

```scala mdoc
runSTM(for {
  stock <- TMap.make("apple" -> 3, "pear" -> 0, "plum" -> 0)
  any   <- stock.find { case (fruit, 0) => fruit }
  all   <- stock.findAll { case (fruit, 0) => fruit }
} yield (any, all))
```

### Taking Bindings

`TMap#takeFirst` removes the first binding at which a partial function is defined and returns the function's result, and `TMap#takeSome` removes every such binding and returns the results in a `NonEmptyChunk`. When no binding matches, both retry the transaction, so the fiber waits until another transaction adds one. This makes a `TMap` usable as a pool of work items that consumers claim by a condition:

```scala mdoc
runSTM(for {
  jobs    <- TMap.make(1 -> "ready", 2 -> "running", 3 -> "ready")
  claimed <- jobs.takeSome { case (id, "ready") => id }
  left    <- jobs.toMap
} yield (claimed, left))
```

### Updating Many Bindings

`TMap#deleteAll` removes the bindings of several keys at once. `TMap#removeIfDiscard` and `TMap#retainIfDiscard` work like `TMap#removeIf` and `TMap#retainIf` but do not return the removed bindings. `TMap#putIfAbsent` adds a binding only when the key is missing, and `TMap#updateWith` computes the new value of one key from its current value as an `Option` (the function takes `Option[V]` and returns `Option[V]`), so returning `None` removes the binding:

```scala mdoc
runSTM(for {
  counts <- TMap.make("a" -> 1, "b" -> 2)
  _      <- counts.updateWith("a")(_.map(_ + 10))
  _      <- counts.updateWith("b")(_ => None)
  _      <- counts.putIfAbsent("c", 3)
  result <- counts.toMap
} yield result)
```

### Transactional Variants

Many of these methods have a variant whose function returns a transaction instead of a plain value: `TMap#findSTM`, `TMap#findAllSTM`, `TMap#takeFirstSTM`, `TMap#takeSomeSTM`, `TMap#mergeSTM`, `TMap#updateWithSTM` and `TMap#getOrElseSTM`. The function can then read or change other transactional data in the same transaction. In the variants that find or take bindings, the function fails with `None` to skip a binding, and fails with `Some(e)` to fail the whole transaction with `e`.
