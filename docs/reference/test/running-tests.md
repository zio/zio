---
id: running-tests
title: "Running Tests"
---

We can run ZIO Tests in two ways:

1. If SBT knows the ZIO Test framework (`zio.test.sbt.ZTestFramework`), our tests are automatically picked up by SBT on invocation of `test`. The [Installation](installation.md) page shows how to set this up, and when `testFrameworks` must be set by hand:

```bash
sbt test                      # run all tests
sbt testOnly HelloWorldSpec   # run a specific test
```

To run a specific test by their labels, we can use the `-t "<label>"` option. Assume we have multiple tests like the below:

```scala mdoc:compile-only
import zio.test._

object ExampleSpec extends ZIOSpecDefault {
  def spec = suite("clock")(
    test("foo") {
      assertTrue(true)
    },
    test("foo bar") {
      assertTrue(true)
    },
    test("foo bar baz") {
      assertTrue(true)
    }
  )
}
```

We can run those test that contains the "bar" label using the following SBT command:
```
testOnly ExampleSpec -- -t "bar"
```
You can also execute the single SBT command directly from the shell with this command that properly quotes and escapes arguments:
```
sbt "testOnly ExampleSpec -- -t \"bar\""
```

It will print the following results after running all tests containing the "bar" label:

```text
+ clock
  + foo bar
  + foo bar baz
2 tests passed. 0 tests failed. 0 tests ignored.

Executed in 278 ms
```

### How `-t` Matches

The `-t` option takes a search term, and a test is selected when its label contains the term as a substring. The match is against the label joined to the labels of its enclosing suites with `" - "`, so a term can also select by the suite. With the `ExampleSpec` above, `-t clock` selects the whole `clock` suite, and `-t "clock - foo bar"` selects `foo bar` and `foo bar baz`:

```text
+ clock
  + foo bar
  + foo bar baz
2 tests passed. 0 tests failed. 0 tests ignored.

Executed in 440 ms
```

We can repeat the option to select the tests that match any of the terms, for example `-t baz -t "foo bar"`. When no test matches, nothing runs and the summary reports `0 tests passed`.

A suite that has a shared layer (see [Sharing Layers within the Same File](sharing-layers-within-the-same-file.md)) is kept even when none of its tests match, so its layer is still acquired and released.

2. However, if we're not using SBT or have some other special needs, the `ZIOSpecDefault` has a `main` method which can be invoked directly or with SBTs `Test/run` or `Test/runMain` commands:

```bash
sbt Test/run                       # prompt to choose which test to run
sbt Test/runMain HelloWorldSpec    # run a specific test
```

The same flags work when we run the spec with `main`, `Test/run` or `Test/runMain`, after the class name:

```bash
sbt "Test/runMain HelloWorldSpec -t hello"
```

If a test fails, a run with `main` finishes with the error `Tests failed.`, so a build script can detect the failure.

## Command-Line Arguments

The following arguments are available after `--` in `testOnly`, or after the class name in `Test/runMain`. Each flag is followed by its value:

| Argument                | Description                                                                                                                                                  |
|-------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `-t <term>`             | Runs only the tests whose label, joined to the labels of the enclosing suites, contains the term. It can be repeated; a test is selected if any term matches. |
| `-tags <tag>`           | Runs only the tests that have the tag, as set with `TestAspect.tag`. It can be repeated.                                                                     |
| `-ignore-tags <tag>`    | Skips the tests that have the tag. It can be repeated.                                                                                                       |
| `-renderer intellij`    | Prints the report as IntelliJ IDEA (TeamCity) service messages. Any other value uses the console renderer.                                                  |
| `-summary false`        | Does not print the final summary line. It takes effect when the spec runs with `main`, `Test/run` or `Test/runMain`.                                         |
| `-reports <directory>`  | Sets the directory for the report files. The JSON results are written to `test-reports-zio/output.json` in that directory, `target` by default.             |

The parser also accepts `-policy <name>`, but no part of ZIO Test reads its value, so it has no effect.

The search terms are applied first, then `-ignore-tags`, then `-tags`. For example, with one test tagged `slow`, `-ignore-tags slow` runs all the other tests, and `-tags slow` runs only the slow one.
