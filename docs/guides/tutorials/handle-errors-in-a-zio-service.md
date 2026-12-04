---
id: handle-errors-in-a-zio-service
title: "Handle Errors in a Real Service"
sidebar_label: "Handle Errors in a Service"
description: "Build a small order service step by step: a domain error type, failures and defects, recovery, a timeout, one retry, and logging the full Cause."
keywords:
  - "Error Handling"
  - "Domain Errors"
  - "Defects"
  - "refineOrDie"
  - "timeoutFail"
  - "Cause"
---

<!-- Outline -->

## Learning Objectives
## Background
## Setup
## 1. A Service That Fails with `Throwable`
## 2. A Domain Error Type
## 3. Failures and Defects at the Boundary
## 4. Recovering Where the Caller Can Act
## 5. Putting a Timeout on a Slow Dependency
## 6. Retrying a Busy Dependency Once
## 7. Reporting Unexpected Errors with Their Cause
## 8. Putting It Together
## Which Operator to Use
## Running the Examples
## What You've Learned
## Where to Go Next
