---
id: "index"
title: "Introduction to State Management in ZIO"
description: "Overview of state management approaches in ZIO, covering recursion, global shared state with Ref, and fiber-local state with FiberRef and ZState."
keywords:
  - "State Management"
  - "Global Shared State"
  - "Fiber-local State"
  - "Ref"
  - "FiberRef"
  - "Concurrent State"
---

When we write a program, more often we need to keep track of some sort of state during the execution of the program. If an object has a state, its behavior is influenced by passing the time.

Here are some examples:

- **Counter**— Assume a RESTful API, which has a set of endpoints, and wants to keep track of how many requests have been made to each endpoint.
- **Bank Account Balance**— Each bank account has a balance, and it can be deposited or withdrawn. So its value is changing over time.
- **Temperature**— The temperature of a room is changing over time.
- **List length**— When we are iterating over a list of items, we might need to keep track of the number of items we have seen so far. So during the calculation of the length of the list, we need an intermediate state that records the number of items we have seen so far.

In imperative programming, one common way to store the state is using a variable. So we can update their values in place. But this approach can introduce bugs, especially when the state is shared between multiple components. So it is better to avoid using variables to keep track of the state.

From the aspect of concurrency, we have two general approaches to maintaining the state in functional programming:
1. **[Recursion](state-management-using-recursion.md)**— In this approach, we can update the state by passing the new state to the next component. This is a very easy way to maintain the state, but it can't be used in a concurrent environment, because we can't share the state between multiple fibers.

2. Concurrent— The concurrent state management is also has two variant, global and fiber-local state management:

   1. **[Global Shared State](global-shared-state.md)**- ZIO has a powerful data type called `Ref`, which is the description of a mutable reference. We can use `Ref` to share the state between multiple fibers, e.g. producer and consumer components.

   2. **[Fiber-local State](../fiber/fiber-local-state/index.md)**— ZIO provides two data types called `FiberRef` and `ZState` that can be used to maintain the state in a concurrent environment, but each fiber has its own state. Their states are not shared between other fibers. This prevents them from clobbering each other's state.

## Which Tool to Use

Each tool keeps state for a different audience. The fiber-local tools are documented with the other fiber pages, under [Fiber-local State](../fiber/fiber-local-state/index.md):

| Tool                                                                    | Who sees the state                                                       | Use it for                                                                                          |
| ----------------------------------------------------------------------- | ------------------------------------------------------------------------ | --------------------------------------------------------------------------------------------------- |
| [Recursion](state-management-using-recursion.md)                        | the computation that passes it along                                     | state that one computation threads through its own steps                                            |
| [`Ref`](../concurrency/primitives/ref.md)                               | every fiber that holds the `Ref`                                         | state that many fibers read and update, such as a counter                                           |
| [`Ref.Synchronized`](../concurrency/primitives/refsynchronized.md)      | every fiber that holds the `Ref.Synchronized`                            | shared state whose updates run effects                                                              |
| [`FiberRef`](../fiber/fiber-local-state/fiberref.md)                    | one fiber; a forked fiber starts with a copy, and joining merges it back | context that follows a fiber, such as a request id or log annotations                               |
| [`ZState`](../fiber/fiber-local-state/zstate.md)                        | one fiber, like `FiberRef`                                               | state that effects read and write through the environment with `ZIO.getState` and `ZIO.updateState` |
| [`ThreadLocalBridge`](../fiber/fiber-local-state/threadlocal-bridge.md) | one fiber, copied into a Java `ThreadLocal`                              | fiber-local values that Java code reads from a `ThreadLocal`                                        |
