package zio.stm

import zio._
import zio.test._
import zio.test.Assertion._
import zio.test.TestAspect._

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
      test("a writer makes progress while readers keep overlapping") {
        for {
          lock    <- TReentrantLock.makeWithWriterPriority.commit
          readers <- ZIO.foreach(List.fill(8)(()))(_ => lock.withReadLock(ZIO.yieldNow).forever.fork)
          _       <- ZIO.foreachDiscard(1 to 100)(_ => lock.withWriteLock(ZIO.unit))
          _       <- ZIO.foreachDiscard(readers)(_.interrupt)
        } yield assertCompletes
      } @@ timeout(30.seconds)
    )
  )
}
