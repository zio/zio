---
id: contributor-guidelines
slug: contributor-guidelines
title: "Contributor Guidelines"
description: "How to contribute to ZIO: get and build the project, find an issue, test and format your change, open a pull request, and get it merged."
---

Thank you for your interest in contributing to ZIO, which is a small, zero-dependency library for doing type-safe, composable concurrent and asynchronous programming!

We welcome contributions from all people! You will learn about functional programming, and you will add your own unique touch to the ZIO project. We are happy to help you to get started and to hear your suggestions and answer your questions.

_You too can contribute to ZIO, we believe in you!_

## Getting Started

This page takes you from an empty folder to a merged pull request, in this order:

1. [Get the project](#get-the-project) and [build it](#build-the-project) on your machine.
2. [Find an issue](#find-an-issue) to work on, and [fix it](#fix-an-issue).
3. [Prepare your code](#prepare-your-code): test it, format it, and commit it.
4. [Create a pull request](#create-a-pull-request), and work with the reviewers to [get it merged](#get-your-pull-request-merged).

Two kinds of contributions have their own guides. To improve these docs, see [Contributing to The ZIO Documentation](contributing-to-documentation.md); small documentation fixes need only a browser. To work on another ZIO library, such as ZIO Prelude, see [Contributing to the ZIO Ecosystem Projects](contributing-to-zio-ecosystem-projects.md).

AI tools are welcome in ZIO. Please read [Using AI Tools](#using-ai-tools) before you open an issue or a pull request with their help.

## Get The Project

You make your changes in your own copy of the ZIO repository, called a _fork_, and then propose them to the main repository with a pull request.

If you do not already have one, sign up for a free [GitHub account](https://github.com/join), and install [Git](https://git-scm.com/downloads). Then [fork the ZIO repository](https://github.com/zio/zio/fork) into your own account.

Next, clone your fork to your machine. Replace `your-user-name` with your GitHub user name:

```bash
git clone git@github.com:your-user-name/zio.git
cd zio
```

These commands connect to GitHub over SSH, so your account needs an [SSH key](https://docs.github.com/en/authentication/connecting-to-github-with-ssh).

Finally, add the main ZIO repository as a remote named `upstream`, and fetch its tags. The build tool uses the tags to work out the project's version:

```bash
git remote add upstream git@github.com:zio/zio.git
git fetch --tags upstream
```

You now have a complete copy of the ZIO project!

## Build the Project

ZIO is built with [sbt](https://www.scala-sbt.org/download/), which needs a JDK. Our CI (the automatic checks that run on every pull request) uses JDK 17, 21 and 25.

Start sbt from the root folder of the project:

```bash
sbt
```

The first start takes a while, because sbt downloads the project's dependencies. The project gives sbt up to 6 GB of memory. If the build is still slow, you can allow more with `sbt -J-Xmx8g`.

The repository contains many modules, and most of them are built for the JVM, Scala.js and Scala Native. The main one is `coreJVM`, the core library on the JVM. To compile it, type this command in the sbt shell:

```
coreJVM/compile
```

The tests of the core library are in a separate module. To compile them:

```
coreTestsJVM/Test/compile
```

If both commands succeed, you are ready to make changes. The `projects` command lists all the modules, and the [sbt documentation](https://www.scala-sbt.org) explains the rest.

## Find an Issue

If you have your own idea for a contribution, [open an issue](https://github.com/zio/zio/issues/new) first, to make sure the ZIO contributors are open to it.

Otherwise, look for a bug or a feature request in the [issue tracker](https://github.com/zio/zio/issues). Labels help you find a good fit; for example, [`good first issue`](https://github.com/zio/zio/issues?q=is%3Aissue%20state%3Aopen%20label%3A%22good%20first%20issue%22) marks issues that suit newcomers.

Before you start on an issue:

1. Check its timeline for pull requests that are already open. If one exists, consider reviewing or helping with it instead of opening a second one. A pull request that repeats an earlier open one and adds nothing new may be closed.
2. Ask in a comment if something is confusing. The author of the issue or another contributor can often help.
3. Check whether it needs a design decision. Some old issues do, especially the ones labelled `performance`. For changes like these, describe your plan in the issue and wait for a maintainer's reply before you write the code.
4. Post a comment saying that you intend to work on it, so that nobody else starts on the same issue.

## Fix an Issue

Create a branch for your change, starting from the latest `series/2.x`, which is ZIO's main branch:

```bash
git fetch upstream
git switch --no-track -c my-fix upstream/series/2.x
```

Then fix the bug or implement the feature, and add tests that cover your change. Follow the [Coding Guidelines](coding-guidelines.md), which describe the style and naming conventions of the ZIO code base.

There are no deadlines, so take your time! For most issues, aim for 2-3 weeks. If an issue stays quiet for much longer, especially a critical one, someone else may pick it up.

If you get stuck, open a [draft pull request](https://docs.github.com/en/pull-requests/collaborating-with-pull-requests/proposing-changes-to-your-work-with-pull-requests/about-pull-requests#draft-pull-requests) with your incomplete work and ask for help, or post a comment on the issue with a link to your branch.

## Prepare Your Code

You've implemented a new feature or fixed a bug, congratulations! Before you ask for a review, test, format and commit your change. Unless a step says otherwise, type the sbt commands in this section in the sbt shell.

### Run the Tests

Start with the tests closest to your change. For example, to run only the tests of `Ref`:

```
coreTestsJVM/testOnly zio.RefSpec
```

Then run all the JVM tests:

```
testJVM
```

Your pull request is also tested on Scala.js and Scala Native, and on Scala 2.12, 2.13 and 3. You don't have to run all of these yourself, because CI runs them for you.

### Format Your Code

CI rejects code that is not formatted. To format all the code:

```
fmt
```

The `build` command formats the code and then runs the JVM tests, in one step.

### Check the Documentation

If you changed a public API or a page in the `docs` folder, check that the code examples in the documentation still compile. This needs a larger thread stack than the default, so start it from your terminal:

```bash
sbt -J-Xss4m docs/mdoc
```

To see the website with your changes, follow [Editing Documentation Locally](contributing-to-documentation.md#editing-documentation-locally).

### Commit and Sync Your Branch

Back in your terminal, see which files you changed:

```bash
git status
```

Add the files that belong to your change, including any new ones, and commit them with a message that says what you did:

```bash
git add core/shared/src/main/scala/zio/NewFile.scala
git commit -m "Optimize race for lists of effects"
```

While you were working, other contributors were probably making their own improvements. Merge them into your branch:

```bash
git pull --no-rebase upstream series/2.x
```

Git may warn you that some files conflict. Don't worry! It means that you and another contributor edited the same parts of the same files. Open each file in a text editor, and combine your changes with theirs (both are important!). Then add the files with `git add`, finish the merge with `git commit`, and run the tests again.

## Create a Pull Request

First, push your branch to your fork:

```bash
git push -u origin my-fix
```

Next, [open a new pull request](https://github.com/zio/zio/compare) on GitHub, and select _compare across forks_. Choose `series/2.x` of `zio/zio` as the base, and your branch in your fork as the head.

In the description, include a short "Problem and solution" section that explains both in plain English, for a reader who has not seen the code, and link the issue. If you write `Fixes #1234`, GitHub closes that issue when the pull request is merged. If an AI tool helped, say so too; see [Using AI Tools](#using-ai-tools).

Finally, click _Create pull request_!

On your first pull request, a bot asks you to sign the [ZIO Contributor License Agreement](#zio-contributor-license-agreement).

## Get Your Pull Request Merged

Once you have a pull request open, it's still your job to get it merged!

Two checks must pass: `ci`, which covers the tests, the formatting and the website, and `license/cla`, which passes when you have signed the agreement. If `ci` fails, open its log to see why, and push a fix to the same branch. The pull request updates itself.

A maintainer also has to review your code. Reviews can take a few days, because open source projects are largely done outside of work, in people's leisure time. Be patient, but don't wait forever. If you haven't gotten a review within a few days, gently remind people that you need one.

Most reviews ask for some changes. This is normal, even for experienced contributors, and it keeps the quality of the code base high. Push your changes as new commits, and tell the reviewers when the code is ready for another look. You don't need to squash your commits, because GitHub combines them into one when the pull request is merged.

When your pull request is approved, a maintainer merges it. If that doesn't happen within a day or so, gently remind folks that it is ready.

Sit back, relax, and enjoy being a ZIO contributor!

## Using AI Tools

AI tools are welcome in ZIO, for code, tests, documentation, issues and pull requests. We ask three things.

**Say when AI helped.** Say in the pull request or issue description that you used AI. A signature such as `🤖 LLM-written` is enough. Saying so is not a mark against you.

**Own it.** You are responsible for every line you submit, whether you wrote it or a tool did. You can explain each change, and you follow up on the review, answering questions and fixing what it finds, with or without AI.

**Respect the CLA.** The [ZIO Contributor License Agreement](#zio-contributor-license-agreement) covers AI-assisted work too, so make sure you have the right to contribute the output under Apache 2.0.

## ZIO Contributor License Agreement

<a id="1-definitions"></a><a id="2-grant-of-rights"></a><a id="21-copyright-license"></a><a id="22-patent-license"></a><a id="23-outbound-license"></a><a id="24-moral-rights"></a><a id="25-our-rights"></a><a id="26-reservation-of-rights"></a><a id="3-agreement"></a><a id="4-disclaimer"></a><a id="5-consequential-damage-waiver"></a><a id="6-miscellaneous"></a>

The Contributor License Agreement (CLA) sets the terms under which you contribute to ZIO. It is a legally binding document, so please read the [full agreement](contributor-license-agreement.md) before you sign it.

A bot asks you to sign it on your first pull request. It covers everything you submit, including code written with an AI tool, so make sure you have the right to contribute it.

## See Also

- [Coding Guidelines](coding-guidelines.md) — Style and naming conventions for ZIO code
- [Contributing to The ZIO Documentation](contributing-to-documentation.md) — How to edit and preview these docs
- [Contributing to the ZIO Ecosystem Projects](contributing-to-zio-ecosystem-projects.md) — Guidelines for the other ZIO libraries
- [Code of Conduct](code-of-conduct.md) — How we treat each other in the ZIO community
