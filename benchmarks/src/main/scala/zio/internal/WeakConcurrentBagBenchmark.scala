package zio.internal

import org.openjdk.jmh.annotations.{Scope => JScope, _}

import java.util.concurrent.{TimeUnit, ThreadLocalRandom}
import java.util.concurrent.atomic.AtomicLong

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@Threads(16)
class WeakConcurrentBagBenchmark {

  @Param(Array("1000"))
  var capacity: Int = _

  var bag: WeakConcurrentBag[BagEntry] = null

  @Setup(Level.Iteration)
  def createBag() = {
    WeakConcurrentBagBenchmark.alive.set(0L)
    WeakConcurrentBagBenchmark.dead.set(0L)

    bag = WeakConcurrentBag(capacity, _.isAlive())
  }

  @Benchmark
  def add(): Any =
    bag.add(BagEntry())

  @TearDown(Level.Iteration)
  def printStats(): Unit =
    if (WeakConcurrentBagBenchmark.instrument) {
      val alive = WeakConcurrentBagBenchmark.alive.get
      val dead  = WeakConcurrentBagBenchmark.dead.get
      println(s"dead: ${dead}")
      println(s"alive: ${alive}")
      println(s"total: ${dead + alive}")
      println(s"aliveness: ${alive.toDouble / (alive.toDouble + dead.toDouble)}")
    }
}

object WeakConcurrentBagBenchmark {
  val alive: AtomicLong = new AtomicLong(0L)
  val dead: AtomicLong  = new AtomicLong(0L)

  // Counts live and dead entries for `printStats`. Off by default: the shared
  // counters are contended by every benchmark thread and skew the results.
  final val instrument = false
}

final case class BagEntry(expiration: Long) {
  import WeakConcurrentBagBenchmark._

  def isAlive(): Boolean = {
    val result = System.nanoTime() <= expiration

    if (instrument) {
      if (result) alive.incrementAndGet() else dead.incrementAndGet()
    }

    result
  }
}
object BagEntry {
  def apply(): BagEntry = {
    val random = ThreadLocalRandom.current()

    BagEntry(System.nanoTime() + random.nextInt(100000))
  }
}
