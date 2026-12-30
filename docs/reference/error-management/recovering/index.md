---
id: index
title: "Recovering From Errors"
description: "Recover from ZIO failures using catching, fallback, folding, retrying, timing out, and sandboxing — operators that work on typed errors, defects, and the full Cause graph."
keywords:
  - "Error Recovery"
  - "catchAll"
  - "orElse"
  - "fold"
  - "retry"
  - "timeout"
  - "sandbox"
---

import ThemedImage from '@theme/ThemedImage';

When a ZIO effect fails, we have several strategies for bringing it back to a successful result. Some operators work on the typed error channel; others reach into the full `Cause` graph to handle defects and interruptions as well.

1. **[Catching](catching.md)** recovers from typed failures, defects, interruptions, and the full `Cause` graph using operators such as `catchAll`, `catchSome`, `catchAllCause`, and `catchAllDefect`.
2. **[Fallback](fallback.md)** provides an alternative effect or value when an effect fails, using `orElse`, `orElseFail`, `orElseSucceed`, and related combinators.
3. **[Folding](folding.md)** handles both success and failure in one step with `fold`, `foldZIO`, `foldCause`, and `foldCauseZIO` — the primitive all other ZIO error operators build on.
4. **[Retrying](retrying.md)** re-runs a failing effect according to a `Schedule` policy, with configurable delays, attempt limits, and fallback strategies.
5. **[Timing Out](timing-out.md)** bounds effect execution time with timeout combinators that safely interrupt the effect and optionally convert the result to a typed failure.
6. **[Sandboxing](sandboxing.md)** exposes the full `Cause` graph — including defects and interruptions — using `sandbox`, `unsandbox`, and `sandboxWith`, so any recovery operator can reach them.

## Which Operator Runs for Which Cause

A failed effect ends with a `Cause`, which can hold typed failures (`ZIO.fail`), defects (`ZIO.die`, or an exception thrown inside `ZIO.succeed`) and interruptions. Each recovery operator looks at that cause to decide whether its handler runs:

<ThemedImage
  alt="A grid of four operator groups against three kinds of cause: a typed failure (ZIO.fail), a defect (ZIO.die) and an interruption the effect raises itself (ZIO.interrupt). catchAll, catchSome, either, foldZIO and retry run on a typed failure only. orElse, orElseFail, orElseSucceed and orElseEither run on a typed failure or an interruption, not on a defect. catchAllDefect and catchSomeDefect run on a defect only. catchAllCause and foldCauseZIO run on all three. If the fiber is interrupted by another fiber, no handler runs: use onInterrupt, ensuring or onExit. With a failure and a defect, catchAll runs and drops the defect; orElse does not. catchSome and catchSomeDefect run only when their partial function matches."
  sources={{
    light: '/img/recovery-matrix-light.svg',
    dark: '/img/recovery-matrix-dark.svg',
  }}
/>

Each cell says whether the operator's handler runs for a cause of that kind.

Read the grid one row at a time. "runs" means the handler, fallback or retry runs; "no" means the operator passes the cause on and the effect still fails. The rows differ because each operator asks a different question about the cause:

- `catchAll`, `catchSome`, `either`, `foldZIO` and `retry` ask whether the cause holds a typed failure. If it does, the handler gets the first failure, and the rest of the cause is dropped, defects included. If it does not, the cause passes through.
- `orElse`, `orElseFail`, `orElseSucceed` and `orElseEither` ask whether the cause holds a defect. If it does not, the fallback runs, so it also replaces an interruption the effect raised itself. If it does, the effect fails with only the defects.
- `catchAllDefect` and `catchSomeDefect` also ask about defects, the other way round: the handler gets the first defect, and any typed failures are dropped. With no defect the handler does not run, and a cause with typed failures is cut down to its first failure.
- `catchAllCause` and `foldCauseZIO` ask nothing: their handler gets the whole cause, whatever it holds.

The interruption column covers an interruption the effect raises itself, with `ZIO.interrupt`. When another fiber interrupts this one while it is interruptible, no recovery handler runs, not even `catchAllCause`: the fiber skips every handler on its way out, and only finalizers such as `onInterrupt`, `ensuring` and `onExit` run.
