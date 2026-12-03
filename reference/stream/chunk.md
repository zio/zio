# Chunk

> A `Chunk[A]` represents a chunk of values of type `A`. Chunks are usually backed by arrays, but expose a purely functional, safe interface to the underlying elements, and they become lazy on operations that would be costly with arrays, such as repeated concatenation. Like lists and arrays, Chunk is an ordered collection.

## Why Chunk?
Arrays are fast and don’t box primitive values but due to `ClassTag` requirements and mutability they are painful to use and don't integrate well into functional code. ZIO chunks are backed by arrays while providing an immutable interface and avoiding `ClassTag` requirements. On the JVM, chunks built from primitive values store them in a primitive array without boxing. Generic operations such as `Chunk#apply` and `Chunk#map` still see boxed values; use the typed accessors (`Chunk#int`, `Chunk#byte`, `Chunk#long`, ...) to read without boxing.

Let's get more details behind why Chunk was invented:

### Immutability
Before Scala 2.13, the standard library had no immutable sequence that stored primitives without boxing; `Array` does, but only by exposing mutable methods such as `update`.

### Ergonomic Design
Every time, when we create an array of generic types in Scala, we need a [ClassTag](https://www.scala-lang.org/api/current/scala/reflect/ClassTag.html) to provide runtime information about that generic type, which is very inconvenient and isn't ergonomic. It leads us to a very cumbersome API.

Chunk does not have the inconvenience of Array in Scala. **Chunk dispenses with the need to have ClassTags**. It utilizes a different approach to solve that problem. 

### High Performance
In addition to being an immutable array that can store primitives without boxing, Chunk has specialized operations for things like appending a single element or concatenating two Chunks together which have significantly higher performance than doing these same operations on the Array. Many Chunk methods have been handwritten to achieve better performance than their corresponding Array implementations in the Scala standard library.

Although Chunk is a common data type in ZIO, it exists primarily to support streaming use cases. 

When we are doing data streaming, a lot of times the source stream is a stream of bytes. Hence, internally we use a Chunk of bytes to represent that, so we don't have to box the bytes. Of course, it can be utilized for Chunks of Ints and many other types. Using Chunk is especially common when we are encoding and decoding at the level of streams. It is a very efficient, high-performance data type. 

## Operations

### Creating a Chunk

Creating empty `Chunk`:
```scala
val emptyChunk = Chunk.empty
// emptyChunk: Chunk[Nothing] = IndexedSeq()
```

Creating a `Chunk` with specified values:
```scala
val specifiedValuesChunk = Chunk(1,2,3)
// specifiedValuesChunk: Chunk[Int] = IndexedSeq(1, 2, 3)
```

Alternatively, we can create a `Chunk` by providing a collection of values:
```scala
val fromIterableChunk: Chunk[Int] = Chunk.fromIterable(List(1, 2, 3))
// fromIterableChunk: Chunk[Int] = IndexedSeq(1, 2, 3)
val fromArrayChunk: Chunk[Int] = Chunk.fromArray(Array(1, 2, 3))
// fromArrayChunk: Chunk[Int] = IndexedSeq(1, 2, 3)
```

Creating a `Chunk` filled with `n` copies of the same element:
```scala
val chunk: Chunk[Int] = Chunk.fill(3)(0)
// chunk: Chunk[Int] = IndexedSeq(0, 0, 0)
```

Creating a `Chunk` using unfold method by repeatedly applying the given function, as long as it returns Some:
```scala
val unfolded = Chunk.unfold(0)(n => if (n < 8) Some((n*2, n+2)) else None)
// unfolded: Chunk[Int] = IndexedSeq(0, 4, 8, 12)
```

### Concatenating chunk

`++` Returns the concatenation of this chunk with the specified chunk. For example:

```scala
Chunk(1,2,3) ++ Chunk(4,5,6)
// res0: Chunk[Int] = IndexedSeq(1, 2, 3, 4, 5, 6)
```

### Collecting chunk

`collect` Returns a filtered, mapped subset of the elements of this chunk.
How to use `collect` function to cherry-pick all strings from Chunk[A]:

```scala
val collectChunk = Chunk("Hello ZIO", 1.5, "Hello ZIO NIO", 2.0, "Some string", 2.5)
// collectChunk: Chunk[Any] = IndexedSeq(
//   "Hello ZIO",
//   1.5,
//   "Hello ZIO NIO",
//   2.0,
//   "Some string",
//   2.5
// )

collectChunk.collect { case string: String => string }
// res1: Chunk[String] = IndexedSeq(
//   "Hello ZIO",
//   "Hello ZIO NIO",
//   "Some string"
// )
```
How to use `collect` function to cherry-pick all the `Double` values from Chunk[A]:

```scala
collectChunk.collect { case digit: Double => digit }
// res2: Chunk[Double] = IndexedSeq(1.5, 2.0, 2.5)
```

`collectWhile` applies a partial function from left to right and collects its results, stopping at the first element where the function is not defined:

```scala
Chunk("Sarah", "Bob", "Jane").collectWhile { case element if element != "Bob" => element }
// res3: Chunk[String] = IndexedSeq("Sarah")
```
or another example:

```scala
Chunk(9, 2, 5, 1, 6).collectWhile { case element if element >= 2 => element }
// res4: Chunk[Int] = IndexedSeq(9, 2, 5)
```
### Dropping chunk

`drop` drops the first `n` elements of the chunk:

```scala
Chunk("Sarah", "Bob", "Jane").drop(1)
// res5: Chunk[String] = IndexedSeq("Bob", "Jane")
```

`dropWhile` drops all elements so long as the predicate returns true:

```scala
Chunk(9, 2, 5, 1, 6).dropWhile(_ >= 2)
// res6: Chunk[Int] = IndexedSeq(1, 6)
```

### Comparing chunks

```scala
Chunk("A","B") == Chunk("A", "C")
// res7: Boolean = false
```

### Converting chunks

`toArray` converts the chunk into an Array.

```scala
Chunk(1,2,3).toArray
```

A `Chunk` is already an immutable `IndexedSeq`, so `Chunk#toSeq` returns the same chunk typed as `Seq`:

```scala
Chunk(1,2,3).toSeq
// res9: Chunk[Int] = IndexedSeq(1, 2, 3)
```
 

### Searching, Splitting and Folding

Besides the methods every Scala `IndexedSeq` has, `Chunk` adds a few of its own. `Chunk#dedupe` removes adjacent duplicates, `Chunk#dropUntil` drops the elements up to and including the first match, `Chunk#splitWhere` splits before the first match, and `Chunk#foldWhile` stops folding as soon as the state no longer satisfies a predicate:

```scala
Chunk(1, 1, 2, 2, 1).dedupe
// res10: Chunk[Int] = IndexedSeq(1, 2, 1)

Chunk(1, 2, 3, 4).dropUntil(_ == 2)
// res11: Chunk[Int] = IndexedSeq(3, 4)

Chunk(1, 2, 3, 4).splitWhere(_ > 2)
// res12: (Chunk[Int], Chunk[Int]) = (IndexedSeq(1, 2), IndexedSeq(3, 4))

Chunk(5, 10, 20, 40).foldWhile(0)(_ < 30)(_ + _)
// res13: Int = 35
```

`Chunk#nonEmptyOrElse` handles the empty case once and passes the rest of the code a [`NonEmptyChunk`](nonemptychunk.md):

```scala
Chunk(3, 1, 2).nonEmptyOrElse("empty")(nonEmpty => s"max is ${nonEmpty.max}")
// res14: String = "max is 3"
```

### Effectful Methods

Some methods take a function that returns a `ZIO` and run it one element at a time, from the first: `Chunk#mapZIO`, `Chunk#mapZIODiscard`, `Chunk#filterZIO`, `Chunk#findZIO`, `Chunk#takeWhileZIO`, `Chunk#dropWhileZIO`, `Chunk#dropUntilZIO`, `Chunk#foldZIO`, `Chunk#foldWhileZIO` and `Chunk#mapAccumZIO`. They stop at the first failure, and the searching ones do not run the function on the elements after the answer is known. `Chunk#mapZIOPar` and `Chunk#mapZIOParDiscard` run the function in parallel.

### Bytes and Bits

Chunks are the unit of binary data in ZIO streams, so they have helpers for bytes and bits. `Chunk#asBase64String` encodes a chunk of bytes, chars or strings as Base64. `Chunk#asBitsByte`, `Chunk#asBitsInt` and `Chunk#asBitsLong` turn bytes, ints or longs into a chunk of `Boolean` bits, and `Chunk#toPackedByte`, `Chunk#toPackedInt` and `Chunk#toPackedLong` pack bits back. `Chunk#toBinaryString` renders bits as text:

```scala
Chunk[Byte](5, 10).asBitsByte.toBinaryString
// res15: String = "0000010100001010"

Chunk[Byte](72, 105).asBase64String
// res16: String = "SGk="
```

For the ints and longs, a `Chunk.BitChunk.Endianness` argument (`BigEndian` or `LittleEndian`) says whether the bits of each number start at its most or its least significant bit.

To read from Java NIO buffers, `Chunk.fromByteBuffer`, `Chunk.fromCharBuffer`, `Chunk.fromIntBuffer`, `Chunk.fromLongBuffer`, `Chunk.fromShortBuffer`, `Chunk.fromFloatBuffer` and `Chunk.fromDoubleBuffer` copy the remaining elements of a buffer into a chunk without moving its position. `Chunk.fromJavaIterable` copies a `java.lang.Iterable`.
