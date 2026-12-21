package zio.internal

import org.openjdk.jmh.annotations.{Scope => JScope, _}

import java.util.{Collections, WeakHashMap}
import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@Threads(8)
class FiberSetBenchmark {
  private var fiberSet: FiberSet[AnyRef]                     = _
  private var syncWeakSet: java.util.Set[AnyRef]             = _
  private var concWeakHashSet: ConcurrentWeakHashSet[AnyRef] = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    fiberSet = FiberSet[AnyRef](64)
    syncWeakSet = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap[AnyRef, java.lang.Boolean]()))
    concWeakHashSet = ConcurrentWeakHashSet[AnyRef]()
  }

  @Benchmark
  def fiberSetAddRemove(): Boolean = {
    val obj = new AnyRef
    val _   = fiberSet.add(obj)
    fiberSet.remove(obj)
  }

  @Benchmark
  def synchronizedWeakHashMapAddRemove(): Boolean = {
    val obj = new AnyRef
    val _   = syncWeakSet.add(obj)
    syncWeakSet.remove(obj)
  }

  @Benchmark
  def concurrentWeakHashSetAddRemove(): Boolean = {
    val obj = new AnyRef
    val _   = concWeakHashSet.add(obj)
    concWeakHashSet.remove(obj)
  }

  @Benchmark
  def fiberSetAddOnly(): Boolean =
    fiberSet.add(new AnyRef)

  @Benchmark
  def synchronizedWeakHashMapAddOnly(): Boolean =
    syncWeakSet.add(new AnyRef)

  @Benchmark
  def concurrentWeakHashSetAddOnly(): Boolean =
    concWeakHashSet.add(new AnyRef)
}
