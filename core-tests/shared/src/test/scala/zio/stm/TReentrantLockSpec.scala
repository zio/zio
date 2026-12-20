package zio.stm

import zio._
import zio.internal.FiberRuntime
import zio.internal.stacktracer.Tracer
import zio.test._
import zio.test.Assertion._
import zio.test.TestAspect._

import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

object TReentrantLockSpec extends ZIOBaseSpec {
  def pollSchedule[E, A]: Schedule[Any, Option[Exit[E, A]], Option[Exit[E, A]]] =
    (Schedule.recurs(100) *>
      Schedule.identity[Option[Exit[E, A]]]).whileOutput(_.isEmpty)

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
    suite("interrupted right after the lock is acquired")(
      test("withWriteLock releases the write lock") {
        for {
          lock        <- TReentrantLock.make.commit
          result      <- interruptedAfterCommit(commitTrace)(lock.withWriteLock(ZIO.unit)(commitTrace))
          (exit, sent) = result
          writeLocks  <- lock.writeLocks.commit
        } yield assertTrue(sent == 1, isInterruptedOnly(exit), writeLocks == 0)
      },
      test("withReadLock releases the read lock") {
        for {
          lock        <- TReentrantLock.make.commit
          result      <- interruptedAfterCommit(commitTrace)(lock.withReadLock(ZIO.unit)(commitTrace))
          (exit, sent) = result
          readLocks   <- lock.readLocks.commit
        } yield assertTrue(sent == 1, isInterruptedOnly(exit), readLocks == 0)
      },
      test("a reentrant withWriteLock releases only the write lock it acquired") {
        for {
          lock                 <- TReentrantLock.make.commit
          heldOnInnerInterrupt <- Ref.make(0)
          inner = lock
                    .withWriteLock(ZIO.unit)(commitTrace)
                    .onInterrupt(lock.fiberWriteLocks.commit.flatMap(heldOnInnerInterrupt.set))
          result         <- interruptedAfterCommit(commitTrace)(lock.withWriteLock(inner))
          (exit, sent)    = result
          heldAfterInner <- heldOnInnerInterrupt.get
          writeLocks     <- lock.writeLocks.commit
        } yield assertTrue(sent == 1, isInterruptedOnly(exit), heldAfterInner == 1, writeLocks == 0)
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
   * Runs `effect` on a new fiber that is sent an interrupt signal right after
   * it runs the first transaction committed with `commitTrace`. Succeeds with
   * the fiber's exit and the number of interrupt signals sent.
   */
  def interruptedAfterCommit[A](commitTrace: Trace)(effect: UIO[A]): UIO[(Exit[Nothing, A], Int)] = {
    val supervisor = new InterruptAfterCommit(commitTrace)
    for {
      fiber <- effect.withRuntimeFlags(RuntimeFlags.enable(RuntimeFlag.OpSupervision)).fork.supervised(supervisor)
      exit  <- fiber.await
      sent  <- supervisor.value
    } yield (exit, sent)
  }

  /**
   * Sends an interrupt signal to a fiber in the step that follows the first
   * `ZIO.Stateful` traced `commitTrace`, which is the step in which `commit`
   * runs a transaction. A transaction that commits without suspending has then
   * committed, and the region that runs it may still be interruptible: the run
   * loop reads the signal from the fiber's inbox before it takes the next step.
   */
  final class InterruptAfterCommit(commitTrace: Trace) extends Supervisor[Int] {
    private val committing  = new AtomicBoolean(false)
    private val signalsSent = new AtomicInteger(0)

    def value(implicit trace: Trace): UIO[Int] = ZIO.succeed(signalsSent.get)

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onEffect[E, A](fiber: Fiber.Runtime[E, A], effect: ZIO[_, _, _])(implicit unsafe: Unsafe): Unit =
      if (committing.compareAndSet(true, false)) {
        signalsSent.incrementAndGet()
        fiber.asInstanceOf[FiberRuntime[E, A]].tellInterrupt(Cause.interrupt(FiberId.None))
      } else {
        val isCommit = effect match {
          case stateful: ZIO.Stateful[_, _, _] => stateful.trace == commitTrace
          case _                               => false
        }
        val isFirstCommit = isCommit && signalsSent.get == 0
        if (isFirstCommit) committing.set(true)
      }
  }
}
