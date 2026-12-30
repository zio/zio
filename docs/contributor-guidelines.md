---
id: contributor-guidelines
slug: contributor-guidelines
title: "Contributor Guidelines"
description: "What is specific to contributing to ZIO: the issue rules, the build and test commands, the required checks, the AI tools policy, and the license agreement."
---

<a id="getting-started"></a>

Thank you for your interest in contributing to ZIO! This page lists what is specific to this project. It assumes that you already know Git, GitHub pull requests and sbt.

Two kinds of contributions have their own guides: [Contributing to The ZIO Documentation](contributing-to-documentation.md), and [Contributing to the ZIO Ecosystem Projects](contributing-to-zio-ecosystem-projects.md) for the other ZIO libraries. Everyone who takes part follows the [Code of Conduct](code-of-conduct.md).

## Find an Issue

Issues labelled [`good first issue`](https://github.com/zio/zio/issues?q=is%3Aissue%20state%3Aopen%20label%3A%22good%20first%20issue%22) suit newcomers. Before you write code:

- If you have your own idea, [open an issue](https://github.com/zio/zio/issues/new) first, to make sure the maintainers are open to it.
- Check the issue's timeline for open pull requests. A pull request that repeats an earlier open one and adds nothing new may be closed. Consider reviewing or helping with the existing one instead.
- Some issues need a design decision, especially the ones labelled `performance`. Describe your plan in the issue, and wait for a maintainer's reply.
- Comment on the issue to say that you are working on it. There are no deadlines, but if an issue stays quiet for much longer than 2-3 weeks, someone else may pick it up.

## Get The Project

[Fork `zio/zio`](https://github.com/zio/zio/fork), and base your work on `series/2.x`, the main branch. In your clone, fetch the tags of the main repository, because the build works out the project's version from them:

```bash
git remote add upstream git@github.com:zio/zio.git
git fetch --tags upstream
```

## Build the Project

ZIO is built with [sbt](https://www.scala-sbt.org/download/). CI uses JDK 17, 21 and 25. Most modules exist for the JVM, Scala.js and Scala Native, with the platform at the end of the name: `coreJVM`, `coreJS`, `coreNative`. The tests of the core library are in a separate module, `coreTestsJVM`.

## Prepare Your Code

<a id="fix-an-issue"></a>

Follow the [Coding Guidelines](coding-guidelines.md). Before you open a pull request, use these commands in the sbt shell:

- `coreTestsJVM/testOnly zio.RefSpec` runs one spec.
- `testJVM` runs all the JVM tests.
- `fmt` formats all the code. CI rejects unformatted code.
- `build` formats the code and then runs the JVM tests.

CI also tests Scala.js, Scala Native, and Scala 2.12, 2.13 and 3, so you don't have to run those yourself.

If you changed a public API or a page in `docs`, check that the documentation examples still compile. This needs a larger thread stack than the default, so start it from your terminal:

```bash
sbt -J-Xss4m docs/mdoc
```

## Create a Pull Request

<a id="get-your-pull-request-merged"></a>

Open the pull request against `series/2.x`. The description starts from a template with four short sections. Write them in plain English, for a reader who has not seen the code:

- **Problem**: what goes wrong or is missing, with a link to the issue. For a bug fix, also explain the cause.
- **Solution**: how your change solves it, and why you chose this way.
- **Testing**: what you tested, and how. For a bug fix, say whether the new test fails without the fix.
- **User-visible changes**: what changes for users in behavior, source compatibility or binary compatibility, and what they must do. Write "None" if nothing does. Maintainers can use this text in the release notes.

These sections are the minimum. Add any others that help the reader, such as the cause of a complex bug, benchmark results for a performance change, or what you left out on purpose. If an AI tool helped, say so in the description; see [Using AI Tools](#using-ai-tools).

To be merged, the pull request needs a maintainer's approval and two passing checks: `ci`, and `license/cla`, which passes when you have signed the [ZIO Contributor License Agreement](#zio-contributor-license-agreement). A bot asks you to sign it on your first pull request. You don't need to squash your commits, because GitHub combines them into one at the merge.

## Using AI Tools

AI tools are welcome in ZIO, for code, tests, documentation, issues and pull requests. We ask three things.

**Say when AI helped.** Say in the pull request or issue description that you used AI. If you know them, name the coding agent and the model, for example `🤖 Written with Claude Code (Claude Opus 5.6)`. Otherwise, a signature such as `🤖 LLM-written` is enough. Saying so is not a mark against you.

**Own it.** You are responsible for every line you submit, whether you wrote it or a tool did. You can explain each change, and you follow up on the review, answering questions and fixing what it finds, with or without AI.

**Respect the CLA.** The [ZIO Contributor License Agreement](#zio-contributor-license-agreement) covers AI-assisted work too, so make sure you have the right to contribute the output under Apache 2.0.

## ZIO Contributor License Agreement

<a id="1-definitions"></a><a id="2-grant-of-rights"></a><a id="21-copyright-license"></a><a id="22-patent-license"></a><a id="23-outbound-license"></a><a id="24-moral-rights"></a><a id="25-our-rights"></a><a id="26-reservation-of-rights"></a><a id="3-agreement"></a><a id="4-disclaimer"></a><a id="5-consequential-damage-waiver"></a><a id="6-miscellaneous"></a>

The Contributor License Agreement (CLA) is a legally binding document that sets the terms under which you contribute to ZIO. Please read the [full agreement](contributor-license-agreement.md) before you sign it. It covers everything you submit, including code written with an AI tool.
