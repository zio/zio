---
id: coordinate-state-with-stm
title: "Coordinate Shared State with STM"
sidebar_label: "Coordinate Shared State with STM"
description: "Build a small seat booking service with TRef and TMap: atomic bookings, both-or-neither pairs, waiting for a free seat, alternatives with orElse, and onCommit."
keywords:
  - "Software Transactional Memory"
  - "Shared State"
  - "Concurrency"
  - "TRef"
  - "TMap"
  - "STM.retry"
---

<!-- OUTLINE (to be replaced section by section)

Domain: a small cinema with seats A1..A4 and B1..B2. A seat has at most one owner.

Intro + Learning Objectives + Background (Ref is enough for one value; link job-processor tutorial and /reference/stm/)

Setup: zio only; the timestamped logger (Log.scala)

1. Check, Then Act, with a Ref
   - book(seat, customer) = get, check, yieldNow, update; five customers race for A1
   - real output: several customers are told they got A1
   - Ref#modify fixes one step on one value; the rest of the tutorial needs more than that

2. One Transaction with TRef and commit
   - TRef[Map[String, String]], STM.fail(SeatTaken), commit
   - same race: exactly one customer gets A1

3. A TMap of Seats, and Two Bookings as One Transaction
   - TMap[String, String]; book written once, bookPair = book(a) *> book(b)
   - contrast: two Ref#modify calls leave a half booking; the transaction keeps neither

4. Waiting for a Free Seat with STM.check
   - bookWhenFree: STM.check(owner.isEmpty); a cancel after 1 s wakes the waiter
   - timestamps from a real run; retryUntil mentioned

5. Alternatives with orElse
   - book(A1) orElse book(A2); bookPair(A1, A2) orElse bookPair(B1, B2): writes of the failed branch are discarded
   - bookWhenFree(A1) orElse book(B1): take another seat now instead of waiting

6. Side Effects Belong After the Commit
   - a println inside the waiting transaction runs twice; STM.onCommit runs once

7. Putting It Together
   - BookingService with TMap; book, bookPair, bookWhenFree, cancel; onCommit logging

Ref, Semaphore or STM? (short table)

Running the Examples / What You've Learned / Where to Go Next
-->
