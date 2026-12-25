/*
 * Copyright 2020-2024 John A. De Goes and the ZIO Contributors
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

package zio.stream.internal

import zio._
import zio.stacktracer.TracingImplicits.disableAutoTrace

import scala.annotation.tailrec

private[zio] class ZInputStream(private var chunks: Iterator[Chunk[Byte]]) extends java.io.InputStream {
  private var current: Chunk[Byte] = Chunk.empty
  private var currentPos: Int      = 0
  private var currentChunkLen: Int = 0
  private var done: Boolean        = false

  // The array backing `current` and the index in it of the first element of `current`, when
  // `current` is a `Chunk.ByteArray` or a slice of one; `currentArray` is `null` otherwise.
  private var currentArray: Array[Byte] = null
  private var currentOffset: Int        = 0

  @inline private def availableInCurrentChunk: Int = currentChunkLen - currentPos

  @inline private def currentIsArrayBacked: Boolean = currentArray ne null

  @inline
  private def readOne(): Byte = {
    val res = current(currentPos)
    currentPos += 1
    res
  }

  private def loadNext(): Unit =
    if (chunks.hasNext) {
      current = chunks.next()
      currentChunkLen = current.length
      currentPos = 0
      setArrayWindow(current, 0)
    } else {
      done = true
    }

  // Element `i` of a `Chunk.ByteArray` is `array(offset + i)`, and element `i` of a slice is element `from + i` of
  // the chunk it slices: `readFromCurrentChunk` copies such a chunk with one `arraycopy`. Other chunks are read
  // element by element through `apply`.
  @tailrec
  private def setArrayWindow(chunk: Chunk[Byte], from: Int): Unit =
    chunk match {
      case array: Chunk.ByteArray =>
        currentArray = array.array
        currentOffset = array.offset + from
      case Chunk.Slice(sliced, offset, _) =>
        setArrayWindow(sliced, from + offset)
      case _ =>
        currentArray = null
    }

  override def read(): Int = {
    @tailrec
    def go(): Int =
      if (done) {
        -1
      } else {
        if (availableInCurrentChunk > 0) {
          readOne() & 0xff
        } else {
          loadNext()
          go()
        }
      }

    go()
  }

  override def read(bytes: Array[Byte], off: Int, len: Int): Int = {
    val isOutsideBuffer = off < 0 || len < 0 || len > bytes.length - off
    if (isOutsideBuffer) {
      throw new IndexOutOfBoundsException(s"off $off, len $len, buffer length ${bytes.length}")
    } else if (done) {
      -1
    } else {
      // cater to InputStream specification
      if (len != 0) {
        val written = doRead(bytes, off, len, 0)
        if (written == 0) -1 else written
      } else {
        0
      }
    }
  }

  @tailrec
  private def doRead(bytes: Array[Byte], off: Int, len: Int, written: Int): Int =
    if (len <= availableInCurrentChunk) {
      readFromCurrentChunk(bytes, off, len)
      written + len
    } else {
      val av = availableInCurrentChunk
      readFromCurrentChunk(bytes, off, av)
      loadNext()
      if (done) {
        written + av
      } else {
        doRead(bytes, off + av, len - av, written + av)
      }
    }

  private def readFromCurrentChunk(bytes: Array[Byte], off: Int, len: Int): Unit =
    if (currentIsArrayBacked) {
      java.lang.System.arraycopy(currentArray, currentOffset + currentPos, bytes, off, len)
      currentPos += len
    } else {
      var i: Int = 0
      while (i < len) {
        bytes.update(off + i, readOne())
        i += 1
      }
    }

  override def available(): Int = availableInCurrentChunk

  override def close(): Unit = {
    chunks = Iterator.empty
    loadNext()
  }
}

private[zio] object ZInputStream {
  def fromPull[R](
    runtime: Runtime[R],
    pull: ZIO[R, Option[Throwable], Chunk[Byte]]
  )(implicit trace: Trace): ZInputStream =
    new ZInputStream(Iterator.empty ++ stream.unfoldPull(runtime, pull)(trace, Unsafe.unsafe))
}
