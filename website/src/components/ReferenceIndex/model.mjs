// The data and the pure functions behind the Reference landing page (index.jsx).
//
// The list of areas is not kept here: the page reads the live reference sidebar (website/sidebars.js) with
// useDocsSidebar(), so a page added to, renamed in or removed from the sidebar shows up on the landing page with the
// next build. This file holds only what the sidebar does not know: an icon and a one-line description for each top-level
// area, the "Most used types" cards and the "What do you need to do?" tasks. Every link in it names a doc id or a sidebar
// category label and is resolved through the sidebar, so it cannot point to a page that is not there.
// website/test/reference-index.test.mjs checks that each area has an entry and that every link resolves.

// One entry per top-level item of the reference sidebar, keyed by areaKey(): a category by its label, a single page by
// its doc id. `name` replaces the sidebar label where that label is a long page title.
export const AREAS = {
  'Core Data Types': {
    icon: 'cube',
    text: 'The ZIO effect type and its aliases, the app entry point, the runtime, how an effect ends, and Duration.',
  },
  'reference/control-flow/index': {
    name: 'Control Flow',
    icon: 'split',
    text: 'Conditionals and loops written as effects: when, unless, ifZIO, loop, iterate and foreach.',
  },
  'Error Management': {
    icon: 'alert',
    text: 'Failures, defects and fatal errors, and how to recover from, transform and accumulate them.',
  },
  'Built-in Services': {
    icon: 'terminal',
    text: 'Console, Clock, Random and System, which the runtime provides to every effect.',
  },
  'Application Architecture': {
    icon: 'grid',
    text: 'Programming paradigms, non-functional requirements and patterns for ZIO applications.',
  },
  'Writing ZIO Services': {
    icon: 'plug',
    text: 'The service pattern: an interface, its implementation and the layer that builds it.',
  },
  'Dependency Injection': {
    icon: 'graph',
    text: 'Build the graph of layers by hand or automatically, share layers and override parts of the graph.',
  },
  'Contextual Types': {
    icon: 'layers',
    text: 'ZEnvironment, ZLayer and its type aliases, and layers derived from constructors.',
  },
  'reference/schedule': {
    icon: 'clock',
    text: 'Repeat and retry effects with delays, limits and jitter.',
  },
  Concurrency: {
    icon: 'branch',
    text: 'Fibers, concurrency primitives, synchronization aids and software transactional memory.',
  },
  'State Management': {
    icon: 'database',
    text: 'Keep state with recursion, in a Ref shared between fibers, or local to one fiber.',
  },
  'Resource Management': {
    icon: 'cycle',
    text: 'Acquire and release resources safely, with scopes, pools and refreshable caches.',
  },
  Streaming: {
    icon: 'waves',
    text: 'Chunks, streams, sinks, pipelines and channels.',
  },
  Observability: {
    icon: 'pulse',
    text: 'Built-in logging and metrics, and distributed tracing with ZIO Telemetry.',
  },
  Configuration: {
    icon: 'sliders',
    text: 'Describe the configuration a program needs and load it from a ConfigProvider.',
  },
  Testing: {
    icon: 'check',
    text: 'ZIO Test: specs, assertions, test aspects, test services and property testing.',
  },
};

// A target is { doc: '<doc id>' } or { category: '<sidebar category label>' }.
export const MOST_USED = [
  {
    icon: 'play',
    name: 'ZIO',
    target: { doc: 'reference/core/zio/zio' },
    text: 'A program as a value: it needs R, may fail with E, and succeeds with A.',
  },
  {
    icon: 'layers',
    name: 'ZLayer',
    target: { doc: 'reference/contextual/zlayer' },
    text: 'Builds the services a program needs from the services they depend on.',
  },
  {
    icon: 'clock',
    name: 'Schedule',
    target: { doc: 'reference/schedule' },
    text: 'Repeats and retries effects with delays, limits and jitter.',
  },
  {
    icon: 'branch',
    name: 'Fiber',
    target: { category: 'Fibers' },
    text: 'An effect that is running: fork starts one, then join or interrupt it.',
  },
  {
    icon: 'box',
    name: 'Ref',
    target: { doc: 'reference/concurrency/primitives/ref' },
    text: 'A mutable reference shared between fibers, updated atomically.',
  },
  {
    icon: 'list',
    name: 'Queue',
    target: { doc: 'reference/concurrency/primitives/queue' },
    text: 'Passes values between fibers; a bounded queue applies back pressure.',
  },
  {
    icon: 'waves',
    name: 'ZStream',
    target: { category: 'ZStream' },
    text: 'Many values over time, pulled chunk by chunk.',
  },
  {
    icon: 'check',
    name: 'ZIO Test',
    target: { category: 'Testing' },
    text: 'Specs, assertions and test services such as TestClock.',
  },
];

export const TASKS = [
  {
    title: 'Describe and Run a Program',
    links: [
      { label: 'ZIO', doc: 'reference/core/zio/zio' },
      { label: 'ZIOApp', doc: 'reference/core/zioapp' },
    ],
  },
  {
    title: 'Handle Failures',
    links: [
      { label: 'Error Management', category: 'Error Management' },
      { label: 'Cause', doc: 'reference/core/cause' },
    ],
  },
  {
    title: 'Repeat or Retry',
    links: [
      { label: 'Schedule', doc: 'reference/schedule' },
      {
        label: 'Retrying',
        doc: 'reference/error-management/recovering/retrying',
      },
    ],
  },
  {
    title: 'Provide Dependencies',
    links: [
      { label: 'ZLayer', doc: 'reference/contextual/zlayer' },
      { label: 'Dependency Injection', category: 'Dependency Injection' },
    ],
  },
  {
    title: 'Run Work Concurrently',
    links: [
      { label: 'Fibers', category: 'Fibers' },
      { label: 'Interruption', category: 'Interruption' },
    ],
  },
  {
    title: 'Share State Between Fibers',
    links: [
      { label: 'Ref', doc: 'reference/concurrency/primitives/ref' },
      {
        label: 'Ref.Synchronized',
        doc: 'reference/concurrency/primitives/refsynchronized',
      },
    ],
  },
  {
    title: 'Make Fibers Wait for Each Other',
    links: [
      { label: 'Promise', doc: 'reference/concurrency/primitives/promise' },
      { label: 'Semaphore', doc: 'reference/concurrency/primitives/semaphore' },
      { label: 'CountdownLatch', doc: 'reference/sync/countdownlatch' },
    ],
  },
  {
    title: 'Process Many Values',
    links: [
      { label: 'ZStream', category: 'ZStream' },
      { label: 'ZSink', category: 'ZSink' },
    ],
  },
];

export const LANDING_DOC_ID = 'reference/index';

const isCategory = (item) => !!item && item.type === 'category';
const isLink = (item) => !!item && item.type === 'link';

export function areaKey(item) {
  return isCategory(item) ? item.label : item.docId;
}

// The AREAS entry of a top-level sidebar item. Docusaurus turns a category without items into a link that keeps the
// category's label (Configuration), so a link is also looked up by its label.
export function areaInfo(item) {
  return AREAS[areaKey(item)] || (isLink(item) && AREAS[item.label]) || null;
}

// Every page under a sidebar item, depth first, in sidebar order: its links, and the categories that have a page of
// their own. Each entry is { label, href }.
export function pagesOf(item) {
  if (isLink(item)) return [{ label: item.label, href: item.href }];
  if (!isCategory(item)) return [];
  const own = item.href ? [{ label: item.label, href: item.href }] : [];
  return own.concat(...item.items.map(pagesOf));
}

// The top-level areas of the reference sidebar, without the landing page itself. Each area has a name, an icon, a
// one-line text (null when AREAS has no entry), its own page, a page count, and its pages in groups: one group without a
// title for the pages directly under it, then one group per sub-category.
export function buildAreas(sidebarItems) {
  return sidebarItems
    .filter(
      (item) =>
        (isLink(item) || isCategory(item)) && item.docId !== LANDING_DOC_ID,
    )
    .map((item) => {
      const info = areaInfo(item) || {};
      const groups = [];
      if (isCategory(item)) {
        const loose = item.items
          .filter(isLink)
          .map((link) => ({ label: link.label, href: link.href }));
        if (loose.length > 0)
          groups.push({ title: null, href: null, pages: loose });
        for (const sub of item.items.filter(isCategory)) {
          groups.push({
            title: sub.label,
            href: sub.href || null,
            pages: sub.items.flatMap(pagesOf),
          });
        }
      }
      const count = isCategory(item)
        ? pagesOf(item).length - (item.href ? 1 : 0)
        : 1;
      return {
        key: areaKey(item),
        name: info.name || item.label,
        icon: info.icon || 'book',
        text: info.text || null,
        href: item.href || null,
        count,
        groups,
      };
    });
}

// The href of a { doc } or { category } target in the sidebar, or null when the sidebar has no such page.
export function resolve(sidebarItems, target) {
  for (const item of sidebarItems) {
    if (target.doc && isLink(item) && item.docId === target.doc)
      return item.href;
    if (isCategory(item)) {
      if (target.category && item.label === target.category && item.href)
        return item.href;
      const found = resolve(item.items, target);
      if (found) return found;
    }
  }
  return null;
}
