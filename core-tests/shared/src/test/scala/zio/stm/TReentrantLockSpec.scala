package zio.stm

import zio._
import zio.internal.FiberRuntime
import zio.internal.stacktracer.Tracer
import zio.test._
import zio.test.Assertion._
import zio.test.TestAspect._

import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}

object TReentrantLockSpec extends ZIOBaseSpec {
  def pollSchedule[E, A]: Schedule[Any, Option[Exit[E, A]], Option[Exit[E, A]]] =
    (Schedule.recurs(100) *>
      Schedule.identity[Option[Exit[E, A]]]).whileOutput(_.isEmpty)

  // Waits until the fiber is suspended, e.g. waiting for a lock, or done.
  def suspendedOrDone(fiber: Fiber.Runtime[_, _]): UIO[Unit] =
    fiber.status.repeatUntil(status => status.isSuspended || status.isDone).unit

  // Whether the calling fiber can acquire a read lock right now. Leaves the lock as it is.
  def admitsReader(lock: TReentrantLock): UIO[Boolean] =
    (lock.acquireRead *> lock.releaseRead).as(true).orElseSucceed(false).commit

  // Whether a writer that waits behind a read lock keeps a reader that holds no read lock out. It doesn't when the
  // lock undercounts its waiting writers.
  def writerKeepsOutNewReaders(lock: TReentrantLock): UIO[Boolean] =
    for {
      _        <- lock.acquireRead.commit
      writer   <- lock.withWriteLock(ZIO.unit).fork
      _        <- suspendedOrDone(writer)
      admitted <- admitsReader(lock).fork.flatMap(_.join)
      _        <- lock.releaseRead.commit *> writer.join
    } yield !admitted

  def writeLockVariants: List[(String, TReentrantLock => UIO[Unit] => UIO[Unit])] =
    List(
      "withWriteLock" -> (lock => (zio: UIO[Unit]) => lock.withWriteLock(zio)),
      "writeLock"     -> (lock => (zio: UIO[Unit]) => ZIO.scoped(lock.writeLock *> zio))
    )

  override def spec = suite("StmReentrantLock")(
    test("1 read lock") {
      for {
        lock  <- TReentrantLock.make.commit
        count <- ZIO.scoped(lock.readLock.flatMap(count => ZIO.succeed(count)))
      } yield assert(count)(equalTo(1))
    },
    test("2 read locks from same fiber") {
      for {
        lock  <- TReentrantLock.make.commit
        count <- ZIO.scoped(lock.readLock.flatMap(_ => ZIO.scoped(lock.readLock.flatMap(count => ZIO.succeed(count)))))
      } yield assert(count)(equalTo(2))
    },
    test("2 read locks from different fibers") {
      for {
        lock    <- TReentrantLock.make.commit
        rlatch  <- Promise.make[Nothing, Unit]
        mlatch  <- Promise.make[Nothing, Unit]
        wlatch  <- Promise.make[Nothing, Unit]
        _       <- ZIO.scoped(lock.readLock.flatMap(count => mlatch.succeed(()) *> rlatch.await as count)).fork
        _       <- mlatch.await
        reader2 <- ZIO.scoped(lock.readLock.flatMap(count => wlatch.succeed(()) as count)).fork
        _       <- wlatch.await
        count   <- reader2.join
      } yield assert(count)(equalTo(1))
    } @@ timeout(10.seconds),
    test("1 write lock then 1 read lock, different fibers") {
      for {
        lock   <- TReentrantLock.make.commit
        rlatch <- Promise.make[Nothing, Unit]
        wlatch <- Promise.make[Nothing, Unit]
        mlatch <- Promise.make[Nothing, Unit]
        _      <- ZIO.scoped(lock.writeLock.flatMap(count => rlatch.succeed(()) *> wlatch.await as count)).fork
        _      <- rlatch.await
        reader <- (mlatch.succeed(()) *> ZIO.scoped(lock.readLock)).fork
        _      <- mlatch.await
        locks  <- (lock.readLocks zipWith lock.writeLocks)(_ + _).commit
        option <- reader.poll.repeat(pollSchedule)
        _      <- wlatch.succeed(())
        rcount <- reader.join
      } yield assert(locks)(equalTo(1)) &&
        assert(option)(isNone) &&
        assert(1)(equalTo(rcount))
    } @@ timeout(10.seconds) @@ flaky,
    test("1 write lock then 1 write lock, different fibers") {
      for {
        lock   <- TReentrantLock.make.commit
        rlatch <- Promise.make[Nothing, Unit]
        wlatch <- Promise.make[Nothing, Unit]
        mlatch <- Promise.make[Nothing, Unit]
        _      <- ZIO.scoped(lock.writeLock.flatMap(count => rlatch.succeed(()) *> wlatch.await as count)).fork
        _      <- rlatch.await
        reader <- (mlatch.succeed(()) *> ZIO.scoped(lock.writeLock)).fork
        _      <- mlatch.await
        locks  <- (lock.readLocks zipWith lock.writeLocks)(_ + _).commit
        option <- reader.poll.repeat(pollSchedule)
        _      <- wlatch.succeed(())
        rcount <- reader.join
      } yield assert(locks)(equalTo(1)) &&
        assert(option)(isNone) &&
        assert(1)(equalTo(rcount))
    } @@ timeout(10.seconds) @@ flaky,
    test("write lock followed by read lock from same fiber") {
      for {
        lock <- TReentrantLock.make.commit
        ref  <- Ref.make(0)
        rcount <- ZIO.scoped(
                    lock.writeLock
                      .flatMap(_ =>
                        ZIO.scoped(lock.readLock.flatMap(count => lock.writeLocks.commit.flatMap(ref.set(_)) as count))
                      )
                  )
        wcount <- ref.get
      } yield assert(rcount)(equalTo(1)) && assert(wcount)(equalTo(1))
    },
    test("upgrade read lock to write lock from same fiber") {
      for {
        lock <- TReentrantLock.make.commit
        ref  <- Ref.make(0)
        rcount <- ZIO.scoped(
                    lock.readLock
                      .flatMap(_ =>
                        ZIO.scoped(lock.writeLock.flatMap(count => lock.writeLocks.commit.flatMap(ref.set(_)) as count))
                      )
                  )
        wcount <- ref.get
      } yield assert(rcount)(equalTo(1)) && assert(wcount)(equalTo(1))
    },
    test("read to writer upgrade with other readers") {
      for {
        lock   <- TReentrantLock.make.commit
        rlatch <- Promise.make[Nothing, Unit]
        mlatch <- Promise.make[Nothing, Unit]
        wlatch <- Promise.make[Nothing, Unit]
        _      <- ZIO.scoped(lock.readLock.flatMap(count => mlatch.succeed(()) *> rlatch.await as count)).fork
        _      <- mlatch.await
        writer <- ZIO
                    .scoped(
                      lock.readLock.flatMap(_ =>
                        wlatch.succeed(()) *> ZIO.scoped(lock.writeLock.flatMap(count => ZIO.succeed(count)))
                      )
                    )
                    .fork
        _      <- wlatch.await
        option <- writer.poll.repeat(pollSchedule)
        _      <- rlatch.succeed(())
        count  <- writer.join
      } yield assert(option)(isNone) && assert(count)(equalTo(1))
    } @@ timeout(10.seconds) @@ flaky,
    suite("waiting writers")(
      test("without writer priority, readers that arrive after a waiting writer still get in") {
        for {
          lock    <- TReentrantLock.make.commit
          held    <- Promise.make[Nothing, Unit]
          release <- Promise.make[Nothing, Unit]
          reader  <- lock.withReadLock(held.succeed(()) *> release.await).fork
          _       <- held.await
          writer  <- lock.withWriteLock(ZIO.unit).fork
          _       <- suspendedOrDone(writer)
          count   <- lock.withReadLock(lock.readLocks.commit)
          _       <- release.succeed(()) *> reader.join *> writer.join
        } yield assertTrue(count == 2)
      } @@ timeout(10.seconds),
      suite("a waiting writer gets the lock before readers that arrive after it")(
        writeLockVariants.map { case (name, withWrite) =>
          test(name) {
            for {
              lock    <- TReentrantLock.makeWithWriterPriority.commit
              order   <- Ref.make(List.empty[String])
              held    <- Promise.make[Nothing, Unit]
              release <- Promise.make[Nothing, Unit]
              _       <- lock.withReadLock(held.succeed(()) *> release.await).fork
              _       <- held.await
              writer  <- withWrite(lock)(order.update("writer" :: _)).fork
              _       <- suspendedOrDone(writer)
              reader  <- lock.withReadLock(order.update("reader" :: _)).fork
              _       <- suspendedOrDone(reader)
              _       <- release.succeed(())
              _       <- writer.join *> reader.join
              result  <- order.get
            } yield assertTrue(result.reverse == List("writer", "reader"))
          } @@ timeout(10.seconds)
        }: _*
      ),
      test("a fiber that holds a read lock can take another one while a writer waits") {
        for {
          lock   <- TReentrantLock.makeWithWriterPriority.commit
          _      <- lock.acquireRead.commit
          writer <- lock.withWriteLock(ZIO.unit).fork
          _      <- suspendedOrDone(writer)
          count  <- lock.acquireRead.commit
          _      <- lock.releaseRead.commit *> lock.releaseRead.commit
          _      <- writer.join
        } yield assertTrue(count == 2)
      } @@ timeout(10.seconds),
      suite("a reader upgrades to a writer while another writer waits")(
        writeLockVariants.map { case (name, withWrite) =>
          test(name) {
            for {
              lock       <- TReentrantLock.makeWithWriterPriority.commit
              writeLocks <- Ref.make(0)
              _          <- lock.acquireRead.commit
              writer     <- lock.withWriteLock(ZIO.unit).fork
              _          <- suspendedOrDone(writer)
              _          <- withWrite(lock)(lock.fiberWriteLocks.commit.flatMap(writeLocks.set))
              readLocks  <- lock.fiberReadLocks.commit
              _          <- lock.releaseRead.commit
              _          <- writer.join
              upgraded   <- writeLocks.get
            } yield assertTrue(upgraded == 1, readLocks == 1)
          } @@ timeout(10.seconds)
        }: _*
      ),
      test("interrupting a waiting writer lets new readers in") {
        def interruptWaitingWriter(write: TReentrantLock => UIO[Any]) =
          for {
            lock    <- TReentrantLock.makeWithWriterPriority.commit
            held    <- Promise.make[Nothing, Unit]
            release <- Promise.make[Nothing, Unit]
            reader  <- lock.withReadLock(held.succeed(()) *> release.await).fork
            _       <- held.await
            writer  <- write(lock).fork
            _       <- suspendedOrDone(writer)
            _       <- writer.interrupt
            count   <- lock.withReadLock(lock.readLocks.commit)
            _       <- release.succeed(()) *> reader.join
          } yield assertTrue(count == 2)

        for {
          withWriteLock <- interruptWaitingWriter(_.withWriteLock(ZIO.unit))
          writeLock     <- interruptWaitingWriter(lock => ZIO.scoped(lock.writeLock))
          lock          <- interruptWaitingWriter(lock => ZIO.scoped(lock.lock))
        } yield withWriteLock && writeLock && lock
      } @@ timeout(10.seconds),
      suite("interrupting writers as they get the lock leaves it free")(
        writeLockVariants.map { case (name, withWrite) =>
          test(name) {
            for {
              lock    <- TReentrantLock.makeWithWriterPriority.commit
              held    <- Promise.make[Nothing, Unit]
              release <- Promise.make[Nothing, Unit]
              reader  <- lock.withReadLock(held.succeed(()) *> release.await).fork
              _       <- held.await
              writers <- ZIO.foreach(List.fill(3)(()))(_ => withWrite(lock)(ZIO.never).fork)
              _       <- ZIO.foreachDiscard(writers)(suspendedOrDone)
              // Interrupts the writers while one of them may be getting the lock that the reader releases.
              _                  <- release.succeed(())
              _                  <- ZIO.foreachParDiscard(writers)(_.interrupt)
              _                  <- reader.join
              locked             <- lock.locked.commit
              admitsReaderAfter  <- admitsReader(lock)
              keepsOutNewReaders <- if (locked) ZIO.succeed(false) else writerKeepsOutNewReaders(lock)
            } yield assertTrue(!locked, admitsReaderAfter, keepsOutNewReaders)
          } @@ nonFlaky(200) @@ timeout(60.seconds)
        }: _*
      ),
      suite("a writer interrupted right after it gets the lock it waited for releases it")(
        List[(String, TReentrantLock => UIO[Any])](
          "withWriteLock" -> (lock => lock.withWriteLock(ZIO.unit)(commitTrace)),
          "writeLock"     -> (lock => ZIO.scoped(lock.writeLock(commitTrace)))
        ).map { case (name, write) =>
          test(name) {
            for {
              lock <- TReentrantLock.makeWithWriterPriority.commit
              // The read lock the writer waits for, held by `FiberId.None` so that the supervisor can release it.
              _ <- ZIO.succeed(unsafeCommit(lock.acquireRead))
              // The writer's first commit registers it as a waiting writer. The supervisor then releases the read
              // lock, so the second commit takes the write lock without suspending, and the writer is interrupted
              // right after it.
              result             <- interruptedAfterSecondCommit(commitTrace, lock.releaseRead, lock.writeLocks)(write(lock))
              locked             <- lock.locked.commit
              keepsOutNewReaders <- if (locked) ZIO.succeed(false) else writerKeepsOutNewReaders(lock)
            } yield assertTrue(
              result.locksHeldWhenSent.contains(1),
              isInterruptedOnly(result.exit),
              !locked,
              keepsOutNewReaders
            )
          }
        }: _*
      ) @@ nonFlaky @@ timeout(60.seconds),
      test("a writer makes progress while readers keep overlapping") {
        for {
          lock    <- TReentrantLock.makeWithWriterPriority.commit
          readers <- ZIO.foreach(List.fill(8)(()))(_ => lock.withReadLock(ZIO.yieldNow).forever.fork)
          _       <- ZIO.foreachDiscard(1 to 100)(_ => lock.withWriteLock(ZIO.unit))
          _       <- ZIO.foreachDiscard(readers)(_.interrupt)
        } yield assertCompletes
      } @@ timeout(30.seconds)
    ),
    suite("waiting for a lock that another fiber holds can be interrupted")(
      test("withWriteLock") {
        for {
          lock <- TReentrantLock.make.commit
          // Another fiber takes a read lock and keeps it.
          _          <- lock.acquireRead.commit.fork.flatMap(_.join)
          waiter     <- lock.withWriteLock(ZIO.unit).fork
          _          <- suspendedOrDone(waiter)
          exit       <- waiter.interrupt
          readLocks  <- lock.readLocks.commit
          writeLocks <- lock.writeLocks.commit
        } yield assertTrue(isInterruptedOnly(exit), readLocks == 1, writeLocks == 0)
      },
      test("withReadLock") {
        for {
          lock <- TReentrantLock.make.commit
          // Another fiber takes a write lock and keeps it.
          _          <- lock.acquireWrite.commit.fork.flatMap(_.join)
          waiter     <- lock.withReadLock(ZIO.unit).fork
          _          <- suspendedOrDone(waiter)
          exit       <- waiter.interrupt
          readLocks  <- lock.readLocks.commit
          writeLocks <- lock.writeLocks.commit
        } yield assertTrue(isInterruptedOnly(exit), readLocks == 0, writeLocks == 1)
      }
    ) @@ timeout(10.seconds),
    suite("interrupted right after the lock is acquired")(
      test("withWriteLock releases the write lock") {
        for {
          lock       <- TReentrantLock.make.commit
          result     <- interruptedAfterCommit(commitTrace, lock.writeLocks)(lock.withWriteLock(ZIO.unit)(commitTrace))
          writeLocks <- lock.writeLocks.commit
        } yield assertTrue(
          result.locksHeldWhenSent.contains(1),
          isInterruptedOnly(result.exit),
          writeLocks == 0
        )
      },
      test("withReadLock releases the read lock") {
        for {
          lock      <- TReentrantLock.make.commit
          result    <- interruptedAfterCommit(commitTrace, lock.readLocks)(lock.withReadLock(ZIO.unit)(commitTrace))
          readLocks <- lock.readLocks.commit
        } yield assertTrue(
          result.locksHeldWhenSent.contains(1),
          isInterruptedOnly(result.exit),
          readLocks == 0
        )
      },
      test("a reentrant withWriteLock releases only the write lock it acquired") {
        for {
          lock                 <- TReentrantLock.make.commit
          heldOnInnerInterrupt <- Ref.make(0)
          inner = lock
                    .withWriteLock(ZIO.unit)(commitTrace)
                    .onInterrupt(lock.fiberWriteLocks.commit.flatMap(heldOnInnerInterrupt.set))
          result         <- interruptedAfterCommit(commitTrace, lock.writeLocks)(lock.withWriteLock(inner))
          heldAfterInner <- heldOnInnerInterrupt.get
          writeLocks     <- lock.writeLocks.commit
        } yield assertTrue(
          result.locksHeldWhenSent.contains(2),
          isInterruptedOnly(result.exit),
          heldAfterInner == 1,
          writeLocks == 0
        )
      }
    ) @@ nonFlaky
  )

  /**
   * Determines if the fiber ended with an interruption only, without a defect
   * such as releasing a lock the fiber does not hold.
   */
  def isInterruptedOnly(exit: Exit[Nothing, Any]): Boolean =
    exit.causeOption.exists(_.isInterruptedOnly)

  /**
   * The trace of the effects whose transaction `interruptedAfterCommit`
   * interrupts, distinct from every trace generated for a call site.
   */
  val commitTrace: Trace = Tracer.instance("TReentrantLockSpec.commitTrace", "TReentrantLockSpec.scala", 1)

  /**
   * The fiber's exit, and the number of locks held when the interrupt signal
   * was sent, or `None` when no signal was sent.
   */
  final case class Interruption[A](exit: Exit[Nothing, A], locksHeldWhenSent: Option[Int])

  /**
   * Runs `effect` on a new fiber that is sent an interrupt signal right after
   * it runs the first transaction committed with `commitTrace`, and reads
   * `locksHeld` when it sends the signal.
   */
  def interruptedAfterCommit[A](commitTrace: Trace, locksHeld: USTM[Int])(
    effect: UIO[A]
  ): UIO[Interruption[A]] = {
    val supervisor = new InterruptAfterCommit(commitTrace, locksHeld)
    for {
      fiber             <- effect.withRuntimeFlags(RuntimeFlags.enable(RuntimeFlag.OpSupervision)).fork.supervised(supervisor)
      exit              <- fiber.await
      locksHeldWhenSent <- supervisor.value
    } yield Interruption(exit, locksHeldWhenSent)
  }

  /**
   * Runs `effect` on a new fiber. Right after the first transaction committed
   * with `commitTrace`, commits `between`; right after the second one, sends
   * the fiber an interrupt signal, and reads `locksHeld`.
   */
  def interruptedAfterSecondCommit[A](commitTrace: Trace, between: USTM[Any], locksHeld: USTM[Int])(
    effect: UIO[A]
  ): UIO[Interruption[A]] = {
    val supervisor = new InterruptAfterSecondCommit(commitTrace, between, locksHeld)
    for {
      fiber             <- effect.withRuntimeFlags(RuntimeFlags.enable(RuntimeFlag.OpSupervision)).fork.supervised(supervisor)
      exit              <- fiber.await
      locksHeldWhenSent <- supervisor.value
    } yield Interruption(exit, locksHeldWhenSent)
  }

  /**
   * Like `InterruptAfterCommit`, but commits `between` in the step that follows
   * the first `ZIO.Stateful` traced `commitTrace`, and sends the interrupt
   * signal in the step that follows the second one.
   */
  final class InterruptAfterSecondCommit(commitTrace: Trace, between: USTM[Any], locksHeld: USTM[Int])
      extends Supervisor[Option[Int]] {
    private val commitsSeen       = new AtomicInteger(0)
    private val afterCommit       = new AtomicBoolean(false)
    private val locksHeldWhenSent = new AtomicReference[Option[Int]](None)

    def value(implicit trace: Trace): UIO[Option[Int]] = ZIO.succeed(locksHeldWhenSent.get)

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onEffect[E, A](fiber: Fiber.Runtime[E, A], effect: ZIO[_, _, _])(implicit unsafe: Unsafe): Unit =
      if (afterCommit.compareAndSet(true, false)) {
        if (commitsSeen.get == 1) { val _ = unsafeCommit(between) }
        else {
          locksHeldWhenSent.set(Some(unsafeCommit(locksHeld)))
          fiber.asInstanceOf[FiberRuntime[E, A]].tellInterrupt(Cause.interrupt(FiberId.None))
        }
      } else {
        val isCommit = effect match {
          case stateful: ZIO.Stateful[_, _, _] => stateful.trace == commitTrace
          case _                               => false
        }
        if (isCommit && commitsSeen.get < 2) {
          commitsSeen.incrementAndGet()
          afterCommit.set(true)
        }
      }
  }

  /**
   * Commits `stm` on the calling thread, without running a fiber, so that a
   * supervisor can read a lock's state from inside the run loop. `stm` must not
   * retry.
   */
  def unsafeCommit[A](stm: USTM[A]): A =
    ZSTM.internal.tryCommitSync(FiberId.None, stm, null, ZEnvironment.empty, Runtime.defaultExecutor)(
      Unsafe.unsafe
    ) match {
      case ZSTM.internal.TryCommit.Done(Exit.Success(a), _) => a
      case other                                            => throw new IllegalStateException(s"Not committed: $other")
    }

  /**
   * Sends an interrupt signal to a fiber in the step that follows the first
   * `ZIO.Stateful` traced `commitTrace`, which is the step in which `commit`
   * runs a transaction. A transaction that commits without suspending has then
   * committed, and the region that runs it may still be interruptible: the run
   * loop reads the signal from the fiber's inbox before it takes the next step.
   * Records the value of `locksHeld` when it sends the signal.
   */
  final class InterruptAfterCommit(commitTrace: Trace, locksHeld: USTM[Int]) extends Supervisor[Option[Int]] {
    private val committing        = new AtomicBoolean(false)
    private val locksHeldWhenSent = new AtomicReference[Option[Int]](None)

    def value(implicit trace: Trace): UIO[Option[Int]] = ZIO.succeed(locksHeldWhenSent.get)

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onEffect[E, A](fiber: Fiber.Runtime[E, A], effect: ZIO[_, _, _])(implicit unsafe: Unsafe): Unit =
      if (committing.compareAndSet(true, false)) {
        locksHeldWhenSent.set(Some(unsafeCommit(locksHeld)))
        fiber.asInstanceOf[FiberRuntime[E, A]].tellInterrupt(Cause.interrupt(FiberId.None))
      } else {
        val isCommit = effect match {
          case stateful: ZIO.Stateful[_, _, _] => stateful.trace == commitTrace
          case _                               => false
        }
        val isFirstCommit = isCommit && locksHeldWhenSent.get.isEmpty
        if (isFirstCommit) committing.set(true)
      }
  }
}
