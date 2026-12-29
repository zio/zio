package zio

import zio.ZIOAspect._
import zio.internal.metrics.metricRegistry
import zio.metrics.MetricKeyType.Histogram
import zio.metrics._
import zio.test._

import java.time.temporal.ChronoUnit
import scala.runtime.ScalaRunTime

object MetricSpec extends ZIOBaseSpec {

  private val labels1 = Set(MetricLabel("x", "a"), MetricLabel("y", "b"))

  private def snapshotOf(name: String): UIO[Set[MetricPair.Untyped]] =
    ZIO.succeed(Unsafe.unsafe(implicit unsafe => metricRegistry.snapshot().filter(_.metricKey.name == name)))

  private def keysOf(pairs: Set[MetricPair.Untyped]): Set[MetricKey.Untyped] =
    pairs.map(pair => pair.metricKey: MetricKey.Untyped)

  def spec = suite("Metric")(
    suite("Counter")(
      test("custom increment as aspect") {
        val c = Metric.counter("c1").tagged(labels1).fromConst(1L)

        for {
          _     <- ZIO.unit @@ c
          _     <- ZIO.unit @@ c
          state <- c.value
        } yield assertTrue(state == MetricState.Counter(2.0))
      },
      test("direct increment") {
        val c = Metric.counter("c2").tagged(labels1)

        for {
          _     <- c.increment
          _     <- c.increment
          state <- c.value
        } yield assertTrue(state == MetricState.Counter(2.0))
      },
      test("custom increment by value as aspect") {
        val c = Metric.counter("c3").tagged(labels1)

        for {
          _     <- ZIO.succeed(10L) @@ c
          _     <- ZIO.succeed(5L) @@ c
          state <- c.value
        } yield assertTrue(state == MetricState.Counter(15.0))
      },
      test("count") {
        for {
          _     <- ZIO.unit @@ Metric.counter("c5").tagged(labels1).contramap[Unit](_ => 1)
          _     <- ZIO.unit @@ Metric.counter("c5").tagged(labels1).contramap[Unit](_ => 1)
          state <- Metric.counter("c5").tagged(labels1).value
        } yield assertTrue(
          state == MetricState.Counter(2.0)
        )
      },
      test("countValue") {
        for {
          _     <- ZIO.succeed(10L) @@ Metric.counter("c6").tagged(labels1)
          _     <- ZIO.succeed(5L) @@ Metric.counter("c6").tagged(labels1)
          state <- Metric.counter("c6").tagged(labels1).value
        } yield assertTrue(
          state == MetricState.Counter(15.0),
          state.count == 15.0
        )
      },
      test("countValueWith") {
        val c = Metric.counter("c7").tagged(labels1).contramap[String](_.length.toLong)
        for {
          _     <- ZIO.succeed("hello") @@ c
          _     <- ZIO.succeed("!") @@ c
          state <- c.value
        } yield assertTrue(
          state == MetricState.Counter(6.0),
          state.count == 6.0
        )
      },
      test("countErrors") {
        val c = Metric.counter("c8").contramap[Unit](_ => 1)

        for {
          _     <- (ZIO.unit @@ c *> ZIO.fail("error") @@ c).ignore
          state <- c.value
        } yield assertTrue(
          state == MetricState.Counter(1.0),
          state.count == 1.0
        )
      },
      test("count + taggedWith") {
        val base = Metric
          .counter("c10")
          .tagged(MetricLabel("static", "0"))
          .contramap[String](_ => 1)

        val c = base.taggedWith[String](string => Set(MetricLabel("dyn", string)))

        for {
          _     <- ZIO.succeed("hello") @@ c
          _     <- ZIO.succeed("!") @@ c
          _     <- ZIO.succeed("!") @@ c
          state <- base.tagged(MetricLabel("dyn", "!")).value
        } yield assertTrue(state == MetricState.Counter(2.0))
      },
      test("trackAll") {
        val base = Metric.counter("c11")
        val c    = base.trackAll(1)

        for {
          _     <- ZIO.succeed("tracked") @@ c
          _     <- ZIO.succeed("tracked") @@ c
          _     <- (ZIO.fail("tracked") @@ c).ignore
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(3.0),
          state.count == 3.0
        )
      },
      test("trackSuccess") {
        val base = Metric.counter("c12").contramap[String](_ => 1)
        val c    = base.trackSuccess

        for {
          _     <- ZIO.succeed("tracked") @@ c
          _     <- ZIO.succeed("tracked") @@ c
          _     <- (ZIO.fail("not tracked") @@ c).ignore
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(2.0),
          state.count == 2.0
        )
      },
      test("trackSuccessWith") {
        val base = Metric.counter("c13")
        val c    = base.trackSuccessWith[String](_ => 1)

        for {
          _     <- ZIO.succeed("tracked") @@ c
          _     <- ZIO.succeed("tracked") @@ c
          _     <- (ZIO.fail("not tracked") @@ c).ignore
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(2.0),
          state.count == 2.0
        )
      },
      test("trackError") {
        val base = Metric.counter("c14").contramap[String](_ => 1)
        val c    = base.trackError

        for {
          _     <- ZIO.succeed("not tracked") @@ c
          _     <- (ZIO.fail("tracked") @@ c).ignore
          _     <- (ZIO.fail("tracked") @@ c).ignore
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(2.0),
          state.count == 2.0
        )
      },
      test("trackErrorWith") {
        val base = Metric.counter("c15")
        val c    = base.trackErrorWith[String](_ => 1)

        for {
          _     <- ZIO.succeed("not tracked") @@ c
          _     <- (ZIO.fail("tracked") @@ c).ignore
          _     <- (ZIO.fail("tracked") @@ c).ignore
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(2.0),
          state.count == 2.0
        )
      },
      test("trackDefect") {
        val base = Metric.counter("c16").contramap[Throwable](_ => 1)
        val c    = base.trackDefect

        for {
          _     <- ZIO.succeed("not tracked") @@ c
          _     <- (ZIO.dieMessage("tracked") @@ c).exit
          _     <- (ZIO.dieMessage("tracked") @@ c).exit
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(2.0),
          state.count == 2.0
        )
      },
      test("trackDefectWith") {
        val base = Metric.counter("c17")
        val c    = base.trackDefectWith(_ => 1)

        for {
          _     <- ZIO.succeed("not tracked") @@ c
          _     <- (ZIO.dieMessage("tracked") @@ c).exit
          _     <- (ZIO.dieMessage("tracked") @@ c).exit
          state <- base.value
        } yield assertTrue(
          state == MetricState.Counter(2.0),
          state.count == 2.0
        )
      },
      test("trackDuration") {
        val base = Metric.counter("c18").contramap[Duration](_.toMillis)
        val c    = base.trackDuration

        for {
          _     <- TestClock.adjust(1.milliseconds) @@ c
          state <- base.value
        } yield assertTrue(
          state.count > 0.0
        )
      },
      test("trackDurationWith") {
        val base = Metric.counter("c19")
        val c    = base.trackDurationWith(_.toMillis)

        for {
          _     <- TestClock.adjust(1.milliseconds) @@ c
          state <- base.value
        } yield assertTrue(
          state.count > 0.0
        )
      }
    ),
    suite("Gauge")(
      test("custom set as aspect") {
        val g = Metric.gauge("g1").tagged(labels1)

        for {
          _     <- ZIO.succeed(1.0) @@ g
          _     <- ZIO.succeed(3.0) @@ g
          state <- g.value
        } yield assertTrue(state == MetricState.Gauge(3.0))
      },
      test("direct increment") {
        val g = Metric.gauge("g2").tagged(labels1)

        for {
          _     <- g.update(1.0)
          _     <- g.update(3.0)
          state <- g.value
        } yield assertTrue(state == MetricState.Gauge(3.0))
      },
      test("custom adjust as aspect") {
        val g = Metric.gauge("g3").tagged(labels1)

        for {
          _     <- ZIO.succeed(10.0) @@ g
          _     <- ZIO.succeed(5.0) @@ g
          state <- g.value
        } yield assertTrue(state == MetricState.Gauge(5.0))
      },
      test("direct adjust") {
        val g = Metric.gauge("g4").tagged(labels1)

        for {
          _     <- g.update(10.0)
          _     <- g.update(5.0)
          state <- g.value
        } yield assertTrue(state == MetricState.Gauge(5.0))
      },
      test("setGauge") {
        val g5 = Metric.gauge("g5").tagged(labels1)

        for {
          _     <- ZIO.succeed(1.0) @@ g5
          _     <- ZIO.succeed(3.0) @@ g5
          state <- g5.value
        } yield assertTrue(state == MetricState.Gauge(3.0))
      },
      test("setGaugeWith") {
        val g = Metric.gauge("g7").tagged(labels1).contramap[Int](_.toDouble)
        for {
          _     <- ZIO.succeed(1) @@ g
          _     <- ZIO.succeed(3) @@ g
          state <- g.value
        } yield assertTrue(state == MetricState.Gauge(3.0))
      },
      test("increment gauge") {
        val g = Metric.gauge("g8").tagged(labels1).contramap[Int](_.toDouble)
        for {
          _     <- ZIO.collectAllPar(Chunk.fill(100)(g.increment))
          state <- g.value
        } yield assertTrue(state == MetricState.Gauge(100.0))
      }
    ),
    suite("Histogram")(
      test("custom observe as aspect") {
        val h = Metric.histogram("h1", Histogram.Boundaries.linear(0, 1.0, 10)).tagged(labels1)

        for {
          _     <- ZIO.succeed(1.0) @@ h
          _     <- ZIO.succeed(3.0) @@ h
          state <- h.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("direct observe") {
        val h = Metric.histogram("h2", Histogram.Boundaries.linear(0, 1.0, 10)).tagged(labels1)

        for {
          _     <- h.update(1.0)
          _     <- h.update(3.0)
          state <- h.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("observeHistogram") {
        val h = Metric
          .histogram("h4", Histogram.Boundaries.linear(0, 1.0, 10))
          .tagged(labels1)

        for {
          _     <- ZIO.succeed(1.0) @@ h
          _     <- ZIO.succeed(3.0) @@ h
          state <- h.value
        } yield assertTrue(
          state.count == 2L,
          state.sum == 4.0,
          state.min == 1.0,
          state.max == 3.0
        )
      },
      test("observeHistogramWith") {
        val h = Metric
          .histogram("h5", Histogram.Boundaries.linear(0, 1.0, 10))
          .tagged(labels1)
          .contramap[String](_.length.toDouble)

        for {
          _     <- ZIO.succeed("x") @@ h
          _     <- ZIO.succeed("xyz") @@ h
          state <- h.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("observeHistogramWith + taggedWith") {
        val boundaries = Histogram.Boundaries.linear(0, 1.0, 10)

        val base = Metric
          .histogram("h6", boundaries)
          .tagged(labels1)
          .contramap[String](_.length.toDouble)

        val h = base.taggedWith[String](s => Set(MetricLabel("dyn", s)))

        for {
          _  <- ZIO.succeed("x") @@ h
          _  <- ZIO.succeed("xyz") @@ h
          r0 <- base.value
          r1 <- base.tagged(MetricLabel("dyn", "x")).value
          r2 <- base.tagged(MetricLabel("dyn", "xyz")).value
        } yield assertTrue(r0.count == 0L, r1.count == 1L, r2.count == 1L)
      },
      test("linear boundaries") {
        val expected = Chunk(10, 20, 30, 40, 50, 60, 70, 80, 90).map(_.toDouble) :+ Double.MaxValue
        val actual   = Histogram.Boundaries.linear(0, 10, 10).values
        assertTrue(actual == expected)
      },
      test("exponential boundaries") {
        val expected = Chunk(1, 2, 4, 8, 16, 32, 64, 128, 256, 512).map(_.toDouble) :+ Double.MaxValue
        val actual   = Histogram.Boundaries.exponential(1, 2, 10).values
        assertTrue(actual == expected)
      },
      test("custom boundaries without zero and negative values") {
        val expected = Chunk(10, 20).map(_.toDouble) :+ Double.MaxValue
        val actual   = Histogram.Boundaries.fromChunk(Chunk(-10, 0, 10, 20)).values
        assertTrue(actual == expected)
      }
    ),
    suite("Summary")(
      test("custom observe as aspect") {
        val s = Metric
          .summary("s1", 1.minute, 10, 0.0, Chunk(0.0, 1.0, 10.0))
          .tagged(labels1)

        for {
          _     <- ZIO.succeed(1.0) @@ s
          _     <- ZIO.succeed(3.0) @@ s
          state <- s.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("direct observe") {
        val s = Metric
          .summary("s2", 1.minute, 10, 0.0, Chunk(0.0, 1.0, 10.0))
          .tagged(labels1)

        for {
          _     <- s.update(1.0)
          _     <- s.update(3.0)
          state <- s.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("observeSummary") {
        val s = Metric
          .summary("s3", 1.minute, 10, 0.0, Chunk(0.0, 1.0, 10.0))
          .tagged(labels1)

        for {
          _     <- ZIO.succeed(1.0) @@ s
          _     <- ZIO.succeed(3.0) @@ s
          state <- s.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("observeSummaryWith") {
        val s = Metric
          .summary("s4", 1.minute, 10, 0.0, Chunk(0.0, 1.0, 10.0))
          .tagged(labels1)
          .contramap[String](_.length.toDouble)

        for {
          _     <- ZIO.succeed("x") @@ s
          _     <- ZIO.succeed("xyz") @@ s
          state <- s.value
        } yield assertTrue(state.count == 2L, state.sum == 4.0, state.min == 1.0, state.max == 3.0)
      },
      test("observeSummaryWith + taggedWith") {
        val s0 = Metric
          .summary("s6", 1.minute, 10, 0.0, Chunk(0.0, 1.0, 10.0))
          .tagged(labels1)
          .contramap[String](_.length.toDouble)

        val s = s0.taggedWith[String](s => Set(MetricLabel("dyn", s)))

        for {
          _  <- ZIO.succeed("x") @@ s
          _  <- ZIO.succeed("xyz") @@ s
          r0 <- s0.value
          r1 <- s0.tagged(MetricLabel("dyn", "x")).value
          r2 <- s0.tagged(MetricLabel("dyn", "xyz")).value
        } yield assertTrue(r0.count == 0L, r1.count == 1L, r2.count == 1L)
      }
    ),
    suite("Frequency")(
      test("custom observe as aspect") {
        val sc = Metric
          .frequency("sc1")
          .tagged(labels1)

        for {
          _     <- ZIO.succeed("hello") @@ sc
          _     <- ZIO.succeed("hello") @@ sc
          _     <- ZIO.succeed("world") @@ sc
          state <- sc.value
        } yield assertTrue(
          state.occurrences.toSet == Set("hello" -> 2L, "world" -> 1L)
        )
      },
      test("direct observe") {
        val sc = Metric
          .frequency("sc2")
          .tagged(labels1)

        for {
          _     <- sc.update("hello")
          _     <- sc.update("hello")
          _     <- sc.update("world")
          state <- sc.value
        } yield assertTrue(
          state.occurrences.toSet == Set("hello" -> 2L, "world" -> 1L)
        )
      },
      test("occurrences") {
        val sc = Metric
          .frequency("sc3")
          .tagged(labels1)

        for {
          _     <- ZIO.succeed("hello") @@ sc
          _     <- ZIO.succeed("hello") @@ sc
          _     <- ZIO.succeed("world") @@ sc
          state <- sc.value
        } yield assertTrue(
          state.occurrences.toSet == Set("hello" -> 2L, "world" -> 1L)
        )
      },
      test("occurrencesWith") {
        val sc = Metric
          .frequency("sc4")
          .tagged(labels1)
          .contramap[Int](_.toString)

        for {
          _     <- ZIO.succeed(1) @@ sc
          _     <- ZIO.succeed(1) @@ sc
          _     <- ZIO.succeed(100) @@ sc
          state <- sc.value
        } yield assertTrue(state.occurrences.toSet == Set("1" -> 2L, "100" -> 1L))
      },
      test("occurrences + taggedWith") {
        val sc0 = Metric
          .frequency("sc6")
          .tagged(labels1)

        val sc = sc0.taggedWith[String](s => Set(MetricLabel("dyn", s)))

        for {
          _  <- ZIO.succeed("hello") @@ sc
          _  <- ZIO.succeed("hello") @@ sc
          _  <- ZIO.succeed("world") @@ sc
          r0 <- sc0.value
          r1 <- sc0.tagged(MetricLabel("dyn", "hello")).value
          r2 <- sc0.tagged(MetricLabel("dyn", "world")).value
        } yield assertTrue(
          r0.occurrences.toSet.isEmpty,
          r1.occurrences.toSet == Set("hello" -> 2L),
          r2.occurrences.toSet == Set("world" -> 1L)
        )
      }
    ),
    test("tags are a region setting") {
      val counter = Metric.counter("counter")
      for {
        _     <- counter.increment @@ tagged("key" -> "value")
        state <- counter.tagged(MetricLabel("key", "value")).value
      } yield assertTrue(state == MetricState.Counter(1L))
    },
    test("timer") {
      val timer               = Metric.timer("timer", ChronoUnit.MILLIS)
      val timerWithBoundaries = Metric.timer("timer", ChronoUnit.MILLIS, Chunk(0.1, 0.2, 0.3))
      for {
        _ <- ZIO.unit @@ timer.trackDuration
        _ <- ZIO.unit @@ timerWithBoundaries.trackDuration
      } yield assertCompletes
    },
    test("timer with duration smaller than the unit") {
      val timer = Metric.timer("timer", ChronoUnit.SECONDS)
      for {
        _         <- TestClock.adjust(1.milliseconds) @@ timer.trackDuration
        histogram <- timer.value
      } yield assertTrue(histogram.sum > 0d)
    },
    suite("MetricKey")(
      test("equal keys have equal and stable hash codes") {
        val boundaries = Histogram.Boundaries.exponential(0.001, 2.0, 20)
        val key1       = MetricKey.histogram("histogram", boundaries)
        val key2       = MetricKey.histogram("histogram", Histogram.Boundaries.exponential(0.001, 2.0, 20))
        val summary1   = MetricKeyType.Summary(1.minute, 10, 0.01, Chunk(0.5, 0.99))
        val summary2   = MetricKeyType.Summary(1.minute, 10, 0.01, Chunk(0.5, 0.99))
        assertTrue(
          key1 == key2,
          key1.hashCode == key2.hashCode,
          key1.hashCode == key1.hashCode,
          key1.hashCode == ScalaRunTime._hashCode((key1.name, key1.keyType, key1.tags, key1.description)),
          boundaries.hashCode == Histogram.Boundaries.exponential(0.001, 2.0, 20).hashCode,
          boundaries.hashCode != Histogram.Boundaries.exponential(0.001, 2.0, 10).hashCode,
          summary1.hashCode == summary2.hashCode,
          summary1.hashCode != summary1.copy(maxSize = 11).hashCode
        )
      },
      test("tagged and copied keys hash from their own fields") {
        val key    = MetricKey.counter("counter", "description")
        val hashed = key.hashCode
        val tagged = key.tagged("x", "a")
        val copied = key.copy(name = "other")
        def expected(key: MetricKey[Any]): Int =
          ScalaRunTime._hashCode((key.name, key.keyType, key.tags, key.description))
        assertTrue(
          tagged.hashCode == expected(tagged),
          tagged.hashCode == MetricKey.counter("counter", "description").tagged("x", "a").hashCode,
          tagged.hashCode != hashed,
          copied.hashCode == expected(copied),
          copied.hashCode != hashed,
          key.hashCode == hashed
        )
      },
      test("a key with a description includes it in its hash code") {
        val keys = List(
          MetricKey.counter("key", "description"),
          MetricKey.frequency("key", "description"),
          MetricKey.gauge("key", "description"),
          MetricKey.histogram("key", "description", Histogram.Boundaries.linear(0, 1, 3)),
          MetricKey.summary("key", "description", 1.minute, 10, 0.01, Chunk(0.5))
        )
        assertTrue(
          keys.forall(key =>
            key.hashCode == ScalaRunTime._hashCode((key.name, key.keyType, key.tags, Some("description")))
          ),
          MetricKey.counter("key", "description").hashCode != MetricKey.counter("key").hashCode
        )
      }
    ),
    test("metrics with description") {
      val name = "counterName"

      val counter1 = Metric.counter(name)
      val counter2 = Metric.counter(name, "description1")
      val counter3 = Metric.counter(name, "description2")

      for {
        _        <- counter1.update(1L)
        _        <- counter2.update(1L)
        _        <- counter3.update(1L)
        r1       <- counter1.value
        r2       <- counter2.value
        r3       <- counter3.value
        snapshot <- ZIO.succeed(Unsafe.unsafe(implicit unsafe => metricRegistry.snapshot()))
        pair1    <- ZIO.fromOption(snapshot.find(_.metricKey == MetricKey.counter(name)))
        pair2    <- ZIO.fromOption(snapshot.find(_.metricKey == MetricKey.counter(name, "description1")))
        pair3    <- ZIO.fromOption(snapshot.find(_.metricKey == MetricKey.counter(name, "description2")))
      } yield assertTrue(
        r1 == MetricState.Counter(1.0),
        r2 == MetricState.Counter(1.0),
        r3 == MetricState.Counter(1.0),
        pair1.metricState == MetricState.Counter(1.0),
        pair1.metricKey.description.isEmpty,
        pair2.metricState == MetricState.Counter(1.0),
        pair2.metricKey.description.contains("description1"),
        pair2.metricKey.toString == "MetricKey(counterName,Counter,Set(),Some(description1))",
        pair3.metricState == MetricState.Counter(1.0),
        pair3.metricKey.description.contains("description2")
      )
    },
    suite("update, modify and value")(
      test("die with the exception thrown by the update value") {
        val error   = new RuntimeException("boom")
        val counter = Metric.counter("update-throws")
        val gauge   = Metric.gauge("modify-throws")
        for {
          updateExit <- counter.update(throw error).exit
          modifyExit <- gauge.modify(throw error).exit
          recovered  <- counter.update(throw error).as(Option.empty[Throwable]).catchAllDefect(t => ZIO.some(t))
          counted    <- counter.value
          gauged     <- gauge.value
        } yield assertTrue(
          updateExit.causeOption.flatMap(_.dieOption).contains(error),
          modifyExit.causeOption.flatMap(_.dieOption).contains(error),
          recovered.contains(error),
          counted.count == 0.0,
          gauged.value == 0.0
        )
      },
      test("update each time the effect runs, not when it is built") {
        val counter   = Metric.counter("update-runs")
        val gauge     = Metric.gauge("modify-runs")
        var evaluated = 0
        val update    = counter.update { evaluated += 1; 1L }
        val modify    = gauge.modify(2.0)
        for {
          before   <- counter.value
          gauged0  <- gauge.value
          built     = evaluated
          _        <- update
          _        <- update
          _        <- modify *> modify
          after    <- counter.value
          gauged   <- gauge.value
          withTags <- counter.tagged("key", "value").value
          _        <- ZIO.tagged("key", "value")(update)
          tagged   <- counter.tagged("key", "value").value
        } yield assertTrue(
          before.count == 0.0,
          gauged0.value == 0.0,
          built == 0,
          after.count == 2.0,
          gauged.value == 4.0,
          withTags.count == 0.0,
          tagged.count == 1.0,
          evaluated == 3
        )
      },
      test("value reads the state with the tags of the fiber") {
        val counter = Metric.counter("value-fiber-tags")
        for {
          _        <- counter.update(3L)
          _        <- ZIO.tagged("key", "value")(counter.update(5L))
          untagged <- counter.value
          tagged   <- ZIO.tagged("key", "value")(counter.value)
        } yield assertTrue(untagged.count == 3.0, tagged.count == 5.0)
      }
    ),
    suite("tagged metric keys")(
      test("a timer updates the key tagged with its time unit") {
        val name  = "tagged-keys-timer"
        val timer = Metric.timer(name, ChronoUnit.MILLIS)
        val key = MetricKey
          .histogram(name, Histogram.Boundaries.fromChunk(Chunk.iterate(1.0, 64)(_ * 2.0)))
          .tagged("time_unit", "millis")
        for {
          _     <- ZIO.foreachDiscard(1 to 5)(i => timer.update(i.millis))
          _     <- ZIO.tagged("key", "value")(ZIO.foreachDiscard(1 to 3)(i => timer.update(i.millis)))
          pairs <- snapshotOf(name)
        } yield assertTrue(
          keysOf(pairs) == Set[MetricKey.Untyped](key, key.tagged("key", "value")),
          pairs.forall(_.metricKey.description.isEmpty),
          pairs.collect { case MetricPair(k, s: MetricState.Histogram) if k == key => s.count } == Set(5L),
          pairs.collect { case MetricPair(k, s: MetricState.Histogram) if k != key => s.count } == Set(3L),
          pairs.collect { case MetricPair(k, s: MetricState.Histogram) if k == key => s.sum } == Set(15.0)
        )
      },
      test("a tagged counter updates the key with all of its tags") {
        val name    = "tagged-keys-counter"
        val counter = Metric.counter(name, "description").tagged("a", "1").tagged(MetricLabel("b", "2"))
        val key     = MetricKey.counter(name, "description").tagged(MetricLabel("a", "1"), MetricLabel("b", "2"))
        for {
          _     <- ZIO.foreachDiscard(1 to 4)(_ => counter.increment)
          _     <- ZIO.tagged("c", "3")(ZIO.foreachDiscard(1 to 2)(_ => counter.increment))
          _     <- ZIO.tagged("a", "1")(counter.increment)
          value <- counter.value
          inTag <- ZIO.tagged("c", "3")(counter.value)
          pairs <- snapshotOf(name)
        } yield assertTrue(
          keysOf(pairs) == Set[MetricKey.Untyped](key, key.tagged("c", "3")),
          pairs.forall(_.metricKey.description.contains("description")),
          pairs.collect { case MetricPair(k, s: MetricState.Counter) if k == key => s.count } == Set(5.0),
          pairs.collect { case MetricPair(k, s: MetricState.Counter) if k != key => s.count } == Set(2.0),
          value.count == 5.0,
          inTag.count == 2.0
        )
      },
      test("contramap, fromConst and tagged commute") {
        val name = "tagged-keys-contramap"
        val base = Metric.counterDouble(name)
        val m1   = base.contramap[String](_.length.toDouble).tagged("a", "1")
        val m2   = base.tagged("a", "1").contramap[String](_.length.toDouble)
        val m3   = base.fromConst(10.0).tagged("a", "1").tagged("b", "2")
        val key  = MetricKey.counter(name).tagged("a", "1")
        for {
          _     <- m1.update("abc")
          _     <- m2.update("de")
          _     <- m3.update(())
          v1    <- m1.value
          v3    <- m3.value
          pairs <- snapshotOf(name)
        } yield assertTrue(
          keysOf(pairs) == Set[MetricKey.Untyped](key, key.tagged("b", "2")),
          v1.count == 5.0,
          v3.count == 10.0,
          m1.keyType == MetricKeyType.Counter,
          m3.keyType == MetricKeyType.Counter
        )
      },
      test("other metrics keep their tags") {
        val name    = "tagged-keys-others"
        val mapped  = Metric.gauge(name).map(_.value).tagged("a", "1")
        val dynamic = Metric.gauge(name).taggedWith[Double](d => Set(MetricLabel("d", d.toString))).tagged("a", "1")
        for {
          _     <- mapped.update(1.0)
          _     <- dynamic.update(2.5)
          value <- mapped.value
          pairs <- snapshotOf(name)
        } yield assertTrue(
          keysOf(pairs) == Set[MetricKey.Untyped](
            MetricKey.gauge(name).tagged("a", "1"),
            MetricKey.gauge(name).tagged(MetricLabel("a", "1"), MetricLabel("d", "2.5"))
          ),
          value == 1.0
        )
      },
      test("a tagged metric looks its key up in the registry on each update") {
        val name    = "tagged-keys-removed"
        val counter = Metric.counter(name).tagged("a", "1")
        val key     = MetricKey.counter(name).tagged("a", "1")
        for {
          _       <- counter.incrementBy(3L)
          before  <- counter.value
          removed <- ZIO.succeed(Unsafe.unsafe(implicit unsafe => metricRegistry.remove(key)))
          _       <- counter.increment
          after   <- counter.value
        } yield assertTrue(before.count == 3.0, removed, after.count == 1.0)
      },
      test("listeners see the full key of each update") {
        val name    = "tagged-keys-listener"
        val counter = Metric.counter(name).tagged("a", "1")
        val timer   = Metric.timer(name, ChronoUnit.SECONDS, Chunk(1.0))
        val key     = MetricKey.counter(name).tagged("a", "1")
        val timeKey =
          MetricKey.histogram(name, Histogram.Boundaries.fromChunk(Chunk(1.0))).tagged("time_unit", "seconds")
        val events = new java.util.concurrent.atomic.AtomicReference(List.empty[(MetricKey.Untyped, Double)])
        val listener = new MetricListener {
          def modifyGauge(key: MetricKey[MetricKeyType.Gauge], value: Double)(implicit unsafe: Unsafe): Unit = ()
          def updateHistogram(key: MetricKey[MetricKeyType.Histogram], value: Double)(implicit unsafe: Unsafe): Unit =
            if (key.name == name) events.set((key, value) :: events.get)
          def updateGauge(key: MetricKey[MetricKeyType.Gauge], value: Double)(implicit unsafe: Unsafe): Unit = ()
          def updateFrequency(key: MetricKey[MetricKeyType.Frequency], value: String)(implicit unsafe: Unsafe): Unit =
            ()
          def updateSummary(key: MetricKey[MetricKeyType.Summary], value: Double, instant: java.time.Instant)(implicit
            unsafe: Unsafe
          ): Unit = ()
          def updateCounter(key: MetricKey[MetricKeyType.Counter], value: Double)(implicit unsafe: Unsafe): Unit =
            if (key.name == name) events.set((key, value) :: events.get)
        }
        ZIO.acquireReleaseWith(ZIO.succeed(Unsafe.unsafe(implicit unsafe => MetricClient.addListener(listener))))(_ =>
          ZIO.succeed(Unsafe.unsafe(implicit unsafe => MetricClient.removeListener(listener)))
        ) { _ =>
          for {
            _ <- counter.incrementBy(2L)
            _ <- ZIO.tagged("b", "2")(counter.increment)
            _ <- timer.update(2.seconds)
          } yield assertTrue(
            events.get.reverse == List[(MetricKey.Untyped, Double)](
              (key, 2.0),
              (key.tagged("b", "2"), 1.0),
              (timeKey, 2.0)
            )
          )
        }
      },
      test("listeners see the same key instance on each update of a tagged metric") {
        val name        = "tagged-keys-instance"
        val counter     = Metric.counter(name).tagged("a", "1")
        val timer       = Metric.timer(name, ChronoUnit.SECONDS, Chunk(1.0))
        val counterKeys = new java.util.concurrent.atomic.AtomicReference(List.empty[MetricKey.Untyped])
        val timerKeys   = new java.util.concurrent.atomic.AtomicReference(List.empty[MetricKey.Untyped])
        val listener = new MetricListener {
          def modifyGauge(key: MetricKey[MetricKeyType.Gauge], value: Double)(implicit unsafe: Unsafe): Unit = ()
          def updateHistogram(key: MetricKey[MetricKeyType.Histogram], value: Double)(implicit unsafe: Unsafe): Unit =
            if (key.name == name) timerKeys.set(key :: timerKeys.get)
          def updateGauge(key: MetricKey[MetricKeyType.Gauge], value: Double)(implicit unsafe: Unsafe): Unit = ()
          def updateFrequency(key: MetricKey[MetricKeyType.Frequency], value: String)(implicit unsafe: Unsafe): Unit =
            ()
          def updateSummary(key: MetricKey[MetricKeyType.Summary], value: Double, instant: java.time.Instant)(implicit
            unsafe: Unsafe
          ): Unit = ()
          def updateCounter(key: MetricKey[MetricKeyType.Counter], value: Double)(implicit unsafe: Unsafe): Unit =
            if (key.name == name) counterKeys.set(key :: counterKeys.get)
        }
        ZIO.acquireReleaseWith(ZIO.succeed(Unsafe.unsafe(implicit unsafe => MetricClient.addListener(listener))))(_ =>
          ZIO.succeed(Unsafe.unsafe(implicit unsafe => MetricClient.removeListener(listener)))
        ) { _ =>
          for {
            _ <- counter.increment *> counter.increment
            _ <- timer.update(1.second) *> timer.update(2.seconds)
          } yield {
            val sameCounterKey = counterKeys.get match {
              case first :: second :: Nil => first eq second
              case _                      => false
            }
            val sameTimerKey = timerKeys.get match {
              case first :: second :: Nil => first eq second
              case _                      => false
            }
            assertTrue(sameCounterKey, sameTimerKey)
          }
        }
      }
    ),
    test("equal histogram and summary states have the same hash code") {
      def histogram(count: Long) =
        MetricState.Histogram(Chunk((1.0, 1L), (2.0, count)), count, min = 0.5, max = 1.5, sum = 2.0)
      def summary(sum: Double) =
        MetricState.Summary(0.1, Chunk((0.5, Some(1.0)), (0.9, None)), count = 2L, min = 0.5, max = 1.5, sum)

      assertTrue(
        histogram(2L) == histogram(2L),
        histogram(2L).hashCode == histogram(2L).hashCode,
        histogram(2L).hashCode != histogram(3L).hashCode,
        summary(2.0) == summary(2.0),
        summary(2.0).hashCode == summary(2.0).hashCode,
        summary(0.0) == summary(-0.0),
        summary(0.0).hashCode == summary(-0.0).hashCode,
        summary(2.0).hashCode != summary(3.0).hashCode
      )
    },
    test("trackDurationWith propagates regional tags") {
      val metric = Metric.timer("timer", ChronoUnit.MILLIS)
      val aspect = metric.trackDuration
      for {
        _     <- ZIO.tagged("key", "value")(ZIO.unit @@ aspect)
        value <- metric.tagged("key", "value").value
        count  = value.count
      } yield assertTrue(count == 1L)
    }
  )
}
