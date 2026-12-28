package zio.concurrent

import zio._
import zio.test._

object TraceSpec extends ZIOSpecDefault {

  private implicit val caller: Trace = Trace("caller", "Caller.scala", 1)

  private def namesWithoutCallerTrace(effects: (String, ZIO[Nothing, Any, Any])*): List[String] =
    effects.collect { case (name, effect) if effect.trace != caller => name }.toList

  /**
   * Runs `effect` until it waits, and returns the trace of what it waits for. A
   * fiber starts at the trace of its `fork`, which must not be `caller`.
   */
  private def traceOfWait(effect: IO[Any, Any]): UIO[Trace] =
    for {
      fiber <- effect.fork(Trace("fork", "Fork.scala", 1))
      trace <- fiber.status.flatMap {
                 case Fiber.Status.Suspended(_, trace, _) => ZIO.succeed(trace)
                 case _                                   => ZIO.fail(())
               }.eventually
      _ <- fiber.interrupt
    } yield trace

  def spec =
    suite("TraceSpec")(
      suite("every effect has the trace of its caller")(
        test("ConcurrentMap") {
          for {
            map <- ConcurrentMap.make(1 -> 2)
            names = namesWithoutCallerTrace(
                      "ConcurrentMap.empty"        -> ConcurrentMap.empty[Int, Int],
                      "ConcurrentMap.fromIterable" -> ConcurrentMap.fromIterable(List(1 -> 2)),
                      "ConcurrentMap.make"         -> ConcurrentMap.make(1 -> 2),
                      "clear"                      -> map.clear,
                      "collectFirst"               -> map.collectFirst { case (_, value) => value },
                      "compute"                    -> map.compute(1, (_, value) => value),
                      "computeIfAbsent"            -> map.computeIfAbsent(1, key => key),
                      "computeIfPresent"           -> map.computeIfPresent(1, (_, value) => value),
                      "exists"                     -> map.exists((_, _) => true),
                      "fold"                       -> map.fold(0)((sum, _) => sum),
                      "forall"                     -> map.forall((_, _) => true),
                      "get"                        -> map.get(1),
                      "isEmpty"                    -> map.isEmpty,
                      "put"                        -> map.put(1, 2),
                      "putAll"                     -> map.putAll(1 -> 2),
                      "putIfAbsent"                -> map.putIfAbsent(1, 2),
                      "remove(key)"                -> map.remove(1),
                      "remove(key, value)"         -> map.remove(1, 2),
                      "removeIf"                   -> map.removeIf((_, _) => true),
                      "replace(key, value)"        -> map.replace(1, 2),
                      "replace(key, old, new)"     -> map.replace(1, 2, 3),
                      "retainIf"                   -> map.retainIf((_, _) => true),
                      "toChunk"                    -> map.toChunk,
                      "toList"                     -> map.toList
                    )
          } yield assertTrue(names == Nil)
        },
        test("ConcurrentSet") {
          for {
            set <- ConcurrentSet.make(1)
            names = namesWithoutCallerTrace(
                      "ConcurrentSet.empty"           -> ConcurrentSet.empty[Int],
                      "ConcurrentSet.empty(capacity)" -> ConcurrentSet.empty[Int](1),
                      "ConcurrentSet.fromIterable"    -> ConcurrentSet.fromIterable(List(1)),
                      "ConcurrentSet.make"            -> ConcurrentSet.make(1),
                      "add"                           -> set.add(1),
                      "addAll"                        -> set.addAll(List(1)),
                      "clear"                         -> set.clear,
                      "collectFirst"                  -> set.collectFirst { case element => element },
                      "contains"                      -> set.contains(1),
                      "containsAll"                   -> set.containsAll(List(1)),
                      "exists"                        -> set.exists(_ => true),
                      "find"                          -> set.find(_ => true),
                      "fold"                          -> set.fold(0)((sum, _) => sum),
                      "forall"                        -> set.forall(_ => true),
                      "isEmpty"                       -> set.isEmpty,
                      "remove"                        -> set.remove(1),
                      "removeAll"                     -> set.removeAll(List(1)),
                      "removeIf"                      -> set.removeIf(_ => true),
                      "retainAll"                     -> set.retainAll(List(1)),
                      "retainIf"                      -> set.retainIf(_ => true),
                      "size"                          -> set.size,
                      "toSet"                         -> set.toSet,
                      "transform"                     -> set.transform(element => element)
                    )
          } yield assertTrue(names == Nil)
        },
        test("CountdownLatch") {
          for {
            latch <- CountdownLatch.make(1)
            names = namesWithoutCallerTrace(
                      "CountdownLatch.make" -> CountdownLatch.make(1),
                      "await"               -> latch.await,
                      "count"               -> latch.count,
                      "countDown"           -> latch.countDown
                    )
          } yield assertTrue(names == Nil)
        },
        test("CyclicBarrier") {
          for {
            barrier <- CyclicBarrier.make(1)
            names = namesWithoutCallerTrace(
                      "CyclicBarrier.make(parties)"         -> CyclicBarrier.make(1),
                      "CyclicBarrier.make(parties, action)" -> CyclicBarrier.make(1, ZIO.unit),
                      "await"                               -> barrier.await,
                      "isBroken"                            -> barrier.isBroken,
                      "reset"                               -> barrier.reset,
                      "waiting"                             -> barrier.waiting
                    )
          } yield assertTrue(names == Nil)
        },
        test("MVar") {
          for {
            mvar <- MVar.make(1)
            names = namesWithoutCallerTrace(
                      "MVar.empty" -> MVar.empty[Int],
                      "MVar.make"  -> MVar.make(1),
                      "isEmpty"    -> mvar.isEmpty,
                      "modify"     -> mvar.modify(value => (value, value)),
                      "put"        -> mvar.put(1),
                      "read"       -> mvar.read,
                      "swap"       -> mvar.swap(1),
                      "take"       -> mvar.take,
                      "tryPut"     -> mvar.tryPut(1),
                      "tryRead"    -> mvar.tryRead,
                      "tryTake"    -> mvar.tryTake,
                      "update"     -> mvar.update(value => value)
                    )
          } yield assertTrue(names == Nil)
        },
        test("ReentrantLock") {
          for {
            lock <- ReentrantLock.make()
            names = namesWithoutCallerTrace(
                      "ReentrantLock.make"   -> ReentrantLock.make(),
                      "hasQueuedFiber"       -> lock.hasQueuedFiber(FiberId.None),
                      "hasQueuedFibers"      -> lock.hasQueuedFibers,
                      "holdCount"            -> lock.holdCount,
                      "isHeldByCurrentFiber" -> lock.isHeldByCurrentFiber,
                      "lock"                 -> lock.lock,
                      "locked"               -> lock.locked,
                      "owner"                -> lock.owner,
                      "queueLength"          -> lock.queueLength,
                      "queuedFibers"         -> lock.queuedFibers,
                      "tryLock"              -> lock.tryLock,
                      "unlock"               -> lock.unlock,
                      "withLock"             -> lock.withLock
                    )
          } yield assertTrue(names == Nil)
        }
      ),
      suite("a waiting fiber is suspended at the trace of its caller")(
        test("CountdownLatch#await") {
          for {
            latch <- CountdownLatch.make(1)
            trace <- traceOfWait(latch.await)
          } yield assertTrue(trace == caller)
        },
        test("CyclicBarrier#await") {
          for {
            barrier <- CyclicBarrier.make(2)
            trace   <- traceOfWait(barrier.await)
          } yield assertTrue(trace == caller)
        },
        test("MVar#take") {
          for {
            mvar  <- MVar.empty[Int]
            trace <- traceOfWait(mvar.take)
          } yield assertTrue(trace == caller)
        },
        test("ReentrantLock#lock") {
          for {
            lock  <- ReentrantLock.make()
            _     <- lock.lock
            trace <- traceOfWait(lock.lock)
          } yield assertTrue(trace == caller)
        }
      )
    )
}
