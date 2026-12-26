package zio.internal.metrics

import zio._
import zio.test._
import zio.test.TestAspect._
import zio.metrics._

object ConcurrentSummarySpec extends ZIOBaseSpec {
  private def summaryOf(maxSize: Int, maxAge: Duration, quantiles: Chunk[Double]): MetricHook.Summary =
    ConcurrentMetricHooks.summary(MetricKey.summary("test", maxAge, maxSize, error = 0.0, quantiles))

  override def spec: Spec[Environment, Any] =
    suite("ConcurrentSummary")(
      test("single observe works with maxSize = 0") {
        val summary = ConcurrentMetricHooks.summary(
          MetricKey.summary(name = "test", maxSize = 0, maxAge = 10.seconds, error = 0.0, quantiles = Chunk.empty)
        )
        val observe = Clock.instant.flatMap(now => ZIO.attempt(summary.update((11.0, now))))

        for {
          _        <- observe
          snapshot <- ZIO.attempt(summary.get())
        } yield assertTrue(
          snapshot.quantiles.isEmpty,
          snapshot.count == 1L,
          snapshot.sum == 11.0
        )
      },
      test("single observe works with arbitrary maxSize") {
        check(Gen.int(0, 100000)) { maxSize =>
          val summary = ConcurrentMetricHooks.summary(
            MetricKey.summary(
              name = "test",
              maxAge = 10.seconds,
              maxSize = maxSize,
              error = 0.0,
              quantiles = Chunk.empty
            )
          )
          val observe = Clock.instant.flatMap(now => ZIO.attempt(summary.update(11.0 -> now)))

          for {
            _        <- observe
            snapshot <- ZIO.attempt(summary.get())
          } yield assertTrue(
            snapshot.quantiles.length <= 1,
            snapshot.count == 1L,
            snapshot.sum == 11.0
          )
        }
      },
      test("a snapshot sorts the samples of the window and ignores the slots that are still empty") {
        for {
          now     <- ZIO.succeed(java.time.Instant.now())
          summary  = summaryOf(maxSize = 10, maxAge = 1.hour, quantiles = Chunk(0.0, 0.5, 1.0))
          _        = List(3.0, 1.0, 2.0).foreach(v => summary.update((v, now)))
          snapshot = summary.get()
        } yield assertTrue(snapshot.quantiles == Chunk((0.0, Some(1.0)), (0.5, Some(2.0)), (1.0, Some(3.0))))
      },
      test("a snapshot keeps only the last maxSize samples") {
        for {
          now     <- ZIO.succeed(java.time.Instant.now())
          summary  = summaryOf(maxSize = 3, maxAge = 1.hour, quantiles = Chunk(0.0, 1.0))
          _        = (1 to 10).foreach(i => summary.update((i.toDouble, now)))
          snapshot = summary.get()
        } yield assertTrue(
          snapshot.quantiles == Chunk((0.0, Some(8.0)), (1.0, Some(10.0))),
          snapshot.count == 10L
        )
      },
      test("a snapshot leaves out the samples that are too old or in the future") {
        for {
          now     <- ZIO.succeed(java.time.Instant.now())
          summary  = summaryOf(maxSize = 10, maxAge = 1.hour, quantiles = Chunk(0.0, 1.0))
          _        = summary.update((1.0, now.minusSeconds(7200)))
          _        = summary.update((2.0, now.minusSeconds(60)))
          _        = summary.update((3.0, now.plusSeconds(7200)))
          snapshot = summary.get()
        } yield assertTrue(snapshot.quantiles == Chunk((0.0, Some(2.0)), (1.0, Some(2.0))))
      },
      test("a maxAge longer than the range of Instant keeps every past sample") {
        for {
          now     <- ZIO.succeed(java.time.Instant.now())
          summary  = summaryOf(maxSize = 10, maxAge = Duration.fromSeconds(Long.MaxValue), quantiles = Chunk(0.5))
          _        = summary.update((1.0, now.minusSeconds(7200)))
          snapshot = summary.get()
        } yield assertTrue(snapshot.quantiles == Chunk((0.5, Some(1.0))))
      },
      test("isWithinMaxAge agrees with Duration.fromInterval") {
        val seconds  = Gen.long(-3L, 3L)
        val nanos    = Gen.elements(0L, 1L, 499999999L, 500000000L, 999999999L)
        val instants = seconds.zipWith(nanos)((s, n) => java.time.Instant.ofEpochSecond(s, n))
        val maxAges  = seconds.zipWith(nanos)((s, n) => java.time.Duration.ofSeconds(s, n))

        check(instants, instants, maxAges) { (instant, now, maxAge) =>
          val age      = Duration.fromInterval(instant, now)
          val expected = !age.isNegative && age.compareTo(maxAge) <= 0
          assertTrue(isWithinMaxAge(instant, now, maxAge) == expected)
        }
      },
      zio.test.suite("stable under load")(
        Seq(0, 1, 100, 100000).map { maxSize =>
          test(s"maxSize = $maxSize") {
            val summary = ConcurrentMetricHooks.summary(
              MetricKey.summary(
                name = "test",
                maxSize = maxSize,
                maxAge = 10.seconds,
                error = 0.0,
                quantiles = Chunk.empty
              )
            )
            val observe     = Clock.instant.flatMap(now => ZIO.attempt(summary.update(11.0 -> now)))
            val getSnapshot = ZIO.attempt(summary.get())

            val test =
              for {
                f1       <- observe.repeat(Schedule.upTo(2.seconds) *> Schedule.count).forkDaemon
                f2       <- observe.repeat(Schedule.upTo(2.seconds) *> Schedule.count).forkDaemon
                _        <- getSnapshot.repeat(Schedule.upTo(2.seconds))
                snapshot <- getSnapshot
                f1Count  <- f1.join
                f2Count  <- f2.join
                count    <- ZIO.attempt(summary.get().count)
                sum      <- ZIO.attempt(summary.get().sum)
              } yield assertTrue(
                snapshot.quantiles.length <= maxSize,
                count == (f1Count + f2Count + 2),
                sum == (f1Count + f2Count + 2) * 11.0
              )

            test
          } @@ withLiveClock
        }: _*
      )
    )
}
