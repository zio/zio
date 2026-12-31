# Agent Instructions for `docs/`

> If a change moves a page or changes its URL (file rename, folder move, front-matter `id`), add a redirect in the same change so the old URL does not 404.

# Agent Instructions for `docs/`

## Keep old URLs working

Add it to the `redirects` array of `@docusaurus/plugin-client-redirects` in `website/docusaurus.config.js`:

```js
{ from: '/reference/concurrency/ref', to: '/reference/concurrency/primitives/ref' },
```

- `from`: old path, starts with `/`, no `.md`.
- `to`: new path, same form.

Then run `node --check website/docusaurus.config.js`.

## Links

When a page moves, update every relative link to it, in the page and in the pages that link to it.
