# ZIO Agent Guidelines

Zero-dependency Scala library for type-safe, composable asynchronous and concurrent programming.

## Git & CI

- Write every PR description with the sections of `.github/pull_request_template.md`, and follow the comments in it. These sections are the minimum: add any others that help the reader. Read the file first: `gh pr create --body` does not apply the template.
- End every PR description with the name of the coding agent and the model that you used, for example `🤖 Written with Claude Code (Claude Opus 5.6)`. If you don't know the model, name only the agent.
- Label every PR when you open it. The labels decide its section in the release notes:
  - Add exactly one main type, for the main effect of the change: `bug`, `enhancement` (new API or behavior), `performance`, `documentation`, or `maintenance` (tests, benchmarks, refactoring, build, CI).
  - If the change breaks source or binary compatibility for users, add `needs: decision` and explain the break in the description. A maintainer then decides whether to add `type: breaking`, which raises the major version of the next release.
  - In other cases, add `blocked`, `blocker` or `needs: decision` only if you can name the PR, issue or question behind it, and name it in the description.
  - Leave all other labels to the bots and the maintainers. A workflow adds the `module: ...` and `benchmarks` labels from the changed files.
  - If you lack permission to add labels, start the title with the matching prefix (`Fix:`, `Feat:`, `Perf:`, `Docs:`, or `Test:`, `Bench:`, `Refactor:`, `Build:`, `CI:` for maintenance), and list the labels you would add in the description.
