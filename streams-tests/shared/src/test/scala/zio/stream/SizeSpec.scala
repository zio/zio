package zio.stream

import zio._
import zio.test._

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8

object SizeSpec extends ZIOBaseSpec {

  private val list  = List(1, 2, 3)
  private val ints  = ZStream(1, 2, 3)
  private val chars = ZStream('a', 'b', 'c')
  private val bytes = ZStream.fromChunk(Chunk[Byte](97, 98, 99))

  private def queue: Queue[Int] = Unsafe.unsafe(implicit unsafe => Queue.unsafe.unbounded[Int](FiberId.None))

  def spec =
    suite("SizeSpec")(
      suite("a size below 1 is a defect that names the operator, the parameter and the size")(
        suite("constructors")(
          diesBelowOne("fromInputStream", "chunkSize") { n =>
            ZStream.fromInputStream(new ByteArrayInputStream("abc".getBytes(UTF_8)), n)
          },
          diesBelowOne("fromIterable", "chunkSize")(ZStream.fromIterable(list, _)),
          diesBelowOne("fromIterable", "chunkSize", "a Chunk")(ZStream.fromIterable(Chunk(1, 2, 3), _)),
          diesBelowOne("fromIterable", "chunkSize", "fromIterableZIO")(ZStream.fromIterableZIO(Exit.succeed(list), _)),
          diesBelowOne("fromIterator", "maxChunkSize")(ZStream.fromIterator(list.iterator, _)),
          diesBelowOne("fromIteratorSucceed", "maxChunkSize")(ZStream.fromIteratorSucceed(list.iterator, _)),
          diesBelowOne("fromJavaIterator", "chunkSize")(ZStream.fromJavaIterator(javaIterator, _)),
          diesBelowOne("fromJavaIteratorSucceed", "chunkSize")(ZStream.fromJavaIteratorSucceed(javaIterator, _)),
          diesBelowOne("fromQueue", "maxChunkSize")(ZStream.fromQueue(queue, _)),
          diesBelowOne("range", "chunkSize")(ZStream.range(1, 5, _))
        ),
        suite("chunks")(
          diesBelowOne("grouped", "chunkSize")(ints.grouped(_)),
          diesBelowOne("groupedWithin", "chunkSize")(ints.groupedWithin(_, 1.second)),
          diesBelowOne("rechunk", "n")(ints.rechunk(_)),
          diesBelowOne("sliding", "chunkSize")(ints.sliding(_)),
          diesBelowOne("sliding", "stepSize")(ints.sliding(2, _))
        ),
        suite("parallelism")(
          diesBelowOne("flatMapPar", "n")(ints.flatMapPar(_)(ZStream.succeed(_))),
          diesBelowOne("flatMapPar", "bufferSize")(ints.flatMapPar(2, _)(ZStream.succeed(_))),
          diesBelowOne("flatMapParSwitch", "n")(ints.flatMapParSwitch(_)(ZStream.succeed(_))),
          diesBelowOne("flatMapParSwitch", "bufferSize")(ints.flatMapParSwitch(2, _)(ZStream.succeed(_))),
          diesBelowOne("flattenPar", "n")(ZStream(ints, ints).flattenPar(_)),
          diesBelowOne("flattenPar", "outputBuffer")(ZStream(ints, ints).flattenPar(2, _)),
          diesBelowOne("flattenStreamsPar", "n")(ZStream(ints, ints) >>> ZPipeline.flattenStreamsPar(_)),
          diesBelowOne("flattenStreamsPar", "outputBuffer") { n =>
            ZStream(ints, ints) >>> ZPipeline.flattenStreamsPar(2, n)
          },
          diesBelowOne("groupBy", "buffer")(ints.groupBy(i => Exit.succeed((i, i)), _) { case (_, s) => s }),
          diesBelowOne("groupByKey", "buffer")(ints.groupByKey(identity, _) { case (_, s) => s }),
          diesBelowOne("mapZIOPar", "n")(ints.mapZIOPar(_)(Exit.succeed(_))),
          diesBelowOne("mapZIOPar", "bufferSize")(ints.mapZIOPar(2, _)(Exit.succeed(_))),
          diesBelowOne("mapZIOParUnordered", "n")(ints.mapZIOParUnordered(_)(Exit.succeed(_))),
          diesBelowOne("mapZIOParUnordered", "bufferSize")(ints.mapZIOParUnordered(2, _)(Exit.succeed(_))),
          diesBelowOne("mergeAll", "n")(ZStream.mergeAll(_)(ints, ints)),
          diesBelowOne("mergeAll", "outputBuffer")(ZStream.mergeAll(2, _)(ints, ints))
        ),
        suite("channels")(
          diesBelowOne("mapOutZIOPar", "n")(n => fromChannel(ints.channel.mapOutZIOPar(n)(Exit.succeed(_)))),
          diesBelowOne("mapOutZIOPar", "bufferSize") { n =>
            fromChannel(ints.channel.mapOutZIOPar(2, n)(Exit.succeed(_)))
          },
          diesBelowOne("mapOutZIOParUnordered", "n") { n =>
            fromChannel(ints.channel.mapOutZIOParUnordered(n)(Exit.succeed(_)))
          },
          diesBelowOne("mapOutZIOParUnordered", "bufferSize") { n =>
            fromChannel(ints.channel.mapOutZIOParUnordered(2, n)(Exit.succeed(_)))
          },
          diesBelowOne("mergeAll", "n")(n => fromChannel(ints.channel.mergeMap(n)(ZChannel.write(_)))),
          diesBelowOne("mergeAll", "bufferSize")(n => fromChannel(ints.channel.mergeMap(2, n)(ZChannel.write(_))))
        ),
        suite("text")(
          diesBelowOne("decodeCharsWith", "bufSize")(bytes >>> ZPipeline.decodeCharsWith(UTF_8, _)),
          diesBelowOne("decodeCharsWithDecoder", "bufSize") { n =>
            bytes >>> ZPipeline.decodeCharsWithDecoder(UTF_8.newDecoder(), n)
          },
          diesBelowOne("encodeCharsWith", "bufferSize")(chars >>> ZPipeline.encodeCharsWith(UTF_8, _))
        )
      ),
      test("building a pipeline with a size below 1 doesn't throw") {
        val pipelines = List[ZPipeline[Any, Any, Int, Any]](
          ZPipeline.grouped(0),
          ZPipeline.groupedWithin(0, 1.second),
          ZPipeline.mapZIOPar(0)(Exit.succeed(_: Int)),
          ZPipeline.mapZIOParUnordered(0)(Exit.succeed(_: Int)),
          ZPipeline.rechunk(0)
        )
        assertTrue(pipelines.size == 5)
      },
      suite("the capacity of a queue or a hub below 1 is a defect that contains the capacity")(
        diesWith("buffer")(capacityMessage(_))(ints.buffer(_).runDrain),
        diesWith("bufferChunks")(capacityMessage(_))(ints.bufferChunks(_).runDrain),
        diesWith("bufferDropping")(capacityMessage(_))(ints.bufferDropping(_).runDrain),
        diesWith("bufferSliding")(capacityMessage(_))(ints.bufferSliding(_).runDrain),
        diesWith("broadcast")(capacityMessage(_))(n => ZIO.scoped(ints.broadcast(1, n))),
        diesWith("toHub")(capacityMessage(_))(n => ZIO.scoped(ints.toHub(n))),
        diesWith("toQueue")(capacityMessage(_))(n => ZIO.scoped(ints.toQueue(n)))
      ),
      test("counts of elements or streams can be 0") {
        for {
          taken     <- ints.take(0).runCollect
          dropped   <- ints.drop(0).runCollect
          collected <- ints.run(ZSink.collectAllN[Int](0))
          streams   <- ZIO.scoped(ints.broadcast(0, 1))
        } yield assertTrue(taken.isEmpty, dropped == Chunk(1, 2, 3), collected.isEmpty, streams.isEmpty)
      }
    )

  private def javaIterator: java.util.Iterator[Int] = {
    val iterator = new java.util.ArrayList[Int]
    list.foreach(iterator.add)
    iterator.iterator
  }

  private def fromChannel[E, A](channel: ZChannel[Any, Any, Any, Any, E, Chunk[A], Any]): ZStream[Any, E, A] =
    ZStream.fromChannel(channel)

  private def capacityMessage(n: Int): String = s"The capacity must be at least 1, but was $n"

  private[stream] def diesBelowOne(operator: String, parameter: String, label: String = "")(
    stream: Int => ZStream[Any, Any, Any]
  ) =
    diesWith(s"$operator: $parameter${if (label.isEmpty) "" else s" ($label)"}")(n =>
      s"$operator: $parameter must be at least 1, but was $n"
    )(stream(_).runDrain)

  private def diesWith(label: String)(message: Int => String)(effect: Int => ZIO[Any, Any, Any]) =
    test(label) {
      ZIO
        .foreach(List(0, -1)) { n =>
          // Not inside an effect: building a stream must not throw.
          val run = effect(n)
          run.exit.map { exit =>
            val defect = exit.causeOption.flatMap(_.dieOption)
            assertTrue(
              defect.exists(_.isInstanceOf[IllegalArgumentException]),
              defect.map(_.getMessage).contains(message(n))
            )
          }
        }
        .map(_.reduce(_ && _))
    }
}
