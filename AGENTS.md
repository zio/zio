# Agent Instructions

## Pull request descriptions

Include a "Problem and solution" section in every PR description. The rest of the description is up to you.

Write it in plain English, for a maintainer who has not seen the code. Keep it short, and say:

- what the problem is, as a ZIO user would notice it, and why it happens (for tests, refactoring or build changes: what gap or cost the PR addresses);
- how the PR solves it, and what changes for users, if anything;
- how you checked it.

Explain internal names when you first use them. Add a small code snippet when it helps, such as before and after for a change in behaviour or API. State only what you have checked.

Good: "`assertTrue(list.sizeIs > 1)` does not compile. The macro turns every `>` into an assertion that needs an `Ordering`, and `sizeIs` has none. Now it does so only when an `Ordering` exists, and otherwise calls `>` as written."

Bad: "Moves `tpesPriority` out of the case so that the guard can use it, making the macro more robust."
