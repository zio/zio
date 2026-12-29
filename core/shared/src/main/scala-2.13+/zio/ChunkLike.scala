/*
 * Copyright 2018-2024 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package zio

import zio.stacktracer.TracingImplicits.disableAutoTrace

import scala.collection.immutable.{IndexedSeq, IndexedSeqOps, StrictOptimizedSeqOps}
import scala.collection.{IterableFactoryDefaults, SeqFactory}
import scala.reflect.ClassTag

/**
 * `ChunkLike` represents the capability for a `Chunk` to extend Scala's
 * collection library. Because of changes to Scala's collection library in 2.13,
 * separate versions of this trait are implemented for Scala 2.12, and for Scala
 * 2.13 and Scala 3. This allows code in `Chunk` to be written without concern
 * for the implementation details of Scala's collection library to the maximum
 * extent possible.
 *
 * Note that `IndexedSeq` is not a referentially transparent interface in that
 * it exposes methods that are partial (e.g. `apply`), allocate mutable state
 * (e.g. `iterator`), or are purely side effecting (e.g. `foreach`). `ChunkLike`
 * extends `IndexedSeq` to provide interoperability with Scala's collection
 * library but users should avoid these methods whenever possible.
 */
trait ChunkLike[+A]
    extends IndexedSeq[A]
    with IndexedSeqOps[A, Chunk, Chunk[A]]
    with StrictOptimizedSeqOps[A, Chunk, Chunk[A]]
    with IterableFactoryDefaults[A, Chunk] { self: Chunk[A] =>

  // this weird () is there to trigger the create of synthetic method $init$ and maintain binary compatibility
  // removing it should trigger a mima failure
  ()

  /**
   * Returns a chunk with `a1` added at the end.
   */
  override final def appended[A1 >: A](a1: A1): Chunk[A1] =
    append(a1)

  /**
   * Returns a chunk with `a1` added at the beginning.
   */
  override final def prepended[A1 >: A](a1: A1): Chunk[A1] =
    prepend(a1)

  /**
   * Returns a filtered, mapped subset of the elements of this chunk. Elements
   * for which `pf` returns `null` are left out of the result. On Scala 2.12,
   * when the builder factory is not a `ChunkCanBuildFrom` or the reusable one
   * of `immutable.IndexedSeq`, `immutable.Seq` or `collection.Seq` (for example
   * `collection.breakOut` to a `Vector`, or a `Chunk` whose static type is
   * `collection.IndexedSeq`), they are kept.
   */
  override def collect[B](pf: PartialFunction[A, B]): Chunk[B] =
    collectChunk(pf)

  /**
   * Copies up to `length` elements of this chunk, starting from its first
   * element, into `dest` at `destPos`, stopping at the end of `dest`. It copies
   * nothing when `length` is zero or negative, or when `destPos` is at or past
   * the end of `dest`. It throws a `java.lang.ArrayIndexOutOfBoundsException`
   * when `destPos` is negative and there are elements to copy. On Scala 2.13
   * and Scala 3, it returns the number of elements copied.
   */
  override def copyToArray[B >: A](dest: Array[B], destPos: Int, length: Int): Int = {
    val n = math.max(math.min(math.min(length, self.length), dest.length - destPos), 0)
    if (n > 0) {
      toArray(0, dest, destPos, n)
    }
    n
  }

  /**
   * Returns the concatenation of mapping every element into a new chunk using
   * the specified function.
   */
  override final def flatMap[B](f: A => IterableOnce[B]): Chunk[B] = {
    val iterator               = self.chunkIterator
    var index                  = 0
    var chunks: List[Chunk[B]] = Nil
    var total                  = 0
    var B0: ClassTag[B]        = null.asInstanceOf[ClassTag[B]]
    while (iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      val bs    = f(a)
      val chunk = Chunk.from(bs)
      if (chunk.length > 0) {
        // With different class tags, the elements go into an array of references. An array of the first class can't be
        // tried first: a `null` copied into an `Array[Int]` becomes `0` without any exception.
        val tag = Chunk.classTagOf(chunk)
        if (B0 eq null) B0 = tag
        else if (B0 != tag) B0 = ClassTag.AnyRef.asInstanceOf[ClassTag[B]]
        chunks ::= chunk
        total += chunk.length
      }
    }
    if (B0 eq null) Chunk.empty
    else {
      def copyChunks(chunks: List[Chunk[B]], dest: Array[B]): Array[B] = {
        val it = chunks.iterator
        var n  = dest.length
        while (it.hasNext) {
          val chunk = it.next()
          n -= chunk.length
          chunk.toArray(n, dest)
        }
        dest
      }

      // The class tag of the first non-empty inner chunk fits only when every element is of that class. When one is
      // not, the copy throws, and the elements go into an array of references instead, as in `toArray`.
      val dest =
        try copyChunks(chunks, Array.ofDim(total)(B0))
        catch {
          case _: ClassCastException | _: ArrayStoreException =>
            copyChunks(chunks, Array.ofDim[AnyRef](total).asInstanceOf[Array[B]])
        }
      Chunk.fromArray(dest)
    }
  }

  /**
   * Flattens a chunk of chunks into a single chunk by concatenating all chunks.
   */
  override def flatten[B](implicit ev: A => IterableOnce[B]): Chunk[B] =
    flatMap(ev(_))

  /**
   * Returns a `SeqFactory` that can construct `Chunk` values. The `SeqFactory`
   * exposes a `newBuilder` method that is not referentially transparent because
   * it allocates mutable state.
   */
  override def iterableFactory: SeqFactory[Chunk] =
    Chunk

  /**
   * Returns a chunk with the elements mapped by the specified function.
   */
  override final def map[B](f: A => B): Chunk[B] =
    mapChunk(f)

  /**
   * Returns the elements sorted with `ord`. With the natural ordering of
   * `Byte`, `Char`, `Double`, `Float`, `Int`, `Long` or `Short` on a chunk of
   * that primitive type, it sorts the unboxed values with
   * `java.util.Arrays.sort`, which puts `-0.0` before `0.0` and `NaN` last.
   */
  override def sorted[A1 >: A](implicit ord: Ordering[A1]): Chunk[A] = {
    implicit val classTag = Chunk.classTagOf(self)
    (ord, classTag) match {
      case (Ordering.Byte, ClassTag.Byte) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Byte]])
        Chunk.fromArray(array).asInstanceOf[Chunk[A]]
      case (Ordering.Char, ClassTag.Char) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Char]])
        Chunk.fromArray(array)
      case (
            Ordering.Double.IeeeOrdering | Ordering.Double.TotalOrdering | Ordering.DeprecatedDoubleOrdering,
            ClassTag.Double
          ) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Double]])
        Chunk.fromArray(array)
      case (
            Ordering.Float.IeeeOrdering | Ordering.Float.TotalOrdering | Ordering.DeprecatedFloatOrdering,
            ClassTag.Float
          ) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Float]])
        Chunk.fromArray(array)
      case (Ordering.Int, ClassTag.Int) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Int]])
        Chunk.fromArray(array)
      case (Ordering.Long, ClassTag.Long) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Long]])
        Chunk.fromArray(array)
      case (Ordering.Short, ClassTag.Short) =>
        val array = self.toArray
        java.util.Arrays.sort(array.asInstanceOf[Array[Short]])
        Chunk.fromArray(array)
      case _ =>
        val array = self.toArray[Any]
        java.util.Arrays.sort(array.asInstanceOf[Array[AnyRef]], ord.asInstanceOf[Ordering[AnyRef]])
        Chunk.fromArray(array).asInstanceOf[Chunk[A]]
    }
  }

  /**
   * Returns a chunk with the element at `index` replaced by `elem`. Throws a
   * `java.lang.IndexOutOfBoundsException` when `index` is negative or not less
   * than the length of the chunk. When `elem` is `null`, index access on the
   * result does not return it: on `Chunk("a", "b").updated(0, null)`,
   * `apply(0)` returns `"a"`, while `toList` gives `List(null, "b")`.
   */
  override final def updated[A1 >: A](index: Int, elem: A1): Chunk[A1] =
    update(index, elem)

  /**
   * Zips this chunk with the index of every element.
   */
  override final def zipWithIndex: Chunk[(A, Int)] =
    zipWithIndexFrom(0)
}
