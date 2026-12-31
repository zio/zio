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
    suite("a tag that is already set")(
      test("is replaced by an inner ZIO.tagged") {
        val counter = Metric.counter("nestedTagged")
        for {
          tags <- ZIO.tagged(MetricLabel("key", "outer"), MetricLabel("other", "1")) {
                    for {
                      before <- ZIO.tags
                      _      <- ZIO.tagged("key", "inner")(counter.increment)
                      after  <- ZIO.tags
                    } yield (before, after)
                  }
          updated <- updatedTags("nestedTagged")
        } yield assertTrue(
          updated == Set(Set(MetricLabel("key", "inner"), MetricLabel("other", "1"))),
          tags._1 == Set(MetricLabel("key", "outer"), MetricLabel("other", "1")),
          tags._2 == tags._1
        )
      },
      test("is replaced by an inner ZIOAspect.tagged") {
        val counter = Metric.counter("nestedAspects").fromConst(1L)
        for {
          _       <- (ZIO.unit @@ counter.trackSuccess @@ tagged("key" -> "inner")) @@ tagged("key" -> "outer")
          updated <- updatedTags("nestedAspects")
        } yield assertTrue(updated == Set(Set(MetricLabel("key", "inner"))))
      },
      test("is replaced by ZIO.taggedScoped until the scope closes") {
        ZIO.tagged("key", "outer") {
          for {
            inner <- ZIO.scoped(ZIO.taggedScoped("key", "scoped") *> ZIO.taggedScoped("key", "inner") *> ZIO.tags)
            outer <- ZIO.tags
          } yield assertTrue(inner == Set(MetricLabel("key", "inner")), outer == Set(MetricLabel("key", "outer")))
        }
      },
      test("is replaced by the last Metric#tagged") {
        val labels  = Set(MetricLabel("key", "last"), MetricLabel("other", "1"))
        val counter = Metric.counter("taggedTwice").tagged(MetricLabel("key", "first"), MetricLabel("other", "1"))
        for {
          _       <- counter.tagged("key", "last").increment
          _       <- counter.contramap[Long](_ + 1).tagged("key", "last").update(1L)
          _       <- counter.map(_.count).tagged("key", "last").update(1L)
          _       <- counter.mapType(_ => ()).tagged("key", "last").update(1L)
          _       <- counter.zip(Metric.counter("zipped")).tagged("key", "last").update((1L, 1L))
          updated <- updatedTags("taggedTwice")
          zipped  <- updatedTags("zipped")
          state   <- Metric.counter("taggedTwice").tagged(labels).value
        } yield assertTrue(
          updated == Set(labels),
          zipped == Set(Set(MetricLabel("key", "last"))),
          state.count == 6.0
        )
      },
      test("is replaced by Metric#taggedWith, and by Metric#tagged after it") {
        val counter = Metric.counterInt("taggedWithTwice").fromConst(1).tagged("key", "static")
        val dynamic = counter.taggedWith[String](value => Set(MetricLabel("key", value)))
        for {
          _       <- dynamic.update("dynamic")
          _       <- dynamic.modify("dynamic")
          _       <- dynamic.taggedWith[String](_ => Set(MetricLabel("key", "last dynamic"))).update("dynamic")
          _       <- dynamic.tagged("key", "last static").update("dynamic")
          updated <- updatedTags("taggedWithTwice")
          state   <- counter.tagged("key", "dynamic").value
        } yield assertTrue(
          updated == Set("dynamic", "last dynamic", "last static").map(value => Set(MetricLabel("key", value))),
          state.count == 2.0
        )
      },
      test("in the fiber is replaced by the one of the metric") {
        val gauge   = Metric.gauge("metricAndFiber").tagged("key", "metric")
        val dynamic = Metric.gauge("metricAndFiber").taggedWith[Double](_ => Set(MetricLabel("key", "metric")))
        ZIO.tagged(MetricLabel("key", "fiber"), MetricLabel("other", "1")) {
          for {
            _       <- gauge.set(1.0)
            _       <- gauge.incrementBy(2.0)
            _       <- dynamic.modify(3.0)
            _       <- dynamic.taggedWith[Double](_ => Set.empty).modify(4.0)
            state   <- gauge.value
            updated <- updatedTags("metricAndFiber")
          } yield assertTrue(
            state.value == 10.0,
            updated == Set(Set(MetricLabel("key", "metric"), MetricLabel("other", "1")))
          )
        }
      },
      test("in a metric key is replaced by Metric#tagged") {
        val metric = Metric.fromMetricKey(MetricKey.counter("taggedKey").tagged("key", "first")).tagged("key", "last")
        for {
          _       <- metric.value
          updated <- updatedTags("taggedKey")
        } yield assertTrue(updated == Set(Set(MetricLabel("key", "last"))))
      },
      test("is replaced by the one of a joined fiber") {
        ZIO.scoped {
          for {
            fiber <- ZIO.taggedScoped("key", "child").fork
            tags  <- ZIO.tagged(MetricLabel("key", "parent"), MetricLabel("other", "1"))(fiber.join *> ZIO.tags)
          } yield assertTrue(tags == Set(MetricLabel("key", "child"), MetricLabel("other", "1")))
        }
      },
      test("in one of two parallel fibers is replaced by the one of the last fiber to finish") {
        ZIO.scoped {
          for {
            _    <- ZIO.taggedScoped("key", "left") <&> ZIO.taggedScoped("key", "right")
            tags <- ZIO.tags
          } yield assertTrue(tags == Set(MetricLabel("key", "left")) || tags == Set(MetricLabel("key", "right")))
        }
      },
      test("doesn't change the unit of a timer") {
        val timer = Metric.timer("timerInRegion", ChronoUnit.MILLIS)
        for {
          _       <- ZIO.tagged("time_unit", "fiber")(timer.update(1.second))
          updated <- updatedTags("timerInRegion")
        } yield assertTrue(updated == Set(Set(MetricLabel("time_unit", "millis"))))
      },
      test("is replaced by the last Metric#tagged of a metric that doesn't override tagged") {
        val counter = Metric.counterInt("customMetric")
        val custom = new Metric[Any, Int, MetricState.Counter] {
          val keyType = ()

          override private[zio] val unsafe: UnsafeAPI =
            new UnsafeAPI {
              override def update(in: Int, extraTags: Set[MetricLabel])(implicit unsafe: Unsafe): Unit =
                counter.unsafe.update(in, extraTags)

              override def value(extraTags: Set[MetricLabel])(implicit unsafe: Unsafe): MetricState.Counter =
                counter.unsafe.value(extraTags)

              override def modify(in: Int, extraTags: Set[MetricLabel])(implicit unsafe: Unsafe): Unit =
                counter.unsafe.modify(in, extraTags)
            }
        }
        val tagged = custom.tagged("key", "first").tagged("key", "last")
        for {
          _       <- ZIO.tagged("key", "fiber")(tagged.update(1))
          _       <- ZIO.tagged("key", "fiber")(tagged.modify(2))
          state   <- ZIO.tagged("key", "fiber")(tagged.value)
          updated <- updatedTags("customMetric")
        } yield assertTrue(updated == Set(Set(MetricLabel("key", "last"))), state.count == 3.0)
      }
    ),
    suite("update and modify")(
      test("die with the exception thrown by the update value") {
        val error   = new RuntimeException("boom")
        val counter = Metric.counter("throwingUpdate")
        val gauge   = Metric.gauge("throwingModify")
        for {
          updated  <- counter.update(throw error).exit
          modified <- gauge.modify(throw error).exit
        } yield assertTrue(updated == Exit.die(error), modified == Exit.die(error))
      },
      test("evaluate the update value each time the effect runs") {
        val counter   = Metric.counter("updateRuns")
        var evaluated = 0L
        val update    = counter.update { evaluated += 1; evaluated }
        for {
          before <- ZIO.succeed(evaluated)
          _      <- update
          _      <- update
          state  <- counter.value
        } yield assertTrue(before == 0L, evaluated == 2L, state.count == 3.0)
      }
    ),
    suite("a tagged metric")(
      test("has one state for each value of the tags of the fiber") {
        val counter = Metric.counter("taggedInRegion").tagged("key", "metric")
        for {
          _       <- counter.incrementBy(3L)
          _       <- ZIO.tagged("region", "1")(counter.incrementBy(5L))
          outside <- counter.value
          inside  <- ZIO.tagged("region", "1")(counter.value)
          updated <- updatedTags("taggedInRegion")
        } yield assertTrue(
          outside.count == 3.0,
          inside.count == 5.0,
          updated == Set(
            Set(MetricLabel("key", "metric")),
            Set(MetricLabel("key", "metric"), MetricLabel("region", "1"))
          )
        )
      },
      test("keeps the description of the metric") {
        val counter = Metric.counter("taggedDescription", "description").tagged("key", "value")
        for {
          _       <- counter.increment
          metrics <- ZIO.metrics
        } yield assertTrue(
          metrics.metrics.map(_.metricKey).filter(_.name == "taggedDescription").map(_.description) ==
            Set(Option("description"))
        )
      },
      test("modify uses the tags of the metric and of the fiber") {
        val gauge = Metric.gauge("taggedModify").tagged("key", "metric")
        for {
          _       <- ZIO.tagged("region", "1")(gauge.modify(1.0))
          _       <- ZIO.tagged("region", "1")(gauge.modify(2.0))
          state   <- ZIO.tagged("region", "1")(gauge.value)
          updated <- updatedTags("taggedModify")
        } yield assertTrue(
          state.value == 3.0,
          updated == Set(Set(MetricLabel("key", "metric"), MetricLabel("region", "1")))
        )
      },
      test("modify after contramap uses the tags of the metric and of the fiber") {
        val gauge = Metric.gauge("contramapModify").contramap[String](_.length.toDouble).tagged("key", "metric")
        for {
          _       <- ZIO.tagged("region", "1")(gauge.modify("a"))
          _       <- ZIO.tagged("region", "1")(gauge.modify("bc"))
          state   <- ZIO.tagged("region", "1")(gauge.value)
          updated <- updatedTags("contramapModify")
        } yield assertTrue(
          state.value == 3.0,
          updated == Set(Set(MetricLabel("key", "metric"), MetricLabel("region", "1")))
        )
      },
      test("modify after map uses the tags of the metric and of the fiber") {
        val gauge = Metric.gauge("mapModify").map(_.value).tagged("key", "metric")
        for {
          _       <- ZIO.tagged("region", "1")(gauge.modify(1.0))
          _       <- ZIO.tagged("region", "1")(gauge.modify(2.0))
          value   <- ZIO.tagged("region", "1")(gauge.value)
          updated <- updatedTags("mapModify")
        } yield assertTrue(
          value == 3.0,
          updated == Set(Set(MetricLabel("key", "metric"), MetricLabel("region", "1")))
        )
      },
      test("starts again from a new state after it was removed from the registry") {
        val counter = Metric.counter("taggedRemoved").tagged("key", "value")
        val key     = MetricKey.counter("taggedRemoved").tagged("key", "value")
        for {
          _       <- counter.incrementBy(3L)
          before  <- counter.value
          removed <- ZIO.succeed(Unsafe.unsafe(implicit unsafe => metricRegistry.remove(key)))
          _       <- counter.increment
          after   <- counter.value
        } yield assertTrue(before.count == 3.0, removed, after.count == 1.0)
      },
      test("notifies the listeners of an update with all the tags") {
        val counter  = Metric.counter("listenerUpdate").tagged("key", "value")
        val listener = new RecordingListener("listenerUpdate")
        for {
          _ <- withListener(listener) {
                 counter.incrementBy(2L) *> ZIO.tagged("region", "1")(counter.incrementBy(3L))
               }
        } yield {
          val key = MetricKey.counter("listenerUpdate").tagged("key", "value")
          assertTrue(listener.events == List(("update", key, 2.0), ("update", key.tagged("region", "1"), 3.0)))
        }
      },
      test("notifies the listeners of a modification with all the tags") {
        val gauge    = Metric.gauge("listenerModify").tagged("key", "value")
        val listener = new RecordingListener("listenerModify")
        for {
          _ <- withListener(listener) {
                 gauge.modify(2.0) *> ZIO.tagged("region", "1")(gauge.modify(3.0))
               }
        } yield {
          val key = MetricKey.gauge("listenerModify").tagged("key", "value")
          assertTrue(listener.events == List(("modify", key, 2.0), ("modify", key.tagged("region", "1"), 3.0)))
        }
      },
      test("builds its key once, not on each update") {
        val counter  = Metric.counter("counterKeyOnce").tagged("key", "value")
        val listener = new RecordingListener("counterKeyOnce")
        for {
          _ <- withListener(listener)(counter.increment *> counter.increment)
        } yield {
          val keys = listener.events.map(_._2)
          assertTrue(keys.size == 2, keys(0) eq keys(1))
        }
      },
      test("builds its key once when it is a timer") {
        val timer    = Metric.timer("timerKeyOnce", ChronoUnit.SECONDS, Chunk(1.0))
        val listener = new RecordingListener("timerKeyOnce")
        for {
          _ <- withListener(listener)(timer.update(1.second) *> timer.update(2.seconds))
        } yield {
          val keys = listener.events.map(_._2)
          assertTrue(keys.size == 2, keys(0) eq keys(1))
        }
      }
    ),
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
      test("tagged replaces the tag with the same key") {
        val key    = MetricKey.counter("counter", "description").tagged(MetricLabel("x", "a"), MetricLabel("y", "b"))
        val tagged = key.tagged("x", "c")
        assertTrue(
          tagged.tags == Set(MetricLabel("x", "c"), MetricLabel("y", "b")),
          tagged.description.contains("description"),
          key.tagged("x", "a") == key,
          key.tagged(Set.empty[MetricLabel]) eq key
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

  /**
   * The tags of each metric with the specified name that was updated or read.
   */
  private def updatedTags(name: String): UIO[Set[Set[MetricLabel]]] =
    ZIO.metrics.map(_.metrics.map(_.metricKey).filter(_.name == name).map(_.tags))

  private def withListener[A](listener: MetricListener)(effect: UIO[A]): UIO[A] =
    ZIO.acquireReleaseWith(ZIO.succeed(Unsafe.unsafe(implicit unsafe => MetricClient.addListener(listener))))(_ =>
      ZIO.succeed(Unsafe.unsafe(implicit unsafe => MetricClient.removeListener(listener)))
    )(_ => effect)

  /**
   * Records the events of the metrics with the specified name, oldest first.
   */
  private final class RecordingListener(name: String) extends MetricListener {
    private val recorded =
      new java.util.concurrent.atomic.AtomicReference(List.empty[(String, MetricKey.Untyped, Double)])

    def events: List[(String, MetricKey.Untyped, Double)] = recorded.get.reverse

    private def record(event: String, key: MetricKey.Untyped, value: Double): Unit =
      if (key.name == name) recorded.set((event, key, value) :: recorded.get)

    def modifyGauge(key: MetricKey[MetricKeyType.Gauge], value: Double)(implicit unsafe: Unsafe): Unit =
      record("modify", key, value)
    def updateGauge(key: MetricKey[MetricKeyType.Gauge], value: Double)(implicit unsafe: Unsafe): Unit =
      record("update", key, value)
    def updateCounter(key: MetricKey[MetricKeyType.Counter], value: Double)(implicit unsafe: Unsafe): Unit =
      record("update", key, value)
    def updateHistogram(key: MetricKey[MetricKeyType.Histogram], value: Double)(implicit unsafe: Unsafe): Unit =
      record("update", key, value)
    def updateFrequency(key: MetricKey[MetricKeyType.Frequency], value: String)(implicit unsafe: Unsafe): Unit = ()
    def updateSummary(key: MetricKey[MetricKeyType.Summary], value: Double, instant: java.time.Instant)(implicit
      unsafe: Unsafe
    ): Unit = ()
  }
}
