package zio.stream.internal

import zio._
import zio.internal.NoValue
import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.stream.ZChannel

import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.annotation.tailrec
import scala.collection.immutable.Queue
import scala.collection.mutable.Stack
import scala.collection.mutable.ListBuffer

private[stream] final class ChannelExecutor[Env, InErr, InElem, InDone, OutErr, OutElem, OutDone](
  initialChannel: () => ZChannel[Env, InErr, InElem, InDone, OutErr, OutElem, OutDone],
  @volatile private var providedEnv: ZEnvironment[Any],
  private val downstream: ChannelExecutor.Downstream[Env]
) { self =>
  import ChannelExecutor._

  private[this] def restorePipe(exit: Exit[Any, Any], prev: ErasedExecutor[Env])(implicit
    trace: Trace
  ): ZIO[Env, Nothing, Any] = {
    val currInput = input
    input = prev

    if (currInput ne null) currInput.close(exit) else Exit.unit
  }

  private[this] final def popAllFinalizersOrNull(exit: Exit[Any, Any])(implicit trace: Trace): URIO[Env, Any] = {

    @tailrec
    def unwind(
      acc: ListBuffer[ZChannel.Fold.Finalizer[Env, Any, Any]]
    ): Iterable[ZChannel.Fold.Finalizer[Env, Any, Any]] =
      if (doneStack.isEmpty) acc
      else {
        doneStack.pop() match {
          case f: ZChannel.Fold.Finalizer[Env, Any, Any] => unwind(acc += f)
          case _                                         => unwind(acc)
        }
      }

    val finalizers = unwind(ListBuffer.empty)
    val effect     = runFinalizersOrNull(finalizers, exit)
    storeInProgressFinalizer(effect)
    effect
  }

  private[this] final def popNextFinalizers(): Stack[ZChannel.Fold.Finalizer[Env, Any, Any]] = {
    val builder = Stack.newBuilder[ZChannel.Fold.Finalizer[Env, Any, Any]]

    @tailrec
    def loop(): Unit =
      if (doneStack.nonEmpty) {
        doneStack.head match {
          case finalizer: ZChannel.Fold.Finalizer[Env, Any, Any] =>
            builder += finalizer
            doneStack.pop()
            loop()
          case _ => ()
        }
      }

    loop()
    builder.result()
  }

  private[this] final def storeInProgressFinalizer(finalizer: URIO[Env, Any]): Boolean =
    if (isNullOrZIOUnit(finalizer)) {
      clearInProgressFinalizer()
      false
    } else {
      inProgressFinalizer = finalizer
      true
    }

  private[this] final def clearInProgressFinalizer(): Unit =
    inProgressFinalizer = null

  def close(ex: Exit[Any, Any])(implicit trace: Trace): ZIO[Env, Nothing, Any] = ZIO.uninterruptible {
    val fs = Array.ofDim[URIO[Env, Any]](5)

    // NOTE: Each finalizer might have altered the state of the vars, so we need to suspend them all
    fs(0) = ZIO.suspendSucceed {
      takeCloseLastSubstream()
    }

    fs(1) = ZIO.suspendSucceed {
      val finalizer = inProgressFinalizer

      if (finalizer eq null) Exit.unit
      else finalizer.ensuring(ZIO.succeed(clearInProgressFinalizer()))
    }

    fs(2) = ZIO.suspendSucceed {
      if (activeSubexecutor eq null) Exit.unit
      else activeSubexecutor.close(ex)
    }

    fs(3) = ZIO.suspendSucceed {
      val selfFinalizers = popAllFinalizersOrNull(ex)

      if (selfFinalizers eq null) Exit.unit
      else selfFinalizers.ensuring(ZIO.succeed(clearInProgressFinalizer()))
    }

    // An upstream that ran in another fiber can hand over its last finalizers until it's closed
    fs(4) = ZIO.suspendSucceed(takeCloseLastSubstream())

    ZIO.foreach(fs)(_.exit).flatMap(Exit.collectAllDiscard(_))
  }

  def getDone: Exit[OutErr, OutDone] = done.asInstanceOf[Exit[OutErr, OutDone]]

  def getEmit: OutElem = emitted.asInstanceOf[OutElem]

  final def run()(implicit trace: Trace): ChannelState[Env, Any] = {
    var result: ChannelState[Env, Any] = null

    while (result eq null) {
      if (activeSubexecutor ne null) {
        result = runSubexecutor()
      } else {
        try {
          currentChannel match {
            case null =>
              result = ChannelState.Done

            case ZChannel.Fold(value, k) =>
              doneStack.push(k.asInstanceOf[ErasedContinuation[Env]])
              currentChannel = value

            case ZChannel.Emit(out) =>
              emitted = out
              currentChannel = if (activeSubexecutor ne null) null else ZChannel.unit
              result = ChannelState.Emit

            case ZChannel.SucceedNow(terminal) =>
              result = doneSucceed(terminal)

            case ZChannel.Succeed(effect) =>
              result = doneSucceed(effect())

            case ZChannel.Fail(error) =>
              result = doneHalt(error())

            case ZChannel.Suspend(effect) =>
              currentChannel = effect()

            case ZChannel.FromZIO(zio) =>
              val pzio = provide(zio())

              if (pzio eq ZIO.unit) {
                result = doneSucceed(()) match {
                  case effect: ChannelState.Effect[?, ?] => effect
                  case _                                 => ChannelState.Effect.unit
                }
              } else {
                result = ChannelState.Effect(
                  pzio
                    .foldCauseZIO(continueWithFailure(_), continueWithSuccess(_))
                )
              }

            case ZChannel.PipeTo(left, right) =>
              val previousInput = input

              val leftExec: ErasedExecutor[Env] = new ChannelExecutor(left, providedEnv, Downstream.ofPipe(downstream))
              leftExec.input = previousInput
              input = leftExec

              addFinalizer(exit => restorePipe(exit, previousInput))

              currentChannel = right().asInstanceOf[Channel[Env]]

            case read: ZChannel.Read[?, ?, ?, ?, ?, ?, ?, ?, ?, ?] =>
              result = ChannelState.Read(
                input,
                onEffect = ZIO.identityFn[ZIO[Env, Nothing, Unit]],
                onEmit = { (out: Any) =>
                  try {
                    currentChannel = read.more(out)
                  } catch {
                    case e: Throwable => continueAsReader(read, Exit.die(e))
                  }
                  null
                },
                onDone = { (exit: Exit[Any, Any]) =>
                  continueAsReader(read, exit)
                  null
                }
              )

            case ensuring: ZChannel.Ensuring[Env, Any, Any, Any, Any, Any, Any] =>
              runEnsuring(ensuring)

            case ZChannel.ConcatAll(combineSubK, combineSubKAndInner, value, k) =>
              val exec: ErasedExecutor[Env] = new ChannelExecutor(value, providedEnv, asDownstream)
              exec.input = input

              activeSubexecutor = Subexecutor.PullFromUpstream(
                exec,
                k.asInstanceOf[Any => Channel[Env]],
                lastDone = NoValue,
                combineSubK.asInstanceOf[(Any, Any) => Any],
                combineSubKAndInner.asInstanceOf[(Any, Any) => Any]
              )
              currentChannel = null

            case bracketOut: ZChannel.BracketOut[Env, Any, Any] =>
              result = runBracketOut(bracketOut)

            case ZChannel.Provide(env, inner) =>
              val previousEnv = providedEnv
              providedEnv = env()
              currentChannel = inner.asInstanceOf[Channel[Env]]

              addFinalizer { _ =>
                ZIO.succeed {
                  providedEnv = previousEnv
                }
              }

            case ZChannel.DeferedUpstream(mkChannel) =>
              // `mkChannel` can run it in any fiber
              runsInAnotherFiber(input)

              val inpAsChannel: ZChannel[Env, Any, Any, Any, Any, Any, Any] = execToPullingChannel(input)

              // when input's provided env is null, we have to explicitly provide it with the 'outer' env
              // otherwise any env provided by downstream will override the 'correct' env when the input channel executes effects.
              val nextChannel: Channel[Env] =
                if (null ne input.providedEnv)
                  mkChannel(inpAsChannel.asInstanceOf[ZChannel[Any, Any, Any, Any, Any, Any, Any]])
                else
                  ZChannel // TODO: can we eliminate the effect evaluation here? i.e. by usingFiber.currentFiber()
                    .environmentWithChannel[Env] { env =>
                      mkChannel(inpAsChannel.provideEnvironment(env))
                    }

              val previousInput = input
              input = null
              addFinalizer(exit => restorePipe(exit, previousInput))
              currentChannel = nextChannel

            case ZChannel.Bridge(bridgeInput, channel) =>
              // PipeTo(left, Bridge(queue, channel))
              // In a fiber: repeatedly run left and push its outputs to the queue
              // Add a finalizer to interrupt the fiber and close the executor
              currentChannel = channel

              if (input ne null) {
                val inputExecutor = input
                input = null
                runsInAnotherFiber(inputExecutor)

                lazy val drainer: URIO[Env, Any] =
                  bridgeInput.awaitRead.flatMap { _ =>
                    val state = inputExecutor.run()

                    state match {
                      case _: ChannelState.Done.type =>
                        val sendInput = inputExecutor.getDone match {
                          case Exit.Failure(cause) => bridgeInput.error(cause)
                          case Exit.Success(value) => bridgeInput.done(value)
                        }

                        sendInput

                      case _: ChannelState.Emit.type =>
                        bridgeInput.emit(inputExecutor.getEmit) *> drainer

                      case ChannelState.Effect(zio) =>
                        zio.foldCauseZIO(
                          cause => bridgeInput.error(cause),
                          _ => drainer
                        )

                      case r: ChannelState.Read[Env, Any] =>
                        ChannelExecutor
                          .readUpstream(
                            r,
                            () => drainer,
                            (cause: Cause[Any]) => bridgeInput.error(cause)
                          )
                    }
                  }

                result = ChannelState.Effect(
                  drainer.forkDaemon.map { fiber =>
                    addFinalizer(exit => fiber.interrupt *> restorePipe(exit, inputExecutor))
                  }
                )
              }
          }
        } catch {
          case t: Throwable => currentChannel = ZChannel.failCause(Cause.die(t))
        }
      }
    }

    result
  }

  private[this] var currentChannel: Channel[Env] = erase(initialChannel())

  private[this] var done: Exit[Any, Any] = _

  private[this] var doneStack: Stack[ErasedContinuation[Env]] = Stack.empty[ErasedContinuation[Env]]

  private[this] var emitted: Any = _

  @volatile
  private[this] var inProgressFinalizer: URIO[Env, Any] = _

  @volatile
  var input: ErasedExecutor[Env] = _

  private[this] var activeSubexecutor: Subexecutor[Env] = _

  /**
   * The finalizers to run before this channel goes on with its upstream: those
   * of its last substream, and those that an upstream in another fiber handed
   * over. `null` when there are none.
   */
  private[this] val closeLastSubstream = new AtomicReference[URIO[Env, Any]](null)

  /**
   * How many channels have finalizers in `closeLastSubstream`, among all those
   * that lead to the same last channel downstream. At 0, there's no need to go
   * through the channels downstream, which can be very many. It's atomic since
   * an upstream in another fiber can hand over finalizers.
   */
  private val holdingChannels: AtomicInteger =
    if (downstream eq null) new AtomicInteger(0) else downstream.executor.holdingChannels

  private[this] def doneSucceed(z: Any)(implicit trace: Trace): ChannelState[Env, Any] =
    if (doneStack.isEmpty) {
      done = Exit.succeed(z)
      currentChannel = null
      ChannelState.Done
    } else {
      doneStack.head match {
        case ZChannel.Fold.K(onSuccess, _) =>
          doneStack.pop()
          currentChannel = onSuccess(z)
          null

        case _: ZChannel.Fold.Finalizer[?, ?, ?] =>
          val finalizers = popNextFinalizers()

          if (doneStack.isEmpty) {
            doneStack = finalizers.asInstanceOf[Stack[ErasedContinuation[Env]]]
            done = Exit.succeed(z)
            currentChannel = null
            ChannelState.Done
          } else {
            val finalizerEffect = runFinalizersOrNull(finalizers, Exit.succeed(z))
            if (storeInProgressFinalizer(finalizerEffect))
              ChannelState.Effect(
                closeDownstreamBefore(finalizerEffect)
                  .ensuring(ZIO.succeed(clearInProgressFinalizer()))
                  .uninterruptible
                  .foldCauseZIO(continueWithFailure(_), _ => continueWithSuccess(z))
              )
            else ChannelState.Effect(ZIO.suspendSucceed(continueWithSuccess(z)))
          }
      }
    }

  private[this] def doneHalt(cause: Cause[Any])(implicit trace: Trace): ChannelState[Env, Any] =
    if (doneStack.isEmpty) {
      done = Exit.failCause(cause)
      currentChannel = null
      ChannelState.Done
    } else {
      doneStack.head match {
        case ZChannel.Fold.K(_, onHalt) =>
          doneStack.pop()
          currentChannel = onHalt(cause)
          null

        case _: ZChannel.Fold.Finalizer[?, ?, ?] =>
          val finalizers = popNextFinalizers()

          if (doneStack.isEmpty) {
            doneStack = finalizers.asInstanceOf[Stack[ErasedContinuation[Env]]]
            done = Exit.failCause(cause)
            currentChannel = null
            ChannelState.Done
          } else {
            val finalizerEffect = runFinalizersOrNull(finalizers, Exit.failCause(cause))
            if (storeInProgressFinalizer(finalizerEffect))
              ChannelState.Effect(
                closeDownstreamBefore(finalizerEffect)
                  .ensuring(ZIO.succeed(clearInProgressFinalizer()))
                  .uninterruptible
                  .foldCauseZIO(
                    finalizerCause => continueWithFailure(cause ++ finalizerCause),
                    _ => continueWithFailure(cause)
                  )
              )
            else ChannelState.Effect(ZIO.suspendSucceed(continueWithFailure(cause)))
          }
      }
    }

  /**
   * `doneSucceed`, for the end of an effect of this channel. When the next
   * continuation throws, the channel fails with that defect: an effect that
   * dies here would leave the channel in the state it had before the effect.
   */
  private[this] def continueWithSuccess(z: Any)(implicit trace: Trace): URIO[Env, Any] =
    try effectOf(doneSucceed(z))
    catch {
      case t: Throwable =>
        currentChannel = ZChannel.failCause(Cause.die(t))
        Exit.unit
    }

  /**
   * `doneHalt`, for the end of an effect of this channel. See
   * `continueWithSuccess`.
   */
  private[this] def continueWithFailure(cause: Cause[Any])(implicit trace: Trace): URIO[Env, Any] =
    try effectOf(doneHalt(cause))
    catch {
      case t: Throwable =>
        currentChannel = ZChannel.failCause(Cause.die(t))
        Exit.unit
    }

  private[this] def effectOf(state: ChannelState[Env, Any]): URIO[Env, Any] =
    state match {
      case ChannelState.Effect(zio) => zio.asInstanceOf[URIO[Env, Any]]
      case _                        => Exit.unit
    }

  /**
   * Goes on with the channel that `read` returns for the end of its upstream.
   */
  private[this] def continueAsReader(read: ZChannel.Read[?, ?, ?, ?, ?, ?, ?, ?, ?, ?], exit: Exit[Any, Any])(implicit
    trace: Trace
  ): Unit = {
    val onExit = (read.done.onExit _).asInstanceOf[Exit[Any, Any] => Channel[Env]]
    try currentChannel = onExit(exit)
    catch {
      case t: Throwable => currentChannel = ZChannel.failCause(Cause.die(t))
    }
  }

  private[this] def asDownstream: Downstream[Env] =
    new Downstream(self.asInstanceOf[ErasedExecutor[Env]], null)

  /**
   * Returns the finalizers of the last substream, which the caller has to run.
   */
  private[this] def takeCloseLastSubstream(): URIO[Env, Any] = {
    val close = closeLastSubstream.getAndSet(null)
    if (close eq null) Exit.unit
    else {
      holdingChannels.decrementAndGet()
      close
    }
  }

  @tailrec
  private def addToCloseLastSubstream(close: URIO[Env, Any])(implicit trace: Trace): Unit = {
    val previous     = closeLastSubstream.get
    val updated      = if (isNullOrZIOUnit(previous)) close else closeBoth(previous, close)
    val startsToHold = previous eq null

    // Counted before it can be taken, so that the count is never too low
    if (startsToHold) holdingChannels.incrementAndGet()
    if (!closeLastSubstream.compareAndSet(previous, updated)) {
      if (startsToHold) holdingChannels.decrementAndGet()
      addToCloseLastSubstream(close)
    }
  }

  /**
   * Runs the finalizers of the last substream, before this channel goes on with
   * its upstream. The channels downstream are done with that substream, and
   * their own last substreams were made from it, so those are closed first.
   */
  private[this] def runCloseLastSubstream(implicit trace: Trace): URIO[Env, Any] =
    ZIO.uninterruptible(closeAfterDownstream(takeCloseLastSubstream()))

  /**
   * Runs the finalizers of the last substreams of the channels downstream, then
   * `finalizers`, those of this channel, which then goes on with something
   * else, for example with the next inner stream of the same chunk or with the
   * right side of a `++`. The channels downstream made their last substreams
   * from this one, so those are closed first.
   *
   * When a channel downstream runs in another fiber, that fiber can still use
   * the elements of all these substreams, and waiting for it can hang. So this
   * only runs `finalizers`.
   */
  private[this] def closeDownstreamBefore(finalizers: URIO[Env, Any])(implicit trace: Trace): URIO[Env, Any] =
    if (downstream eq null) finalizers
    else
      // Suspended since the substreams can change until this effect runs
      ZIO.suspendSucceed {
        if (holdingChannels.get > 0 && allDownstreamInThisFiber) closeAfterDownstream(finalizers)
        else finalizers
      }

  /**
   * Whether a channel downstream is known to run in another fiber. Once it
   * does, it always does.
   */
  private var anotherFiberDownstream: Boolean = false

  private[this] def allDownstreamInThisFiber: Boolean = {
    var next = downstream
    while ((next ne null) && !next.isInAnotherFiber && !next.executor.anotherFiberDownstream)
      next = next.executor.downstream

    val allInThisFiber = next eq null
    if (!allInThisFiber) rememberAnotherFiberDownstream(next)
    allInThisFiber
  }

  /**
   * Remembers it for this channel and for those between it and `end`, so that
   * deeply nested channels don't all look for the other fiber again.
   */
  private[this] def rememberAnotherFiberDownstream(end: Downstream[Env]): Unit = {
    anotherFiberDownstream = true
    var next = downstream
    while (next ne end) {
      next.executor.anotherFiberDownstream = true
      next = next.executor.downstream
    }
  }

  private[this] def closeAfterDownstream(close: URIO[Env, Any])(implicit trace: Trace): URIO[Env, Any] = {
    var closeAll = close
    var next     = downstream

    // The channel that is the furthest downstream ends up first
    while ((next ne null) && !next.isInAnotherFiber) {
      closeAll = next.executor.closeLastSubstreamBefore(closeAll)
      next = next.executor.downstream
    }

    if (next eq null) closeAll
    else {
      // Only the fiber that runs the channels downstream knows when they are done with the substream
      if (!isNullOrZIOUnit(closeAll)) next.executor.addToCloseLastSubstream(closeAll)
      Exit.unit
    }
  }

  /**
   * An upstream in another fiber can hand over finalizers until it's closed.
   * This runs them right after that, and not when this whole channel ends.
   */
  private[this] def closeHandedOverSubstreams: Exit[Any, Any] => URIO[Env, Any] =
    _ => takeCloseLastSubstream()

  /**
   * Whether a channel downstream, in the same fiber, has a finished substream
   * whose finalizers haven't run yet. The next channel can have none while one
   * after it does: on the right side of a `++`, it's new, but the one after it
   * has already used the elements of the left side.
   */
  private[this] def downstreamHoldsSubstream: Boolean = {
    var next  = downstream
    var holds = false
    while (!holds && (next ne null) && !next.isInAnotherFiber) {
      holds = next.executor.holdsSubstream
      next = next.executor.downstream
    }
    holds
  }

  private def holdsSubstream: Boolean =
    closeLastSubstream.get ne null

  /**
   * Runs the finalizers of the last substream of this channel, then `close`,
   * those of a finished substream of the upstream.
   */
  private def closeLastSubstreamBefore(close: URIO[Env, Any])(implicit trace: Trace): URIO[Env, Any] = {
    val closeOwn = takeCloseLastSubstream()
    if (isNullOrZIOUnit(closeOwn)) close
    else
      closeOwn.foldCauseZIO(
        cause => {
          // The upstream is running, and it must not fail with, or recover from, a failure of this channel. So this
          // channel fails the next time that it closes its last substream.
          addToCloseLastSubstream(Exit.failCause(cause))
          close
        },
        _ => close
      )
  }

  /**
   * Makes `upstream`, and what it reads from, hand over the finalizers of their
   * substreams to the channels downstream instead of running them.
   */
  @tailrec
  private[this] def runsInAnotherFiber(upstream: ErasedExecutor[Env]): Unit =
    if (upstream ne null) {
      upstream.handOverFinalizers()
      runsInAnotherFiber(upstream.input)
    }

  private def handOverFinalizers(): Unit =
    if (downstream ne null) downstream.runsInAnotherFiber()

  /**
   * Runs both effects, even when the first one dies.
   */
  private[this] def closeBoth(first: URIO[Env, Any], second: URIO[Env, Any])(implicit trace: Trace): URIO[Env, Any] =
    first.exit.zipWith(second.exit)(_ *> _).unexit

  private def runBracketOut(
    bracketOut: ZChannel.BracketOut[Env, Any, Any]
  )(implicit trace: Trace): ChannelState.Effect[Env, Any] =
    ChannelState.Effect {
      ZIO.uninterruptible {
        provide(ZIO.suspendSucceed(bracketOut.acquire())).foldCauseZIO(
          cause => ZIO.succeed { currentChannel = ZChannel.refailCause(cause) },
          out =>
            ZIO.succeed {
              addFinalizer(exit => provide(bracketOut.finalizer(out, exit)))
              currentChannel = ZChannel.write(out)
            }
        )
      }
    }

  private def provide[Env, OutErr, OutDone](
    zio: ZIO[Env, OutErr, OutDone]
  )(implicit trace: Trace): ZIO[Env, OutErr, OutDone] =
    if ((providedEnv eq null) || (zio eq ZIO.unit)) zio
    else zio.provideEnvironment(providedEnv.asInstanceOf[ZEnvironment[Env]])

  private[this] def runEnsuring(ensuring: ZChannel.Ensuring[Env, Any, Any, Any, Any, Any, Any])(implicit
    trace: Trace
  ) = {
    // The finalizer needs the environment of here. Saving it means that it doesn't matter what `providedEnv` is when the
    // finalizer runs.
    val env = providedEnv.asInstanceOf[ZEnvironment[Env]]
    addFinalizer(if (env eq null) ensuring.finalizer else exit => ensuring.finalizer(exit).provideEnvironment(env))
    currentChannel = ensuring.channel
  }

  private[this] def addFinalizer(f: Finalizer[Env]): Unit =
    doneStack.push(ZChannel.Fold.Finalizer(f))

  private[this] def runFinalizersOrNull(
    finalizers: Iterable[ZChannel.Fold.Finalizer[Env, Any, Any]],
    ex: Exit[Any, Any]
  )(implicit trace: Trace): URIO[Env, Any] =
    if (finalizers.isEmpty) null
    else
      ZIO
        .foreach(finalizers)(f => ZIO.suspendSucceed(f.finalizer.apply(ex)).exit)
        .map(results => Exit.collectAllDiscard(results))
        .unexit

  private[this] def runSubexecutor()(implicit trace: Trace): ChannelState[Env, Any] =
    activeSubexecutor match {
      case subexec: Subexecutor.PullFromUpstream[Env] =>
        pullFromUpstream(subexec)

      case subexec: Subexecutor.PullFromChild[Env] =>
        pullFromChild(
          subexec.childExecutor,
          subexec.parentSubexecutor
        )

      case Subexecutor.Emit(value, next) =>
        this.emitted = value
        this.activeSubexecutor = next
        ChannelState.Emit
    }

  private def replaceSubexecutor(nextSubExec: Subexecutor[Env]): Unit = {
    currentChannel = null
    activeSubexecutor = nextSubExec
  }

  private def finishSubexecutorWithCloseEffect(
    subexecDone: Exit[Any, Any],
    closeFns: (Exit[Any, Any]) => URIO[Env, Any]*
  )(implicit trace: Trace): ChannelState[Env, Any] = {
    addFinalizer { _ =>
      ZIO
        .foreach(closeFns) { closeFn =>
          {
            val closeEffect = closeFn(subexecDone)
            if (closeEffect eq null) Exit.unit
            else closeEffect
          }.exit
        }
        .flatMap(Exit.collectAllDiscard(_))
    }

    val state = subexecDone.foldExit(doneHalt, doneSucceed)
    activeSubexecutor = null
    state
  }

  private final def pullFromUpstream(
    self: Subexecutor.PullFromUpstream[Env]
  )(implicit trace: Trace): ChannelState[Env, Any] =
    ChannelState.Read(
      self.upstreamExecutor,
      onEffect = (effect: ZIO[Env, Nothing, Unit]) => runCloseLastSubstream *> effect,
      onEmit = { (emitted: Any) =>
        if (closeLastSubstream.get ne null) {
          runCloseLastSubstream.foldCauseZIO(
            // The finalizer of the last child died: this channel fails, like when its upstream fails
            cause => {
              val closeEffect =
                finishSubexecutorWithCloseEffect(
                  Exit.failCause(cause),
                  self.upstreamExecutor.close,
                  closeHandedOverSubstreams
                ).effectOrNullIgnored
              if (closeEffect eq null) Exit.unit else closeEffect
            },
            _ =>
              ZIO.succeed {
                val childExecutor: ErasedExecutor[Env] =
                  new ChannelExecutor(
                    () => self.createChild(emitted),
                    providedEnv,
                    downstream
                  )
                childExecutor.input = input

                activeSubexecutor = Subexecutor.PullFromChild[Env](childExecutor, self)
              }
          )
        } else {
          val childExecutor: ErasedExecutor[Env] =
            new ChannelExecutor(
              () => self.createChild(emitted),
              providedEnv,
              downstream
            )
          childExecutor.input = input

          activeSubexecutor = Subexecutor.PullFromChild[Env](childExecutor, self)
          null
        }
      },
      onDone = { (exit: Exit[Any, Any]) =>
        finishSubexecutorWithCloseEffect(
          // When no child is done, the combination receives `null` as the
          // combined child result.
          exit.mapExit { doneValue =>
            val noChildIsDone = self.lastDone.asInstanceOf[AnyRef] eq NoValue
            self.combineWithChildResult(if (noChildIsDone) null else self.lastDone, doneValue)
          },
          _ => takeCloseLastSubstream(),
          self.upstreamExecutor.close,
          closeHandedOverSubstreams
        ).effectOrNullIgnored // NOTE: assuming finalizers cannot fail
      }
    )

  private def pullFromChild(
    childExecutor: ErasedExecutor[Env],
    parentSubexecutor: Subexecutor.PullFromUpstream[Env]
  )(implicit trace: Trace): ChannelState[Env, Any] = {
    def handleSubexecFailure(cause: Cause[Any]): ChannelState[Env, Any] =
      finishSubexecutorWithCloseEffect(
        Exit.failCause(cause),
        parentSubexecutor.close,
        childExecutor.close,
        closeHandedOverSubstreams
      )

    def finishWithDoneValue(doneValue: Any): Unit = {
      val isFirstChildDone = parentSubexecutor.lastDone.asInstanceOf[AnyRef] eq NoValue
      val modifiedParent =
        parentSubexecutor.copy(
          lastDone =
            if (isFirstChildDone) doneValue
            else parentSubexecutor.combineChildResults(parentSubexecutor.lastDone, doneValue)
        )

      addToCloseLastSubstream(childExecutor.close(Exit.succeed(doneValue)))
      replaceSubexecutor(modifiedParent)
    }

    ChannelState.Read(
      childExecutor,
      onEffect = (effect: ZIO[Env, Nothing, Unit]) =>
        if (downstreamHoldsSubstream) ZIO.uninterruptible(closeAfterDownstream(Exit.unit)) *> effect
        else effect,
      onEmit = { (emitted: Any) =>
        this.activeSubexecutor = Subexecutor.Emit(emitted, this.activeSubexecutor)
        null
      },
      onDone = { (exit: Exit[Any, Any]) =>
        exit match {
          case Exit.Failure(cause) =>
            handleSubexecFailure(cause).effectOrNullIgnored // NOTE: assuming finalizers cannot fail
          case Exit.Success(doneValue) =>
            finishWithDoneValue(doneValue)
            null
        }
      }
    )
  }
}

private[stream] object ChannelExecutor {
  type Channel[R]            = ZChannel[R, Any, Any, Any, Any, Any, Any]
  type ErasedExecutor[Env]   = ChannelExecutor[Env, Any, Any, Any, Any, Any, Any]
  type ErasedContinuation[R] = ZChannel.Fold.Continuation[R, Any, Any, Any, Any, Any, Any, Any, Any]
  type Finalizer[R]          = Exit[Any, Any] => URIO[R, Any]

  /**
   * The channel that uses the substreams of an executor: `executor`, which made
   * its own substreams from their elements.
   */
  final class Downstream[Env](val executor: ErasedExecutor[Env], private val parent: Downstream[Env]) {
    @volatile private[this] var inAnotherFiber = false

    def runsInAnotherFiber(): Unit =
      inAnotherFiber = true

    @tailrec
    def isInAnotherFiber: Boolean =
      if (inAnotherFiber) true
      else if (parent eq null) false
      else parent.isInAnotherFiber
  }

  object Downstream {

    /**
     * For the left side of a pipe, which can run in another fiber than the
     * right side.
     */
    def ofPipe[Env](parent: Downstream[Env]): Downstream[Env] =
      if (parent eq null) null else new Downstream(parent.executor, parent)
  }

  sealed trait ChannelState[-R, +E] { self =>
    def effectOrNullIgnored(implicit trace: Trace): ZIO[R, Nothing, Unit] =
      self match {
        case ChannelState.Effect(zio) => zio.ignore
        case _                        => null
      }
  }

  @inline
  private def isNullOrZIOUnit[R, E, A](zio: ZIO[R, E, A]): Boolean =
    (zio eq null) || (zio eq ZIO.unit) || (zio eq Exit.unit)

  /**
   * The maximum number of steps that can be taken without yielding back to the
   * Fiber runloop. After this, we will yield back to the runloop to maintain
   * interruptability.
   */
  @inline
  private def MaxSteps = 128

  object ChannelState {
    case object Emit                                   extends ChannelState[Any, Nothing]
    case object Done                                   extends ChannelState[Any, Nothing]
    final case class Effect[R, E](zio: ZIO[R, E, Any]) extends ChannelState[R, E]
    object Effect {
      val unit: ChannelState[Any, Nothing] = Effect(ZIO.unit)
    }
    final case class Read[R, E](
      upstream: ErasedExecutor[R],
      onEffect: ZIO[R, Nothing, Unit] => ZIO[R, Nothing, Unit],
      onEmit: Any => ZIO[R, Nothing, Unit],
      onDone: Exit[Any, Any] => ZIO[R, Nothing, Unit]
    ) extends ChannelState[R, E]
  }

  private[ChannelExecutor] sealed abstract class Subexecutor[-R] {
    def close(ex: Exit[Any, Any])(implicit trace: Trace): URIO[R, Any]
  }
  private[ChannelExecutor] object Subexecutor {

    /**
     * Execute upstreamExecutor and for each emitted element, spawn a child
     * channel and continue with processing it by PullFromChild
     */
    final case class PullFromUpstream[R](
      upstreamExecutor: ErasedExecutor[R],
      createChild: Any => Channel[R],
      lastDone: Any,
      combineChildResults: (Any, Any) => Any,
      combineWithChildResult: (Any, Any) => Any
    ) extends Subexecutor[R] { self =>
      def close(ex: Exit[Any, Any])(implicit trace: Trace): URIO[R, Any] =
        upstreamExecutor.close(ex)
    }

    /**
     * Execute the childExecutor and on each emitted value, decide what to do by
     * onEmit
     */
    final case class PullFromChild[R](
      childExecutor: ErasedExecutor[R],
      parentSubexecutor: PullFromUpstream[R]
    ) extends Subexecutor[R] {
      def close(ex: Exit[Any, Any])(implicit trace: Trace): URIO[R, Any] = {
        val fin1 = childExecutor.close(ex)
        val fin2 = parentSubexecutor.close(ex)

        if (fin1 eq null) fin2
        else if (fin2 eq null) fin1
        else fin1.exit.zipWith(fin2.exit)(_ *> _).unexit
      }
    }

    final case class Emit[R](value: Any, next: Subexecutor[R]) extends Subexecutor[R] {
      def close(ex: Exit[Any, Any])(implicit trace: Trace): URIO[R, Any] =
        next.close(ex)
    }
  }

  private def erase[R](channel: ZChannel[R, _, _, _, _, _, _]): Channel[R] =
    channel.asInstanceOf[Channel[R]]

  private[stream] def readUpstream[R, E, E2, A](
    r: ChannelExecutor.ChannelState.Read[R, E],
    onSuccess: () => ZIO[R, E2, A],
    onFailure: Cause[E] => ZIO[R, E2, A]
  )(implicit trace: Trace): ZIO[R, E2, A] = {
    val readStack = Stack.empty[ChannelState.Read[Any, Any]]

    @tailrec def read(opsTillYield: Int, current: ChannelState.Read[Any, Any]): ZIO[R, E2, A] =
      if (current.upstream eq null) ZIO.dieMessage("Unexpected end of input for channel execution")
      else if (0 == opsTillYield) readAux(current)
      else {
        current.upstream.run() match {
          case _: ChannelState.Emit.type =>
            val emitEffect = current.onEmit(current.upstream.getEmit)
            if (readStack.isEmpty) {
              if (emitEffect eq null) ZIO.suspendSucceed(onSuccess())
              else
                emitEffect.foldCauseZIO(onFailure, _ => onSuccess())
            } else {
              val next = readStack.pop()
              if (emitEffect eq null) read(opsTillYield - 1, next)
              else (emitEffect.foldCauseZIO(onFailure, _ => readAux(next)))
            }
          case _: ChannelState.Done.type =>
            val doneEffect = current.onDone(current.upstream.getDone)
            if (readStack.isEmpty) {
              if (doneEffect eq null) ZIO.suspendSucceed(onSuccess())
              else
                doneEffect.foldCauseZIO(onFailure, _ => onSuccess())
            } else {
              val next = readStack.pop()
              if (doneEffect eq null) read(opsTillYield - 1, next)
              else (doneEffect.foldCauseZIO(onFailure, _ => readAux(next)))
            }
          case ChannelState.Effect(zio) =>
            current
              .onEffect(zio.asInstanceOf[ZIO[Any, Nothing, Unit]])
              .foldCauseZIO(
                // The upstream failed, so it is done: give it that failure as its end, then stop reading it, as when
                // it is done
                cause =>
                  ZIO.suspendSucceed {
                    val doneEffect = current.onDone(Exit.failCause(cause))
                    if (doneEffect eq null) Exit.unit
                    else doneEffect
                  }.foldCauseZIO(onFailure, _ => if (readStack.isEmpty) onSuccess() else readAux(readStack.pop())),
                _ => readAux(current)
              )
          case r2: ChannelState.Read[Any, Any] =>
            readStack.push(current)
            read(opsTillYield - 1, r2)
        }
      }

    def readAux(current: ChannelState.Read[Any, Any]): ZIO[R, E2, A] =
      ZIO.suspendSucceed(read(MaxSteps, current))

    readAux(r.asInstanceOf[ChannelState.Read[Any, Any]])
  }

  private[ChannelExecutor] def execToPullingChannel[Env](
    exec: ErasedExecutor[Env]
  )(implicit trace: Trace): ZChannel[Env, Any, Any, Any, Any, Any, Any] = {
    val MAX_STEPS = 128
    def ch2(st: ChannelState[Env, Any]): ZChannel[Env, Any, Any, Any, Any, Any, Any] =
      st match {
        case _: ChannelState.Done.type =>
          exec.getDone match {
            case Exit.Success(res) =>
              ZChannel.succeedNow(res)
            case Exit.Failure(c) =>
              ZChannel.refailCause(c)
          }
        case _: ChannelState.Emit.type =>
          ZChannel.write(exec.getEmit) *> ch2(exec.run())
        case ChannelState.Effect(zio) =>
          if (zio eq ZIO.unit) ZChannel.suspend(ch2(exec.run()))
          else ZChannel.fromZIO(zio) *> ch2(exec.run())
        case r: ChannelState.Read[Env, Any] =>
          readChAux(r, Stack.empty[ChannelState.Read[Env, Any]]) *> ch2(exec.run())
      }

    def readChAux(
      current: ChannelState.Read[Env, Any],
      readStack: Stack[ChannelState.Read[Env, Any]]
    ): ZChannel[Env, Any, Any, Any, Any, Any, Any] =
      ZChannel.unwrap(ZIO.unit as readChAux0(current, readStack))

    def readChAux0(
      current: ChannelState.Read[Env, Any],
      readStack: Stack[ChannelState.Read[Env, Any]]
    ): ZChannel[Env, Any, Any, Any, Any, Any, Any] =
      readCh(current, readStack, MaxSteps)

    @tailrec def readCh(
      current: ChannelState.Read[Env, Any],
      readStack: Stack[ChannelState.Read[Env, Any]],
      opsTillYield: Int
    ): ZChannel[Env, Any, Any, Any, Any, Any, Any] =
      if (0 == opsTillYield) readChAux(current, readStack)
      else {
        current.upstream.run() match {
          case _: ChannelState.Emit.type =>
            val emitEffect = current.onEmit(current.upstream.getEmit)
            if (readStack.isEmpty) {
              if (emitEffect eq null) ZChannel.unit
              else ZChannel.fromZIO(emitEffect)
            } else {
              val next = readStack.pop()
              if (emitEffect eq null) readCh(next, readStack, opsTillYield - 1)
              else ZChannel.fromZIO(emitEffect) *> readChAux0(next, readStack)
            }
          case _: ChannelState.Done.type =>
            val doneEffect = current.onDone(current.upstream.getDone)
            if (readStack.isEmpty) {
              if (doneEffect eq null) ZChannel.unit
              else ZChannel.fromZIO(doneEffect)
            } else {
              val next = readStack.pop()
              if (doneEffect eq null) readCh(next, readStack, opsTillYield - 1)
              else ZChannel.fromZIO(doneEffect) *> readChAux0(next, readStack)
            }
          case ChannelState.Effect(zio) =>
            ZChannel
              .fromZIO(current.onEffect(zio.asInstanceOf[ZIO[Any, Nothing, Unit]]))
              .foldCauseChannel(
                // The upstream failed, so it is done: give it that failure as its end, then stop reading it, as when
                // it is done
                cause =>
                  ZChannel
                    .fromZIO(ZIO.suspendSucceed {
                      val doneEffect = current.onDone(Exit.failCause(cause))
                      if (doneEffect eq null) Exit.unit
                      else doneEffect
                    })
                    .flatMap(_ => if (readStack.isEmpty) ZChannel.unit else readChAux0(readStack.pop(), readStack)),
                _ => readChAux0(current, readStack)
              )
          case r2: ChannelState.Read[Env, Any] =>
            readStack.push(current)
            readCh(r2, readStack, opsTillYield - 1)
        }
      }

    ZChannel.suspend(ch2(exec.run()))
  }

}

/**
 * Consumer-side view of [[SingleProducerAsyncInput]] for variance purposes.
 */
private[stream] sealed trait AsyncInputConsumer[+Err, +Elem, +Done] {
  def takeWith[A](
    onError: Cause[Err] => A,
    onElement: Elem => A,
    onDone: Done => A
  )(implicit trace: Trace): UIO[A]
}

/**
 * Producer-side view of [[SingleProducerAsyncInput]] for variance purposes.
 */
private[stream] sealed trait AsyncInputProducer[-Err, -Elem, -Done] {
  def emit(el: Elem)(implicit trace: Trace): UIO[Any]
  def done(a: Done)(implicit trace: Trace): UIO[Any]
  def error(cause: Cause[Err])(implicit trace: Trace): UIO[Any]
  def awaitRead(implicit trace: Trace): UIO[Any]
}

/**
 * An MVar-like abstraction for sending data to channels asynchronously.
 * Designed for one producer and multiple consumers.
 *
 * Features the following semantics:
 *   - Buffer of size 1
 *   - When emitting, the producer waits for a consumer to pick up the value to
 *     prevent "reading ahead" too much.
 *   - Once an emitted element is read by a consumer, it is cleared from the
 *     buffer, so that at most one consumer sees every emitted element.
 *   - When sending a done or error signal, the producer does not wait for a
 *     consumer to pick up the signal. The signal stays in the buffer after
 *     being read by a consumer, so it can be propagated to multiple consumers.
 *   - Trying to publish another emit/error/done after an error/done have
 *     already been published results in an interruption.
 */
private[stream] final class SingleProducerAsyncInput[Err, Elem, Done](
  ref: Ref[SingleProducerAsyncInput.State[Err, Elem, Done]]
) extends AsyncInputConsumer[Err, Elem, Done]
    with AsyncInputProducer[Err, Elem, Done] {
  import SingleProducerAsyncInput.State

  def emit(el: Elem)(implicit trace: Trace): UIO[Any] =
    Promise.make[Nothing, Unit].flatMap { p =>
      ref.modify {
        case s @ State.Emit(notifyConsumers) =>
          val (notifyConsumer, notifyConsumers) = s.notifyConsumers.dequeue
          (
            notifyConsumer.succeed(Right(el)),
            if (notifyConsumers.isEmpty) State.Empty(p)
            else State.Emit(notifyConsumers)
          )
        case s @ State.Error(_)              => (ZIO.interrupt, s)
        case s @ State.Done(_)               => (ZIO.interrupt, s)
        case s @ State.Empty(notifyProducer) => (notifyProducer.await, s)
      }.flatten
    }

  def done(a: Done)(implicit trace: Trace): UIO[Any] =
    ref.modify {
      case State.Emit(notifyConsumers)     => (ZIO.foreachDiscard(notifyConsumers)(_.succeed(Left(a))), State.Done(a))
      case s @ State.Error(_)              => (ZIO.interrupt, s)
      case s @ State.Done(_)               => (ZIO.interrupt, s)
      case s @ State.Empty(notifyProducer) => (notifyProducer.await, s)
    }.flatten

  def error(cause: Cause[Err])(implicit trace: Trace): UIO[Any] =
    ref.modify {
      case State.Emit(notifyConsumers)     => (ZIO.foreachDiscard(notifyConsumers)(_.failCause(cause)), State.Error(cause))
      case s @ State.Error(_)              => (ZIO.interrupt, s)
      case s @ State.Done(_)               => (ZIO.interrupt, s)
      case s @ State.Empty(notifyProducer) => (notifyProducer.await, s)
    }.flatten

  def takeWith[A](
    onError: Cause[Err] => A,
    onElement: Elem => A,
    onDone: Done => A
  )(implicit trace: Trace): UIO[A] =
    Promise.make[Err, Either[Done, Elem]].flatMap { p =>
      ref.modify {
        case State.Emit(notifyConsumers) =>
          (p.await.foldCause(onError, _.fold(onDone, onElement)), State.Emit(notifyConsumers.enqueue(p)))
        case s @ State.Error(a) => (ZIO.succeed(onError(a)), s)
        case s @ State.Done(a)  => (ZIO.succeed(onDone(a)), s)
        case s @ State.Empty(notifyProducer) =>
          (notifyProducer.succeed(()) *> p.await.foldCause(onError, _.fold(onDone, onElement)), State.Emit(Queue(p)))
      }.flatten
    }

  def take[A](implicit trace: Trace): UIO[Exit[Either[Err, Done], Elem]] =
    takeWith(c => Exit.failCause(c.map(Left(_))), Exit.succeed(_), d => Exit.fail(Right(d)))

  def close(implicit trace: Trace): UIO[Any] =
    ZIO.fiberIdWith(id => error(Cause.interrupt(id)))

  def awaitRead(implicit trace: Trace): UIO[Any] =
    ref.modify {
      case s @ State.Empty(notifyProducer) => (notifyProducer.await, s)
      case s                               => (ZIO.unit, s)
    }.flatten
}

private[stream] object SingleProducerAsyncInput {
  def make[Err, Elem, Done](implicit trace: Trace): UIO[SingleProducerAsyncInput[Err, Elem, Done]] =
    ZIO.fiberIdWith(fiberId => Exit.succeed(unsafe.make(fiberId)(Unsafe)))

  object unsafe {
    def make[Err, Elem, Done](fiberId: FiberId)(implicit unsafe: Unsafe): SingleProducerAsyncInput[Err, Elem, Done] = {
      val promise: Promise[Nothing, Unit]      = Promise.unsafe.make[Nothing, Unit](fiberId)
      val initialState: State[Err, Elem, Done] = State.Empty[Err, Elem, Done](promise)
      val ref: Ref[State[Err, Elem, Done]]     = Ref.unsafe.make(initialState)
      new SingleProducerAsyncInput[Err, Elem, Done](ref)
    }
  }

  private[SingleProducerAsyncInput] sealed trait State[Err, Elem, Done]
  private[SingleProducerAsyncInput] object State {
    case class Empty[Err, Elem, Done](notifyProducer: Promise[Nothing, Unit]) extends State[Err, Elem, Done]
    case class Emit[Err, Elem, Done](notifyConsumers: Queue[Promise[Err, Either[Done, Elem]]])
        extends State[Err, Elem, Done]
    case class Error[Err, Elem, Done](cause: Cause[Err]) extends State[Err, Elem, Done]
    case class Done[Err, Elem, Done](done: Done)         extends State[Err, Elem, Done]
  }
}
