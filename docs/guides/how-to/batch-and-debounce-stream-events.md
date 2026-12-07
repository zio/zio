---
id: batch-and-debounce-stream-events
title: "Batch and Debounce Stream Events"
description: "Group stream events into batches by size or time with groupedWithin, and act only after events stop arriving with debounce."
keywords:
  - "Batching"
  - "Debounce"
  - "groupedWithin"
  - "grouped"
  - "ZStream"
---

<!-- OUTLINE (replaced by the full text in the next commits)

Intro: two goals - send events in batches (size OR time, whichever first), and act only after a quiet period.
## The Problem            - one write per event is slow; grouped(n) alone makes the last batch wait
## Prerequisites          - zio, zio-streams; Timeline helper prints times
## Batching by Size with grouped      - grouped(3), trickle: last batch waits for the stream to end
## Batching by Size or Time with groupedWithin  - burst fills batches; trickle fires the timer; when timer starts; partial batch at end; empty batches
## Writing Each Batch in One Call      - mapZIO on the batch; back-pressure while the write runs
## Acting After a Quiet Period with debounce  - gaps; same-chunk rule; rechunk(1)
## Choosing Between debounce, throttle and groupedWithin  - table, link rate-limit-calls
## Batching by Weight (optional)       - foldWeighted
## Running the Examples
-->
