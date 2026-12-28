package zio.stream.internal

private[stream] object Size {

  /**
   * Returns `size`, or throws if it's below 1. To be called inside an effect,
   * so that the stream dies when it runs, instead of throwing when it's built.
   */
  def atLeastOne(operator: String, parameter: String, size: Int): Int =
    if (size >= 1) size
    else throw new IllegalArgumentException(s"$operator: $parameter must be at least 1, but was $size")
}
