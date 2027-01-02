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

import zio.internal.{NoValue, Platform}

import java.nio._
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicInteger
import scala.annotation.tailrec
import scala.collection.mutable
import scala.collection.mutable.Builder
import scala.math.log
import scala.reflect.{ClassTag, classTag}
import scala.util.hashing.MurmurHash3

/**
 * A `Chunk[A]` is an immutable, indexed sequence of values of type `A`. Chunks
 * are usually backed by arrays, but expose an immutable interface to the
 * underlying elements, and they become lazy on operations that would be costly
 * with arrays, such as repeated concatenation.
 *
 * Chunks built from primitive values, for example with
 * `Chunk.fromArray(Array(1, 2, 3))`, keep them in a primitive array without
 * boxing. A chunk can also mix primitive types, as in `Chunk[AnyVal](1, 2.0)`.
 * On the JVM, a `null` that follows a primitive first element becomes that
 * primitive's zero value: `Chunk[Any](1, null)` is `Chunk(1, 0)`. Besides the
 * Scala collection operations, a chunk has effectful variants such as `mapZIO`,
 * `filterZIO` and `foldZIO`.
 *
 * {{{
 * val numbers: Chunk[Int] = Chunk(1, 2, 3) ++ Chunk.fromIterable(List(4, 5))
 * val evens: Chunk[Int]   = numbers.filter(_ % 2 == 0).map(_ * 10)
 * val second: Int         = numbers(1)
 * val asList: List[Int]   = evens.toList
 * // evens  == Chunk(20, 40)
 * // second == 2
 * // asList == List(20, 40)
 * }}}
 *
 * The implementation of balanced concatenation is based on the one for
 * Conc-Trees in "Conc-Trees for Functional and Parallel Programming" by
 * Aleksandar Prokopec and Martin Odersky.
 * [[http://aleksandar-prokopec.com/resources/docs/lcpc-conc-trees.pdf]]
 *
 * @see
 *   [[https://zio.dev/reference/stream/chunk/ Chunk]]
 */
sealed abstract class Chunk[+A] extends ChunkLike[A] with Serializable { self =>

  /**
   * Returns a `Chunk.ChunkIterator` over the elements of this chunk. The caller
   * passes the index of the next element to each `hasNextAt` and `nextAt` call,
   * starting at `0`.
   */
  def chunkIterator: Chunk.ChunkIterator[A]

  /**
   * Concatenates this chunk with the specified chunk: the result holds the
   * elements of this chunk followed by those of `that`, so `Chunk(1, 2) ++
   * Chunk(3)` is `Chunk(1, 2, 3)`.
   */
  final def ++[A1 >: A](that: Chunk[A1]): Chunk[A1] =
    (self, that) match {
      case (Chunk.AppendN(start, buffer, bufferUsed, _), that) =>
        val chunk = Chunk.fromArray(buffer.asInstanceOf[Array[A1]]).take(bufferUsed)
        start ++ chunk ++ that
      case (self, Chunk.PrependN(end, buffer, bufferUsed, _)) =>
        val chunk = Chunk.fromArray(buffer.asInstanceOf[Array[A1]]).takeRight(bufferUsed)
        self ++ chunk ++ end
      case (self, Chunk.Empty) => self
      case (Chunk.Empty, that) => that
      case (self, that) =>
        val diff = that.concatDepth - self.concatDepth
        if (math.abs(diff) <= 1) Chunk.Concat(self, that)
        else if (diff < -1) {
          if (self.left.concatDepth >= self.right.concatDepth) {
            val nr = self.right ++ that
            Chunk.Concat(self.left, nr)
          } else {
            val nrr = self.right.right ++ that
            if (nrr.concatDepth == self.concatDepth - 3) {
              val nr = Chunk.Concat(self.right.left, nrr)
              Chunk.Concat(self.left, nr)
            } else {
              val nl = Chunk.Concat(self.left, self.right.left)
              Chunk.Concat(nl, nrr)
            }
          }
        } else {
          if (that.right.concatDepth >= that.left.concatDepth) {
            val nl = self ++ that.left
            Chunk.Concat(nl, that.right)
          } else {
            val nll = self ++ that.left.left
            if (nll.concatDepth == that.concatDepth - 3) {
              val nl = Chunk.Concat(nll, that.left.right)
              Chunk.Concat(nl, that.right)
            } else {
              val nr = Chunk.Concat(that.left.right, that.right)
              Chunk.Concat(nll, nr)
            }
          }
        }
    }

  /**
   * Concatenates this chunk with the specified non-empty chunk, and returns the
   * result as a `NonEmptyChunk`.
   */
  final def ++[A1 >: A](that: NonEmptyChunk[A1]): NonEmptyChunk[A1] =
    that.prepend(self)

  /**
   * Returns the bitwise AND of this chunk of booleans and the specified chunk,
   * element by element. The result has the length of the shorter chunk.
   */
  def &(that: Chunk[Boolean])(implicit ev: A <:< Boolean): Chunk.BitChunkByte =
    Chunk.bitwise(self.asInstanceOf[Chunk[Boolean]], that, _ & _)

  /**
   * Returns the bitwise OR of this chunk of booleans and the specified chunk,
   * element by element. The result has the length of the shorter chunk.
   */
  def |(that: Chunk[Boolean])(implicit ev: A <:< Boolean): Chunk.BitChunkByte =
    Chunk.bitwise(self.asInstanceOf[Chunk[Boolean]], that, _ | _)

  /**
   * Returns the bitwise XOR (exclusive or) of this chunk of booleans and the
   * specified chunk, element by element. The result has the length of the
   * shorter chunk.
   */
  def ^(that: Chunk[Boolean])(implicit ev: A <:< Boolean): Chunk.BitChunkByte =
    Chunk.bitwise(self.asInstanceOf[Chunk[Boolean]], that, _ ^ _)

  /**
   * Returns the bitwise NOT of this chunk of booleans: each `true` becomes
   * `false` and each `false` becomes `true`.
   */
  def negate(implicit ev: A <:< Boolean): Chunk.BitChunkByte = {
    val bits      = self.length
    val fullBytes = bits >> 3
    val remBytes  = bits & 7
    val arr       = Array.ofDim[Byte](fullBytes + (if (remBytes == 0) 0 else 1))
    var i         = 0
    var mask      = 128
    while (i < fullBytes) {
      var byte = 0
      mask = 128
      (0 until 8).foreach { k =>
        byte = byte | (if (!ev(self(i * 8 + k))) mask else 0)
        mask >>= 1
      }
      arr(i) = byte.asInstanceOf[Byte]
      i += 1
    }
    if (remBytes != 0) {
      var byte = 0
      mask = 128
      (0 until remBytes).foreach { k =>
        byte = byte | (if (!ev(self(fullBytes * 8 + k))) mask else 0)
        mask >>= 1
      }
      arr(fullBytes) = byte.asInstanceOf[Byte]
    }
    Chunk.BitChunkByte(Chunk.fromArray(arr), 0, bits)
  }

  /**
   * Encodes this chunk as a Base64 string. A chunk of bytes is encoded as it
   * is. A chunk of chars is encoded from the low 8 bits of each char, so chars
   * above U+00FF lose their high bits. A chunk of strings is concatenated and
   * encoded with the platform's default charset.
   */
  def asBase64String(implicit ev: Chunk.IsText[A]): String = {
    val encoder = java.util.Base64.getEncoder
    ev match {
      case Chunk.IsText.byteIsText =>
        encoder.encodeToString(self.asInstanceOf[Chunk[Byte]].toArray)
      case Chunk.IsText.charIsText =>
        encoder.encodeToString(self.asInstanceOf[Chunk[Char]].toArray.map(_.toByte))
      case Chunk.IsText.strIsText =>
        encoder.encodeToString(ev.convert(self).getBytes)
    }
  }

  /**
   * Converts a chunk of ints to a chunk of bits, 32 bits per int. With
   * `BigEndian` the bits of each int start at its most significant bit; with
   * `LittleEndian` they start at its least significant bit. An empty chunk
   * gives an empty chunk.
   */
  final def asBitsInt(endianness: Chunk.BitChunk.Endianness)(implicit ev: A <:< Int): Chunk[Boolean] =
    if (self.isEmpty) Chunk.empty
    else Chunk.BitChunkInt(self.asInstanceOf[Chunk[Int]], endianness, 0, length << 5)

  /**
   * Converts a chunk of longs to a chunk of bits, 64 bits per long. With
   * `BigEndian` the bits of each long start at its most significant bit; with
   * `LittleEndian` they start at its least significant bit. An empty chunk
   * gives an empty chunk.
   */
  final def asBitsLong(endianness: Chunk.BitChunk.Endianness)(implicit ev: A <:< Long): Chunk[Boolean] =
    if (self.isEmpty) Chunk.empty
    else Chunk.BitChunkLong(self.asInstanceOf[Chunk[Long]], endianness, 0, length << 6)

  /**
   * Converts a chunk of bytes to a chunk of bits, 8 bits per byte, starting at
   * the most significant bit of each byte. An empty chunk gives an empty chunk.
   *
   * {{{
   * val bits: Chunk[Boolean] = Chunk(5.toByte).asBitsByte
   * // bits.toBinaryString == "00000101"
   * }}}
   */
  final def asBitsByte(implicit ev: A <:< Byte): Chunk[Boolean] =
    if (self.isEmpty) Chunk.empty
    else Chunk.BitChunkByte(self.map(ev), 0, length << 3)

  /**
   * Packs this chunk of booleans into bytes, 8 booleans per byte, the first
   * boolean of each group in the most significant bit. When the length is not a
   * multiple of 8, the last byte holds the remaining booleans in its low bits:
   * `Chunk(true, false, true).toPackedByte` is `Chunk(5)`. It reverses
   * `asBitsByte`.
   */
  def toPackedByte(implicit ev: A <:< Boolean): Chunk[Byte] =
    if (self.isEmpty) Chunk.empty
    else Chunk.ChunkPackedBoolean[Byte](self.asInstanceOf[Chunk[Boolean]], 8, Chunk.BitChunk.Endianness.BigEndian)

  /**
   * Packs this chunk of booleans into ints, 32 booleans per int. With
   * `BigEndian` the first boolean of each group goes to the most significant
   * bit, and a last, shorter group fills the low bits. With `LittleEndian` each
   * int is the bit-reversed `BigEndian` value. It reverses `asBitsInt` with the
   * same endianness.
   */
  def toPackedInt(endianness: Chunk.BitChunk.Endianness)(implicit ev: A <:< Boolean): Chunk[Int] =
    if (self.isEmpty) Chunk.empty
    else Chunk.ChunkPackedBoolean[Int](self.asInstanceOf[Chunk[Boolean]], 32, endianness)

  /**
   * Packs this chunk of booleans into longs, 64 booleans per long. With
   * `BigEndian` the first boolean of each group goes to the most significant
   * bit, and a last, shorter group fills the low bits. With `LittleEndian` each
   * long is the bit-reversed `BigEndian` value. It reverses `asBitsLong` with
   * the same endianness.
   */
  def toPackedLong(endianness: Chunk.BitChunk.Endianness)(implicit ev: A <:< Boolean): Chunk[Long] =
    if (self.isEmpty) Chunk.empty
    else Chunk.ChunkPackedBoolean[Long](self.asInstanceOf[Chunk[Boolean]], 64, endianness)

  /**
   * Converts this chunk to a string. A chunk of bytes is decoded with the
   * platform's default charset, a chunk of chars gives the string of those
   * chars, and a chunk of strings is concatenated.
   */
  final def asString(implicit ev: Chunk.IsText[A]): String = ev.convert(self)

  /**
   * Decodes this chunk of bytes into a string with the given charset.
   */
  final def asString(charset: Charset)(implicit ev: A <:< Byte): String =
    self.asInstanceOf[Chunk[Byte]] match {
      case Chunk.ByteArray(array, offset, length)                  => new String(array, offset, length, charset)
      case Chunk.Slice(Chunk.ByteArray(array, offset, _), from, l) => new String(array, offset + from, l, charset)
      case bytes                                                   => new String(bytes.toArray, charset)
    }

  /**
   * Returns the element at the specified index as a `Boolean`. On a chunk
   * backed by an array of `Boolean` values it reads the array without boxing.
   */
  def boolean(index: Int)(implicit ev: A <:< Boolean): Boolean =
    ev(apply(index))

  /**
   * Returns the element at the specified index as a `Byte`. On a chunk backed
   * by an array of `Byte` values it reads the array without boxing.
   */
  def byte(index: Int)(implicit ev: A <:< Byte): Byte =
    ev(apply(index))

  /**
   * Returns the element at the specified index as a `Char`. On a chunk backed
   * by an array of `Char` values it reads the array without boxing.
   */
  def char(index: Int)(implicit ev: A <:< Char): Char =
    ev(apply(index))

  /**
   * Transforms the elements of the chunk with the specified partial function,
   * from the first element, for as long as the function is defined, and stops
   * at the first element where it is not. A `null` result of `pf` also stops
   * the transformation.
   */
  def collectWhile[B](pf: PartialFunction[A, B]): Chunk[B] =
    if (isEmpty) Chunk.empty else self.materialize.collectWhile(pf)

  /**
   * Runs the effects that `pf` returns, one element at a time from the first,
   * for as long as `pf` is defined, and collects their results. Stops at the
   * first element where `pf` is not defined or whose effect succeeds with
   * `null`, and fails with the first failure.
   */
  def collectWhileZIO[R, E, B](pf: PartialFunction[A, ZIO[R, E, B]])(implicit
    trace: Trace
  ): ZIO[R, E, Chunk[B]] =
    if (isEmpty) ZIO.succeed(Chunk.empty) else self.materialize.collectWhileZIO(pf)

  /**
   * Runs the effect that `pf` returns for each element where `pf` is defined,
   * one element at a time from the first, and collects the results. Elements
   * where `pf` is not defined, and effects that succeed with `null`, add
   * nothing to the result. Fails with the first failure.
   */
  def collectZIO[R, E, B](pf: PartialFunction[A, ZIO[R, E, B]])(implicit trace: Trace): ZIO[R, E, Chunk[B]] =
    if (isEmpty) ZIO.succeed(Chunk.empty) else self.materialize.collectZIO(pf)

  /**
   * Determines whether this chunk and the specified chunk have the same length
   * and every pair of corresponding elements of this chunk and the specified
   * chunk satisfy the specified predicate.
   */
  final def corresponds[B](that: Chunk[B])(f: (A, B) => Boolean): Boolean =
    if (self.length != that.length) false
    else {
      val leftIterator  = self.chunkIterator
      val rightIterator = that.chunkIterator
      var index         = 0
      var equal         = true
      while (equal && leftIterator.hasNextAt(index) && rightIterator.hasNextAt(index)) {
        val a = leftIterator.nextAt(index)
        val b = rightIterator.nextAt(index)
        index += 1
        equal = f(a, b)
      }
      equal
    }

  /**
   * Removes adjacent duplicates, compared with `==`, keeping the first element
   * of each run: `Chunk(1, 1, 2, 2, 1).dedupe` is `Chunk(1, 2, 1)`. A run of
   * `null` elements keeps its first `null`, like any other run.
   */
  def dedupe: Chunk[A] = {
    val builder = ChunkBuilder.make[A]()

    var lastA = null.asInstanceOf[A]

    // `lastA` starts as `null`, so the loop skips the leading `null`s: keep the first one. Starting from `NoValue`
    // instead makes the loop about 25% slower on numbers.
    if (nonEmpty && (head.asInstanceOf[AnyRef] eq null)) builder += lastA

    foreach { a =>
      if (a != lastA) builder += a

      lastA = a
    }

    builder.result()
  }

  /**
   * Returns the element at the specified index as a `Double`. On a chunk backed
   * by an array of `Double` values it reads the array without boxing.
   */
  def double(index: Int)(implicit ev: A <:< Double): Double =
    ev(apply(index))

  /**
   * Drops the first `n` elements of the chunk. Returns the chunk unchanged when
   * `n <= 0`, and an empty chunk when `n` is at least the length.
   */
  override def drop(n: Int): Chunk[A] = {
    val len = self.length

    if (n <= 0) self
    else if (n >= len) Chunk.empty
    else
      self match {
        case Chunk.Slice(c, o, l) => Chunk.Slice(c, o + n, l - n)
        case Chunk.Concat(l, r) =>
          if (n > l.length) r.drop(n - l.length)
          else Chunk.Concat(l.drop(n), r)
        case _ =>
          if (depth >= Chunk.MaxDepthBeforeMaterialize) Chunk.Slice(self.materialize, n, len - n)
          else Chunk.Slice(self, n, len - n)
      }
  }

  /**
   * Drops the last `n` elements of the chunk. Returns the chunk unchanged when
   * `n <= 0`, and an empty chunk when `n` is at least the length.
   */
  override def dropRight(n: Int): Chunk[A] = {
    val len = self.length

    if (n <= 0) self
    else if (n >= len) Chunk.empty
    else
      self match {
        case Chunk.Slice(c, o, l) => Chunk.Slice(c, o, l - n)
        case Chunk.Concat(l, r) =>
          if (n > r.length) l.dropRight(n - r.length)
          else Chunk.Concat(l, r.dropRight(n))
        case _ =>
          if (depth >= Chunk.MaxDepthBeforeMaterialize) Chunk.Slice(self.materialize, 0, len - n)
          else Chunk.Slice(self, 0, len - n)
      }
  }

  /**
   * Drops the elements up to and including the first one that satisfies `f`:
   * `Chunk(1, 2, 3, 4).dropUntil(_ == 2)` is `Chunk(3, 4)`. Returns an empty
   * chunk when no element satisfies `f`.
   */
  def dropUntil(f: A => Boolean): Chunk[A] = {
    val iterator = self.chunkIterator
    var continue = true
    var i        = 0
    while (continue && iterator.hasNextAt(i)) {
      val a = iterator.nextAt(i)
      if (f(a)) continue = false
      i += 1
    }
    drop(i)
  }

  /**
   * Drops the elements up to and including the first one for which the
   * effectful predicate succeeds with `true`. The predicate runs one element at
   * a time from the first, and does not run on the elements after that one.
   * Returns an empty chunk when no element matches, and fails with the first
   * failure of the predicate.
   */
  def dropUntilZIO[R, E](p: A => ZIO[R, E, Boolean])(implicit trace: Trace): ZIO[R, E, Chunk[A]] =
    ZIO.suspendSucceed {
      val iterator = self.chunkIterator

      // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow the
      // stack
      def loop(start: Int): ZIO[R, E, Chunk[A]] = {
        var index                       = start
        var result: ZIO[R, E, Chunk[A]] = null
        while (result eq null)
          if (!iterator.hasNextAt(index)) result = Exit.emptyChunk
          else
            p(iterator.nextAt(index)) match {
              case Exit.Success(false) => index += 1
              case effect =>
                val i = index
                result = effect.flatMap(b => if (b) Exit.succeed(drop(i + 1)) else loop(i + 1))
            }
        result
      }

      loop(0)
    }

  /**
   * Drops the elements at the start of the chunk for as long as the predicate
   * returns `true`.
   */
  override def dropWhile(f: A => Boolean): Chunk[A] = {
    val iterator = self.chunkIterator
    var continue = true
    var i        = 0
    while (continue && iterator.hasNextAt(i)) {
      val a = iterator.nextAt(i)
      if (f(a)) {
        i += 1
      } else {
        continue = false
      }
    }
    drop(i)
  }

  /**
   * Drops the elements at the start of the chunk for as long as the effectful
   * predicate succeeds with `true`. The predicate runs one element at a time
   * from the first, and does not run on the elements after the first `false`.
   * Fails with the first failure of the predicate.
   */
  def dropWhileZIO[R, E](p: A => ZIO[R, E, Boolean])(implicit trace: Trace): ZIO[R, E, Chunk[A]] =
    ZIO.suspendSucceed {
      val iterator = self.chunkIterator

      // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow the
      // stack
      def loop(start: Int): ZIO[R, E, Chunk[A]] = {
        var index                       = start
        var result: ZIO[R, E, Chunk[A]] = null
        while (result eq null)
          if (!iterator.hasNextAt(index)) result = Exit.emptyChunk
          else
            p(iterator.nextAt(index)) match {
              case Exit.Success(true) => index += 1
              case effect =>
                val i = index
                result = effect.flatMap(b => if (b) loop(i + 1) else Exit.succeed(drop(i)))
            }
        result
      }

      loop(0)
    }

  /**
   * Returns `true` when `that` is a `Seq` with the same elements in the same
   * order, compared with `==`, so `Chunk(1, 2) == List(1, 2)` is `true`.
   */
  override def equals(that: Any): Boolean =
    (self eq that.asInstanceOf[AnyRef]) || (that match {
      case that: scala.collection.Seq[_] => self.corresponds(that)(_ == _)
      case _                             => false
    })

  /**
   * Determines whether a predicate is satisfied for at least one element of
   * this chunk.
   */
  override final def exists(f: A => Boolean): Boolean = {
    val iterator = self.chunkIterator
    var index    = 0
    var exists   = false
    while (!exists && iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      exists = f(a)
    }
    exists
  }

  /**
   * Returns the elements of this chunk that satisfy the predicate, in their
   * original order.
   */
  override def filter(f: A => Boolean): Chunk[A] = {
    val iterator = self.chunkIterator
    var index    = 0
    while (iterator.hasNextAt(index) && f(iterator.nextAt(index))) {
      index += 1
    }

    // Not `hasNextAt`: a chunk backed by a `scala.Iterator` has already consumed the rejected element
    val keepsAll = index == length
    if (keepsAll) self
    else {
      val builder = ChunkBuilder.make[A]()
      builder.sizeHint(length - 1) // `f` rejected the element at `index`

      val prefix = self.chunkIterator
      var i      = 0
      while (i < index) {
        builder += prefix.nextAt(i)
        i += 1
      }

      index += 1
      while (iterator.hasNextAt(index)) {
        val a = iterator.nextAt(index)
        index += 1
        if (f(a)) {
          builder += a
        }
      }
      builder.result()
    }
  }

  /**
   * Filters this chunk by the specified effectful predicate, retaining all
   * elements for which the predicate evaluates to true. The predicate runs one
   * element at a time from the first, and the result fails with the first
   * failure.
   */
  final def filterZIO[R, E](f: A => ZIO[R, E, Boolean])(implicit trace: Trace): ZIO[R, E, Chunk[A]] =
    ZIO.filter(self)(f)

  /**
   * Returns the first element that satisfies the predicate, or `None` when no
   * element does.
   */
  override final def find(f: A => Boolean): Option[A] = {
    val iterator          = self.chunkIterator
    var index             = 0
    var result: Option[A] = None
    while (result.isEmpty && iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      if (f(a)) {
        result = Some(a)
      }
    }
    result
  }

  /**
   * Returns the first element that satisfies the effectful predicate, or `None`
   * when no element does. The predicate runs one element at a time from the
   * first, and does not run on the elements after the first match.
   */
  final def findZIO[R, E](f: A => ZIO[R, E, Boolean])(implicit trace: Trace): ZIO[R, E, Option[A]] =
    if (self.isEmpty) ZIO.none
    else
      ZIO.suspendSucceed {
        val iterator = self.chunkIterator

        // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow
        // the stack
        def loop(start: Int): ZIO[R, E, Option[A]] = {
          var index                        = start
          var result: ZIO[R, E, Option[A]] = null
          while (result eq null)
            if (!iterator.hasNextAt(index)) result = Exit.none
            else {
              val a = iterator.nextAt(index)
              index += 1
              f(a) match {
                case Exit.Success(false) => ()
                case effect =>
                  val next = index
                  result = effect.flatMap(if (_) Exit.succeed(Some(a)) else loop(next))
              }
            }
          result
        }

        loop(0)
      }

  /**
   * Returns the element at the specified index as a `Float`. On a chunk backed
   * by an array of `Float` values it reads the array without boxing.
   */
  def float(index: Int)(implicit ev: A <:< Float): Float =
    ev(apply(index))

  /**
   * Folds over the elements in this chunk from the left.
   */
  override def foldLeft[S](s0: S)(f: (S, A) => S): S = {
    val iterator = self.chunkIterator
    var index    = 0
    var s        = s0
    while (iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      s = f(s, a)
    }
    s
  }

  /**
   * Effectfully folds over the elements in this chunk from the left, one
   * element at a time. Fails with the first failure of `f`, without running it
   * on the remaining elements.
   *
   * {{{
   * val total: UIO[Int] =
   *   Chunk(1, 2, 3).foldZIO(0)((sum, n) => ZIO.succeed(sum + n))
   * // succeeds with 6
   * }}}
   */
  final def foldZIO[R, E, S](s: S)(f: (S, A) => ZIO[R, E, S])(implicit trace: Trace): ZIO[R, E, S] =
    ZIO.foldLeft(self)(s)(f)

  /**
   * Folds over the elements in this chunk from the right.
   */
  override def foldRight[S](s0: S)(f: (A, S) => S): S = {
    val iterator = self.reverseIterator
    var s        = s0
    while (iterator.hasNext) {
      val a = iterator.next()
      s = f(a, s)
    }
    s
  }

  /**
   * Folds over the elements in this chunk from the left. Stops the fold early
   * when the condition is not fulfilled: `pred` is checked on the initial state
   * and after each step, and the fold returns the current state as soon as it
   * is `false`.
   */
  final def foldWhile[S](s0: S)(pred: S => Boolean)(f: (S, A) => S): S = {
    val iterator = self.chunkIterator
    var index    = 0
    var s        = s0
    var continue = pred(s)
    while (continue && iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      s = f(s, a)
      continue = pred(s)
    }
    s
  }

  /**
   * Effectfully folds over the elements in this chunk from the left, for as
   * long as `pred` holds for the current state. `pred` is checked before each
   * element; when it is `false`, the fold succeeds with the current state.
   * Fails with the first failure of `f`.
   */
  final def foldWhileZIO[R, E, S](
    z: S
  )(pred: S => Boolean)(f: (S, A) => ZIO[R, E, S])(implicit trace: Trace): ZIO[R, E, S] =
    ZIO.suspendSucceed {
      val iterator = self.chunkIterator

      // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow the
      // stack
      def loop(s0: S, start: Int): ZIO[R, E, S] = {
        var s                    = s0
        var index                = start
        var result: ZIO[R, E, S] = null
        while (result eq null)
          if (iterator.hasNextAt(index) && pred(s)) {
            val effect = f(s, iterator.nextAt(index))
            index += 1
            effect match {
              case Exit.Success(s1) => s = s1
              case _ =>
                val next = index
                result = effect.flatMap(loop(_, next))
            }
          } else result = Exit.succeed(s)
        result
      }

      loop(z, 0)
    }

  /**
   * Determines whether a predicate is satisfied for all elements of this chunk.
   */
  override final def forall(f: A => Boolean): Boolean = {
    val iterator = self.chunkIterator
    var index    = 0
    var exists   = true
    while (exists && iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      exists = f(a)
    }
    exists
  }

  /**
   * Returns a hash code computed from the elements in order. A chunk has the
   * same hash code as a `List` or a `Vector` with the same elements.
   */
  override final def hashCode: Int =
    toArrayOrNull match {
      case null  => Vector.empty[AnyRef].hashCode()
      case array => MurmurHash3.arrayHash(array, MurmurHash3.seqSeed)
    }

  /**
   * Returns the first element of this chunk. Note that this method is partial:
   * it throws an `IndexOutOfBoundsException` if the chunk is empty. Consider
   * using `headOption` to explicitly handle the possibility that the chunk is
   * empty, or iterating over the elements of the chunk in lower level,
   * performance sensitive code unless you really only need the first element of
   * the chunk.
   */
  override def head: A =
    self(0)

  /**
   * Returns the first element of this chunk if it exists.
   */
  override final def headOption: Option[A] =
    if (isEmpty) None else Some(self(0))

  /**
   * Returns the first index for which the given predicate is satisfied after or
   * at some given index, or `-1` when there is none. A negative `from` searches
   * from index `0`.
   */
  override final def indexWhere(f: A => Boolean, from: Int): Int = {
    val iterator = self.chunkIterator
    var i        = 0
    var result   = -1
    while (result < 0 && iterator.hasNextAt(i)) {
      val a = iterator.nextAt(i)
      if (i >= from && f(a)) {
        result = i
      }
      i += 1
    }
    result
  }

  /**
   * Returns the element at the specified index as an `Int`. On a chunk backed
   * by an array of `Int` values it reads the array without boxing.
   */
  def int(index: Int)(implicit ev: A <:< Int): Int =
    ev(apply(index))

  /**
   * Determines if the chunk is empty.
   */
  override final def isEmpty: Boolean =
    length == 0

  /**
   * Returns the last element of this chunk if it exists.
   */
  override final def lastOption: Option[A] =
    if (isEmpty) None else Some(self(self.length - 1))

  /**
   * Returns the element at the specified index as a `Long`. On a chunk backed
   * by an array of `Long` values it reads the array without boxing.
   */
  def long(index: Int)(implicit ev: A <:< Long): Long =
    ev(apply(index))

  /**
   * Statefully maps over the chunk, producing new elements of type `B`. Returns
   * the final state and the new elements.
   */
  final def mapAccum[S1, B](s1: S1)(f1: (S1, A) => (S1, B)): (S1, Chunk[B]) = {
    val iterator = self.chunkIterator
    var index    = 0
    val builder  = ChunkBuilder.make[B]()
    builder.sizeHint(length)
    var s = s1
    while (iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      val tuple = f1(s, a)
      s = tuple._1
      builder += tuple._2
    }
    (s, builder.result())
  }

  /**
   * Statefully and effectfully maps over the elements of this chunk to produce
   * new elements, one element at a time from the first. Succeeds with the final
   * state and the new elements, or fails with the first failure.
   */
  final def mapAccumZIO[R, E, S1, B](
    s1: S1
  )(f1: (S1, A) => ZIO[R, E, (S1, B)])(implicit trace: Trace): ZIO[R, E, (S1, Chunk[B])] =
    ZIO.suspendSucceed {
      val iterator = self.chunkIterator
      val builder  = ChunkBuilder.make[B]()
      builder.sizeHint(length)

      // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow the
      // stack
      def loop(s0: S1, start: Int): ZIO[R, E, (S1, Chunk[B])] = {
        var s                                 = s0
        var index                             = start
        var result: ZIO[R, E, (S1, Chunk[B])] = null
        while (result eq null)
          if (iterator.hasNextAt(index)) {
            val effect = f1(s, iterator.nextAt(index))
            index += 1
            effect match {
              case Exit.Success((s1, b)) =>
                builder += b
                s = s1
              case _ =>
                val next = index
                result = effect.flatMap { case (s1, b) =>
                  builder += b
                  loop(s1, next)
                }
            }
          } else result = Exit.succeed((s, builder.result()))
        result
      }

      loop(s1, 0)
    }

  /**
   * Effectfully maps the elements of this chunk, one element at a time from the
   * first. Fails with the first failure of `f`, without running it on the
   * remaining elements.
   *
   * {{{
   * val doubled: UIO[Chunk[Int]] =
   *   Chunk(1, 2, 3).mapZIO(n => ZIO.succeed(n * 2))
   * // succeeds with Chunk(2, 4, 6)
   * }}}
   */
  final def mapZIO[R, E, B](f: A => ZIO[R, E, B])(implicit trace: Trace): ZIO[R, E, Chunk[B]] =
    ZIO.foreach(self)(f)

  /**
   * Effectfully maps the elements of this chunk purely for the effects, one
   * element at a time from the first. Fails with the first failure of `f`.
   */
  final def mapZIODiscard[R, E](f: A => ZIO[R, E, Any])(implicit trace: Trace): ZIO[R, E, Unit] =
    ZIO.foreachDiscard(self)(f)

  /**
   * Effectfully maps the elements of this chunk in parallel. The results keep
   * the order of the elements. When one effect fails, the others are
   * interrupted and the result fails.
   */
  final def mapZIOPar[R, E, B](f: A => ZIO[R, E, B])(implicit trace: Trace): ZIO[R, E, Chunk[B]] =
    ZIO.foreachPar(self)(f)

  /**
   * Effectfully maps the elements of this chunk in parallel purely for the
   * effects. When one effect fails, the others are interrupted and the result
   * fails.
   */
  final def mapZIOParDiscard[R, E](f: A => ZIO[R, E, Any])(implicit trace: Trace): ZIO[R, E, Unit] =
    ZIO.foreachParDiscard(self)(f)

  /**
   * Materializes a chunk into a chunk backed by an array. This method can
   * improve the performance of bulk operations. A chunk that is already backed
   * by an array is returned as it is, and an empty chunk gives an empty chunk.
   */
  def materialize[A1 >: A]: Chunk[A1] =
    self.toArrayOrNull[A1] match {
      case null  => Chunk.Empty
      case array => Chunk.fromArray(array)
    }

  /**
   * Returns `ifEmpty` when this chunk is empty; otherwise applies `fn` to this
   * chunk as a `NonEmptyChunk`.
   */
  def nonEmptyOrElse[B](ifEmpty: => B)(fn: NonEmptyChunk[A] => B): B =
    if (isEmpty) ifEmpty else fn(NonEmptyChunk.nonEmpty(self))

  /**
   * Partitions the elements of this chunk into two chunks using the specified
   * function.
   */
  override final def partitionMap[B, C](f: A => Either[B, C]): (Chunk[B], Chunk[C]) = {
    val bs = ChunkBuilder.make[B]()
    val cs = ChunkBuilder.make[C]()
    foreach { a =>
      f(a) match {
        case Left(b)  => bs += b
        case Right(c) => cs += c
      }
    }
    (bs.result(), cs.result())
  }

  /**
   * Returns the element at the specified index as a `Short`. On a chunk backed
   * by an array of `Short` values it reads the array without boxing.
   */
  def short(index: Int)(implicit ev: A <:< Short): Short =
    ev(apply(index))

  /**
   * Returns the elements from index `from` (inclusive) to index `until`
   * (exclusive). Both indices are clamped to the bounds of the chunk, so
   * `Chunk(1, 2, 3, 4).slice(-2, 2)` is `Chunk(1, 2)`, and `until <= from`
   * gives an empty chunk.
   */
  override def slice(from: Int, until: Int): Chunk[A] = {
    val start = if (from < 0) 0 else if (from > length) length else from
    val end   = if (until < start) start else if (until > length) length else until
    if (depth > Chunk.MaxDepthBeforeMaterialize) Chunk.Slice(self.materialize, start, end - start)
    else Chunk.Slice(self, start, end - start)
  }

  /**
   * Splits this chunk into the longest prefix whose elements satisfy `f`, and
   * the remaining elements.
   */
  override def span(f: A => Boolean): (Chunk[A], Chunk[A]) =
    splitWhere(!f(_))

  /**
   * Splits this chunk into `n` chunks whose sizes differ by at most one, the
   * longer ones first: `Chunk(1, 2, 3, 4, 5, 6, 7).split(3)` is `Chunk(Chunk(1,
   * 2, 3), Chunk(4, 5), Chunk(6, 7))`. A chunk with fewer than `n` elements
   * gives one chunk per element. `split(0)` throws an `ArithmeticException`. A
   * negative `n` does not split the chunk into `n` parts: `Chunk(1,
   * 2).split(-5)` is `Chunk(Chunk(1), Chunk(2))`, `Chunk(1, 2, 3, 4,
   * 5).split(-2)` is `Chunk(Chunk())` and `Chunk(1, 2, 3, 4, 5).split(-3)` is
   * `Chunk(Chunk(), Chunk())`.
   */
  final def split(n: Int): Chunk[Chunk[A]] = {
    val length    = self.length
    val quotient  = length / n
    val remainder = length % n
    val iterator  = self.chunkIterator
    var index     = 0
    val chunks    = ChunkBuilder.make[Chunk[A]]()
    var i         = 0
    while (i < remainder) {
      val chunk = ChunkBuilder.make[A]()
      var j     = 0
      while (j <= quotient) {
        chunk += iterator.nextAt(index)
        index += 1
        j += 1
      }
      chunks += chunk.result()
      i += 1
    }
    if (quotient > 0) {
      while (i < n) {
        val chunk = ChunkBuilder.make[A]()
        var j     = 0
        while (j < quotient) {
          chunk += iterator.nextAt(index)
          index += 1
          j += 1
        }
        chunks += chunk.result()
        i += 1
      }
    }
    chunks.result()
  }

  /**
   * Returns two splits of this chunk at the specified index: `(take(n),
   * drop(n))`, the first `n` elements and the rest. A negative `n` gives an
   * empty first chunk, and an `n` past the end an empty second chunk.
   */
  override final def splitAt(n: Int): (Chunk[A], Chunk[A]) =
    (take(n), drop(n))

  /**
   * Splits this chunk on the first element that matches this predicate. That
   * element starts the second chunk; when no element matches, the second chunk
   * is empty.
   */
  final def splitWhere(f: A => Boolean): (Chunk[A], Chunk[A]) = {
    val iterator = self.chunkIterator
    var continue = true
    var i        = 0
    while (continue && iterator.hasNextAt(i)) {
      val a = iterator.nextAt(i)
      if (f(a)) {
        continue = false
      } else {
        i += 1
      }
    }
    splitAt(i)
  }

  /**
   * Takes the first `n` elements of the chunk. Returns an empty chunk when `n
   * <= 0`, and the chunk unchanged when `n` is at least the length.
   */
  override def take(n: Int): Chunk[A] =
    if (n <= 0) Chunk.Empty
    else if (n >= length) this
    else
      self match {
        case Chunk.Slice(c, o, _) => Chunk.Slice(c, o, n)
        case Chunk.Concat(l, r) =>
          if (n > l.length) Chunk.Concat(l, r.take(n - l.length))
          else l.take(n)
        case _ =>
          if (depth >= Chunk.MaxDepthBeforeMaterialize) Chunk.Slice(self.materialize, 0, n)
          else Chunk.Slice(self, 0, n)
      }

  /**
   * Takes the last `n` elements of the chunk. Returns an empty chunk when `n <=
   * 0`, and the chunk unchanged when `n` is at least the length.
   */
  override def takeRight(n: Int): Chunk[A] =
    if (n <= 0) Chunk.Empty
    else if (n >= length) this
    else
      self match {
        case Chunk.Slice(c, o, l) => Chunk.Slice(c, o + l - n, n)
        case Chunk.Concat(l, r) =>
          if (n > r.length) Chunk.Concat(l.takeRight(n - r.length), r)
          else r.takeRight(n)
        case _ =>
          if (depth >= Chunk.MaxDepthBeforeMaterialize) Chunk.Slice(self.materialize, length - n, n)
          else Chunk.Slice(self, length - n, n)
      }

  /**
   * Takes all elements so long as the predicate returns true.
   */
  override def takeWhile(f: A => Boolean): Chunk[A] = {
    val iterator = self.chunkIterator
    var continue = true
    var i        = 0
    while (continue && iterator.hasNextAt(i)) {
      val a = iterator.nextAt(i)
      if (!f(a)) {
        continue = false
      } else {
        i += 1
      }
    }
    take(i)
  }

  /**
   * Takes all elements so long as the effectual predicate returns true. The
   * predicate runs one element at a time from the first, and does not run on
   * the elements after the first `false`. Fails with the first failure of the
   * predicate.
   */
  def takeWhileZIO[R, E](p: A => ZIO[R, E, Boolean])(implicit trace: Trace): ZIO[R, E, Chunk[A]] =
    ZIO.suspendSucceed {
      val iterator = self.chunkIterator

      // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow the
      // stack
      def loop(start: Int): ZIO[R, E, Chunk[A]] = {
        var index                       = start
        var result: ZIO[R, E, Chunk[A]] = null
        while (result eq null)
          if (!iterator.hasNextAt(index)) result = Exit.succeed(take(index))
          else
            p(iterator.nextAt(index)) match {
              case Exit.Success(true) => index += 1
              case effect =>
                val i = index
                result = effect.flatMap(b => if (b) loop(i + 1) else Exit.succeed(take(i)))
            }
        result
      }

      loop(0)
    }

  /**
   * Converts the chunk into a new array. A chunk of primitive values gives a
   * primitive array: `Chunk(1, 2).toArray` is an `Array[Int]`.
   */
  override def toArray[A1 >: A: ClassTag]: Array[A1] = {
    val dest = Array.ofDim[A1](self.length)

    try {
      self.toArray(0, dest)
      dest
    } catch {
      case _: ClassCastException | _: ArrayStoreException =>
        val dest = Array.ofDim[AnyRef](self.length).asInstanceOf[Array[A1]]
        self.toArray(0, dest)
        dest
    }
  }

  /**
   * Renders this chunk of bits as a binary string, with `1` for `true` and `0`
   * for `false`.
   */
  final def toBinaryString(implicit ev: A <:< Boolean): String = {
    val bits    = self.asInstanceOf[Chunk[Boolean]]
    val builder = new scala.collection.mutable.StringBuilder
    bits.foreach(bit => if (bit) builder.append("1") else builder.append("0"))
    builder.toString
  }

  /**
   * Returns the elements of this chunk as a `List`.
   */
  override final def toList: List[A] = {
    val listBuilder = List.newBuilder[A]
    fromBuilder(listBuilder)
  }

  /**
   * Returns the elements of this chunk as a `Vector`.
   */
  override final def toVector: Vector[A] = {
    val vectorBuilder = Vector.newBuilder[A]
    fromBuilder(vectorBuilder)
  }

  /**
   * Renders this chunk as `Chunk(` followed by its elements separated by commas
   * without spaces and `)`, for example `Chunk(1,2,3)`.
   */
  override final def toString: String =
    toArrayOrNull match {
      case null  => "Chunk()"
      case array => array.mkString("Chunk(", ",", ")")
    }

  /**
   * Zips this chunk with the specified chunk to produce a new chunk with pairs
   * of elements from each chunk. The returned chunk will have the length of the
   * shorter chunk. Elements are combined with `Zippable`, so tuples are
   * flattened (`Chunk((1, 2)).zip(Chunk(3))` is `Chunk((1, 2, 3))`) and zipping
   * with a chunk of `Unit` keeps the elements of this chunk.
   */
  final def zip[B](that: Chunk[B])(implicit zippable: Zippable[A, B]): Chunk[zippable.Out] =
    zipWith(that)(zippable.zip(_, _))

  /**
   * Zips this chunk with the specified chunk to produce a new chunk with pairs
   * of elements from each chunk, filling in missing values from the shorter
   * chunk with `None`. The returned chunk will have the length of the longer
   * chunk.
   */
  final def zipAll[B](that: Chunk[B]): Chunk[(Option[A], Option[B])] =
    zipAllWith(that)(a => (Some(a), None), b => (None, Some(b)))((a, b) => (Some(a), Some(b)))

  /**
   * Zips this chunk with the specified chunk to produce a new chunk with pairs
   * of elements from each chunk combined using the specified function `both`.
   * If one chunk is shorter than the other uses the specified function `left`
   * or `right` to map the element that does exist to the result type. The
   * returned chunk has the length of the longer chunk.
   */
  final def zipAllWith[B, C](
    that: Chunk[B]
  )(left: A => C, right: B => C)(both: (A, B) => C): Chunk[C] = {
    val length = self.length.max(that.length)
    if (length == 0) Chunk.empty
    else {
      val leftIterator  = self.chunkIterator
      val rightIterator = that.chunkIterator
      var index         = 0
      val builder       = ChunkBuilder.make[C]()
      builder.sizeHint(length)
      while (leftIterator.hasNextAt(index) && rightIterator.hasNextAt(index)) {
        val a = leftIterator.nextAt(index)
        val b = rightIterator.nextAt(index)
        index += 1
        val c = both(a, b)
        builder += c
      }
      while (leftIterator.hasNextAt(index)) {
        val a = leftIterator.nextAt(index)
        index += 1
        val c = left(a)
        builder += c
      }
      while (rightIterator.hasNextAt(index)) {
        val b = rightIterator.nextAt(index)
        index += 1
        val c = right(b)
        builder += c
      }
      builder.result()
    }
  }

  /**
   * Zips this chunk with the specified chunk using the specified combiner. The
   * returned chunk has the length of the shorter chunk.
   */
  final def zipWith[B, C](that: Chunk[B])(f: (A, B) => C): Chunk[C] = {
    val length = self.length.min(that.length)
    if (length == 0) Chunk.empty
    else {
      val leftIterator  = self.chunkIterator
      val rightIterator = that.chunkIterator
      var index         = 0
      val builder       = ChunkBuilder.make[C]()
      builder.sizeHint(length)
      while (leftIterator.hasNextAt(index) && rightIterator.hasNextAt(index)) {
        val a = leftIterator.nextAt(index)
        val b = rightIterator.nextAt(index)
        index += 1
        val c = f(a, b)
        builder += c
      }
      builder.result()
    }
  }

  /**
   * Zips this chunk with the index of every element, starting from the initial
   * index value.
   */
  final def zipWithIndexFrom(indexOffset: Int): Chunk[(A, Int)] = {
    val iterator = self.chunkIterator
    var index    = 0
    val builder  = ChunkBuilder.make[(A, Int)]()
    builder.sizeHint(length)
    var i = indexOffset
    while (iterator.hasNextAt(index)) {
      val a = iterator.nextAt(index)
      index += 1
      builder += ((a, i))
      i += 1
    }
    builder.result()
  }

  // noinspection AccessorLikeMethodIsUnit
  protected[zio] final def toArray[A1 >: A](n: Int, dest: Array[A1]): Unit =
    toArray(0, dest, n, length)

  protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit =
    if (!isEmpty && length > 0) materialize.toArray(srcPos, dest, destPos, length)

  /**
   * Appends an element to the chunk.
   */
  protected def append[A1 >: A](a1: A1): Chunk[A1] = {
    val buffer = Array.ofDim[AnyRef](Chunk.BufferSize)
    buffer(0) = a1.asInstanceOf[AnyRef]
    if (depth >= Chunk.MaxDepthBeforeMaterialize) Chunk.AppendN(self.materialize, buffer, 1, new AtomicInteger(1))
    else Chunk.AppendN(self, buffer, 1, new AtomicInteger(1))
  }

  /**
   * Returns a filtered, mapped subset of the elements of this chunk. A `null`
   * result of `pf` adds nothing to the result.
   */
  protected def collectChunk[B](pf: PartialFunction[A, B]): Chunk[B] =
    if (isEmpty) Chunk.empty else self.materialize.collectChunk(pf)

  protected def concatDepth: Int =
    0

  protected def depth: Int =
    0

  protected def left: Chunk[A] =
    Chunk.empty

  /**
   * Returns a chunk with the elements mapped by the specified function.
   */
  protected def mapChunk[B](f: A => B): Chunk[B] = {
    val iter   = self.chunkIterator
    val newArr = Array.ofDim[AnyRef](self.length).asInstanceOf[Array[B]]
    var i      = 0
    while (iter.hasNextAt(i)) {
      newArr(i) = f(iter.nextAt(i))
      i += 1
    }
    Chunk.fromArray(newArr)
  }

  /**
   * Prepends an element to the chunk.
   */
  protected def prepend[A1 >: A](a1: A1): Chunk[A1] = {
    val buffer = Array.ofDim[AnyRef](Chunk.BufferSize)
    buffer(Chunk.BufferSize - 1) = a1.asInstanceOf[AnyRef]
    if (depth >= Chunk.MaxDepthBeforeMaterialize) Chunk.PrependN(self.materialize, buffer, 1, new AtomicInteger(1))
    else Chunk.PrependN(self, buffer, 1, new AtomicInteger(1))
  }

  protected def right: Chunk[A] =
    Chunk.empty

  /**
   * Returns a chunk with the element at the specified index replaced by `a1`.
   * Throws an `IndexOutOfBoundsException` when the index is out of range.
   */
  protected def update[A1 >: A](index: Int, a1: A1): Chunk[A1] =
    if (index < 0 || index >= length) throw new IndexOutOfBoundsException(s"Update chunk access to $index")
    else {
      val bufferIndices = Array.ofDim[Int](Chunk.UpdateBufferSize)
      val bufferValues  = Array.ofDim[AnyRef](Chunk.UpdateBufferSize)
      bufferIndices(0) = index
      bufferValues(0) = a1.asInstanceOf[AnyRef]
      if (depth >= Chunk.MaxDepthBeforeMaterialize)
        Chunk.Update(self.materialize, bufferIndices, bufferValues, 1, new AtomicInteger(1))
      else Chunk.Update(self, bufferIndices, bufferValues, 1, new AtomicInteger(1))
    }

  private final def fromBuilder[A1 >: A, B[_]](builder: Builder[A1, B[A1]]): B[A1] = {
    val c   = materialize
    var i   = 0
    val len = c.length
    builder.sizeHint(len)
    while (i < len) {
      builder += c(i)
      i += 1
    }
    builder.result()
  }

  /**
   * A helper function that converts the chunk into an array, or returns `null`
   * for the `Empty` chunk.
   */
  private final def toArrayOrNull[A1 >: A]: Array[A1] =
    if (self eq Chunk.Empty) null
    else self.toArray(Chunk.classTagOf(self))
}

/**
 * Creates chunks: from values (`Chunk(1, 2, 3)`), from Scala and Java
 * collections, iterators, arrays and NIO buffers, or by repeating or unfolding
 * a function. It also holds the array-backed chunk types and
 * `Chunk.ChunkIterator`.
 */
object Chunk extends ChunkFactory with ChunkPlatformSpecific {

  /**
   * Returns a chunk from a number of values. `Chunk()` is the empty chunk.
   */
  override def apply[A](as: A*): Chunk[A] =
    if (as.size == 1) single(as.head) else fromIterable(as)

  /*
   * Performs bitwise operations on boolean chunks returning a Chunk.BitChunk
   */
  private def bitwise(
    left: Chunk[Boolean],
    right: Chunk[Boolean],
    op: (Boolean, Boolean) => Boolean
  ): Chunk.BitChunkByte = {
    val bits      = left.length min right.length
    val fullBytes = bits >> 3
    val remBits   = bits & 7
    val arr = Array.ofDim[Byte](
      if (remBits == 0) fullBytes else fullBytes + 1
    )
    var i    = 0
    var mask = 128
    while (i < fullBytes) {
      var byte = 0
      mask = 128
      (0 until 8).foreach { k =>
        byte = byte | (if (op(left(i * 8 + k), right(i * 8 + k))) mask else 0)
        mask >>= 1
      }
      arr(i) = byte.toByte
      i += 1
    }
    if (remBits != 0) {
      val offset = fullBytes * 8
      var byte   = 0
      mask = 128
      (0 until remBits).foreach { k =>
        byte = byte | (if (op(left(offset + k), right(offset + k))) mask else 0)
        mask >>= 1
      }
      arr(fullBytes) = byte.toByte
    }
    Chunk.BitChunkByte(Chunk.fromArray(arr), 0, bits)
  }

  /**
   * Returns the empty chunk.
   */
  override def empty[A]: Chunk[A] =
    Empty

  /**
   * Returns a chunk backed by an array. The array is not copied, so later
   * writes to it change the chunk.
   *
   * '''WARNING''': The array must not be mutated after creating the chunk. If
   * you're unsure whether the array will be mutated, prefer
   * `Chunk.fromIterable`, or `Chunk.from` on Scala 2.13 and 3, which create a
   * copy of the provided array.
   */
  def fromArray[A](array: Array[A]): Chunk[A] =
    (if (array.isEmpty) Empty
     else
       (array.asInstanceOf[AnyRef]: @unchecked) match {
         case x: Array[AnyRef]  => AnyRefArray(x, 0, array.length)
         case x: Array[Int]     => IntArray(x, 0, array.length)
         case x: Array[Double]  => DoubleArray(x, 0, array.length)
         case x: Array[Long]    => LongArray(x, 0, array.length)
         case x: Array[Float]   => FloatArray(x, 0, array.length)
         case x: Array[Char]    => CharArray(x, 0, array.length)
         case x: Array[Byte]    => ByteArray(x, 0, array.length)
         case x: Array[Short]   => ShortArray(x, 0, array.length)
         case x: Array[Boolean] => BooleanArray(x, 0, array.length)
       }).asInstanceOf[Chunk[A]]

  /**
   * Returns a chunk with a copy of the remaining bytes of a
   * [[java.nio.ByteBuffer]], from its position to its limit. The position of
   * the buffer is left unchanged.
   */
  def fromByteBuffer(buffer: ByteBuffer): Chunk[Byte] = {
    val dest = Array.ofDim[Byte](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with a copy of the remaining chars of a
   * [[java.nio.CharBuffer]], from its position to its limit. The position of
   * the buffer is left unchanged.
   */
  def fromCharBuffer(buffer: CharBuffer): Chunk[Char] = {
    val dest = Array.ofDim[Char](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with a copy of the remaining doubles of a
   * [[java.nio.DoubleBuffer]], from its position to its limit. The position of
   * the buffer is left unchanged.
   */
  def fromDoubleBuffer(buffer: DoubleBuffer): Chunk[Double] = {
    val dest = Array.ofDim[Double](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with a copy of the remaining floats of a
   * [[java.nio.FloatBuffer]], from its position to its limit. The position of
   * the buffer is left unchanged.
   */
  def fromFloatBuffer(buffer: FloatBuffer): Chunk[Float] = {
    val dest = Array.ofDim[Float](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with a copy of the remaining ints of a
   * [[java.nio.IntBuffer]], from its position to its limit. The position of the
   * buffer is left unchanged.
   */
  def fromIntBuffer(buffer: IntBuffer): Chunk[Int] = {
    val dest = Array.ofDim[Int](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with a copy of the remaining longs of a
   * [[java.nio.LongBuffer]], from its position to its limit. The position of
   * the buffer is left unchanged.
   */
  def fromLongBuffer(buffer: LongBuffer): Chunk[Long] = {
    val dest = Array.ofDim[Long](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with a copy of the remaining shorts of a
   * [[java.nio.ShortBuffer]], from its position to its limit. The position of
   * the buffer is left unchanged.
   */
  def fromShortBuffer(buffer: ShortBuffer): Chunk[Short] = {
    val dest = Array.ofDim[Short](buffer.remaining())
    val pos  = buffer.position()
    buffer.get(dest)
    buffer.position(pos)
    Chunk.fromArray(dest)
  }

  /**
   * Returns a chunk with the elements of an iterable. A `Chunk` is returned as
   * it is and a `Vector` is wrapped without copying; other collections,
   * including arrays, are copied, so later writes to a mutable source do not
   * change the chunk.
   */
  def fromIterable[A](it: Iterable[A]): Chunk[A] =
    it match {
      case chunk: Chunk[A]              => chunk
      case iterable if iterable.isEmpty => Empty
      case vector: Vector[A]            => VectorChunk(vector)
      case arrSeq: mutable.ArraySeq[A]  => fromArraySeq(arrSeq)
      case iterable =>
        val builder = ChunkBuilder.make[A]()
        builder.sizeHint(iterable)
        builder ++= iterable
        builder.result()
    }

  /**
   * Creates a chunk from an iterator.
   */
  def fromIterator[A](iterator: Iterator[A]): Chunk[A] =
    if (iterator.hasNext) {
      val builder = ChunkBuilder.make[A]()
      builder ++= iterator
      builder.result()
    } else Empty

  /**
   * Returns a chunk with a copy of the elements of a Java iterable, in
   * iteration order.
   */
  def fromJavaIterable[A](iterable: java.lang.Iterable[A]): Chunk[A] = {
    val builder = ChunkBuilder.make[A]()
    if (iterable.isInstanceOf[java.util.Collection[_]]) {
      builder.sizeHint(iterable.asInstanceOf[java.util.Collection[_]].size())
    }
    val iterator = iterable.iterator()
    while (iterator.hasNext()) {
      builder += iterator.next()
    }
    builder.result()
  }

  /**
   * Creates a chunk from a Java iterator.
   */
  def fromJavaIterator[A](iterator: java.util.Iterator[A]): Chunk[A] = {
    val builder = ChunkBuilder.make[A]()
    while (iterator.hasNext()) {
      val a = iterator.next()
      builder += a
    }
    builder.result()
  }

  /**
   * Returns a chunk of `n` elements, evaluating `elem` once for each element.
   * Returns an empty chunk when `n <= 0`.
   */
  override def fill[A](n: Int)(elem: => A): Chunk[A] =
    if (n <= 0) Chunk.empty
    else {
      val builder = ChunkBuilder.make[A]()
      builder.sizeHint(n)

      var i = 0
      while (i < n) {
        builder += elem
        i += 1
      }
      builder.result()
    }

  /**
   * Returns a chunk of `len` elements: `start`, `f(start)`, `f(f(start))` and
   * so on. Returns an empty chunk when `len <= 0`.
   */
  override def iterate[A](start: A, len: Int)(f: A => A): Chunk[A] =
    if (len <= 0) Chunk.empty
    else {
      val builder = ChunkBuilder.make[A]()
      builder.sizeHint(len)

      var i = 0
      var a = start
      while (i < len) {
        builder += a
        a = f(a)
        i += 1
      }
      builder.result()
    }

  /**
   * Returns a new, empty `ChunkBuilder` that builds a chunk element by element.
   */
  def newBuilder[A]: ChunkBuilder[A] =
    ChunkBuilder.make()

  /**
   * Returns a chunk with the single element `a`, which is evaluated before the
   * call.
   */
  def single[A](a: A): Chunk[A] =
    Singleton(a)

  /**
   * Alias for [[Chunk.single]].
   */
  def succeed[A](a: A): Chunk[A] =
    single(a)

  /**
   * Constructs a `Chunk` by repeatedly applying the function `f` as long as it
   * returns `Some`.
   */
  def unfold[S, A](s: S)(f: S => Option[(A, S)]): Chunk[A] = {

    @tailrec
    def go(s: S, builder: ChunkBuilder[A]): Chunk[A] =
      f(s) match {
        case Some((a, s)) => go(s, builder += a)
        case None         => builder.result()
      }

    go(s, ChunkBuilder.make[A]())
  }

  /**
   * Constructs a `Chunk` by repeatedly applying the effectual function `f` as
   * long as it returns `Some`. Fails with the first failure of `f`.
   */
  def unfoldZIO[R, E, A, S](
    s: S
  )(f: S => ZIO[R, E, Option[(A, S)]])(implicit trace: Trace): ZIO[R, E, Chunk[A]] =
    ZIO.suspendSucceed {
      val builder = ChunkBuilder.make[A]()

      // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them cannot overflow the
      // stack
      def loop(s0: S): ZIO[R, E, Chunk[A]] = {
        var s                           = s0
        var result: ZIO[R, E, Chunk[A]] = null
        while (result eq null)
          f(s) match {
            case Exit.Success(Some((a, s1))) =>
              builder += a
              s = s1
            case effect =>
              result = effect.flatMap {
                case Some((a, s1)) =>
                  builder += a
                  loop(s1)
                case None => Exit.succeed(builder.result())
              }
          }
        result
      }

      loop(s)
    }

  /**
   * A chunk with the single element `()`.
   */
  val unit: Chunk[Unit] = single(())

  /**
   * Returns the `ClassTag` for the element type of the chunk.
   */
  private[zio] def classTagOf[A](chunk: Chunk[A]): ClassTag[A] =
    chunk match {
      case x: AppendN[_]            => x.classTag.asInstanceOf[ClassTag[A]]
      case x: Arr[_]                => x.classTag.asInstanceOf[ClassTag[A]]
      case x: Concat[_]             => x.classTag.asInstanceOf[ClassTag[A]]
      case _: Empty.type            => classTag[java.lang.Object].asInstanceOf[ClassTag[A]]
      case x: PrependN[_]           => x.classTag.asInstanceOf[ClassTag[A]]
      case x: Singleton[_]          => x.classTag.asInstanceOf[ClassTag[A]]
      case x: Slice[_]              => x.classTag.asInstanceOf[ClassTag[A]]
      case x: Update[_]             => x.classTag.asInstanceOf[ClassTag[A]]
      case x: VectorChunk[_]        => x.classTag.asInstanceOf[ClassTag[A]]
      case x: ChunkPackedBoolean[_] => x.classTag.asInstanceOf[ClassTag[A]]
      case _: BitChunk[_]           => ClassTag.Boolean.asInstanceOf[ClassTag[A]]
    }

  /**
   * Returns the class tag of an array for elements of `classTag`, followed by
   * the ones of the chunk. An array of primitives is kept when it can, because
   * boxing its elements is slow. An element of another class then throws when
   * it's copied into the array.
   */
  private[zio] def commonClassTag[A](classTag: ClassTag[A], chunk: Chunk[A]): ClassTag[A] = {
    val chunkClassTag = classTagOf(chunk)

    if (classTag == chunkClassTag) classTag
    // A `null` copied into an `Array[Int]` becomes `0` without any exception. On Scala.js, an element of another class
    // doesn't throw either.
    else if (
      classTag.runtimeClass.isPrimitive && !Platform.isJS &&
      (chunkClassTag.runtimeClass.isPrimitive || !holdsNull(chunk))
    ) classTag
    else ClassTag.AnyRef.asInstanceOf[ClassTag[A]]
  }

  private def holdsNull(chunk: Chunk[Any]): Boolean = {
    val iterator = chunk.chunkIterator
    var index    = 0
    var found    = false
    while (!found && iterator.hasNextAt(index)) {
      found = iterator.nextAt(index) == null
      index += 1
    }
    found
  }

  /**
   * Evidence that a chunk of `T` can be converted to text, used by
   * `Chunk#asString` and `Chunk#asBase64String`. Instances exist for `Byte`,
   * `Char` and `String`.
   */
  sealed trait IsText[-T] {

    /**
     * Converts a chunk of `T` to a string.
     */
    def convert(chunk: Chunk[T]): String
  }

  /**
   * The `IsText` instances for `Byte`, `Char` and `String`.
   */
  object IsText {

    /**
     * Decodes a chunk of bytes with the platform's default charset.
     */
    implicit val byteIsText: IsText[Byte] =
      new IsText[Byte] {
        def convert(chunk: Chunk[Byte]): String =
          chunk match {
            case ByteArray(array, offset, length)            => new String(array, offset, length)
            case Slice(ByteArray(array, offset, _), from, l) => new String(array, offset + from, l)
            case _                                           => new String(chunk.toArray)
          }
      }

    /**
     * Returns the string made of the chars of the chunk.
     */
    implicit val charIsText: IsText[Char] =
      new IsText[Char] {
        def convert(chunk: Chunk[Char]): String =
          chunk match {
            case CharArray(array, offset, length)            => new String(array, offset, length)
            case Slice(CharArray(array, offset, _), from, l) => new String(array, offset + from, l)
            case _                                           => new String(chunk.toArray)
          }
      }

    /**
     * Concatenates the strings of the chunk.
     */
    implicit val strIsText: IsText[String] =
      new IsText[String] { def convert(chunk: Chunk[String]): String = chunk.toArray.mkString }
  }

  /**
   * The maximum number of elements in the buffer for fast append.
   */
  private val BufferSize: Int =
    64

  /**
   * The maximum depth of elements in the chunk before it is materialized.
   */
  private val MaxDepthBeforeMaterialize: Int =
    128

  /**
   * The maximum number of elements in the buffer for fast update.
   */
  private val UpdateBufferSize: Int =
    256

  private final case class AppendN[A](start: Chunk[A], buffer: Array[AnyRef], bufferUsed: Int, chain: AtomicInteger)
      extends Chunk[A] { self =>

    def chunkIterator: ChunkIterator[A] =
      start.chunkIterator ++ ChunkIterator.fromArray(buffer.asInstanceOf[Array[A]]).sliceIterator(0, bufferUsed)

    implicit val classTag: ClassTag[A] = classTagOf(start)

    override val depth: Int =
      start.depth + 1

    val length: Int =
      start.length + bufferUsed

    override protected def append[A1 >: A](a1: A1): Chunk[A1] =
      if (bufferUsed < buffer.length && chain.compareAndSet(bufferUsed, bufferUsed + 1)) {
        buffer(bufferUsed) = a1.asInstanceOf[AnyRef]
        AppendN(start, buffer, bufferUsed + 1, chain)
      } else {
        val buffer = Array.ofDim[AnyRef](BufferSize)
        buffer(0) = a1.asInstanceOf[AnyRef]
        val chunk = Chunk.fromArray(self.buffer.asInstanceOf[Array[A1]]).take(bufferUsed)
        AppendN(start ++ chunk, buffer, 1, new AtomicInteger(1))
      }

    def apply(n: Int): A =
      if (n < 0 || n >= length) throw new IndexOutOfBoundsException(s"Append chunk access to $n")
      else if (n < start.length) start(n)
      else buffer(n - start.length).asInstanceOf[A]

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit = {
      val n = math.max(math.min(math.min(length, start.length - srcPos), dest.length - destPos), 0)
      if (n > 0) start.toArray(math.min(start.length, srcPos), dest, destPos, n)

      val n2 = length - n
      if (n2 > 0) Array.copy(buffer, math.max(srcPos - start.length, 0), dest, destPos + n, n2)
    }
  }

  private final case class PrependN[A](end: Chunk[A], buffer: Array[AnyRef], bufferUsed: Int, chain: AtomicInteger)
      extends Chunk[A] { self =>

    def chunkIterator: ChunkIterator[A] =
      ChunkIterator
        .fromArray(buffer.asInstanceOf[Array[A]])
        .sliceIterator(BufferSize - bufferUsed, bufferUsed) ++ end.chunkIterator

    implicit val classTag: ClassTag[A] = classTagOf(end)

    override val depth: Int =
      end.depth + 1

    val length: Int =
      end.length + bufferUsed

    override protected def prepend[A1 >: A](a1: A1): Chunk[A1] =
      if (bufferUsed < buffer.length && chain.compareAndSet(bufferUsed, bufferUsed + 1)) {
        buffer(BufferSize - bufferUsed - 1) = a1.asInstanceOf[AnyRef]
        PrependN(end, buffer, bufferUsed + 1, chain)
      } else {
        val buffer = Array.ofDim[AnyRef](BufferSize)
        buffer(BufferSize - 1) = a1.asInstanceOf[AnyRef]
        val chunk = Chunk.fromArray(self.buffer.asInstanceOf[Array[A1]]).takeRight(bufferUsed)
        PrependN(chunk ++ end, buffer, 1, new AtomicInteger(1))
      }

    def apply(n: Int): A =
      if (n < 0 || n >= length) throw new IndexOutOfBoundsException(s"Prepend chunk access to $n")
      else if (n < bufferUsed) buffer(BufferSize - bufferUsed + n).asInstanceOf[A]
      else end(n - bufferUsed)

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit = {
      val n = math.max(math.min(math.min(length, bufferUsed - srcPos), dest.length - destPos), 0)
      if (n > 0) Array.copy(buffer, math.min(BufferSize, BufferSize - bufferUsed + srcPos), dest, destPos, n)

      val n2 = length - n
      if (n2 > 0) end.toArray(math.max(srcPos - bufferUsed, 0), dest, destPos + n, n2)
    }
  }

  private final case class Update[A](
    chunk: Chunk[A],
    bufferIndices: Array[Int],
    bufferValues: Array[AnyRef],
    used: Int,
    chain: AtomicInteger
  ) extends Chunk[A] { self =>

    def chunkIterator: ChunkIterator[A] =
      ChunkIterator.fromArray(self.toArray)

    implicit val classTag: ClassTag[A] = Chunk.classTagOf(chunk)

    override val depth: Int =
      chunk.depth + 1

    def length: Int = chunk.length

    def apply(i: Int): A = {
      var j = used - 1
      var a = NoValue.asInstanceOf[A]
      while (j >= 0) {
        if (bufferIndices(j) == i) {
          a = bufferValues(j).asInstanceOf[A]
          j = -1
        } else {
          j -= 1
        }
      }
      val isUpdated = a.asInstanceOf[AnyRef] ne NoValue
      if (isUpdated) a else chunk(i)
    }

    override protected def update[A1 >: A](i: Int, a: A1): Chunk[A1] =
      if (i < 0 || i >= length) throw new IndexOutOfBoundsException(s"Update chunk access to $i")
      else if (used < UpdateBufferSize && chain.compareAndSet(used, used + 1)) {
        bufferIndices(used) = i
        bufferValues(used) = a.asInstanceOf[AnyRef]
        Update(chunk, bufferIndices, bufferValues, used + 1, chain)
      } else {
        val bufferIndices = Array.ofDim[Int](UpdateBufferSize)
        val bufferValues  = Array.ofDim[AnyRef](UpdateBufferSize)
        bufferIndices(0) = i
        bufferValues(0) = a.asInstanceOf[AnyRef]
        val array = self.asInstanceOf[Chunk[AnyRef]].toArray
        Update(Chunk.fromArray(array.asInstanceOf[Array[A1]]), bufferIndices, bufferValues, 1, new AtomicInteger(1))
      }

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit =
      if (length > 0) {
        chunk.toArray(srcPos, dest, destPos, length)
        var i = 0
        while (i < used) {
          val index = bufferIndices(i)
          val value = self.bufferValues(i)
          if (index >= srcPos && index < srcPos + length)
            dest(index - srcPos + destPos) = value.asInstanceOf[A1]
          i += 1
        }
      }
  }

  private[zio] sealed abstract class Arr[A] extends Chunk[A] with Serializable { self =>

    val array: Array[A]

    /**
     * The index in `array` of the first element of this chunk.
     */
    def offset: Int

    /**
     * The `ClassTag` of the elements of `array`, from its component type. Every
     * array chunk overrides it: the arrays of primitives with a constant, which
     * needs no field, and `AnyRefArray` with a `val`. It is concrete here,
     * rather than abstract, to keep `Arr` binary compatible.
     */
    implicit def classTag: ClassTag[A] =
      ClassTag(array.getClass.getComponentType)

    override def collectZIO[R, E, B](
      pf: PartialFunction[A, ZIO[R, E, B]]
    )(implicit trace: Trace): ZIO[R, E, Chunk[B]] = ZIO.suspendSucceed {
      val builder = ChunkBuilder.make[B]()
      builder.sizeHint(length)

      val orElse = (_: A) => ZIO.succeed(null.asInstanceOf[B])

      def loop(index: Int): ZIO[R, E, Chunk[B]] =
        if (index < length) {
          val a = self(index)
          pf.applyOrElse(a, orElse).flatMap { b =>
            if (b != null) builder += b
            loop(index + 1)
          }
        } else ZIO.succeed(builder.result())

      loop(0)
    }

    override def collectWhile[B](pf: PartialFunction[A, B]): Chunk[B] = {
      val self    = array
      val start   = offset
      val len     = length
      val builder = ChunkBuilder.make[B]()
      builder.sizeHint(len)

      var i    = 0
      var done = false
      while (!done && i < len) {
        val b = pf.applyOrElse(self(start + i), (_: A) => null.asInstanceOf[B])

        if (b != null) {
          builder += b
        } else {
          done = true
        }

        i += 1
      }

      builder.result()
    }

    override def collectWhileZIO[R, E, B](
      pf: PartialFunction[A, ZIO[R, E, B]]
    )(implicit trace: Trace): ZIO[R, E, Chunk[B]] =
      ZIO.suspendSucceed {
        val builder = ChunkBuilder.make[B]()
        builder.sizeHint(length)

        val orElse = (_: A) => ZIO.succeed(null.asInstanceOf[B])

        def loop(index: Int): ZIO[R, E, Chunk[B]] =
          if (index < length) {
            val a = self(index)
            pf.applyOrElse(a, orElse).flatMap { b =>
              if (b != null) {
                builder += b
                loop(index + 1)
              } else {
                ZIO.succeed(builder.result())
              }
            }
          } else ZIO.succeed(builder.result())

        loop(0)
      }

    override def dropWhile(f: A => Boolean): Chunk[A] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      drop(i)
    }

    override def filter(f: A => Boolean): Chunk[A] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = ChunkBuilder.make[A]()
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder += self(j)
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder += elem
          }

          i += 1
        }

        builder.result()
      }
    }

    override def foldLeft[S](s0: S)(f: (S, A) => S): S = {
      val len = self.length
      var s   = s0

      var i = 0
      while (i < len) {
        s = f(s, self(i))
        i += 1
      }

      s
    }

    override def foldRight[S](s0: S)(f: (A, S) => S): S = {
      val self  = array
      val start = offset
      val len   = length
      var s     = s0

      var i = len - 1
      while (i >= 0) {
        s = f(self(start + i), s)
        i -= 1
      }

      s
    }

    override def foreach[B](f: A => B): Unit =
      if (coversArray) array.foreach(f)
      else {
        val self = array
        val end  = offset + length
        var i    = offset
        while (i < end) {
          f(self(i))
          i += 1
        }
      }

    override def iterator: Iterator[A] =
      if (coversArray) array.iterator
      else array.iterator.slice(offset, offset + length)

    override def materialize[A1 >: A]: Chunk[A1] =
      self

    /**
     * Takes all elements so long as the predicate returns true.
     */
    override def takeWhile(f: A => Boolean): Chunk[A] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit =
      if (length > 0) Array.copy(array, offset + srcPos, dest, destPos, length)

    override protected def collectChunk[B](pf: PartialFunction[A, B]): Chunk[B] = {
      val len     = self.length
      val builder = ChunkBuilder.make[B]()
      builder.sizeHint(len)

      var i = 0
      while (i < len) {
        val b = pf.applyOrElse(self(i), (_: A) => null.asInstanceOf[B])
        if (b != null) {
          builder += b
        }

        i += 1
      }
      builder.result()
    }

    override protected def mapChunk[B](f: A => B): Chunk[B] = {
      implicit val ct: ClassTag[B] = ClassTag.AnyRef.asInstanceOf[ClassTag[B]]
      val elements                 = if (coversArray) array else array.slice(offset, offset + length)
      Chunk.fromArray(elements.map(f))
    }

    /**
     * Whether this chunk holds every element of `array`.
     */
    private def coversArray: Boolean =
      offset == 0 && length == array.length
  }

  private final case class Concat[A](override protected val left: Chunk[A], override protected val right: Chunk[A])
      extends Chunk[A] {
    self =>

    def chunkIterator: ChunkIterator[A] =
      left.chunkIterator ++ right.chunkIterator

    implicit val classTag: ClassTag[A] = {
      val lct = classTagOf(left)
      val rct = classTagOf(right)

      if (left eq Empty) lct
      else if (right eq Empty) rct
      else if (lct == rct) lct
      else ClassTag.AnyRef.asInstanceOf[ClassTag[A]]
    }

    override val concatDepth: Int =
      1 + math.max(left.concatDepth, right.concatDepth)

    override val depth: Int =
      1 + math.max(left.depth, right.depth)

    override val length: Int =
      left.length + right.length

    override def apply(n: Int): A =
      if (n < left.length) left(n) else right(n - left.length)

    override def foreach[B](f: A => B): Unit = {
      left.foreach(f)
      right.foreach(f)
    }

    override def iterator: Iterator[A] =
      left.iterator ++ right.iterator

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit = {
      val n = math.max(math.min(math.min(length, left.length - srcPos), dest.length - destPos), 0)
      if (n > 0) left.toArray(math.min(left.length, srcPos), dest, destPos, n)

      val n2 = length - n
      if (n2 > 0) right.toArray(math.max(srcPos - left.length, 0), dest, destPos + n, n2)
    }
  }

  private final case class Singleton[A](a: A) extends Chunk[A] with ChunkIterator[A] { self =>

    implicit val classTag: ClassTag[A] =
      Tags.fromValue(a)

    override def length = 1

    override def apply(n: Int): A =
      if (n == 0) a
      else throw new ArrayIndexOutOfBoundsException(s"Singleton chunk access to $n")

    override def foreach[B](f: A => B): Unit = {
      val _ = f(a)
    }

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit =
      if (length > 0) dest(destPos) = a

    override def chunkIterator: ChunkIterator[A] =
      self

    override def hasNextAt(index: Int): Boolean =
      index == 0

    override def nextAt(index: Int): A =
      if (index == 0) a
      else throw new ArrayIndexOutOfBoundsException(s"Singleton chunk access to $index")

    override def sliceIterator(offset: Int, length: Int): ChunkIterator[A] =
      if (offset <= 0 && length >= 1) self
      else ChunkIterator.empty
  }

  private final case class Slice[A](private val chunk: Chunk[A], offset: Int, l: Int) extends Chunk[A] {

    def chunkIterator: ChunkIterator[A] =
      chunk.chunkIterator.sliceIterator(offset, l)

    implicit val classTag: ClassTag[A] =
      classTagOf(chunk)

    override val depth: Int =
      chunk.depth + 1

    override def length: Int = l

    override def apply(n: Int): A =
      chunk.apply(offset + n)

    override def foreach[B](f: A => B): Unit = {
      var i = 0
      while (i < length) {
        f(apply(i))
        i += 1
      }
    }

    override def iterator: Iterator[A] =
      chunk.iterator.slice(offset, offset + l)

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit = {
      val n = math.min(length, l - srcPos)
      if (n > 0) chunk.toArray(srcPos + offset, dest, destPos, n)
    }
  }

  private final case class VectorChunk[A](private val vector: Vector[A]) extends Chunk[A] {

    def chunkIterator: ChunkIterator[A] =
      ChunkIterator.fromVector(vector)

    implicit val classTag: ClassTag[A] =
      Tags.fromValue(vector(0))

    override def length: Int = vector.length

    override def apply(n: Int): A =
      vector(n)

    override def foreach[B](f: A => B): Unit =
      vector.foreach(f)

    override protected[zio] def toArray[A1 >: A](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit =
      if (length > 0) vector.drop(srcPos).copyToArray(dest, destPos, length)
  }

  /**
   * Bit operations on a primitive type `T` (`Byte`, `Int` or `Long`), used to
   * pack chunks of booleans.
   */
  private[zio] trait BitOps[T] extends Serializable {

    /** The value with no bit set. */
    def zero: T

    /** The value `1`. */
    def one: T

    /**
     * Reverses the order of the bits of `a`. The `Byte` instance throws an
     * `UnsupportedOperationException`.
     */
    def reverse(a: T): T

    /** Shifts `x` left by `n` bits. */
    def <<(x: T, n: Int): T

    /** Shifts `x` right by `n` bits, keeping the sign bit. */
    def >>(x: T, n: Int): T

    /** Returns the bitwise OR of `x` and `y`. */
    def |(x: T, y: T): T

    /** Returns the bitwise AND of `x` and `y`. */
    def &(x: T, y: T): T

    /** Returns the bitwise XOR (exclusive or) of `x` and `y`. */
    def ^(x: T, y: T): T

    /** Returns the bitwise NOT of `x`. */
    def invert(x: T): T

    /** The `ClassTag` of `T`. */
    def classTag: ClassTag[T]
  }

  private[zio] object BitOps {
    def apply[T](implicit ops: BitOps[T]): BitOps[T] = ops
    implicit val ByteOps: BitOps[Byte] = new BitOps[Byte] {
      def zero: Byte                = 0
      def one: Byte                 = 1
      def reverse(a: Byte): Byte    = throw new UnsupportedOperationException
      def <<(x: Byte, n: Int): Byte = (x << n).toByte
      def >>(x: Byte, n: Int): Byte = (x >> n).toByte
      def |(x: Byte, y: Byte): Byte = (x | y).toByte
      def &(x: Byte, y: Byte): Byte = (x & y).toByte
      def ^(x: Byte, y: Byte): Byte = (x ^ y).toByte
      def invert(x: Byte): Byte     = (~x).toByte
      def classTag: ClassTag[Byte]  = ClassTag.Byte
    }
    implicit val IntOps: BitOps[Int] = new BitOps[Int] {
      def zero: Int               = 0
      def one: Int                = 1
      def reverse(a: Int): Int    = Integer.reverse(a)
      def <<(x: Int, n: Int): Int = x << n
      def >>(x: Int, n: Int): Int = x >> n
      def |(x: Int, y: Int): Int  = x | y
      def &(x: Int, y: Int): Int  = x & y
      def ^(x: Int, y: Int): Int  = x ^ y
      def invert(x: Int): Int     = ~x
      def classTag: ClassTag[Int] = ClassTag.Int
    }
    implicit val LongOps: BitOps[Long] = new BitOps[Long] {
      def zero: Long                = 0L
      def one: Long                 = 1L
      def reverse(a: Long): Long    = java.lang.Long.reverse(a)
      def <<(x: Long, n: Int): Long = x << n
      def >>(x: Long, n: Int): Long = x >> n
      def |(x: Long, y: Long): Long = x | y
      def &(x: Long, y: Long): Long = x & y
      def ^(x: Long, y: Long): Long = x ^ y
      def invert(x: Long): Long     = ~x
      def classTag: ClassTag[Long]  = ClassTag.Long
    }
  }

  private[zio] sealed abstract class BitChunk[T](
    chunk: Chunk[T],
    val bits: Int
  ) extends Chunk[Boolean]
      with ChunkIterator[Boolean] {
    self =>

    protected val minBitIndex: Int
    protected val maxBitIndex: Int

    protected val bitsLog2: Int = (log(bits.toDouble) / log(2d)).toInt

    val length: Int =
      maxBitIndex - minBitIndex

    protected def elementAt(n: Int): T

    protected def newBitChunk(chunk: Chunk[T], min: Int, max: Int): BitChunk[T]

    // The elements that hold the bits, when both indexes are on an element
    // boundary. An unsliced chunk is returned as it is, without using
    // maxBitIndex as a position: it overflows when there are 2^31 bits or more.
    protected def wholeElements: Chunk[T] =
      if (minBitIndex == 0 && maxBitIndex == chunk.length << bitsLog2) chunk
      else chunk.take(maxBitIndex >> bitsLog2).drop(minBitIndex >> bitsLog2)

    override def drop(n: Int): Chunk[Boolean] = {
      val index  = minBitIndex + ((n max 0) min length)
      val toDrop = index >> bitsLog2
      val min    = index & bits - 1
      val max    = maxBitIndex - index + min
      newBitChunk(chunk.drop(toDrop), min, max)
    }

    override def take(n: Int): Chunk[Boolean] = {
      val index  = minBitIndex + ((n max 0) min length)
      val toTake = (index + bits - 1) >> bitsLog2
      newBitChunk(chunk.take(toTake), minBitIndex, index)
    }

    // Iterates over bits in 3 phases:
    // 1. Prefix bits: individual bits before the first full element
    // 2. Full elements: process entire bytes/ints/longs efficiently via foreachElement
    // 3. Suffix bits: individual bits after the last full element
    override def foreach[A](f: Boolean => A): Unit = {
      val minElementIndex = (minBitIndex + bits - 1) >> bitsLog2 // first full element index
      val maxElementIndex = maxBitIndex >> bitsLog2              // last full element index (exclusive)
      val minFullBitIndex = (minElementIndex << bitsLog2) min maxBitIndex
      val maxFullBitIndex = (maxElementIndex << bitsLog2) max minFullBitIndex
      val prefixBits      = minFullBitIndex - minBitIndex        // count of leading bits before first full element
      val suffixBitsStart = maxFullBitIndex - minBitIndex        // 0-based index where trailing bits start

      // Phase 1: prefix bits (before first full element)
      var i = 0
      while (i < prefixBits) {
        f(self.apply(i))
        i += 1
      }

      // Phase 2: full elements (processed efficiently without bit extraction)
      i = minElementIndex
      while (i < maxElementIndex) {
        foreachElement(f, elementAt(i))
        i += 1
      }

      // Phase 3: suffix bits (after last full element)
      i = suffixBitsStart
      while (i < length) {
        f(self.apply(i))
        i += 1
      }
    }

    protected def foreachElement[A](f: Boolean => A, elem: T): Unit

    override protected[zio] def toArray[A1 >: Boolean](
      srcPos: Int,
      dest: Array[A1],
      destPos: Int,
      length: Int
    ): Unit = {
      var i = 0
      while (i < length) {
        dest(i + destPos) = self.apply(i + srcPos)
        i += 1
      }
    }

    def chunkIterator: ChunkIterator[Boolean] =
      self

    def hasNextAt(index: Int): Boolean =
      index < length

    def nextAt(index: Int): Boolean =
      self(index)

    override def slice(from: Int, until: Int): BitChunk[T] = {
      val lo = from max 0
      if (lo <= 0 && until >= self.length) self
      else if (lo >= self.length || until <= lo) newBitChunk(Chunk.empty, 0, 0)
      else newBitChunk(chunk, self.minBitIndex + lo, self.minBitIndex + (until min self.length))
    }

    def sliceIterator(offset: Int, length: Int): ChunkIterator[Boolean] = {
      val lo = offset max 0
      if (lo <= 0 && length >= self.length) self
      else if (lo >= self.length || length <= 0) ChunkIterator.empty
      else newBitChunk(chunk, self.minBitIndex + lo, self.minBitIndex + lo + (length min (self.length - lo)))
    }

  }

  /**
   * Holds the `Endianness` type used by `Chunk#asBitsInt`, `Chunk#asBitsLong`,
   * `Chunk#toPackedInt` and `Chunk#toPackedLong`.
   */
  object BitChunk {

    /**
     * The bit order used to convert between ints or longs and their bits.
     */
    sealed trait Endianness

    /**
     * The two bit orders, `BigEndian` and `LittleEndian`.
     */
    object Endianness {

      /**
       * The bits of each int or long start at its most significant bit.
       */
      case object BigEndian extends Endianness

      /**
       * The bits of each int or long start at its least significant bit.
       */
      case object LittleEndian extends Endianness
    }

  }

  private[zio] final case class BitChunkByte(bytes: Chunk[Byte], minBitIndex: Int, maxBitIndex: Int)
      extends BitChunk[Byte](bytes, 8) {
    self =>

    override val length: Int =
      maxBitIndex - minBitIndex

    override def apply(n: Int): Boolean = {
      val bitIndex = n + minBitIndex
      (bytes(bitIndex >> bitsLog2) & (1 << (bits - 1 - (bitIndex & bits - 1)))) != 0
    }

    override protected def elementAt(n: Int): Byte = bytes(n)

    override protected def newBitChunk(bytes: Chunk[Byte], min: Int, max: Int): BitChunk[Byte] =
      BitChunkByte(bytes, min, max)

    override protected def foreachElement[A](f: Boolean => A, byte: Byte): Unit = {
      f((byte & 128) != 0)
      f((byte & 64) != 0)
      f((byte & 32) != 0)
      f((byte & 16) != 0)
      f((byte & 8) != 0)
      f((byte & 4) != 0)
      f((byte & 2) != 0)
      f((byte & 1) != 0)
      ()
    }

    override def toPackedByte(implicit ev: Boolean <:< Boolean): Chunk[Byte] =
      if (minBitIndex == maxBitIndex) Chunk.empty
      else if ((minBitIndex & bits - 1) != 0) ChunkPackedBoolean[Byte](self, bits, BitChunk.Endianness.BigEndian)
      else if ((maxBitIndex & bits - 1) != 0) {
        val minByteIndex = minBitIndex >> bitsLog2
        val maxByteIndex = maxBitIndex >> bitsLog2
        val maxByte      = bytes(maxByteIndex)
        val maxByteValue = (maxByte & 0xff) >> bits - (maxBitIndex & bits - 1)
        bytes.slice(minByteIndex, maxByteIndex) :+ maxByteValue.toByte
      } else wholeElements

    private def nthByte(n: Int): Byte = {
      val offset    = minBitIndex & 7
      val startByte = minBitIndex >> 3
      if (offset == 0) {
        bytes(n + startByte)
      } else {
        val leftover = minBitIndex + (n + 1) * 8 - maxBitIndex
        if (leftover <= 0) {
          val index  = n + startByte
          val first  = ((255 >> offset) & bytes(index)) << offset
          val second = (255 << (8 - offset) & 255 & bytes(index + 1)) >> (8 - offset)
          (first | second).asInstanceOf[Byte]
        } else {
          throw new ArrayIndexOutOfBoundsException(s"There are only $leftover bits left.")
        }
      }
    }

    private def bitwise(that: BitChunkByte, f: (Byte, Byte) => Byte, g: (Boolean, Boolean) => Boolean): BitChunkByte = {
      val bits      = self.length min that.length
      val bytes     = bits >> 3
      val leftovers = bits - bytes * 8
      val arr = Array.ofDim[Byte](
        if (leftovers == 0) bytes else bytes + 1
      )

      (0 until bytes).foreach { n =>
        arr(n) = f(self.nthByte(n), that.nthByte(n))
      }

      if (leftovers != 0) {
        val offset     = bytes * 8
        var last: Byte = null.asInstanceOf[Byte]
        var mask       = 128
        var i          = 0
        while (i < leftovers) {
          if (g(self.apply(offset + i), that.apply(offset + i)))
            last = (last | mask).asInstanceOf[Byte]
          i += 1
          mask >>= 1
        }
        arr(bytes) = last
      }

      BitChunkByte(Chunk.fromArray(arr), 0, bits)
    }

    def and(that: BitChunkByte): BitChunkByte =
      bitwise(that, (l, r) => (l & r).asInstanceOf[Byte], _ && _)

    def &(that: BitChunkByte): BitChunkByte =
      bitwise(that, (l, r) => (l & r).asInstanceOf[Byte], _ && _)

    def or(that: BitChunkByte): BitChunkByte =
      bitwise(that, (l, r) => (l | r).asInstanceOf[Byte], _ || _)

    def |(that: BitChunkByte): BitChunkByte =
      bitwise(that, (l, r) => (l | r).asInstanceOf[Byte], _ || _)

    def xor(that: BitChunkByte): BitChunkByte =
      bitwise(that, (l, r) => (l ^ r).asInstanceOf[Byte], _ ^ _)

    def ^(that: BitChunkByte): BitChunkByte =
      bitwise(that, (l, r) => (l ^ r).asInstanceOf[Byte], _ ^ _)

    def negate: BitChunkByte = {
      val bits      = self.length
      val bytes     = bits >> 3
      val leftovers = bits - bytes * 8

      val arr = Array.ofDim[Byte](
        if (leftovers == 0) bytes else bytes + 1
      )

      (0 until bytes).foreach { n =>
        arr(n) = (~self.nthByte(n)).asInstanceOf[Byte]
      }

      if (leftovers != 0) {
        val offset     = bytes * 8
        var last: Byte = null.asInstanceOf[Byte]
        var mask       = 128
        var i          = 0
        while (i < leftovers) {
          if (!self.apply(offset + i))
            last = (last | mask).asInstanceOf[Byte]
          i += 1
          mask >>= 1
        }
        arr(bytes) = last
      }

      BitChunkByte(Chunk.fromArray(arr), 0, bits)
    }
  }

  private[zio] final case class BitChunkInt(
    ints: Chunk[Int],
    endianness: BitChunk.Endianness,
    minBitIndex: Int,
    maxBitIndex: Int
  ) extends BitChunk[Int](ints, 32) {
    self =>

    override val length: Int =
      maxBitIndex - minBitIndex

    override protected def elementAt(n: Int): Int =
      respectEndian(endianness, ints(n))

    override def apply(n: Int): Boolean = {
      val bitIndex = n + minBitIndex
      (elementAt(bitIndex >> bitsLog2) & (1 << (bits - 1 - (bitIndex & bits - 1)))) != 0
    }

    override protected def newBitChunk(chunk: Chunk[Int], min: Int, max: Int): BitChunk[Int] =
      BitChunkInt(chunk, endianness, min, max)

    override protected def foreachElement[A](f: Boolean => A, int: Int): Unit = {
      f((int & 0x80000000) != 0)
      f((int & 0x40000000) != 0)
      f((int & 0x20000000) != 0)
      f((int & 0x10000000) != 0)
      f((int & 0x8000000) != 0)
      f((int & 0x4000000) != 0)
      f((int & 0x2000000) != 0)
      f((int & 0x1000000) != 0)
      f((int & 0x800000) != 0)
      f((int & 0x400000) != 0)
      f((int & 0x200000) != 0)
      f((int & 0x100000) != 0)
      f((int & 0x80000) != 0)
      f((int & 0x40000) != 0)
      f((int & 0x20000) != 0)
      f((int & 0x10000) != 0)
      f((int & 0x8000) != 0)
      f((int & 0x4000) != 0)
      f((int & 0x2000) != 0)
      f((int & 0x1000) != 0)
      f((int & 0x800) != 0)
      f((int & 0x400) != 0)
      f((int & 0x200) != 0)
      f((int & 0x100) != 0)
      f((int & 0x80) != 0)
      f((int & 0x40) != 0)
      f((int & 0x20) != 0)
      f((int & 0x10) != 0)
      f((int & 0x8) != 0)
      f((int & 0x4) != 0)
      f((int & 0x2) != 0)
      f((int & 0x1) != 0)
      ()
    }

    override def toPackedInt(endianness: BitChunk.Endianness)(implicit ev: Boolean <:< Boolean): Chunk[Int] =
      if (minBitIndex == maxBitIndex) Chunk.empty
      else if ((minBitIndex & bits - 1) != 0) ChunkPackedBoolean[Int](self, bits, endianness)
      else if ((maxBitIndex & bits - 1) != 0) {
        val minIntIndex = minBitIndex >> bitsLog2
        val maxIntIndex = maxBitIndex >> bitsLog2
        val maxInt      = elementAt(maxIntIndex)
        val maxIntValue = maxInt >>> bits - (maxBitIndex & bits - 1)
        val fullInts    = ints.slice(minIntIndex, maxIntIndex)

        if (self.endianness == endianness) fullInts :+ respectEndian(endianness, maxIntValue)
        else fullInts.map(Integer.reverse) :+ respectEndian(endianness, maxIntValue)

      } else if (self.endianness == endianness) wholeElements
      else wholeElements.map(Integer.reverse)

    private def respectEndian(endianness: BitChunk.Endianness, bigEndianValue: Int) =
      if (endianness == BitChunk.Endianness.BigEndian) bigEndianValue
      else Integer.reverse(bigEndianValue)
  }

  private[zio] final case class BitChunkLong(
    longs: Chunk[Long],
    endianness: BitChunk.Endianness,
    minBitIndex: Int,
    maxBitIndex: Int
  ) extends BitChunk[Long](longs, 64) {
    self =>

    override protected def elementAt(n: Int): Long =
      if (endianness == BitChunk.Endianness.BigEndian) longs(n) else java.lang.Long.reverse(longs(n))

    def apply(n: Int): Boolean = {
      val bitIndex = n + minBitIndex
      (elementAt(bitIndex >> bitsLog2) & (1L << (bits - 1 - (bitIndex & bits - 1)))) != 0
    }

    override protected def newBitChunk(longs: Chunk[Long], min: Int, max: Int): BitChunk[Long] =
      BitChunkLong(longs, endianness, min, max)

    override protected def foreachElement[A](f: Boolean => A, long: Long): Unit = {
      f((long & 0x8000000000000000L) != 0)
      f((long & 0x4000000000000000L) != 0)
      f((long & 0x2000000000000000L) != 0)
      f((long & 0x1000000000000000L) != 0)
      f((long & 0x800000000000000L) != 0)
      f((long & 0x400000000000000L) != 0)
      f((long & 0x200000000000000L) != 0)
      f((long & 0x100000000000000L) != 0)
      f((long & 0x80000000000000L) != 0)
      f((long & 0x40000000000000L) != 0)
      f((long & 0x20000000000000L) != 0)
      f((long & 0x10000000000000L) != 0)
      f((long & 0x8000000000000L) != 0)
      f((long & 0x4000000000000L) != 0)
      f((long & 0x2000000000000L) != 0)
      f((long & 0x1000000000000L) != 0)
      f((long & 0x800000000000L) != 0)
      f((long & 0x400000000000L) != 0)
      f((long & 0x200000000000L) != 0)
      f((long & 0x100000000000L) != 0)
      f((long & 0x80000000000L) != 0)
      f((long & 0x40000000000L) != 0)
      f((long & 0x20000000000L) != 0)
      f((long & 0x10000000000L) != 0)
      f((long & 0x8000000000L) != 0)
      f((long & 0x4000000000L) != 0)
      f((long & 0x2000000000L) != 0)
      f((long & 0x1000000000L) != 0)
      f((long & 0x800000000L) != 0)
      f((long & 0x400000000L) != 0)
      f((long & 0x200000000L) != 0)
      f((long & 0x100000000L) != 0)
      f((long & 0x80000000L) != 0)
      f((long & 0x40000000L) != 0)
      f((long & 0x20000000L) != 0)
      f((long & 0x10000000L) != 0)
      f((long & 0x8000000L) != 0)
      f((long & 0x4000000L) != 0)
      f((long & 0x2000000L) != 0)
      f((long & 0x1000000L) != 0)
      f((long & 0x800000L) != 0)
      f((long & 0x400000L) != 0)
      f((long & 0x200000L) != 0)
      f((long & 0x100000L) != 0)
      f((long & 0x80000L) != 0)
      f((long & 0x40000L) != 0)
      f((long & 0x20000L) != 0)
      f((long & 0x10000L) != 0)
      f((long & 0x8000L) != 0)
      f((long & 0x4000L) != 0)
      f((long & 0x2000L) != 0)
      f((long & 0x1000L) != 0)
      f((long & 0x800L) != 0)
      f((long & 0x400L) != 0)
      f((long & 0x200L) != 0)
      f((long & 0x100L) != 0)
      f((long & 0x80L) != 0)
      f((long & 0x40L) != 0)
      f((long & 0x20L) != 0)
      f((long & 0x10L) != 0)
      f((long & 0x8L) != 0)
      f((long & 0x4L) != 0)
      f((long & 0x2L) != 0)
      f((long & 0x1L) != 0)
      ()
    }

    override def toPackedLong(endianness: BitChunk.Endianness)(implicit ev: Boolean <:< Boolean): Chunk[Long] =
      if (minBitIndex == maxBitIndex) Chunk.empty
      else if ((minBitIndex & bits - 1) != 0) ChunkPackedBoolean[Long](self, bits, endianness)
      else if ((maxBitIndex & bits - 1) != 0) {
        val minLongIndex = minBitIndex >> bitsLog2
        val maxLongIndex = maxBitIndex >> bitsLog2
        val maxLong      = elementAt(maxLongIndex)
        val maxLongValue = maxLong >>> bits - (maxBitIndex & bits - 1)
        val fullLongs    = longs.slice(minLongIndex, maxLongIndex)

        if (self.endianness == endianness) fullLongs :+ respectEndian(endianness, maxLongValue)
        else fullLongs.map(java.lang.Long.reverse) :+ respectEndian(endianness, maxLongValue)

      } else if (self.endianness == endianness) wholeElements
      else wholeElements.map(java.lang.Long.reverse)

    private def respectEndian(endianness: BitChunk.Endianness, bigEndianValue: Long) =
      if (endianness == BitChunk.Endianness.BigEndian) bigEndianValue
      else java.lang.Long.reverse(bigEndianValue)

  }

  private[zio] final case class ChunkPackedBoolean[T](
    unpacked: Chunk[Boolean],
    bits: Int,
    endianness: Chunk.BitChunk.Endianness
  )(implicit val ops: BitOps[T])
      extends Chunk[T]
      with ChunkIterator[T] {
    self =>

    import ops._

    override val length: Int       = unpacked.length / bits + (if (unpacked.length % bits == 0) 0 else 1)
    private def bitOr0(index: Int) = if (index < unpacked.length && unpacked(index)) one else zero
    override def apply(n: Int): T =
      if (n < 0 || n >= length)
        throw new IndexOutOfBoundsException(s"Packed boolean chunk index $n out of bounds [0, $length)")
      else {
        val offset     = n * bits
        val bitsToRead = if ((n + 1) * bits > unpacked.length) unpacked.length % bits else bits
        var elem       = zero
        var i          = bitsToRead - 1
        while (i >= 0) {
          val shiftBy = bitsToRead - 1 - i
          val index   = offset + i
          val shifted = <<(bitOr0(index), shiftBy)
          elem = ops.|(elem, shifted)
          i -= 1
        }

        if (endianness == BitChunk.Endianness.BigEndian) elem else ops.reverse(elem)
      }

    override protected[zio] def toArray[A1 >: T](srcPos: Int, dest: Array[A1], destPos: Int, length: Int): Unit = {
      var i = 0
      while (i < length) {
        dest(i + destPos) = self.apply(i + srcPos)
        i += 1
      }
    }

    override def chunkIterator: ChunkIterator[T] =
      self

    implicit def classTag: ClassTag[T] =
      ops.classTag

    def hasNextAt(index: Int): Boolean =
      index < length

    def nextAt(index: Int): T =
      self(index)

    def sliceIterator(offset: Int, length: Int): ChunkIterator[T] =
      if (offset <= 0 && length >= this.length) self
      else if (offset >= this.length || length <= 0) ChunkIterator.empty
      else {
        val from  = offset max 0
        val until = from + (length min (this.length - from))
        ChunkPackedBoolean(unpacked.slice(from * bits, until * bits), bits, endianness)
      }
  }

  private case object Empty extends Chunk[Nothing] { self =>

    def chunkIterator: ChunkIterator[Nothing] =
      ChunkIterator.empty

    override def length: Int = 0

    override def apply(n: Int): Nothing =
      throw new ArrayIndexOutOfBoundsException(s"Empty chunk access to $n")

    override def equals(that: Any): Boolean =
      that match {
        case seq: scala.collection.Seq[_] => seq.isEmpty
        case _                            => false
      }

    override def foreach[B](f: Nothing => B): Unit = {
      val _ = f
    }

    /**
     * Returns the empty chunk itself: an empty chunk needs no backing array.
     */
    override def materialize[A1]: Chunk[A1] =
      Empty

    override def toArray[A1: ClassTag]: Array[A1] =
      Array.empty
  }

  /**
   * A chunk backed by an array of references. It holds the `length` elements of
   * `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class AnyRefArray[A <: AnyRef](array: Array[A], offset: Int, override val length: Int)
      extends Arr[A]
      with ChunkIterator[A] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): A =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[A] =
      self

    override implicit val classTag: ClassTag[A] =
      ClassTag(array.getClass.getComponentType)

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): A =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[A] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else AnyRefArray(array, self.offset + offset, self.length - offset min length)
  }

  /**
   * A chunk backed by an array of `Byte` values. It holds the `length` elements
   * of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class ByteArray(array: Array[Byte], offset: Int, override val length: Int)
      extends Arr[Byte]
      with ChunkIterator[Byte] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Byte =
      array(index + offset)
    override def byte(index: Int)(implicit ev: Byte <:< Byte): Byte =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Byte] =
      self

    override implicit def classTag: ClassTag[Byte] =
      ClassTag.Byte

    override def filter(f: Byte => Boolean): Chunk[Byte] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Byte
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override protected def mapChunk[B](f: Byte => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Byte =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Byte] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else ByteArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Byte => Boolean): Chunk[Byte] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Char` values. It holds the `length` elements
   * of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class CharArray(array: Array[Char], offset: Int, override val length: Int)
      extends Arr[Char]
      with ChunkIterator[Char] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Char =
      array(index + offset)
    override def char(index: Int)(implicit ev: Char <:< Char): Char =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Char] =
      self

    override implicit def classTag: ClassTag[Char] =
      ClassTag.Char

    override def filter(f: Char => Boolean): Chunk[Char] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Char
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override protected def mapChunk[B](f: Char => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Char =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Char] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else CharArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Char => Boolean): Chunk[Char] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Int` values. It holds the `length` elements
   * of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class IntArray(array: Array[Int], offset: Int, override val length: Int)
      extends Arr[Int]
      with ChunkIterator[Int] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Int =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Int] =
      self

    override implicit def classTag: ClassTag[Int] =
      ClassTag.Int

    override def filter(f: Int => Boolean): Chunk[Int] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Int
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override def int(index: Int)(implicit ev: Int <:< Int): Int =
      array(index + offset)
    override protected def mapChunk[B](f: Int => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Int =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Int] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else IntArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Int => Boolean): Chunk[Int] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Long` values. It holds the `length` elements
   * of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class LongArray(array: Array[Long], offset: Int, override val length: Int)
      extends Arr[Long]
      with ChunkIterator[Long] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Long =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Long] =
      self

    override implicit def classTag: ClassTag[Long] =
      ClassTag.Long

    override def filter(f: Long => Boolean): Chunk[Long] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Long
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override def long(index: Int)(implicit ev: Long <:< Long): Long =
      array(index + offset)
    override protected def mapChunk[B](f: Long => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Long =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Long] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else LongArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Long => Boolean): Chunk[Long] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Double` values. It holds the `length`
   * elements of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class DoubleArray(array: Array[Double], offset: Int, override val length: Int)
      extends Arr[Double]
      with ChunkIterator[Double] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Double =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Double] =
      self

    override implicit def classTag: ClassTag[Double] =
      ClassTag.Double

    override def double(index: Int)(implicit ev: Double <:< Double): Double =
      array(index + offset)
    override def filter(f: Double => Boolean): Chunk[Double] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Double
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override protected def mapChunk[B](f: Double => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Double =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Double] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else DoubleArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Double => Boolean): Chunk[Double] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Float` values. It holds the `length`
   * elements of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class FloatArray(array: Array[Float], offset: Int, override val length: Int)
      extends Arr[Float]
      with ChunkIterator[Float] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Float =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Float] =
      self

    override implicit def classTag: ClassTag[Float] =
      ClassTag.Float

    override def filter(f: Float => Boolean): Chunk[Float] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Float
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }
    override def float(index: Int)(implicit ev: Float <:< Float): Float =
      array(index + offset)

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override protected def mapChunk[B](f: Float => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Float =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Float] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else FloatArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Float => Boolean): Chunk[Float] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Short` values. It holds the `length`
   * elements of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class ShortArray(array: Array[Short], offset: Int, override val length: Int)
      extends Arr[Short]
      with ChunkIterator[Short] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Short =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Short] =
      self

    override implicit def classTag: ClassTag[Short] =
      ClassTag.Short

    override def filter(f: Short => Boolean): Chunk[Short] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Short
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override protected def mapChunk[B](f: Short => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Short =
      array(index + offset)
    override def short(index: Int)(implicit ev: Short <:< Short): Short =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Short] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else ShortArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Short => Boolean): Chunk[Short] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A chunk backed by an array of `Boolean` values. It holds the `length`
   * elements of `array` that start at index `offset`, without copying them.
   * `Chunk.fromArray` creates it with offset `0` and the full length of the
   * array. The operations over the whole chunk, such as `map` and `toArray`,
   * read only the elements in that window. The ones that take an index, such as
   * `apply` and `nextAt`, do not check it.
   */
  final case class BooleanArray(array: Array[Boolean], offset: Int, length: Int)
      extends Arr[Boolean]
      with ChunkIterator[Boolean] { self =>

    /**
     * Returns the element at `index`, read from `array(index + offset)` without
     * checking `index` against `length`.
     */
    def apply(index: Int): Boolean =
      array(index + offset)
    override def boolean(index: Int)(implicit ev: Boolean <:< Boolean): Boolean =
      array(index + offset)

    /**
     * Returns this chunk, which is its own `ChunkIterator`.
     */
    def chunkIterator: ChunkIterator[Boolean] =
      self

    override implicit def classTag: ClassTag[Boolean] =
      ClassTag.Boolean

    override def filter(f: Boolean => Boolean): Chunk[Boolean] = {
      val len = self.length

      var i = 0
      while (i < len && f(self(i))) {
        i += 1
      }

      val keepsAll = i == len
      if (keepsAll) self
      else {
        val builder = new ChunkBuilder.Boolean
        builder.sizeHint(len - 1) // `f` rejected the element at `i`

        var j = 0
        while (j < i) {
          builder.addOne(self(j))
          j += 1
        }

        i += 1
        while (i < len) {
          val elem = self(i)

          if (f(elem)) {
            builder.addOne(elem)
          }

          i += 1
        }

        builder.result()
      }
    }

    /**
     * Returns `true` when `index` is less than `length`.
     */
    def hasNextAt(index: Int): Boolean =
      index < length
    override protected def mapChunk[B](f: Boolean => B): Chunk[B] = {
      val len = self.length
      if (len == 0) Empty
      else {
        val oldArr = array
        val head   = f(oldArr(offset))
        var newArr = Array.ofDim[B](len)(Chunk.Tags.fromValue(head))
        var i      = 1
        newArr(0) = head
        while (i < len) {
          val newVal = f(oldArr(offset + i))
          try {
            newArr(i) = newVal
          } catch {
            case _: ClassCastException =>
              val newArr2 = Array.ofDim[AnyRef](len)
              var ii      = 0
              while (ii < i) {
                newArr2(ii) = newArr(ii).asInstanceOf[AnyRef]
                ii += 1
              }
              newArr = newArr2.asInstanceOf[Array[B]]
              newArr(i) = newVal
          }
          i += 1
        }
        Chunk.fromArray(newArr)
      }
    }

    /**
     * Returns the element at `index`, read from `array(index + offset)`.
     */
    def nextAt(index: Int): Boolean =
      array(index + offset)

    /**
     * Returns an iterator over at most `length` elements starting at `offset`,
     * sharing the array. Returns this chunk when the slice covers all of it,
     * and an empty iterator when `offset` is at least the length of this chunk
     * or `length <= 0`.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[Boolean] =
      if (offset <= 0 && length >= self.length) self
      else if (offset >= self.length || length <= 0) ChunkIterator.empty
      else BooleanArray(array, self.offset + offset, self.length - offset min length)
    override def takeWhile(f: Boolean => Boolean): Chunk[Boolean] = {
      val self  = array
      val start = offset
      val len   = length

      var i = 0
      while (i < len && f(self(start + i))) {
        i += 1
      }

      take(i)
    }
  }

  /**
   * A `ChunkIterator` is a specialized iterator that supports efficient
   * iteration over chunks. Unlike a normal iterator, the caller is responsible
   * for providing an `index` with each call to `hasNextAt` and `nextAt`. By
   * contract this should be `0` initially and incremented by `1` each time
   * `nextAt` is called. This allows the caller to maintain the current index in
   * local memory rather than the iterator having to do it on the heap for array
   * backed chunks.
   */
  sealed trait ChunkIterator[+A] { self =>

    /**
     * Checks if the chunk iterator has an element at `index`.
     */
    def hasNextAt(index: Int): Boolean

    /**
     * The length of the iterator.
     */
    def length: Int

    /**
     * Gets the next element from the chunk iterator.
     */
    def nextAt(index: Int): A

    /**
     * Returns an iterator over at most `length` elements of this iterator,
     * starting at `offset`. It can be this iterator itself when the slice
     * covers all of it.
     */
    def sliceIterator(offset: Int, length: Int): ChunkIterator[A]

    /**
     * Concatenates this chunk iterator with the specified chunk iterator.
     */
    final def ++[A1 >: A](that: ChunkIterator[A1]): ChunkIterator[A1] =
      ChunkIterator.Concat(self, that)
  }

  /**
   * Constructors for `ChunkIterator`.
   */
  object ChunkIterator {

    /**
     * The empty iterator.
     */
    val empty: ChunkIterator[Nothing] =
      Empty

    /**
     * Constructs an iterator from an array of arbitrary values. The array is
     * not copied.
     */
    def fromArray[A](array: Array[A]): ChunkIterator[A] =
      array match {
        case array: Array[AnyRef]  => Chunk.AnyRefArray(array, 0, array.length)
        case array: Array[Boolean] => Chunk.BooleanArray(array, 0, array.length)
        case array: Array[Byte]    => Chunk.ByteArray(array, 0, array.length)
        case array: Array[Char]    => Chunk.CharArray(array, 0, array.length)
        case array: Array[Double]  => Chunk.DoubleArray(array, 0, array.length)
        case array: Array[Float]   => Chunk.FloatArray(array, 0, array.length)
        case array: Array[Int]     => Chunk.IntArray(array, 0, array.length)
        case array: Array[Long]    => Chunk.LongArray(array, 0, array.length)
        case array: Array[Short]   => Chunk.ShortArray(array, 0, array.length)
      }

    /**
     * Constructs an iterator from a `Vector`. It reads the vector through a
     * Scala `Iterator`, so it can be traversed once. `hasNextAt` and `nextAt`
     * ignore the index: `hasNextAt` is `true` while elements remain, and
     * `nextAt` returns the next element.
     */
    def fromVector[A](vector: Vector[A]): ChunkIterator[A] =
      if (vector.length <= 0) Empty
      else Iterator(vector.iterator, vector.length)

    private final case class Concat[A](left: ChunkIterator[A], right: ChunkIterator[A]) extends ChunkIterator[A] {
      self =>
      def hasNextAt(index: Int): Boolean =
        index < length
      val length: Int =
        left.length + right.length
      def nextAt(index: Int): A =
        if (left.hasNextAt(index)) left.nextAt(index)
        else right.nextAt(index - left.length)
      def sliceIterator(offset: Int, length: Int): ChunkIterator[A] =
        if (offset <= 0 && length >= self.length) self
        else if (offset >= self.length || length <= 0) Empty
        else if (offset >= left.length) right.sliceIterator(offset - left.length, length)
        else if (length <= left.length - offset) left.sliceIterator(offset, length)
        else
          Concat(
            left.sliceIterator(offset, left.length - offset),
            right.sliceIterator(0, offset + length - left.length)
          )
    }

    private case object Empty extends ChunkIterator[Nothing] { self =>
      def hasNextAt(index: Int): Boolean                                  = false
      def length: Int                                                     = 0
      def nextAt(index: Int): Nothing                                     = throw new ArrayIndexOutOfBoundsException(s"Empty chunk access to $index")
      def sliceIterator(offset: Int, length: Int): ChunkIterator[Nothing] = self
    }

    private final case class Iterator[A](iterator: scala.Iterator[A], length: Int) extends ChunkIterator[A] { self =>
      def hasNextAt(index: Int): Boolean =
        iterator.hasNext
      def nextAt(index: Int): A =
        iterator.next()
      def sliceIterator(offset: Int, length: Int): ChunkIterator[A] =
        if (offset <= 0 && length >= self.length) self
        else if (offset >= self.length || length <= 0) Empty
        else Iterator(iterator.slice(offset, offset + length), self.length - offset min length)
    }
  }
}
