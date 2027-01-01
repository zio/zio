import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { dropIndexId, dropIndexIds } from '../scripts/drop-index-ids.mjs';

test('the default id of an index page is removed, quoted or not', () => {
  for (const id of ['index', '"index"', "'index'"]) {
    assert.equal(dropIndexId(`---\nid: ${id}\ntitle: "Fiber"\n---\n\nText\n`), '---\ntitle: "Fiber"\n---\n\nText\n');
  }
});

test('any other id, and text below the front matter, are kept', () => {
  for (const page of [
    '---\nid: getting-started\ntitle: "Start"\n---\n',
    '---\nid: index-types\n---\n',
    '---\ntitle: "Docs"\n---\n\n```\n---\nid: index\n---\n```\n',
    'No front matter\n\n---\nid: index\n---\n',
  ]) {
    assert.equal(dropIndexId(page), page);
  }
});

test('only the index pages of a directory are changed', async () => {
  const dir = await mkdtemp(path.join(tmpdir(), 'drop-index-ids-'));
  try {
    const page = '---\nid: index\ntitle: "Page"\n---\n';
    await mkdir(path.join(dir, 'reference', 'fiber'), { recursive: true });
    await writeFile(path.join(dir, 'index.mdx'), page);
    await writeFile(path.join(dir, 'reference', 'fiber', 'index.md'), page);
    await writeFile(path.join(dir, 'reference', 'other.md'), page);
    assert.equal(await dropIndexIds(dir), 2);
    assert.equal(await readFile(path.join(dir, 'reference', 'fiber', 'index.md'), 'utf8'), '---\ntitle: "Page"\n---\n');
    assert.equal(await readFile(path.join(dir, 'reference', 'other.md'), 'utf8'), page);
  } finally {
    await rm(dir, { recursive: true });
  }
});
