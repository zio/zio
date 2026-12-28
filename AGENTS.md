# Agent Instructions

## Pull request descriptions

Include a short "Problem and solution" section, in plain English, for a maintainer who has not seen the code: what goes wrong and why, how the PR solves it, and how you checked it. Add a small code snippet if it helps.

- Good: "`assertTrue(list.sizeIs > 1)` does not compile, because the macro needs an `Ordering` for every `>`. Now it uses one only if it exists."
- Bad: "Moves `tpesPriority` out of the case so that the guard can use it."
