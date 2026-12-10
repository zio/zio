---
id: index
title: "Fiber-local State"
description: "Overview of fiber-local state in ZIO: FiberRef, ZState and ThreadLocalBridge, and how their values are copied on fork and merged on join."
keywords:
  - "Fiber-local State"
  - "FiberRef"
  - "ZState"
  - "ThreadLocalBridge"
---

`FiberRef` and `ZState` are state management tools scoped to a fiber: each fiber has its own copy, a forked child starts with its parent's current value, and its changes are merged back into the parent on join. `ThreadLocalBridge` keeps a `FiberRef` in sync with a Java `ThreadLocal`, for code that reads thread-local values.

Each has its own page: [`FiberRef`](fiberref.md), [`ZState`](zstate.md) and [`ThreadLocalBridge`](threadlocal-bridge.md).
