---
id: index
title: "Introduction to ZIO Streams"
---

import ThemedImage from '@theme/ThemedImage';

```scala mdoc:invisible
import zio.{ZIO, Task}
import zio.Queue
import zio.stream.{ZStream, ZPipeline}
import java.nio.file.{Files, Path, Paths}
import zio.Console._
import java.io.IOException
```

The primary goal of a streaming library is to introduce **a high-level API that abstracts the mechanism of reading and writing operations using data sources and destinations**.

A streaming library helps us to concentrate on the business logic and separates us from low-level implementation details.

## Installation

ZIO Streams ships as its own module. In order to use it, we need to add the following line to our `build.sbt` file:

```scala mdoc:passthrough
println(s"""```scala""")
println(
s"""libraryDependencies += "dev.zio" %% "zio-streams" % "${zio.BuildInfo.version.split('+').head}""""
)
println(s"""```""")
```

## Use Cases

There are lots of examples of streaming that people might not recognize, this is a common problem especially for beginners. A beginner might say "I don't need a streaming library. Why should I use that?". It's because they don't see streams. Once we use a streaming library, we start to see streams everywhere but until then we don't understand where they are. 

Before diving into ZIO Streams, let's list some use cases of a streaming solution and see why we would want to program in a streaming fashion:

- **Files** — Every time an old school API interacting with a file has very low-level operators like "Open a file, get me an InputStream, and a method to read the next chunk from that InputStream, and also another method to close the file". Although that is a very low-level imperative API, there is a way to see files as streams of bytes. 

- **Sockets** — Instead of working with low-level APIs, we can use streams to provide a stream-based implementation of server socket that hides the low-level implementation details of sockets. We could model socket communication as a function from a stream of bytes to a stream of bytes. We can view the input of that socket as being a stream, and its output as being another stream.

- **Event-Sourcing** — These days, it is common to want to build event-sourced applications which work on events or messages in a queuing system like Kafka or AMQP systems and so forth. The foundation of this architecture is streaming. Also, they are useful when we want to do a lot of data analytics and so forth.  

- **UI Applications** — Streams are the foundation of almost every single modern UI application. Every time we click on something, under the hood that is an event. We can use low-level APIs like subscribing callbacks to the user events but also we can view those as streams of events. So we can model subscriptions as streams of events in UI applications. 

- **HTTP Server** —  An HTTP Server can be viewed as a stream. We have a stream of requests that are being transformed to a stream of responses; a function from a stream of bytes that go to a stream of bytes.

So streams are everywhere. We can see all of these different things as being streams. Everywhere we look we can find streams. Basically, all data-driven applications, almost all data-driven applications can benefit from streams. 

## Motivation

Assume, we would like to take a list of numbers and grab all the prime numbers and then do some more hard work on each of these prime numbers. We can do it using `ZIO.foreachPar` and `ZIO.filterPar` operators like this:

```scala mdoc:silent
import zio.ZIOAspect._

def isPrime(number: Int): Task[Boolean] = ZIO.succeed(???)
def moreHardWork(i: Int): Task[Boolean] = ZIO.succeed(???)

val numbers = 1 to 1000

for {
  primes <- ZIO.filterPar(numbers)(isPrime)
  _      <- ZIO.foreachPar(primes)(moreHardWork) @@ parallel(20)
} yield ()
```

This processes the list in parallel and filters all the prime numbers, then takes all the prime numbers and does some more hard work on them.

There are two problems with this example:

- **High Latency** — We are not getting any pipelining, we are doing batch processing. We need to wait for the entire list to be processed in the first step before we can continue to the next step. This can lead to a pretty severe loss of performance.

- **Limited Memory** — We need to keep the entire list in memory as we process it and this doesn't work if we are working with an infinite data stream.

With ZIO stream we can change this program to the following code:

```scala mdoc:silent:nest
def prime(number: Int): Task[(Boolean, Int)] = ZIO.succeed(???)

ZStream.fromIterable(numbers)
  .mapZIOParUnordered(20)(prime(_))
  .filter(_._1).map(_._2)
  .mapZIOParUnordered(20)(moreHardWork(_))
```

We converted the list of numbers using `ZStream.fromIterable` into a `ZStream`, then we mapped it in parallel, twenty items at a time, and then we performed the hard work problem, twenty items of a time. This is a pipeline, and this easily works for an infinite list.

One might ask, "Okay, I can get the pipelining by using fibers and queues. So why should I use ZIO streams?". It is extremely tempting to write the pipeline like this. We can create a bunch of queues and fibers, then we have fibers that copy information between the queues and perform the processing concurrently. It ends up something like this:

```scala mdoc:silent:nest
def writeToInput(q: Queue[Int]): Task[Unit]                            = ZIO.succeed(???)
def processBetweenQueues(from: Queue[Int], to: Queue[Int]): Task[Unit] = ZIO.succeed(???)
def printElements(q: Queue[Int]): Task[Unit]                           = ZIO.succeed(???)

for {
  input  <- Queue.bounded[Int](16)
  middle <- Queue.bounded[Int](16)
  output <- Queue.bounded[Int](16)
  _      <- writeToInput(input).fork
  _      <- processBetweenQueues(input, middle).fork
  _      <- processBetweenQueues(middle, output).fork
  _      <- printElements(output).fork
} yield ()
```

We created a bunch of queues for buffering source, destination elements, and intermediate results.

There are some problems with this solution. As fibers are low-level concurrency tools, using them to create a data pipeline is not straightforward. We need to handle interruptions properly. We should care about resources and make sure every resource is released. We need to shut down the pipeline in the right way by waiting for queues to be drained.

Although fibers are very efficient and more performant than threads, they are advanced concurrency tools. So it is better to avoid using them to do manual pipelining. Instead, we can use ZIO streams:

```scala mdoc:silent:nest
def generateElement: Task[Int]    = ZIO.succeed(???)
def process(i: Int): Task[Int]    = ZIO.succeed(???)
def printElem(i: Int): Task[Unit] = ZIO.succeed(???)

ZStream
  .repeatZIO(generateElement)
  .buffer(16)
  .mapZIO(process(_))
  .buffer(16)
  .mapZIO(process(_))
  .buffer(16)
  .tap(printElem(_))
```

We have a buffer in between each step. We performed our computations in between. This is everything we need to get that pipelining in the same fashion that it looked before.

## Why Streams?

ZIO stream has super compelling advantages of using high-level streams. ZIO solution to streaming solves a lot of common streaming pain points. It shines in the following topics:

### 1. High-level and Declarative

This means in a very short snippet of a fluent code we can solve very outrageously complicated problems with just a few simple lines.

### 2. Asynchronous and Non-blocking

They are asynchronous and non-blocking: waiting for data suspends a fiber, not a thread. (For the Reactive Streams standard, see the `zio-interop-reactivestreams` library.) They're super-efficient and very scalable. We can minimize our application latency and increase its performance. We can avoid wasting precious thread resources by using non-blocking and asynchronous ZIO streams. 

### 3. Concurrency and Parallelism

Streams are concurrent. They have a lot of concurrent operators. All the operations on them are safe to use in presence of concurrency. And also just like ZIO gives us parallel operators with everything, there are lots of parallel operators. We can use the parallel version of operators, like `mapZIOPar`, `flatMapPar`.

Parallel operators allow us to fully saturate and utilize all CPU cores of our machine. If we need to do bulk processing on a lot of data and use all the cores on our machine, so we can speed up the process by using these parallel operators. 

### 4. Resource Safety

Resource safety is not a simple thing to guarantee. Assume when we have several streams, some of them are sockets and files, some of them are API calls and database queries. When we have all these streams, and we are transforming and combining them, and we are timing some out, and also some of them are doing concurrent merges; what happens when things go wrong in one part of that stream graph? ZIO streams guarantees that every resource a stream acquires is released when the stream ends, whether it succeeds, fails or is interrupted. 

So when streams have to be terminated for error or timeout or interruption reasons or whatever, ZIO will always safely shutdown and release the resources associated with that stream usage. 

We don't have to worry about resource management anymore. We can work at high-level and just declaratively describe our stream graph and then ZIO will handle the tricky job of executing that and releasing every resource when something goes wrong, when a timeout or interruption happens, or when we are done with a result. 

### 5. High Performance and Efficiency

When we are doing an I/O job, the granularity of data is not at the level of a single byte. For example, we never read or write a single element from/to a file descriptor. We always use multiple elements. So when we are doing an I/O operation it is a poor practice to read/write element by element and this decreases the performance of our program. 

In order to achieve high efficiency, ZIO stream implicitly chunks everything, but it still presents us with a nice API that is at the level of every single element. So we can always deal with streams of individual elements even though behind-the-scenes ZIO is doing some chunking to make that performant. This is one of the tricks that enables ZIO streams to have such great performance. 

ZIO Streams are working at the level of chunks. Every time we are working with ZIO streams, we are also working with chunks implicitly. So there are no streams with individual elements. Streams always use chunks. Every time we pull an element out of a ZIO stream, we end up pulling a chunk of elements under the hood. 

### 6. Seamless Integration with ZIO

ZIO stream has a powerful seamless integrated support for ZIO. It uses `Scope`, `Schedule`, and any other powerful data types in ZIO. So we can stay within the same ecosystem and get all its significant benefits.

### 7. Back-Pressure

We get back-pressuring for free. With ZIO streams it is actually not a back-pressuring, but it is equivalent. In push-based streams like Akka Streams, streams are push-based; when an element comes in, it is pushed downward in the pipeline. That is what leads to the need for back-pressuring. Back-pressuring makes the push-based stream much more complicated than it needs to be. 

Push-based streams are good at splitting streams because we have one element, and we can push it to two different places. That is nice and elegant, but they're terrible at merging streams and that is because you end up needing to use queues, and then we run into a problem. In the case of using queues, we need back-pressuring, which leads to a complicated architecture. 

In ZIO when we merge streams, ZIO uses pull-based streams. They need minimal computation because we pull elements at the end of our data pipeline when needed. When the sink asks for one element, then that ripples all the way back through the very edges of the system. 

A sequential pipeline does no work until downstream pulls. Concurrent operators such as `ZStream#buffer`, `ZStream#merge`, and `ZStream#mapZIOPar` run their upstream on separate fibers and let it run ahead by a bounded amount (`buffer` and `mapZIOPar` through a bounded queue, `merge` by at most one chunk per side); when that limit is reached the producer waits, which gives back-pressure without a separate protocol.

<ThemedImage
  alt="Without buffer, stream.mapZIO(f).run(sink) runs on one fiber: the sink pulls mapZIO, mapZIO pulls the upstream, and one chunk flows back each time. With buffer(16), a producer fiber runs the upstream and calls offerAll to fill Queue.bounded(16), and the sink takes one element at a time. When the queue is full, the producer waits. bufferSliding(n) drops the oldest element and bufferDropping(n) the new one, so neither waits. When the stream is done, the producer fiber is interrupted and the queue is shut down. mapZIOPar also uses a bounded queue of 16; merge runs each side at most one chunk ahead."
  sources={{
    light: '/img/stream-buffer-light.svg',
    dark: '/img/stream-buffer-dark.svg',
  }}
/>

Without a buffer the upstream runs only when the sink pulls; with `buffer(16)` it runs ahead on its own fiber until the queue is full.

### 8. Infinite Data using Finite Memory

Streams let us work on infinite data in a finite amount of memory. When we are writing streaming logic, we don't have to worry about how much data we are ultimately going to process.

That is because we are just building a workflow, a description of the processing. We are not manually loading up everything into memory, into a list, and then doing our processing on a list. That doesn't work very well because we can only fit a finite amount of memory into our computer at one time. 

ZIO streams enable us just concentrate on our business problem, and not on how much memory this program is going to consume. So we can write these computations that work over streams that are totally infinite but in a finite amount of memory and ZIO handles that for us.

Assume we have the following code. This is a snippet of a code that reads a file into a string using Apache Commons IO, splits the string into new lines, then iterates over lines and prints them out. It is pretty simple and easy to read and also it is simple to understand:

```scala mdoc:compile-only
import org.apache.commons.io.FileUtils
import java.io.File

for (line <- FileUtils.readFileToString(new File("file.txt")).split('\n'))
  println(line)
```

The only problem here is that if we run this code with a file that is very large which is bigger than our memory, that is not going to work. Instead, we can reach the same functionality, by using the stream API:

```scala mdoc:silent:nest
ZStream.fromFileName("file.txt")
  .via(ZPipeline.utf8Decode >>> ZPipeline.splitLines)
  .foreach(printLine(_))
```

By using ZIO streams, we do not care how big a file is, we just concentrate on the logic of our application.

## Core Abstractions

To define a stream workflow there are three core abstractions in ZIO stream; _Streams_, _Sinks_, and _Pipelines_:

1. **[ZStream](zstream/index.md)** — Streams act as _sources_ of values. We get elements from them. They produce values.

2. **[ZSink](zsink/index.md)** — Sinks act as _receptacles_ or _sinks_ for values. They consume values.

3. **[ZPipeline](zpipeline.md)** — Pipelines act as _transformers_ of values. They take individual values, and they transform or decode them. 

### Stream

The `ZStream` data type is similar to the `ZIO` effect: it has `R`, `E`, and `A`. It has environment, error, and element type. 

The difference between the `ZIO` and `ZStream` is that:

- A `ZIO` effect will always succeed or fail. If it succeeds, it will succeed with a single element.

- A `ZStream` can succeed with zero or more elements. So we can have an _empty stream_. A `ZStream[R, E, A]` doesn't necessarily produce any `A`s, it produces zero or more `A`s. 

So, that is a big difference. The type `ZStream[R, E, A]` never guarantees that a stream is non-empty: any stream may produce zero, one, many, or infinitely many `A`s.

There is no way to check to see if a stream is empty or not, because that computation hasn't started. Streams are super lazy, so there is no way to say "Oh! does this stream contain anything?" No! We can't figure that out. We have to use it and try to do something with it, and then we are going to figure out whether it had something.

### Sink

The basic idea behind the `Sink` is that **it consumes values of some type, and then it ends up when it is done. When the sink is done, it produces the value of a different type**. 

Sinks are a bit like **parsers**; they consume some input, when they're done, they produce a value. Also, they are like **databases**; they read enough from input when they don't want anymore, they can produce some value or return unit.

Some sinks will produce nothing as their return type parameter is `Nothing`, which means that the sink is always going to accept more and more input; it is never ever going to be done. 

Just like Streams, sinks are super compositional. Sink's operators allow us to combine two sinks together or transform them. That allows us to generate a vast variety of sinks.

Streams and Sinks are duals in category theory. One produces values, and the other one consumes them. They are mere images of each other. They both have to exist. A streaming library cannot be complete unless it has streams and sinks. ZIO has a real sink, and we can compose sinks to build new sinks.

### Pipeline

With `Pipeline`s, we can transform streams from one type to another, in a **stateful fashion**, which is sometimes necessary when we are doing encoding and decoding. 

Pipeline is a transformer of element types. Pipeline accepts some element of type `A` and produces some element of type `B`, and it may fail along the way or use the environment. It just transforms elements from one type to another type in a stateful way. 

For example, we can write counter with pipelines. We take strings and then split them into lines, and then we take the lines, and we split them into words, and then we count them. 

Another common use case of pipelines is **writing codecs**. We can use them to decode the bytes into strings. We have a bunch of bytes, and we want to end up with a JSON and then once we are in JSON land we want to go from JSON to our user-defined data type. So, by writing a pipeline we can convert that JSON to our user-defined data type.

Pipelines can be thought of as **element transformers**. They transform elements of a stream:

1. We can take a pipeline, and we can stack it onto a stream to change the element type. For example, we have a Stream of `A`s, and a pipeline that goes from `A` to `B`, so we can take that pipeline from `A` to `B` and stack it on the stream to get back a stream of `B`s. 

2. Also, we can stack a pipeline onto the front of a sink to change the input element type. If some sink consumes `B`s, and we have a pipeline from `A` to `B` we can take that pipeline stack it onto the front of the sink and get back a new sink that consumes `A`s. 

Assume we are building the data pipeline, the elements come from the far left, and they end up on the far right. Events come from the stream, they end up on the sink, along the way they're transformed by pipelines. **Pipelines are the middle section of the pipe that keep on transforming those elements in a stateful way**. 

<ThemedImage
  alt="A ZStream[R, E, A] produces elements, a ZPipeline[R, E, A, B] transforms them, and a ZSink[R, E, B, L, Z] consumes them and ends with a Z. Elements flow downstream, left to right, in chunks: Chunk[A], then Chunk[B]. Demand flows upstream, right to left: the sink pulls, and each stage pulls from the one before. What >>> returns: stream >>> pipeline is a ZStream, the same as stream.via(pipeline); pipeline >>> pipeline is a ZPipeline; pipeline >>> sink is a ZSink; stream >>> sink is a ZIO, the same as stream.run(sink). Nothing is pulled until that ZIO runs. buffer, merge and mapZIOPar let upstream run ahead by a bounded amount. All three types wrap a ZChannel, and >>> pipes one channel into the next."
  sources={{
    light: '/img/stream-pipe-light.svg',
    dark: '/img/stream-pipe-dark.svg',
  }}
/>

Elements flow from the stream to the sink, while the sink's demand flows back the other way.
