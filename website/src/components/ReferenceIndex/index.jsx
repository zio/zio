import React, { useRef, useState } from 'react';
import clsx from 'clsx';
import Link from '@docusaurus/Link';
import { useDocsSidebar } from '@docusaurus/plugin-content-docs/client';
import Icon from './icons';
import { MOST_USED, TASKS, buildAreas, resolve } from './model.mjs';
import styles from './styles.module.css';

// The Reference landing page (docs/reference/index.md): a hero, a switch between the most used types and common tasks,
// then every area of the reference sidebar as a row that opens in place to list its pages. The areas come from the live
// sidebar (see model.mjs), so they always match it.

const TABS = [
  { id: 'types', label: 'Most used types' },
  { id: 'tasks', label: 'What do you need to do?' },
];

function MostUsed({ items }) {
  return (
    <ul className={styles.cards}>
      {MOST_USED.map((card) => {
        const href = resolve(items, card.target);
        if (!href) return null;
        return (
          <li key={card.name}>
            <Link className={clsx('card-modern', styles.card)} to={href}>
              <span className={styles.cardHead}>
                <span className={clsx('card-icon-tile', styles.tile)}>
                  <Icon name={card.icon} size={20} />
                </span>
                <code className={styles.cardName}>{card.name}</code>
              </span>
              <span className={styles.cardText}>{card.text}</span>
            </Link>
          </li>
        );
      })}
    </ul>
  );
}

function Tasks({ items }) {
  return (
    <ul className={styles.cards}>
      {TASKS.map((task) => (
        <li
          key={task.title}
          className={clsx('card-modern', styles.card, styles.task)}
        >
          <span className={styles.taskTitle}>{task.title}</span>
          <span className={styles.chips}>
            {task.links.map((link) => {
              const href = resolve(items, link);
              return href ? (
                <Link key={link.label} className={styles.chip} to={href}>
                  {link.label}
                </Link>
              ) : null;
            })}
          </span>
        </li>
      ))}
    </ul>
  );
}

function StartFrom({ items }) {
  const [tab, setTab] = useState(TABS[0].id);
  const refs = useRef({});
  const onKeyDown = (e) => {
    const i = TABS.findIndex((t) => t.id === tab);
    const step = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
    if (!step) return;
    e.preventDefault();
    const next = TABS[(i + step + TABS.length) % TABS.length].id;
    setTab(next);
    refs.current[next]?.focus();
  };
  return (
    <section className={styles.section} aria-label="Start here">
      <div
        role="tablist"
        aria-label="Start from"
        className={styles.tabs}
        onKeyDown={onKeyDown}
      >
        {TABS.map((t) => (
          <button
            key={t.id}
            ref={(el) => (refs.current[t.id] = el)}
            id={`ref-tab-${t.id}`}
            role="tab"
            type="button"
            aria-selected={tab === t.id}
            aria-controls={`ref-panel-${t.id}`}
            tabIndex={tab === t.id ? 0 : -1}
            className={styles.tab}
            onClick={() => setTab(t.id)}
          >
            {t.label}
          </button>
        ))}
      </div>
      {TABS.map((t) => (
        <div
          key={t.id}
          id={`ref-panel-${t.id}`}
          role="tabpanel"
          aria-labelledby={`ref-tab-${t.id}`}
          hidden={tab !== t.id}
        >
          {t.id === 'types' ? (
            <MostUsed items={items} />
          ) : (
            <Tasks items={items} />
          )}
        </div>
      ))}
    </section>
  );
}

function Pages({ pages }) {
  return (
    <ul className={styles.pages}>
      {pages.map((page) => (
        <li key={page.href}>
          <Link className={styles.chip} to={page.href}>
            {page.label}
          </Link>
        </li>
      ))}
    </ul>
  );
}

function AreaHead({ area, open }) {
  return (
    <>
      <span className={clsx('card-icon-tile', styles.tile, styles.rowTile)}>
        <Icon name={area.icon} size={18} />
      </span>
      <span className={styles.rowText}>
        <span className={styles.rowName}>{area.name}</span>
        {area.text && <span className={styles.rowDesc}>{area.text}</span>}
      </span>
      <span className={styles.count}>
        {area.count} {area.count === 1 ? 'page' : 'pages'}
        {open === undefined ? (
          <span aria-hidden="true">→</span>
        ) : (
          <span className={styles.marker} aria-hidden="true" />
        )}
      </span>
    </>
  );
}

function Area({ area }) {
  // An area that is one page (Control Flow, Schedule, Configuration) is a plain link; an area with pages opens in place.
  if (area.groups.length === 0) {
    return (
      <li>
        <Link className={styles.row} to={area.href}>
          <AreaHead area={area} />
        </Link>
      </li>
    );
  }
  return (
    <li>
      <details className={styles.area}>
        <summary className={styles.row}>
          <AreaHead area={area} open={false} />
        </summary>
        <div className={styles.body}>
          {area.href && (
            <Link className={styles.overview} to={area.href}>
              {area.name} overview →
            </Link>
          )}
          {area.groups.map((group) => (
            <div key={group.title || '_'} className={styles.group}>
              {group.title && (
                <h3 className={styles.groupTitle}>
                  {group.href ? (
                    <Link to={group.href}>{group.title}</Link>
                  ) : (
                    group.title
                  )}
                </h3>
              )}
              <Pages pages={group.pages} />
            </div>
          ))}
        </div>
      </details>
    </li>
  );
}

export default function ReferenceIndex() {
  const sidebar = useDocsSidebar();
  const items = sidebar ? sidebar.items : [];
  const areas = buildAreas(items);
  return (
    <div className={styles.page}>
      <header className={styles.hero}>
        <span className="eyebrow">Reference</span>
        <h1 className={styles.title}>
          Every ZIO type, <span className="gradient-text">in one place</span>
        </h1>
        <p className={styles.lead}>
          Start with the types most programs use, or with what you need to do.
          Every area of the reference is listed below.
        </p>
      </header>

      <StartFrom items={items} />

      <section className={styles.section} aria-labelledby="all-areas">
        <h2 id="all-areas" className={styles.h2}>
          All areas
        </h2>
        <ul className={styles.areas}>
          {areas.map((area) => (
            <Area key={area.key} area={area} />
          ))}
        </ul>
      </section>
    </div>
  );
}
