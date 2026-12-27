---
id: concurrentset
title: ConcurrentSet
description: "Thread-safe set wrapper using ConcurrentHashMap for concurrent ZIO operations."
keywords:
  - ConcurrentSet
  - "Thread-safe Set"
  - "Concurrent Collections"
  - "Set Operations"
---

import ThemedImage from '@theme/ThemedImage';

A `ConcurrentSet` is a Set wrapper over `java.util.concurrent.ConcurrentHashMap`.

## Creation

| Method                                                      | Definition                                                           |
|-------------------------------------------------------------|----------------------------------------------------------------------|
| `empty[A]: UIO[ConcurrentSet[A]]`                           | Makes an empty `ConcurrentSet`                                       |
| `empty[A](initialCapacity: Int): UIO[ConcurrentSet[A]]`     | Makes an empty `ConcurrentSet` with initial capacity                 |
| `fromIterable[A](as: Iterable[(A)]): UIO[ConcurrentSet[A]]` | Makes a new `ConcurrentSet` initialized with the provided collection |
| `make[A](as: A*): UIO[ConcurrentSet[A]]`                    | Makes a new `ConcurrentSet` initialized with the provided elements   |

## Update Operations

Basic operations are provided to manipulate the values in the `ConcurrentSet`. When several fibers use the same set, act on the `Boolean` that an update returns, not on a `contains` call made before it:

<ThemedImage
  alt="Fibers A and B both want to run the job named job once, using a ConcurrentSet of started jobs. Left, contains then add, two calls: A's contains returns false, B's contains returns false, then A adds job and runs it, and B adds job and runs it too; both saw false before either added, so the job can run twice. Right, add, one call: A's add returns true and A runs the job; B's add returns false and B skips it; only one fiber gets true, so the job runs once. In the probe, 8 fibers using contains then add ran one job up to 8 times; with add, always once. add checks and adds in one step, and its Boolean says whether this call added the element. contains only reports a moment: another fiber can add or remove the element right after."
  sources={{
    light: '/img/concurrentset-add-once-light.svg',
    dark: '/img/concurrentset-add-once-dark.svg',
  }}
/>

`contains` then `add` is two steps, so two fibers can both see `false`; `add` checks and adds in one step, so only one fiber gets `true`.

### Adding Values

| Method                                  | Definition          |
|-----------------------------------------|---------------------|
| `add(x: A): UIO[Boolean]`               | Adds a new value.   |
| `addAll(xs: Iterable[A]): UIO[Boolean]` | Adds all new values.|

### Updating Values

| Method                            | Definition                                                            |
|-----------------------------------|-----------------------------------------------------------------------|
| `transform(f: A => A): UIO[Unit]` | Transform all elements of the ConcurrentSet using the given function. |

`transform` is not a single step, so other fibers can see the set while it is half done:

<ThemedImage
  alt="A ConcurrentSet made with 1, 2 and 3, time going from left to right. Fiber A runs transform(_ + 10) in three steps: copy the elements, remove all of them, then add the mapped copies. After the remove step the set is empty. During the last step, fiber B calls size, which can return 0, and fiber C calls add(4). At the end the set is 4, 11, 12 and 13: 4 stays 4, not 14. transform is three steps: copy the elements, remove them, then add the mapped copies. In between, other fibers see a partial set: in the probe, size during a transform went down to 0. An element added during the transform is not mapped: 20 of 20 times it was kept as it was."
  sources={{
    light: '/img/concurrentset-transform-gap-light.svg',
    dark: '/img/concurrentset-transform-gap-dark.svg',
  }}
/>

`transform` copies the elements, removes them, then adds the mapped copies; in between, `size` can return 0, and an element added meanwhile is not mapped.

A set holds each value once, so results of `f` that are equal become one element:

<ThemedImage
  alt="A ConcurrentSet made with 1, 2, 3 and 4, then transform(_ / 2). Before: 4 elements. 1 maps to 0, 2 maps to 1, 3 maps to 1, and 4 maps to 2. After: 3 elements, 0, 1 and 2, because 2 and 3 both map to 1 and become one element. A set holds each value once, so results of transform that are equal merge, and the set can shrink. transform is not one step: other fibers can see the set half-way through. To keep every result, read the elements with toSet and map them into a List."
  sources={{
    light: '/img/concurrentset-transform-merge-light.svg',
    dark: '/img/concurrentset-transform-merge-dark.svg',
  }}
/>

`transform(_ / 2)` maps 2 and 3 to 1, so the set goes from four elements to three.

### Removing Values

| Method                                     | Definition                                                                              |
|--------------------------------------------|-----------------------------------------------------------------------------------------|
| `remove(x: A): UIO[Boolean]`               | Removes the entry for the given value if it is mapped to an existing element.           |
| `removeAll(xs: Iterable[A]): UIO[Boolean]` | Removes all the entries for the given values if they are mapped to an existing element. |
| `removeIf(p: A => Boolean): UIO[Boolean]`  | Removes all elements which satisfy the given predicate.                                 |
| `retainAll(xs: Iterable[A]): UIO[Boolean]` | Retain all the entries for the given values if they are mapped to an existing element.  |
| `retainIf(p: A => Boolean): UIO[Boolean]`  | Removes all elements which do not satisfy the given predicate.                          |
| `clear: UIO[Unit]`                         | Removes all elements.                                                                   |

The `Boolean` that each of these calls returns says whether the call itself changed the set:

<ThemedImage
  alt="A table of what the Boolean returned by each ConcurrentSet call means. add(x) returns true when x was missing and this call added it; false means x was already there. remove(x) returns true when x was there and this call removed it; false means x was not there. addAll, removeAll and retainAll return true when the set changed; false means nothing changed. removeIf(p) and retainIf(p) return true when some element was removed; false means nothing was removed. contains(x) returns true when x is in the set right now; false means it is not, right now. The Boolean of an update comes from the same step that changed the set, so it is safe to act on. contains, size and isEmpty only report a moment; another fiber can change the set right after. In the probe, add(4) twice returned true, then false; retainAll with nothing to drop returned false."
  sources={{
    light: '/img/concurrentset-booleans-light.svg',
    dark: '/img/concurrentset-booleans-dark.svg',
  }}
/>

An update's `Boolean` comes from the same step that changed the set, so it is safe to act on; `contains` only reports a moment.

## Retrieval Operations

| Method                                                       | Definition                                                                                                 |
|--------------------------------------------------------------|------------------------------------------------------------------------------------------------------------|
| `collectFirst[B](pf: PartialFunction[A, B]): UIO[Option[B]]` | Finds the first element of a set for which the partial function is defined and applies the function to it. |
| `exists(p: A => Boolean): UIO[Boolean]`                      | Tests whether a given predicate holds true for at least one element in the set.                            |
| `fold[R, E, S](zero: S)(f: (S, A) => S): UIO[S]`             | Folds the elements of a set using the given binary operator.                                               |
| `forall(p: A => Boolean): UIO[Boolean]`                      | Tests whether a predicate is satisfied by all elements of a set.                                           |
| `find[B](p: A => Boolean): UIO[Option[A]]`                   | Retrieves the elements in which predicate is satisfied.                                                    |
| `contains(x: A): UIO[Boolean]`                               | Tests whether if the element is in the set.                                                                |
| `containsAll(xs: Iterable[A]): UIO[Boolean]`                 | Tests if the elements in the collection are a subset of the set.                                           |
| `size: UIO[Int]`                                             | Number of elements in the set.                                                                             |
| `isEmpty: UIO[Boolean]`                                      | True if there are no elements in the set.                                                                  |
| `toSet: UIO[Set[A]]`                                         | Convert the ConcurrentSet to Set.                                                                          |

## Example Usage

Given:

```scala mdoc:silent
import zio.concurrent.ConcurrentSet

for {
  emptySet  <- ConcurrentSet.empty[Int] 
  setA      <- ConcurrentSet.make[Int](1, 2, 3, 4)
} yield ()
```

| Operation                                 | Result                |
|-------------------------------------------|-----------------------|
| `emptySet.add(1).toSet`                   | Set(1)                |
| `setA.addAll(Chunk(5, 6).toSet)`          | Set(1, 2, 3, 4, 5, 6) |
| `setA.remove(1).toSet`                    | Set(2, 3, 4)          |
| `setA.removeAll(List(1, 3)).toSet`        | Set(2, 4)             |
| `setA.retainAll(List(1, 3, 5, 6)).toSet`  | Set(1, 3)             |
| `setA.clear.isEmpty`                      | true                  |
| `setA.contains(5)`                        | false                 |
| `setA.containsAll(Chunk(1, 2, 3))`        | true                  |
| `setA.exists(_ > 4)`                      | false                 |
| `setA.forall(_ < 5)`                      | true                  |
| `setA.removeIf(_ % 2 == 0)`               | Set(1, 3)             |
| `setA.retainIf(_ % 2 == 0)`               | Set(2, 4)             |
| `setA.find(_ > 2)`                        | Some(3)               |
| `setA.collectFirst { case 3 => "Three" }` | Some("Three")         |
| `setA.size`                               | 4                     |
| `setA.transform(_ + 10)`                  | Set(11, 12, 13, 14)   |
| `setA.fold(0)(_ + _)`                     | 10                    |
