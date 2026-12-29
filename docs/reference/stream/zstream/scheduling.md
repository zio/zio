---
id: "scheduling"
title: "Scheduling"
description: "ZStream scheduling combinators for controlling emission timing and spacing of stream outputs using configurable schedule policies."
keywords:
  - "ZStream"
  - "Schedule"
  - "Scheduling"
---

To schedule the output of a stream we use `ZStream#schedule` combinator.

Let's space between each emission of the given stream:

```scala mdoc:silent:nest
import zio._
import zio.stream._

val stream = ZStream(1, 2, 3, 4, 5).schedule(Schedule.spaced(1.second))
```

Before each element is emitted, the schedule is stepped with it and its delay is waited, so the first element is delayed too. When the schedule is done, it is reset and the stream goes on; no element is dropped. Each element is emitted in its own chunk.

`ZStream#scheduleWith` and `ZStream#scheduleEither` also emit the schedule's output each time it ends, right after the element that ended it. `ZStream#scheduleEither` emits the elements as `Right` and the schedule's output as `Left`; `ZStream#scheduleWith` takes two functions that map both to one type.
