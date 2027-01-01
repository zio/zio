#!/usr/bin/env node
// Removes `id: index` from the front matter of the index pages in website/docs.
//
// The id of an index page is `index` by default, so Docusaurus renders the same
// site without it. But docusaurus-plugin-llms names the Markdown file of a page
// after its id, and would write `reference/fiber/index.md` to
// `reference/index.md` instead of `reference/fiber.md`.
//
// Runs before `docusaurus build`, on the generated copy of the docs, because the
// pages of the ecosystem libraries come from npm packages.

import { readFile, readdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export function dropIndexId(source) {
  const frontMatter = source.match(/^---\r?\n[\s\S]*?^---[ \t]*$/m);
  if (!frontMatter || frontMatter.index !== 0) return source;
  const withoutId = frontMatter[0].replace(/^id:[ \t]*(["']?)index\1[ \t]*\r?\n/m, '');
  return withoutId + source.slice(frontMatter[0].length);
}

export async function dropIndexIds(dir) {
  let changed = 0;
  for (const entry of await readdir(dir, { recursive: true })) {
    if (!/^index\.mdx?$/.test(path.basename(entry))) continue;
    const file = path.join(dir, entry);
    const source = await readFile(file, 'utf8');
    const result = dropIndexId(source);
    if (result !== source) {
      await writeFile(file, result);
      changed += 1;
    }
  }
  return changed;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const dir = path.resolve(process.argv[2] || 'docs');
  console.log(`drop-index-ids: changed ${await dropIndexIds(dir)} index page(s) in ${dir}`);
}
