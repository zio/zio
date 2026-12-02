---
id: tracing
title: "Introduction to Tracing in ZIO"
sidebar_label: Tracing
description: "ZIO's distributed tracing support via OpenTelemetry API for tracking requests across multiple services in distributed systems."
keywords:
  - "Distributed Tracing"
  - "OpenTelemetry API"
  - "Request Tracking"
  - "Service Tracing"
  - "Telemetry Integration"
  - "Request Lifetime"
---

Although logs and metrics are useful for understanding the behavior of individual services, they are not enough to provide a complete overview of the lifetime of a request in a distributed system.

In a distributed system, a request can span multiple services and each service can make multiple requests to other services to fulfill the request. In such a scenario, we need to have a way to track the lifetime of a request across multiple services to diagnose what services are the bottlenecks and where the request is spending most of its time.

ZIO Telemetry supports tracing through the OpenTelemetry API. To learn more about tracing, please refer to the [ZIO Telemetry documentation](https://zio.dev/zio-telemetry/opentelemetry).

ZIO's implicit `Trace` parameter is a different thing. ZIO creates a `Trace` at each call site of a ZIO operator, recording its source location. The default logger uses it for the `location`, `file` and `line` fields of each log entry (see [ZLogger](logging/zlogger.md)), and a [`Cause`](../core/cause.md) uses it for the ZIO stack trace of each failure. It does not follow a request across services: distributed tracing needs ZIO Telemetry.
