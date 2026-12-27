---
id: index
title: "ZIO Guides"
sidebar_label: "Overview"
---

## Quickstart Guides

The following guides have been written to help you get started with ZIO with minimal effort and without the need to fully understand the underlying technology:

1. [ZIO Quickstart: Hello World](quickstarts/hello-world.md)
2. [ZIO Quickstart: Building a RESTful Web Service](quickstarts/restful-webservice.md)
3. [ZIO Quickstart: Building a GraphQL Web Service](quickstarts/graphql-webservice.md)
4. [ZIO Quickstart: Building a gRPC Server and Client](https://scalapb.github.io/zio-grpc/docs/quickstart/)

## Guides

1. [The Differ Data Type](compositional-fiberref-updates-with-differ.md) — Learn how `Differ[Value, Patch]` powers compositional, patch-based `FiberRef` updates that faithfully merge concurrent fiber changes.

## Tutorial Guides

1. [How to Make a ZIO Application Configurable?](tutorials/make-a-zio-application-configurable.md)
2. [How to Encode and Decode JSON Data](tutorials/encode-and-decode-json-data.md)
3. [How to Enable Logging in a ZIO Application?](tutorials/enable-logging-in-a-zio-application.md)
4. [How to Create a Custom Logger for a ZIO Application?](tutorials/create-custom-logger-for-a-zio-application.md)
5. [How to Run Our First ZIO Project With VSCode?](tutorials/run-our-first-zio-project-with-vscode.md)
6. [How to Run Our First ZIO Project With IntelliJ IDEA?](tutorials/running-our-first-zio-project-with-intellij-idea.md) 
7. [How to Build a RESTful Web Service](tutorials/build-a-restful-webservice.md)
8. [How to Deploy a ZIO Application Using Docker?](tutorials/deploy-a-zio-application-using-docker.md)
9. [How to Monitor a ZIO Application Using ZIO's Built-in Metric System?](tutorials/monitor-a-zio-application-using-zios-built-in-metric-system.md)
10. [How to Produce/Consume Data To/From Kafka Topics?](/zio-kafka/tutorial)
11. [How to Debug a ZIO Application?](tutorials/debug-a-zio-application.md)
12. [How to Hot-Swap Services with Reloadable?](tutorials/reloadable-services.md)
13. [How to Build a Concurrent Job Processor with Fibers, Queue and Ref?](tutorials/build-a-concurrent-job-processor.md)
14. [How to Process a Large File with ZIO Streams?](tutorials/process-a-large-file-with-zio-streams.md)
15. [How to Build an Application from Services and Layers?](tutorials/build-an-app-with-services-and-layers.md)
16. [How to Test a ZIO Application End to End?](tutorials/test-a-zio-application.md)
17. [How to Handle Errors in a Real Service?](tutorials/handle-errors-in-a-zio-service.md)
18. [How to Coordinate Shared State with STM?](tutorials/coordinate-state-with-stm.md)
19. [Schedule Step by Step — Retry and Repeat Policies in ZIO](tutorials/retry-and-repeat-policies-with-schedule.md)
20. [Tutorial: How to Build a GraphQL Web Service](tutorials/build-a-graphql-webservice.md)
21. [Tutorial: How to Gracefully Shutdown ZIO Applications?](tutorials/gracefully-shutdown-zio-application.md)
22. [Getting Started with ThreadLocalBridge](tutorials/getting-started-threadlocal-bridge.md)

## How-to Guides

1. [Run Many Effects in Parallel with a Concurrency Limit](how-to/run-effects-in-parallel-with-a-limit.md)
2. [Run a Background Job for the Lifetime of the Application](how-to/run-a-background-job.md)
3. [Limit the Rate of Calls to an External Service](how-to/rate-limit-calls.md)
4. [Batch and Debounce Stream Events](how-to/batch-and-debounce-stream-events.md)
5. [Pool Connections with ZPool](how-to/pool-connections-with-zpool.md)
6. [Diagnose a Slow or Stalled ZIO Application](how-to/diagnose-a-slow-application.md)
7. [Read a ZIO Stack Trace](how-to/read-a-zio-stack-trace.md)

## Integration Guides

1. [How to Build and Run a ZIO Application on Scala Native](scala-native.md)
2. [How to Build and Run a ZIO Application on Scala.js](scala-js.md)
3. [How to Interop with Cats Effect?](interop/with-cats-effect.md)
4. [How to Interop with Future?](interop/with-future.md)
5. [How to Interop with Java?](interop/with-java.md)
6. [How to Interop with JavaScript?](interop/with-javascript.md)

## Migration Guides

1. [ZIO 2.2 Migration Guide](migrate/zio-2.2-migration-guide.md)
2. [ZIO 2.x Migration Guide](migrate/migration-guide.md)
3. [How to Migrate from Cats Effect to ZIO?](migrate/from-cats-effect.md)
4. [How to Migrate from Monix to ZIO?](migrate/from-monix.md)
5. [How to Migrate from Scala Future to ZIO?](migrate/from-future.md)
6. [How to Migrate From Akka to ZIO?](migrate/from-akka.md)
