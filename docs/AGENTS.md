# Agent Instructions for `docs/`

These rules apply to every change under `docs/`, the source of the zio.dev documentation.

## Keep old URLs working

Every documentation page has a public URL, derived from its path under `docs/` and its `id`. Readers, search engines and other sites link to those URLs.

Whenever a change alters the URL of an existing documentation page, you must add a redirection rule for the old URL in the same change, so that the old address does not return a 404 error. This covers moving a page to another folder, renaming a file, changing a front-matter `id`, and renaming a folder that holds pages.

Add the rule to the `@docusaurus/plugin-client-redirects` entry in `website/docusaurus.config.js`. Each rule has two fields:

- `from`: the old URL path, starting with `/`, without the `.md` extension, for example `/reference/concurrency/ref`.
- `to`: the new URL path, in the same form, for example `/reference/concurrency/primitives/ref`.

Use this form for each rule, inside the `redirects` array of that plugin entry:

```js
{
  from: '/reference/concurrency/ref',
  to: '/reference/concurrency/primitives/ref',
},
```

The rules that exist today, for the Concurrency Primitives move:

| Old URL                                | New URL                                          |
| -------------------------------------- | ------------------------------------------------ |
| `/reference/concurrency/ref`           | `/reference/concurrency/primitives/ref`          |
| `/reference/concurrency/refsynchronized` | `/reference/concurrency/primitives/refsynchronized` |
| `/reference/concurrency/promise`       | `/reference/concurrency/primitives/promise`      |
| `/reference/concurrency/queue`         | `/reference/concurrency/primitives/queue`        |
| `/reference/concurrency/hub`           | `/reference/concurrency/primitives/hub`          |
| `/reference/concurrency/semaphore`     | `/reference/concurrency/primitives/semaphore`    |

The old `/reference/concurrency/primitives` URL needs no rule: the folder index now serves it.

Before you push, check each new rule by hand: the `from` path must not resolve to a page that still exists, and the `to` path must resolve to the moved page. Run `node --check website/docusaurus.config.js` to confirm the config still parses.

Do not add a redirect for a page that has not moved, and do not delete an existing redirect unless the page it points to is removed on purpose.

## Links

When you move a page, update every relative link that points at it, both in the moved page and in every page that links to it. Relative links must resolve to real files. The `sbt docs/mdoc` run reports broken links as warnings.
