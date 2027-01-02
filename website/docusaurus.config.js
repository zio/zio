// @ts-check

const path = require('path');

const { themes: prismThemes } = require('prism-react-renderer');
const lightCodeTheme = prismThemes.github;
const darkCodeTheme = prismThemes.vsDark;
const { getEditUrl } = require('./editUrl');

// Ecosystem projects are copied from these npm packages into docs/<project>
// and served at /<project>, each with its own sidebar.
const ecosystemProjects = Object.keys(require('./package.json').dependencies)
  .filter((name) => name.startsWith('@zio.dev/'))
  .map((name) => name.split('/')[1]);

/** @type {import('@docusaurus/types').Config} */
const config = {
  title: 'ZIO',
  tagline:
    'Type-safe, composable asynchronous and concurrent programming for Scala',
  url: 'https://zio.dev',
  baseUrl: '/',
  onBrokenLinks: 'warn',
  onBrokenMarkdownLinks: 'warn',
  favicon: 'img/favicon.png',
  organizationName: 'zio',
  projectName: 'zio',
  themeConfig: {
    announcementBar: {
      id: 'announcementBar-zioblocks',
      content:
        '<img src="/img/ecosystem/zio-blocks-icon.svg" alt="" style="height: 1.1em; vertical-align: middle;"> <b>ZIO Blocks</b> has a new website! Visit <a href="https://zioblocks.com" target="_blank">zioblocks.com</a> to explore the docs 🚀',
      // Theme tokens, so the bar follows light and dark mode like the navbar.
      backgroundColor: 'var(--ifm-background-surface-color)',
      textColor: 'var(--ifm-font-color-base)',
      isCloseable: true,
    },
    // Link preview card: 1200x630, built by static/img/social/src/build_cards.py.
    image: 'https://zio.dev/img/social/zio-social-og-light.png',
    algolia: {
      // The application ID provided by Algolia
      appId: 'IAX8GRSWEQ',

      // Public API key: it is safe to commit it
      apiKey: '6d38dc1ca6f0305c6e883ef79f82523d',

      indexName: 'zio',

      // Optional: see doc section below
      contextualSearch: true,

      // Optional: path for search page that enabled by default (`false` to disable it)
      searchPagePath: 'search',
    },
    docs: {
      sidebar: {
        hideable: true,
        autoCollapseCategories: true,
      },
    },
    prism: {
      theme: lightCodeTheme,
      darkTheme: darkCodeTheme,
      additionalLanguages: ['json', 'java', 'scala'],
    },
    navbar: {
      logo: {
        alt: 'ZIO',
        src: '/img/navbar_brand.png',
      },
      items: [
        {
          type: 'doc',
          docId: 'overview/getting-started',
          label: 'Getting Started',
          position: 'left',
        },
        {
          type: 'doc',
          docId: 'reference/index',
          label: 'Reference',
          position: 'left',
        },
        // The Scaladoc is plain HTML copied into static/api by `sbt apiDocs`, outside the Docusaurus router:
        // pathname:// makes it a full page load and keeps the broken link checker off it. The API pages copy this
        // navbar (scripts/lib/api-theme.mjs, NAV_LINKS).
        {
          to: 'pathname:///api/',
          label: 'API',
          position: 'left',
          target: '_self',
        },
        {
          type: 'doc',
          docId: 'guides/index',
          label: 'Guides',
          position: 'left',
        },
        {
          // Not `type: 'doc'`: that item is only active on pages of the
          // ecosystem sidebar, but each project has a sidebar of its own.
          to: '/ecosystem/',
          label: 'Ecosystem',
          position: 'left',
          activeBaseRegex: `^/(ecosystem|${ecosystemProjects.join('|')})(/|$)`,
        },
        {
          type: 'doc',
          docId: 'resources/index',
          label: 'Resources',
          position: 'left',
        },
        {
          type: 'doc',
          docId: 'events/index',
          label: 'Events',
          position: 'left',
        },
        { to: 'blog', label: 'Blog', position: 'right' },
        {
          type: 'docsVersionDropdown',
          position: 'right',
          dropdownActiveClassDisabled: true,
        },
        {
          href: 'https://github.com/zio/zio',
          position: 'right',
          className: 'header-github-link',
          'aria-label': 'GitHub repository',
        },
      ],
    },
    footer: {
      links: [
        {
          title: 'Learn',
          items: [
            {
              label: 'Getting Started',
              href: '/overview/getting-started',
            },
            {
              label: 'Reference',
              href: '/reference',
            },
            {
              label: 'Guides',
              href: '/guides',
            },
            {
              label: 'API Reference',
              to: 'pathname:///api/',
              target: '_self',
            },
          ],
        },
        {
          title: 'Community and Social',
          items: [
            {
              label: 'GitHub',
              href: 'https://github.com/zio/zio',
            },
            {
              label: 'Discord',
              href: 'https://discord.gg/2ccFBr4',
            },
            {
              label: 'Twitter',
              href: 'https://twitter.com/zioscala',
            },
          ],
        },
        {
          title: 'ZIO Newsletter',
          items: [
            {
              html: `
                <a href="https://ziverge.us21.list-manage.com/subscribe?u=320ecb1626d9d6e2f5c111cce&id=75ac6a8d09" target="_blank" class="button button--primary button--sm">Subscribe</a>
              `,
            },
          ],
        },
        {
          title: 'Contribution',
          items: [
            {
              label: 'Contributor Guidelines',
              href: '/contributor-guidelines',
            },
            {
              label: 'Contributing to ZIO Ecosystem',
              href: '/contributing-to-zio-ecosystem',
            },
            {
              label: 'Contributing to the ZIO Documentation',
              href: '/contributing-to-documentation',
            },
            {
              label: 'Coding Guidelines',
              href: '/coding-guidelines',
            },
            {
              label: 'Contributor License Agreement',
              href: '/contributor-license-agreement',
            },
          ],
        },
        {
          title: 'More',
          items: [
            {
              label: 'Blog',
              href: '/blog',
            },
            {
              label: 'FAQ',
              href: '/faq',
            },
            {
              label: 'Best Practices',
              href: '/best-practices',
            },
            {
              label: 'Adopters',
              href: '/adopters',
            },
            {
              label: 'Code of Conduct',
              href: '/code-of-conduct',
            },
          ],
        },
      ],
      // Copyright, licence and credit on one line; the year is the build year.
      copyright: `Copyright © ${new Date().getFullYear()} ZIO Maintainers · Licensed under the <a href="https://github.com/zio/zio/blob/series/2.x/LICENSE">Apache License 2.0</a> · Built with <a href="https://docusaurus.io/">Docusaurus</a>`,
    },
  },
  presets: [
    [
      '@docusaurus/preset-classic',
      {
        debug: true,
        theme: {
          customCss: [require.resolve('./src/css/custom.css')],
        },
        docs: {
          routeBasePath: '/',
          sidebarPath: require.resolve('./sidebars.js'),
          // Keep the agent instructions out of the site; keep Docusaurus's default exclusions.
          exclude: [
            '**/_*.{js,jsx,ts,tsx,md,mdx}',
            '**/_*/**',
            '**/*.test.{js,jsx,ts,tsx}',
            '**/__tests__/**',
            '**/AGENTS.md',
          ],
          lastVersion: 'current',
          versions: {
            current: {
              label: '2.x',
            },
            '1.0.18': {
              label: '1.0.18',
              path: '1.0.18',
            },
          },
          remarkPlugins: [
            [
              require('blended-include-code-plugin'),
              { marker: 'CODE_INCLUDE' },
            ],
            [
              require('remark-kroki-plugin'),
              {
                krokiBase: 'https://kroki.io',
                lang: 'kroki',
                imgRefDir: '/img/kroki',
                imgDir: 'static/img/kroki',
              },
            ],
          ],
          editUrl: getEditUrl,
        },
        blog: {
          blogTitle: 'ZIO Blog',
          blogDescription: 'Stay Up-to-Date with ZIO and its Ecosystem!',
          postsPerPage: 'ALL',
        },
        googleAnalytics: {
          trackingID: 'UA-237088290-2',
          anonymizeIP: true,
        },
        gtag: {
          trackingID: 'G-SH0HNKLNRT',
          anonymizeIP: true,
        },
      },
    ],
  ],
  clientModules: [require.resolve('./src/clientModules/ecosystem-sidebar.js')],
  plugins: [
    async function myPlugin(context, options) {
      return {
        name: 'docusaurus-tailwindcss',
        configurePostCss(postcssOptions) {
          postcssOptions.plugins.push(require('@tailwindcss/postcss'));
          return postcssOptions;
        },
      };
    },
    [path.join(__dirname, './plugins/zio-ecosystem-docusaurus'), {}],
    [path.join(__dirname, './plugins/google-fonts'), {}],
    [
      '@docusaurus/plugin-client-redirects',
      {
        redirects: [
          // Anatomy page folded into the services index
          {
            from: '/reference/services/anatomy',
            to: '/reference/services/',
          },
          // Fiber reference pages merged into /reference/fiber/
          {
            from: '/reference/fiber/fiber',
            to: '/reference/fiber/',
          },
          {
            from: '/reference/fiber/fiberid',
            to: '/reference/fiber/observing#fiberid',
          },
          {
            from: '/reference/fiber/fiberstatus',
            to: '/reference/fiber/observing#fiberstatus',
          },
          // Schedule pages from before the single-page rewrite (#11177), now a sub-section again.
          // Old #anchors of /reference/schedule/ are redirected by AnchorRedirects on that page.
          {
            from: '/reference/schedule/repetition',
            to: '/reference/schedule/repeating-and-retrying#repeating-effects--ziorepeat',
          },
          {
            from: '/reference/schedule/retrying',
            to: '/reference/schedule/repeating-and-retrying#retrying-effects--zioretry',
          },
          {
            from: '/reference/schedule/built-in-schedules',
            to: '/reference/schedule/creating-schedules',
          },
          {
            from: '/reference/schedule/combinators',
            to: '/reference/schedule/combining-schedules',
          },
          {
            from: '/reference/schedule/examples',
            to: '/reference/schedule/',
          },
          {
            to: '/contributor-guidelines',
            from: '/about/about_contributing',
          },
          {
            from: '/zio-http',
            to: 'https://ziohttp.com',
          },
          {
            from: '/tutorials/producing-consuming-data-from-kafka-topics',
            to: '/zio-kafka/tutorial',
          },
          {
            from: [
              '/ecosystem/tools',
              '/ecosystem/templates',
              '/ecosystem/tools-and-templates',
              '/ecosystem/officials',
              '/ecosystem/community',
              '/ecosystem/compatible',
            ],
            to: '/ecosystem/',
          },
          {
            from: '/ecosystem/community/zio-amqp',
            to: '/zio-amqp',
          },
          {
            from: '/reference/concurrency/ref',
            to: '/reference/concurrency/primitives/ref',
          },
          {
            from: '/reference/concurrency/refsynchronized',
            to: '/reference/concurrency/primitives/refsynchronized',
          },
          {
            from: '/reference/concurrency/promise',
            to: '/reference/concurrency/primitives/promise',
          },
          {
            from: '/reference/concurrency/queue',
            to: '/reference/concurrency/primitives/queue',
          },
          {
            from: '/reference/concurrency/hub',
            to: '/reference/concurrency/primitives/hub',
          },
          {
            from: '/reference/concurrency/semaphore',
            to: '/reference/concurrency/primitives/semaphore',
          },
          // Concurrency primitive pages moved into the primitives folder
          // Fiber pages moved under /reference/fiber/ (interruption, fiber-local state, Supervisor)
          {
            from: '/reference/interruption',
            to: '/reference/fiber/interruption/',
          },
          {
            from: '/reference/interruption/interruptible-regions',
            to: '/reference/fiber/interruption/interruptible-regions',
          },
          {
            from: '/reference/interruption/triggering-interruption',
            to: '/reference/fiber/interruption/triggering-interruption',
          },
          {
            from: '/reference/interruption/interruption-and-finalizers',
            to: '/reference/fiber/interruption/interruption-and-finalizers',
          },
          {
            from: '/reference/interruption/blocking-operations',
            to: '/reference/fiber/interruption/blocking-operations',
          },
          {
            from: '/reference/interruption/common-pitfalls',
            to: '/reference/fiber/interruption/common-pitfalls',
          },
          {
            from: '/reference/state-management/fiber-local-state',
            to: '/reference/fiber/fiber-local-state/',
          },
          {
            from: '/reference/state-management/fiberref',
            to: '/reference/fiber/fiber-local-state/fiberref',
          },
          {
            from: '/reference/state-management/zstate',
            to: '/reference/fiber/fiber-local-state/zstate',
          },
          {
            from: '/reference/state-management/threadlocal-bridge',
            to: '/reference/fiber/fiber-local-state/threadlocal-bridge',
          },
          {
            from: '/reference/observability/supervisor',
            to: '/reference/fiber/supervisor',
          },
          // zio-metrics-connectors: pages moved in the docs restructure (zio-metrics-connectors#301)
          {
            from: '/zio-metrics-connectors/metrics/index',
            to: '/zio-metrics-connectors/how-it-works',
          },
          {
            from: '/zio-metrics-connectors/metrics/metric-reference',
            to: '/zio-metrics-connectors/reference/metric-reference',
          },
          {
            from: '/zio-metrics-connectors/metrics/prometheus-client',
            to: '/zio-metrics-connectors/reference/prometheus-client',
          },
          {
            from: '/zio-metrics-connectors/metrics/statsd-client',
            to: '/zio-metrics-connectors/reference/statsd-client',
          },
          {
            from: '/zio-metrics-connectors/metrics/datadog-client',
            to: '/zio-metrics-connectors/reference/datadog-client',
          },
          {
            from: '/zio-metrics-connectors/metrics/micrometer-connector',
            to: '/zio-metrics-connectors/reference/micrometer-connector',
          },
          {
            from: '/zio-metrics-connectors/metrics/instrumentation-examples',
            to: '/zio-metrics-connectors/how-to/instrument-an-application',
          },
          // zio-redis: pages moved in the docs restructure (zio-redis#1375)
          {
            from: '/zio-redis/async-redis',
            to: '/zio-redis/concepts/async-redis',
          },
          {
            from: '/zio-redis/cluster',
            to: '/zio-redis/concepts/cluster',
          },
          {
            from: '/zio-redis/codecs',
            to: '/zio-redis/concepts/codecs',
          },
          {
            from: '/zio-redis/error-handling',
            to: '/zio-redis/concepts/error-handling',
          },
          {
            from: '/zio-redis/pub-sub',
            to: '/zio-redis/concepts/pub-sub',
          },
          {
            from: '/zio-redis/configuration',
            to: '/zio-redis/reference/configuration',
          },
          {
            from: '/zio-redis/commands/connection',
            to: '/zio-redis/reference/commands/connection',
          },
          {
            from: '/zio-redis/commands/geo',
            to: '/zio-redis/reference/commands/geo',
          },
          {
            from: '/zio-redis/commands/hashes',
            to: '/zio-redis/reference/commands/hashes',
          },
          {
            from: '/zio-redis/commands/hyperloglog',
            to: '/zio-redis/reference/commands/hyperloglog',
          },
          {
            from: '/zio-redis/commands/keys',
            to: '/zio-redis/reference/commands/keys',
          },
          {
            from: '/zio-redis/commands/lists',
            to: '/zio-redis/reference/commands/lists',
          },
          {
            from: '/zio-redis/commands/scripting',
            to: '/zio-redis/reference/commands/scripting',
          },
          {
            from: '/zio-redis/commands/sets',
            to: '/zio-redis/reference/commands/sets',
          },
          {
            from: '/zio-redis/commands/sorted-sets',
            to: '/zio-redis/reference/commands/sorted-sets',
          },
          {
            from: '/zio-redis/commands/streams',
            to: '/zio-redis/reference/commands/streams',
          },
          {
            from: '/zio-redis/commands/strings',
            to: '/zio-redis/reference/commands/strings',
          },
          {
            from: '/zio-redis/tutorial-rate-limiter',
            to: '/zio-redis/tutorials/rate-limiter',
          },
          {
            from: '/zio-redis/how-to-cache-with-ttl',
            to: '/zio-redis/how-to/cache-with-ttl',
          },
          {
            from: '/zio-redis/how-to-distributed-lock',
            to: '/zio-redis/how-to/distributed-lock',
          },
          {
            from: '/zio-redis/testing',
            to: '/zio-redis/how-to/test-with-embedded-redis',
          },
        ],
      },
    ],
    [
      'docusaurus-plugin-llms',
      /** @type {import('docusaurus-plugin-llms').PluginOptions} */
      ({
        generateLLMsTxt: true,
        generateLLMsFullTxt: true,
        generateMarkdownFiles: true,
        docsDir: 'docs',
        ignoreFiles: [],
        title: 'ZIO',
        description:
          'Type-safe, composable asynchronous and concurrent programming for Scala.',
        includeBlog: false,
        pathTransformation: {
          ignorePaths: ['docs'],
          addPaths: [],
        },
        includeOrder: [
          'overview/**',
          'reference/**',
          'guides/**',
          'ecosystem/**',
          'resources/**',
          'events/**',
          'faq.md',
          'best-practices.md',
        ],
        excludeImports: true,
        removeDuplicateHeadings: true,
        includeUnmatchedLast: true,
        preserveDirectoryStructure: false,
      }),
    ],
    [
      'docusaurus-plugin-copy-page-button',
      {
        enabledActions: ['copy', 'view', 'chatgpt', 'claude', 'gemini'],
        // Same spot on every page: top of the article column (not the TOC rail).
        placement: 'article',
      },
    ],
  ],
  markdown: {
    mermaid: true,
  },
  themes: ['@docusaurus/theme-mermaid'],
};

module.exports = config;
