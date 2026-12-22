package zio.stm

import zio._
import zio.internal.FiberRuntime
import zio.internal.stacktracer.Tracer
import zio.test._
import zio.test.Assertion._
import zio.test.TestAspect._

import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}

object TReentrantLockSpec extends ZIOBaseSpec {
  def pollSchedule[E, A]: Schedule[Any, Option[Exit[E, A]], Option[Exit[E, A]]] =
    (Schedule.recurs(100) *>
      Schedule.identity[Option[Exit[E, A]]]).whileOutput(_.isEmpty)

  // Waits until the fiber is suspended, e.g. waiting for a lock, or done.
  def suspendedOrDone(fiber: Fiber.Runtime[_, _]): UIO[Unit] =
    fiber.status.repeatUntil(status => status.isSuspended || status.isDone).unit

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
    suite("waiting for a lock that another fiber holds can be interrupted")(
      test("withWriteLock") {
        for {
          lock       <- TReentrantLock.make.commit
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
          lock       <- TReentrantLock.make.commit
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
   * Commits `stm` on the calling thread, without running a fiber, so that a
   * supervisor can read a lock's state from inside the run loop. `stm` must
   * not retry.
   */
  def unsafeCommit[A](stm: USTM[A]): A =
    ZSTM.internal.tryCommitSync(FiberId.None, stm, null, ZEnvironment.empty, Runtime.defaultExecutor)(
      Unsafe.unsafe
    ) match {
      case ZSTM.internal.TryCommit.Done(Exit.Success(a), _) => a
      case other                                             => throw new IllegalStateException(s"Not committed: $other")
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
