---
id: pool-connections-with-zpool
title: "Pool Connections with ZPool"
sidebar_label: "Pool Connections"
description: "Keep a pool of expensive connections with ZPool, borrow one per request, replace broken ones, and share the pool as a layer that closes at shutdown."
keywords:
  - "Connection pool"
  - "ZPool"
  - "Resource management"
  - "ZLayer.scoped"
  - "Bounded concurrency"
---

<!-- OUTLINE (to be replaced by the page text)

Intro: goal (pool of expensive connections, borrow per request, returned automatically,
sized fixed or min-max, broken ones replaced, shared as a layer closed at shutdown).
Recipe table: situation -> API.

## The Problem
One connection per request (slow open, many sockets) vs one shared connection (bottleneck).
compile-only "before" without ZPool. Link reference Motivation.

## Prerequisites
zio dependency, assumed knowledge (Scope, ZLayer), the fake Connection (prints open/close with id).

## Make a Fixed Pool
ZPool.make(ZIO.acquireRelease(open)(close), 3): all 3 open at creation, all close when the scope closes.
Example: FixedPoolExample.

## Borrow One Connection per Request
ZIO.scoped(pool.get.flatMap(use)). 3 connections, 6 concurrent requests with timestamps: extra requests wait.
The connection returns when the inner scope closes, also on failure and interruption.
Examples: BorrowExample, ReturnExample.

## Replace a Broken Connection
invalidate on a connection error; printed ids show when the old one closes and a new one opens.
Example: InvalidateExample.

## Grow and Shrink with Load
make(get, 2 to 4, ttl): opens extra connections under load up to max; after ttl of no activity
it closes idle extras (measured).
Example: GrowShrinkExample.

## Share the Pool as a Layer
ZLayer.scoped builds the pool, a small UserRepo service borrows from it, connections close at shutdown.
Link H-4. Example: LayerExample.

## When Not to Use ZPool
Database libraries with their own pool (JDBC pools): use theirs. ZPool fits clients that have none.

## Running the Examples
## Going Further
-->
