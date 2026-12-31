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
          test("fromInputStream: chunkSize") {
            for {
              zero     <- ZStream.fromInputStream(new ByteArrayInputStream("abc".getBytes(UTF_8)), 0).runDrain.exit
              negative <- ZStream.fromInputStream(new ByteArrayInputStream("abc".getBytes(UTF_8)), -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromInputStream: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromInputStream: chunkSize must be at least 1, but was -1"
            )
          },
          test("fromIterable: chunkSize") {
            for {
              zero     <- ZStream.fromIterable(list, 0).runDrain.exit
              negative <- ZStream.fromIterable(list, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromIterable: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromIterable: chunkSize must be at least 1, but was -1"
            )
          },
          test("fromIterable: chunkSize (a Chunk)") {
            for {
              zero     <- ZStream.fromIterable(Chunk(1, 2, 3), 0).runDrain.exit
              negative <- ZStream.fromIterable(Chunk(1, 2, 3), -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromIterable: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromIterable: chunkSize must be at least 1, but was -1"
            )
          },
          test("fromIterableZIO: chunkSize") {
            for {
              zero     <- ZStream.fromIterableZIO(Exit.succeed(list), 0).runDrain.exit
              negative <- ZStream.fromIterableZIO(Exit.succeed(list), -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromIterable: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromIterable: chunkSize must be at least 1, but was -1"
            )
          },
          test("fromIterator: maxChunkSize") {
            for {
              zero     <- ZStream.fromIterator(list.iterator, 0).runDrain.exit
              negative <- ZStream.fromIterator(list.iterator, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromIterator: maxChunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromIterator: maxChunkSize must be at least 1, but was -1"
            )
          },
          test("fromIteratorSucceed: maxChunkSize") {
            for {
              zero     <- ZStream.fromIteratorSucceed(list.iterator, 0).runDrain.exit
              negative <- ZStream.fromIteratorSucceed(list.iterator, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromIteratorSucceed: maxChunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromIteratorSucceed: maxChunkSize must be at least 1, but was -1"
            )
          },
          test("fromJavaIterator: chunkSize") {
            for {
              zero     <- ZStream.fromJavaIterator(javaIterator, 0).runDrain.exit
              negative <- ZStream.fromJavaIterator(javaIterator, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromJavaIterator: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromJavaIterator: chunkSize must be at least 1, but was -1"
            )
          },
          test("fromJavaIteratorSucceed: chunkSize") {
            for {
              zero     <- ZStream.fromJavaIteratorSucceed(javaIterator, 0).runDrain.exit
              negative <- ZStream.fromJavaIteratorSucceed(javaIterator, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromJavaIteratorSucceed: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromJavaIteratorSucceed: chunkSize must be at least 1, but was -1"
            )
          },
          test("fromQueue: maxChunkSize") {
            for {
              zero     <- ZStream.fromQueue(queue, 0).runDrain.exit
              negative <- ZStream.fromQueue(queue, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "fromQueue: maxChunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "fromQueue: maxChunkSize must be at least 1, but was -1"
            )
          },
          test("range: chunkSize") {
            for {
              zero     <- ZStream.range(1, 5, 0).runDrain.exit
              negative <- ZStream.range(1, 5, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "range: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "range: chunkSize must be at least 1, but was -1"
            )
          }
        ),
        suite("chunks")(
          test("grouped: chunkSize") {
            for {
              zero     <- ints.grouped(0).runDrain.exit
              negative <- ints.grouped(-1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "grouped: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "grouped: chunkSize must be at least 1, but was -1"
            )
          },
          test("groupedWithin: chunkSize") {
            for {
              zero     <- ints.groupedWithin(0, 1.second).runDrain.exit
              negative <- ints.groupedWithin(-1, 1.second).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "groupedWithin: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "groupedWithin: chunkSize must be at least 1, but was -1"
            )
          },
          test("rechunk: n") {
            for {
              zero     <- ints.rechunk(0).runDrain.exit
              negative <- ints.rechunk(-1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "rechunk: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "rechunk: n must be at least 1, but was -1"
            )
          },
          test("sliding: chunkSize") {
            for {
              zero     <- ints.sliding(0).runDrain.exit
              negative <- ints.sliding(-1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "sliding: chunkSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "sliding: chunkSize must be at least 1, but was -1"
            )
          },
          test("sliding: stepSize") {
            for {
              zero     <- ints.sliding(2, 0).runDrain.exit
              negative <- ints.sliding(2, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "sliding: stepSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "sliding: stepSize must be at least 1, but was -1"
            )
          }
        ),
        suite("parallelism")(
          test("flatMapPar: n") {
            for {
              zero     <- ints.flatMapPar(0)(ZStream.succeed(_)).runDrain.exit
              negative <- ints.flatMapPar(-1)(ZStream.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flatMapPar: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flatMapPar: n must be at least 1, but was -1"
            )
          },
          test("flatMapPar: bufferSize") {
            for {
              zero     <- ints.flatMapPar(2, 0)(ZStream.succeed(_)).runDrain.exit
              negative <- ints.flatMapPar(2, -1)(ZStream.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flatMapPar: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flatMapPar: bufferSize must be at least 1, but was -1"
            )
          },
          test("flatMapParSwitch: n") {
            for {
              zero     <- ints.flatMapParSwitch(0)(ZStream.succeed(_)).runDrain.exit
              negative <- ints.flatMapParSwitch(-1)(ZStream.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flatMapParSwitch: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flatMapParSwitch: n must be at least 1, but was -1"
            )
          },
          test("flatMapParSwitch: bufferSize") {
            for {
              zero     <- ints.flatMapParSwitch(2, 0)(ZStream.succeed(_)).runDrain.exit
              negative <- ints.flatMapParSwitch(2, -1)(ZStream.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flatMapParSwitch: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flatMapParSwitch: bufferSize must be at least 1, but was -1"
            )
          },
          test("flattenPar: n") {
            for {
              zero     <- ZStream(ints, ints).flattenPar(0).runDrain.exit
              negative <- ZStream(ints, ints).flattenPar(-1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flattenPar: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flattenPar: n must be at least 1, but was -1"
            )
          },
          test("flattenPar: outputBuffer") {
            for {
              zero     <- ZStream(ints, ints).flattenPar(2, 0).runDrain.exit
              negative <- ZStream(ints, ints).flattenPar(2, -1).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flattenPar: outputBuffer must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flattenPar: outputBuffer must be at least 1, but was -1"
            )
          },
          test("flattenStreamsPar: n") {
            for {
              zero     <- ZStream(ints, ints).via(ZPipeline.flattenStreamsPar[Any, Nothing, Int](0)).runDrain.exit
              negative <- ZStream(ints, ints).via(ZPipeline.flattenStreamsPar[Any, Nothing, Int](-1)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flattenStreamsPar: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flattenStreamsPar: n must be at least 1, but was -1"
            )
          },
          test("flattenStreamsPar: outputBuffer") {
            for {
              zero     <- ZStream(ints, ints).via(ZPipeline.flattenStreamsPar[Any, Nothing, Int](2, 0)).runDrain.exit
              negative <- ZStream(ints, ints).via(ZPipeline.flattenStreamsPar[Any, Nothing, Int](2, -1)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "flattenStreamsPar: outputBuffer must be at least 1, but was 0",
              negative.is(_.die).getMessage == "flattenStreamsPar: outputBuffer must be at least 1, but was -1"
            )
          },
          test("groupBy: buffer") {
            for {
              zero     <- ints.groupBy(i => Exit.succeed((i, i)), 0) { case (_, group) => group }.runDrain.exit
              negative <- ints.groupBy(i => Exit.succeed((i, i)), -1) { case (_, group) => group }.runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "groupBy: buffer must be at least 1, but was 0",
              negative.is(_.die).getMessage == "groupBy: buffer must be at least 1, but was -1"
            )
          },
          test("groupByKey: buffer") {
            for {
              zero     <- ints.groupByKey(identity, 0) { case (_, group) => group }.runDrain.exit
              negative <- ints.groupByKey(identity, -1) { case (_, group) => group }.runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "groupByKey: buffer must be at least 1, but was 0",
              negative.is(_.die).getMessage == "groupByKey: buffer must be at least 1, but was -1"
            )
          },
          test("mapZIOPar: n") {
            for {
              zero     <- ints.mapZIOPar(0)(Exit.succeed(_)).runDrain.exit
              negative <- ints.mapZIOPar(-1)(Exit.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapZIOPar: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapZIOPar: n must be at least 1, but was -1"
            )
          },
          test("mapZIOPar: bufferSize") {
            for {
              zero     <- ints.mapZIOPar(2, 0)(Exit.succeed(_)).runDrain.exit
              negative <- ints.mapZIOPar(2, -1)(Exit.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapZIOPar: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapZIOPar: bufferSize must be at least 1, but was -1"
            )
          },
          test("mapZIOParByKey: buffer") {
            for {
              zero     <- ints.mapZIOParByKey(identity, 0)(Exit.succeed(_)).runDrain.exit
              negative <- ints.mapZIOParByKey(identity, -1)(Exit.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "groupByKey: buffer must be at least 1, but was 0",
              negative.is(_.die).getMessage == "groupByKey: buffer must be at least 1, but was -1"
            )
          },
          test("mapZIOParUnordered: n") {
            for {
              zero     <- ints.mapZIOParUnordered(0)(Exit.succeed(_)).runDrain.exit
              negative <- ints.mapZIOParUnordered(-1)(Exit.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapZIOParUnordered: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapZIOParUnordered: n must be at least 1, but was -1"
            )
          },
          test("mapZIOParUnordered: bufferSize") {
            for {
              zero     <- ints.mapZIOParUnordered(2, 0)(Exit.succeed(_)).runDrain.exit
              negative <- ints.mapZIOParUnordered(2, -1)(Exit.succeed(_)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapZIOParUnordered: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapZIOParUnordered: bufferSize must be at least 1, but was -1"
            )
          },
          test("mergeAll: n") {
            for {
              zero     <- ZStream.mergeAll(0)(ints, ints).runDrain.exit
              negative <- ZStream.mergeAll(-1)(ints, ints).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mergeAll: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mergeAll: n must be at least 1, but was -1"
            )
          },
          test("mergeAll: outputBuffer") {
            for {
              zero     <- ZStream.mergeAll(2, 0)(ints, ints).runDrain.exit
              negative <- ZStream.mergeAll(2, -1)(ints, ints).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mergeAll: outputBuffer must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mergeAll: outputBuffer must be at least 1, but was -1"
            )
          }
        ),
        suite("channels")(
          test("mapOutZIOPar: n") {
            for {
              zero     <- ZStream.fromChannel(ints.channel.mapOutZIOPar(0)(Exit.succeed(_))).runDrain.exit
              negative <- ZStream.fromChannel(ints.channel.mapOutZIOPar(-1)(Exit.succeed(_))).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapOutZIOPar: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapOutZIOPar: n must be at least 1, but was -1"
            )
          },
          test("mapOutZIOPar: bufferSize") {
            for {
              zero     <- ZStream.fromChannel(ints.channel.mapOutZIOPar(2, 0)(Exit.succeed(_))).runDrain.exit
              negative <- ZStream.fromChannel(ints.channel.mapOutZIOPar(2, -1)(Exit.succeed(_))).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapOutZIOPar: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapOutZIOPar: bufferSize must be at least 1, but was -1"
            )
          },
          test("mapOutZIOParUnordered: n") {
            for {
              zero     <- ZStream.fromChannel(ints.channel.mapOutZIOParUnordered(0)(Exit.succeed(_))).runDrain.exit
              negative <- ZStream.fromChannel(ints.channel.mapOutZIOParUnordered(-1)(Exit.succeed(_))).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapOutZIOParUnordered: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapOutZIOParUnordered: n must be at least 1, but was -1"
            )
          },
          test("mapOutZIOParUnordered: bufferSize") {
            for {
              zero     <- ZStream.fromChannel(ints.channel.mapOutZIOParUnordered(2, 0)(Exit.succeed(_))).runDrain.exit
              negative <- ZStream.fromChannel(ints.channel.mapOutZIOParUnordered(2, -1)(Exit.succeed(_))).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mapOutZIOParUnordered: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mapOutZIOParUnordered: bufferSize must be at least 1, but was -1"
            )
          },
          test("mergeMap: n") {
            for {
              zero     <- ZStream.fromChannel(ints.channel.mergeMap(0)(ZChannel.write(_))).runDrain.exit
              negative <- ZStream.fromChannel(ints.channel.mergeMap(-1)(ZChannel.write(_))).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mergeAll: n must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mergeAll: n must be at least 1, but was -1"
            )
          },
          test("mergeMap: bufferSize") {
            for {
              zero     <- ZStream.fromChannel(ints.channel.mergeMap(2, 0)(ZChannel.write(_))).runDrain.exit
              negative <- ZStream.fromChannel(ints.channel.mergeMap(2, -1)(ZChannel.write(_))).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "mergeAll: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "mergeAll: bufferSize must be at least 1, but was -1"
            )
          }
        ),
        suite("text")(
          test("decodeCharsWith: bufSize") {
            for {
              zero     <- bytes.via(ZPipeline.decodeCharsWith(UTF_8, 0)).runDrain.exit
              negative <- bytes.via(ZPipeline.decodeCharsWith(UTF_8, -1)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "decodeCharsWith: bufSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "decodeCharsWith: bufSize must be at least 1, but was -1"
            )
          },
          test("decodeCharsWithDecoder: bufSize") {
            for {
              zero     <- bytes.via(ZPipeline.decodeCharsWithDecoder(UTF_8.newDecoder(), 0)).runDrain.exit
              negative <- bytes.via(ZPipeline.decodeCharsWithDecoder(UTF_8.newDecoder(), -1)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "decodeCharsWithDecoder: bufSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "decodeCharsWithDecoder: bufSize must be at least 1, but was -1"
            )
          },
          test("encodeCharsWith: bufferSize") {
            for {
              zero     <- chars.via(ZPipeline.encodeCharsWith(UTF_8, 0)).runDrain.exit
              negative <- chars.via(ZPipeline.encodeCharsWith(UTF_8, -1)).runDrain.exit
            } yield assertTrue(
              zero.is(_.die).getMessage == "encodeCharsWith: bufferSize must be at least 1, but was 0",
              negative.is(_.die).getMessage == "encodeCharsWith: bufferSize must be at least 1, but was -1"
            )
          }
        )
      ),
      test("the defect of a size is an IllegalArgumentException") {
        for {
          exit <- ints.rechunk(0).runDrain.exit
        } yield assertTrue(exit.is(_.die).isInstanceOf[IllegalArgumentException])
      },
      test("the defect of a capacity is an IllegalArgumentException") {
        for {
          exit <- ints.buffer(0).runDrain.exit
        } yield assertTrue(exit.is(_.die).isInstanceOf[IllegalArgumentException])
      },
      test("groupBy evaluates its buffer once per run") {
        var evaluations = 0
        val stream = ints.groupBy(
          i => Exit.succeed((i, i)), {
            evaluations += 1
            16
          }
        ) { case (_, group) => group }
        for {
          _ <- stream.runDrain
        } yield assertTrue(evaluations == 1)
      },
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
        test("buffer") {
          for {
            zero     <- ints.buffer(0).runDrain.exit
            negative <- ints.buffer(-1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        },
        test("bufferChunks") {
          for {
            zero     <- ints.bufferChunks(0).runDrain.exit
            negative <- ints.bufferChunks(-1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        },
        test("bufferDropping") {
          for {
            zero     <- ints.bufferDropping(0).runDrain.exit
            negative <- ints.bufferDropping(-1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        },
        test("bufferSliding") {
          for {
            zero     <- ints.bufferSliding(0).runDrain.exit
            negative <- ints.bufferSliding(-1).runDrain.exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        },
        test("broadcast") {
          for {
            zero     <- ZIO.scoped(ints.broadcast(1, 0)).exit
            negative <- ZIO.scoped(ints.broadcast(1, -1)).exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        },
        test("toHub") {
          for {
            zero     <- ZIO.scoped(ints.toHub(0)).exit
            negative <- ZIO.scoped(ints.toHub(-1)).exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        },
        test("toQueue") {
          for {
            zero     <- ZIO.scoped(ints.toQueue(0)).exit
            negative <- ZIO.scoped(ints.toQueue(-1)).exit
          } yield assertTrue(
            zero.is(_.die).getMessage == "The capacity must be at least 1, but was 0",
            negative.is(_.die).getMessage == "The capacity must be at least 1, but was -1"
          )
        }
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
}
