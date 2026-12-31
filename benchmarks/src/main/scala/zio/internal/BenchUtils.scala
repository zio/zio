package zio.internal

object BenchUtils {
  def queueByType[A](
    tpe: BenchQueueType,
    capacity: Int
  ): MutableConcurrentQueue[A] = tpe match {
    case RingBufferPow2Type          => RingBufferPow2(capacity)
    case RingBufferArbType           => RingBufferArb(capacity)
    case OneElementQueueType         => OneElementConcurrentQueue(addMetrics = false)
    case OneElementQueueNoMetricType => new OneElementConcQueueNoMetric()
    case LinkedQueueNoMetricType     => LinkedQueue[A](addMetrics = false)
    case JucBlockingType             => new JucBlockingQueue
    case JCToolsType                 => new JCToolsQueue(capacity)
    case NotThreadSafeType           => new NotThreadSafeQueue(capacity)
  }

  def queueByType[A](tpe: String, capacity: Int): MutableConcurrentQueue[A] =
    BenchQueueType
      .lookup(tpe)
      .fold(sys.error(s"$tpe is not a valid BenchQueueType"))(parsedTpe => queueByType(parsedTpe, capacity))
}
