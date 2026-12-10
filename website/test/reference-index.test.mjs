import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import {
  AREAS,
  MOST_USED,
  TASKS,
  LANDING_DOC_ID,
  areaKey,
  areaInfo,
  buildAreas,
  resolve,
} from '../src/components/ReferenceIndex/model.mjs';

// The Reference landing page lists the areas of the live reference sidebar. These tests load website/sidebars.js, turn
// its reference sidebar into the shape useDocsSidebar() gives the page, and check that model.mjs covers it: an icon and a
// line for every area, and every curated link pointing to a page the sidebar has.

// sidebars.js requires two files that `docusaurus generate-sidebar` writes; `yarn test` runs before that, so they are
// replaced by empty ones here.
function loadSidebars() {
  const file = fileURLToPath(new URL('../sidebars.js', import.meta.url));
  const module = { exports: {} };
  const stub = (name) =>
    name.includes('per-project-sidebars')
      ? {}
      : name.includes('ecosystem-sidebar')
        ? []
        : null;
  new Function('require', 'module', 'exports', readFileSync(file, 'utf8'))(
    stub,
    module,
    module.exports,
  );
  return module.exports;
}

// A doc id in a sidebar is a string or { type: 'doc', id }; the page gets { type: 'link', docId, label, href }.
function toProp(item) {
  if (typeof item === 'string')
    return { type: 'link', docId: item, label: item, href: `/${item}` };
  if (item.type === 'doc')
    return {
      type: 'link',
      docId: item.id,
      label: item.label || item.id,
      href: `/${item.id}`,
    };
  if (item.type === 'category') {
    const href =
      item.link && item.link.type === 'doc' ? `/${item.link.id}` : undefined;
    const items = item.items.filter(Boolean).map(toProp);
    // As Docusaurus does: a category without items becomes a link to its page, with the category's label.
    if (items.length === 0)
      return { type: 'link', docId: item.link.id, label: item.label, href };
    return { type: 'category', label: item.label, href, items };
  }
  return item;
}

const reference = loadSidebars()
  ['reference-sidebar'].filter(Boolean)
  .map(toProp);

test('the reference sidebar starts with the landing page', () => {
  assert.equal(reference[0].docId, LANDING_DOC_ID);
});

test('every top-level area of the sidebar has an icon and a line in model.mjs', () => {
  const areas = reference.filter((item) => item.docId !== LANDING_DOC_ID);
  const missing = areas.filter((item) => !areaInfo(item)).map(areaKey);
  assert.deepEqual(
    missing,
    [],
    `add these to AREAS in model.mjs: ${missing.join(', ')}`,
  );
});

test('model.mjs describes no area that the sidebar does not have', () => {
  const keys = new Set(
    reference.flatMap((item) => [areaKey(item), item.label]),
  );
  const stale = Object.keys(AREAS).filter((key) => !keys.has(key));
  assert.deepEqual(
    stale,
    [],
    `remove these from AREAS in model.mjs: ${stale.join(', ')}`,
  );
});

test('every most-used card and every task link points to a page in the sidebar', () => {
  const targets = [
    ...MOST_USED.map((card) => card.target),
    ...TASKS.flatMap((task) => task.links),
  ];
  const broken = targets.filter((target) => !resolve(reference, target));
  assert.deepEqual(broken, []);
});

test('a category named by a link is named once in the sidebar', () => {
  const labels = [];
  const walk = (items) =>
    items.forEach(
      (item) =>
        item.type === 'category' && (labels.push(item.label), walk(item.items)),
    );
  walk(reference);
  const named = [
    ...MOST_USED.map((card) => card.target),
    ...TASKS.flatMap((task) => task.links),
  ]
    .filter((target) => target.category)
    .map((target) => target.category);
  for (const label of new Set(named)) {
    assert.equal(labels.filter((l) => l === label).length, 1, label);
  }
});

test('the areas list every page of the reference sidebar exactly once', () => {
  const pages = [];
  const walk = (items) =>
    items.forEach((item) => {
      if (item.type === 'link') pages.push(item.href);
      if (item.type === 'category') {
        if (item.href) pages.push(item.href);
        walk(item.items);
      }
    });
  walk(reference.filter((item) => item.docId !== LANDING_DOC_ID));
  const listed = buildAreas(reference).flatMap((area) => [
    ...(area.href ? [area.href] : []),
    ...area.groups.flatMap((group) => [
      ...(group.href ? [group.href] : []),
      ...group.pages.map((p) => p.href),
    ]),
  ]);
  assert.deepEqual([...new Set(listed)].sort(), [...new Set(pages)].sort());
});

test('an area follows the sidebar: its pages, groups and count', () => {
  const sidebar = [
    {
      type: 'link',
      docId: LANDING_DOC_ID,
      label: 'ZIO Reference',
      href: '/reference/',
    },
    {
      type: 'category',
      label: 'Streaming',
      href: '/reference/stream/',
      items: [
        {
          type: 'link',
          docId: 'reference/stream/chunk',
          label: 'Chunk',
          href: '/reference/stream/chunk',
        },
        {
          type: 'category',
          label: 'ZStream',
          href: '/reference/stream/zstream/',
          items: [
            {
              type: 'link',
              docId: 'reference/stream/zstream/operations',
              label: 'Operations',
              href: '/o',
            },
          ],
        },
      ],
    },
    {
      type: 'link',
      docId: 'reference/new-page',
      label: 'New Page',
      href: '/reference/new-page',
    },
  ];
  const [streaming, added] = buildAreas(sidebar);
  assert.equal(streaming.name, 'Streaming');
  assert.equal(streaming.count, 3);
  assert.deepEqual(streaming.groups, [
    {
      title: null,
      href: null,
      pages: [{ label: 'Chunk', href: '/reference/stream/chunk' }],
    },
    {
      title: 'ZStream',
      href: '/reference/stream/zstream/',
      pages: [{ label: 'Operations', href: '/o' }],
    },
  ]);
  // A page the data does not know yet still shows up, with the fallback icon and no line.
  assert.deepEqual(
    [added.name, added.icon, added.text, added.count],
    ['New Page', 'book', null, 1],
  );
});
