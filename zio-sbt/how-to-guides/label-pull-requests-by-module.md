# Label Pull Requests by Module

> With `ciEnableLabeler`, the plugin generates `labeler.yml`, a workflow that runs [`actions/labeler`](https://github.com/actions/labeler) to label each pull request with the modules it changes. To find the open pull requests of a module, search for `is:pr is:open label:"module: core"`.

The labeler is off by default, because it needs two things that a build can't set up: the labels, and the permission to run.

## 1. Enable the Labeler

```scala
ThisBuild / ciEnableLabeler := true
```

Then run `sbt ciGenerateGithubWorkflow` and commit `.github/workflows/labeler.yml` and `.github/labeler.yml`. Both belong to the build: existing files are overwritten, and `ciCheckGithubWorkflow` fails when they are out of date.

## 2. Create the Labels

The labeler can't create labels, so its run fails when it needs one that doesn't exist. Print the commands that create them, and run the ones you need:

```bash
sbt ciPrintLabelCommands
```

## 3. Allow the Workflow to Run

The workflow uses the `pull_request_target` event, because a `pull_request` run has no permission to label pull requests from forks. GitHub blocks this event in public repositories by default. An admin has to allow it with a policy, in **Settings > Actions > Policies** of the repository or of the organization:

- **Repositories** (organization only): the ones that use the labeler.
- **Workflows**: include by pattern `.github/workflows/labeler.yml`.
- **Events**: only `pull_request_target`.

:::warning
Don't leave out the workflow pattern. The policy would then apply to every workflow, and block the ones that run on `push` or `pull_request`.
:::

The workflow never checks out or runs code of the pull request, and its token can only read the repository and write to pull requests. Keep it that way: don't add steps to a workflow that uses `pull_request_target`.

The labeler starts working once the generated files are on the default branch, because GitHub reads them from there.

## How Modules Are Found

The plugin derives one label from the folder of each sbt project:

| Folder | Label | Why |
| --- | --- | --- |
| `core/jvm`, `core/js`, `core/native` | `module: core` | The platforms of a cross-platform project are one module |
| `core-tests` | `module: core` | Tests count as the module they test, if there is one |
| `zio-json-yaml` in the repository `zio-json` | `module: yaml` | The repository name is dropped |
| `zio-json` in the repository `zio-json` | `module: zio-json` | There is nothing else to call it |
| `benchmarks`, `zio-kafka-bench` | `benchmarks` | |
| `examples`, `examples/core` | `examples` | |

The root project and projects without a `src` folder are skipped. So are the projects of [sbt-projectmatrix](https://github.com/sbt/sbt-projectmatrix), whose folders are not their source folders: add rules for them. A build with fewer than two labels gets no labeler, because every change would get the same label.

When a pull request stops changing a module, the next push removes the label, even if someone added it by hand. Labels that the labeler doesn't know are never touched.

## Change the Rules

`ciLabelerRules` adds rules. When a rule names the folder of a module, it replaces the derived one, which is how to rename a label:

```scala
import zio.sbt.githubactions.LabelerRule

ThisBuild / ciLabelerRules := Seq(
  LabelerRule("documentation", Seq("docs/**")),
  LabelerRule("module: core", Seq("zio-kafka/**", "zio-kafka-test/**"))
)
```

To write the whole list yourself, also set `ThisBuild / ciLabelerDeriveRules := false`.
