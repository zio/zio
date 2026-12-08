# Agent Instructions for `docs/`

Rules for every change under `docs/` (the zio.dev documentation source).

## Keep old URLs working

If a change alters a page's public URL, add a redirect in the same change. This covers moving a page, renaming its file, changing its front-matter `id`, or renaming a folder that holds pages.

Add the rule to the `redirects` array of the `@docusaurus/plugin-client-redirects` entry in `website/docusaurus.config.js`:

```js
{
  from: '/reference/concurrency/ref',
  to: '/reference/concurrency/primitives/ref',
},
```

- `from`: the old URL path, starting with `/`, without `.md`.
- `to`: the new URL path, in the same form.

Existing rules for the Concurrency Primitives move:

| Old URL                                  | New URL                                             |
| ---------------------------------------- | --------------------------------------------------- |
| `/reference/concurrency/ref`             | `/reference/concurrency/primitives/ref`             |
| `/reference/concurrency/refsynchronized` | `/reference/concurrency/primitives/refsynchronized` |
| `/reference/concurrency/promise`         | `/reference/concurrency/primitives/promise`         |
| `/reference/concurrency/queue`           | `/reference/concurrency/primitives/queue`           |
| `/reference/concurrency/hub`             | `/reference/concurrency/primitives/hub`             |
| `/reference/concurrency/semaphore`       | `/reference/concurrency/primitives/semaphore`       |

The old `/reference/concurrency/primitives` URL needs no rule: the folder index serves it.

Before pushing:

- Check that each `from` path no longer resolves to a page, and each `to` path resolves to the moved page.
- Run `node --check website/docusaurus.config.js`.

Do not add a redirect for a page that has not moved. Do not delete a rule unless its target page is removed on purpose.

## Links

When you move a page, update every relative link to it, both in the page and in the pages that link to it. `sbt docs/mdoc` reports broken links as warnings.
