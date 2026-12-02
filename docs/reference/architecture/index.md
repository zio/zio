---
id: index
title: "Introduction to Application Architecture in ZIO"
sidebar_label: "Application Architecture"
description: "Overview of how to design and structure ZIO applications: the programming paradigms ZIO builds on, the non-functional requirements it helps meet, architectural patterns such as onion architecture and sidecars, and functional design patterns for data and domain modeling."
keywords:
  - "Application Architecture"
  - "Programming Paradigms"
  - "Non-functional Requirements"
  - "Onion Architecture"
  - "Sidecar Pattern"
  - "Functional Design Patterns"
  - "Domain Modeling"
---

The architecture of a ZIO application is shaped by the programming paradigms ZIO builds on, by the qualities the application must have, and by the patterns we use to structure its code and design its APIs. This section covers each of these in turn, from the paradigm level down to concrete patterns built from `ZLayer`, `ZIOApp`, and ZIO Streams.

## Pages in This Section

The section has four pages, ordered from the general to the specific:

- **[Programming Paradigms in ZIO](programming-paradigm.md)** — How ZIO combines functional programming for code maintainability with object-oriented programming for code organization, and how it relates to declarative, structured, and aspect-oriented programming through structured concurrency, `Scope`, `ZIOAspect`, and `TestAspect`.
- **[Non-functional Requirements](non-functional-requirements.md)** — Correctness, testability, maintainability, low latency, high throughput, robustness, resiliency, efficiency, and developer productivity, and the ZIO features that support each one.
- **[Architectural Patterns](architectural-patterns.md)** — Onion architecture assembled from `ZLayer` values, streaming architecture with ZIO Streams, the sidecar pattern with `ZIOApp#<>` or `ZIOApp#bootstrap`, and where to draw module boundaries as an application grows.
- **[Functional Design Patterns](functional-design-patterns.md)** — Functional data modeling with algebraic data types, and functional domain modeling with executable and declarative encodings, shown by building a small effect system from scratch.

## Where to Go Next

The patterns in this section rely on the following parts of the documentation:

- **[Writing ZIO Services](../service-pattern/index.md)** — How to define the services that form the layers of an onion architecture.
- **[Dependency Injection in ZIO](../di/index.md)** — How to assemble those services into a whole application with `ZLayer`.
- **[ZIO Streams](../stream/index.md)** — The streaming data types behind a streaming architecture.
- **[ZIO Test](../test/index.md)** — How to write tests as values, with test versions of the standard services such as `TestClock` and `TestConsole`.
