---
id: tarray
title: "TArray"
description: "Array of mutable references for STM transactions: create, read, update, transform, fold and search elements atomically."
keywords:
  - "STM Collections"
  - "Transactional Array"
  - "Array Element Update"
  - "Array Transformation"
  - "Array Search"
---

`TArray` is an array of mutable references that can participate in transactions in STM.

## Create a TArray

Creating an empty `TArray`:

```scala mdoc:silent
import zio._
import zio.stm._

val emptyTArray: STM[Nothing, TArray[Int]] = TArray.empty[Int]
```

Or creating a `TArray` with specified values:

```scala mdoc:silent
import zio._
import zio.stm._

val specifiedValuesTArray: STM[Nothing, TArray[Int]] = TArray.make(1, 2, 3)
```

Alternatively, you can create a `TArray` by providing a collection of values:

```scala mdoc:silent
import zio._
import zio.stm._

val iterableTArray: STM[Nothing, TArray[Int]] = TArray.fromIterable(List(1, 2, 3))
```

## Retrieve the value from a TArray

The n-th element of the array can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tArrayGetElem: UIO[Int] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  elem   <- tArray(2)
} yield elem).commit
```

Accessing the non-existing indexes aborts the transaction with `ArrayIndexOutOfBoundsException`.

## Update the value of a TArray

Updating the n-th element of an array can be done as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tArrayUpdateElem: UIO[TArray[Int]] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  _      <- tArray.update(2, el => el + 10)
} yield tArray).commit
```

Updating the n-th element of an array can be done effectfully via `updateSTM`:

```scala mdoc:silent
import zio._
import zio.stm._

val tArrayUpdateMElem: UIO[TArray[Int]] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  _      <- tArray.updateSTM(2, el => STM.succeed(el + 10))
} yield tArray).commit
```

Updating the non-existing indexes aborts the transaction with `ArrayIndexOutOfBoundsException`.

## Transform elements of a TArray

The transform function `A => A` allows computing a new value for every element in the array: 

```scala mdoc:silent
import zio._
import zio.stm._

val transformTArray: UIO[TArray[Int]] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  _      <- tArray.transform(a => a * a)
} yield tArray).commit
```

The elements can be mapped effectfully via `transformSTM`:

```scala mdoc:silent
import zio._
import zio.stm._

val transformSTMTArray: UIO[TArray[Int]] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  _      <- tArray.transformSTM(a => STM.succeed(a * a))
} yield tArray).commit
```

Folds the elements of a `TArray` from first to last into one value, starting from the specified zero and combining with the specified function:

```scala mdoc:silent
import zio._
import zio.stm._

val foldTArray: UIO[Int] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  sum    <- tArray.fold(0)(_ + _)
} yield sum).commit
```

The elements can be folded effectfully via `foldSTM`:

```scala mdoc:silent
import zio._
import zio.stm._

val foldSTMTArray: UIO[Int] = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  sum    <- tArray.foldSTM(0)((acc, el) => STM.succeed(acc + el))
} yield sum).commit
```

## Perform effects for TArray elements

`foreach` is used for performing an STM effect for each element in the array:

```scala mdoc:silent
import zio._
import zio.stm._

val foreachTArray = (for {
  tArray <- TArray.make(1, 2, 3, 4)
  tQueue <- TQueue.unbounded[Int]
  _      <- tArray.foreach(a => tQueue.offer(a).unit)
} yield tArray).commit
```

## Search a TArray

`TArray` has the search and summary methods of a Scala `IndexedSeq`, each running inside a transaction:

| Method                                                        | Returns                                                       |
| ------------------------------------------------------------- | ------------------------------------------------------------- |
| `TArray#find`, `TArray#findLast`                              | The first or last element that satisfies a predicate          |
| `TArray#collectFirst`                                         | A partial function applied to the first element it accepts    |
| `TArray#indexOf`, `TArray#lastIndexOf`, `TArray#indexWhere`   | The index of a match, or -1 when there is none                |
| `TArray#exists`, `TArray#forall`, `TArray#contains`           | Whether some or every element matches                         |
| `TArray#count`                                                | The number of elements that satisfy a predicate               |
| `TArray#maxOption`, `TArray#minOption`, `TArray#reduceOption` | The greatest, least or combined element, or `None` when empty |
| `TArray#toChunk`                                              | All elements, copied into a `Chunk`                           |

Most of them have a variant whose predicate or function returns a transaction: `TArray#findSTM`, `TArray#findLastSTM`, `TArray#collectFirstSTM`, `TArray#indexWhereSTM`, `TArray#existsSTM`, `TArray#forallSTM`, `TArray#countSTM` and `TArray#reduceOptionSTM`.

To search an array of scores and summarize it in one transaction:

```scala mdoc
def runSTM[E, A](stm: STM[E, A]): A =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(stm.commit).getOrThrowFiberFailure()
  }

runSTM(for {
  scores <- TArray.make(72, 95, 64, 88)
  first  <- scores.indexWhere(_ > 90)
  high   <- scores.count(_ >= 70)
  best   <- scores.maxOption
} yield (first, high, best))
```
