---
id: index
title: "Introduction to Observability in ZIO"
sidebar_label: Observability
description: "Overview of observability in ZIO: built-in logging, metrics, and fiber supervision, plus distributed tracing through ZIO Telemetry."
keywords:
  - "ZIO Observability"
  - "ZIO Logging"
  - "ZIO Metrics"
  - "Distributed Tracing"
  - "Supervisor"
  - "Application Monitoring"
---

Observability is the ability to understand what a running application is doing from the outside. In a highly concurrent application, where many fibers run at once and services are spread across several servers, we need information emitted by the application itself to find out about errors, response latency, and where a request spends its time. ZIO provides the building blocks for this in its core library, and connects to external tools for the rest.

## Pages in This Section

The section has three parts:

- **[Logging](logging/index.md)** — A lightweight built-in logging facade that standardizes the interface to logging functionality. It covers `ZIO.log`, log levels, log spans, and log annotations, and it can be plugged into an existing logging backend. The [ZLogger](logging/zlogger.md) page documents the composable functional logging interface behind it.
- **[Metrics](metrics/index.md)** — Counter, gauge, histogram, summary, and frequency metrics, defined as ZIO aspects that can be applied to an effect without changing its signature. The section also covers [metric labels](metrics/metriclabel.md) and [JVM metrics](metrics/jvm.md).
- **[Tracing](tracing.md)** — How to follow the lifetime of a request across several services in a distributed system, supported through the OpenTelemetry API in [ZIO Telemetry](https://zio.dev/zio-telemetry/opentelemetry).

## Where to Go Next

- **[ZIO Logging](https://zio.dev/zio-logging)** — Logging backends that the built-in logging facade can be plugged into.
- **[ZIO Telemetry](https://zio.dev/zio-telemetry/opentelemetry)** — Tracing through the OpenTelemetry API.
- **[Supervisor](../fiber/supervisor.md)** — `Supervisor[A]`, which observes when fibers start and end and produces a value of type `A`, for example the number of running fibers. It is documented with the other fiber pages.
- **[Fiber](../fiber/index.md)** — The lightweight threads of execution that a `Supervisor` observes.
