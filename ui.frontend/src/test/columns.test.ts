import { beforeEach, describe, expect, it } from 'vitest';
import {
  ALL_COLUMN_IDS,
  DEFAULT_COLUMNS,
  availableColumns,
  columnsStorageKey,
  densityStorageKey,
  gridFor,
  isRequiredColumn,
  moveColumn,
  normaliseColumns,
  readColumns,
  readDensity,
  reorderColumn,
  toggleColumn,
  writeColumns,
  writeDensity,
} from '../lib/columns';
import type { ColumnId } from '../lib/columns';

describe('column definitions', () => {
  it('never lets a structural column be hidden', () => {
    expect(isRequiredColumn('job')).toBe(true);
    expect(isRequiredColumn('select')).toBe(true);
    expect(isRequiredColumn('actions')).toBe(true);
    expect(isRequiredColumn('vendor')).toBe(false);
    // Toggling a structural column is a no-op, not a removal.
    expect(toggleColumn(['job', 'status', 'vendor', 'select', 'actions'], 'job')).toEqual(
      ['select', 'job', 'status', 'vendor', 'actions'],
    );
    expect(toggleColumn(['select', 'status', 'job', 'actions'], 'actions')).toContain('actions');
  });

  it('starts without the conditional Sling column', () => {
    expect(DEFAULT_COLUMNS).not.toContain('sling');
    expect(DEFAULT_COLUMNS).toContain('job');
    expect(availableColumns(false)).not.toContain('sling');
    expect(availableColumns(true)).toContain('sling');
  });

  it('puts Created in the defaults, immediately after the job it belongs to (F6)', () => {
    // The list is a time window: age is a default column, not an offer.
    expect(DEFAULT_COLUMNS).toContain('created');
    expect(availableColumns(false)).toContain('created');
    expect(DEFAULT_COLUMNS.indexOf('created')).toBe(DEFAULT_COLUMNS.indexOf('job') + 1);
    // ...and it is still the operator's to hide, unlike the structural three.
    expect(isRequiredColumn('created')).toBe(false);
  });

  it('keeps vendor and retries out of the default set but on offer (F6/F16)', () => {
    // The default grid has to fit a laptop table box; these two are useful, not load-bearing.
    expect(DEFAULT_COLUMNS).not.toContain('vendor');
    expect(DEFAULT_COLUMNS).not.toContain('retries');
    expect(availableColumns(true)).toEqual(expect.arrayContaining(['vendor', 'retries']));
  });

  it('keeps the select track wide enough to hit (F18)', () => {
    expect(gridFor(['select', 'job'])).toBe('40px minmax(200px, 1fr)');
  });

  it('gives the three row actions room to breathe instead of a 52px track', () => {
    expect(gridFor(['actions'])).toBe('104px');
  });
});

describe('normalising a stored list', () => {
  it('drops unknown ids, restores required columns and keeps the stored order', () => {
    expect(normaliseColumns(['vendor', 'nope', 'actions', 'job']))
      .toEqual(['select', 'status', 'vendor', 'job', 'actions']);
  });

  it('round-trips a custom order instead of forcing canonical order', () => {
    expect(normaliseColumns(['select', 'status', 'job', 'created', 'actions']))
      .toEqual(['select', 'status', 'job', 'created', 'actions']);
  });

  it('filters columns this payload cannot fill', () => {
    const available = availableColumns(false);
    expect(normaliseColumns(['sling', 'job', 'created'], available))
      .toEqual(['select', 'job', 'created', 'status', 'actions']);
  });

  it('builds a grid with no gap for a hidden column', () => {
    const withVendor = gridFor(['select', 'job', 'status', 'vendor', 'actions']);
    const withoutVendor = gridFor(['select', 'job', 'status', 'actions']);
    expect(withVendor).toBe('40px minmax(200px, 1fr) 116px 140px 104px');
    expect(withoutVendor).toBe('40px minmax(200px, 1fr) 116px 104px');
    expect(gridFor(['select', 'job', 'actions'])).toBe('40px minmax(200px, 1fr) 104px');
  });

  it('gives Created its own track in the default grid (F6)', () => {
    // The template puts the 120 px Created track immediately after the job track.
    expect(gridFor(['select', 'job', 'created'])).toBe('40px minmax(200px, 1fr) 120px');
    expect(gridFor(DEFAULT_COLUMNS)).toContain('minmax(200px, 1fr) 120px 116px');
  });

  it('toggling adds a column at the end of the chosen order, before the pinned actions', () => {
    // Start from every offerable column (optional ones included), remove duration, add it back.
    const base = normaliseColumns(availableColumns(false));
    const withDuration = toggleColumn(base.filter((id) => id !== 'duration'), 'duration');
    expect(withDuration).toEqual([
      ...ALL_COLUMN_IDS.filter((id) => id !== 'sling' && id !== 'duration' && id !== 'actions'),
      'duration',
      'actions',
    ]);
  });

  it('moves a column one slot up or down and keeps the edge tracks fixed', () => {
    const base: ColumnId[] = ['select', 'job', 'status', 'created', 'actions'];
    expect(moveColumn(base, 'status', -1)).toEqual(['select', 'status', 'job', 'created', 'actions']);
    expect(moveColumn(base, 'status', 1)).toEqual(['select', 'job', 'created', 'status', 'actions']);
    expect(moveColumn(base, 'select', 1)).toEqual(base);
    expect(moveColumn(base, 'actions', -1)).toEqual(base);
    expect(moveColumn(base, 'vendor', 1)).toEqual(base);
  });

  it('reorders a column onto another column slot without moving the pinned edges', () => {
    const base: ColumnId[] = ['select', 'job', 'status', 'topic', 'created', 'actions'];
    expect(reorderColumn(base, 'status', 'created')).toEqual([
      'select', 'job', 'topic', 'created', 'status', 'actions',
    ]);
    expect(reorderColumn(base, 'job', 'topic')).toEqual(['select', 'status', 'topic', 'job', 'created', 'actions']);
    expect(reorderColumn(base, 'select', 'created')).toEqual(base);
    expect(reorderColumn(base, 'job', 'actions')).toEqual(base);
    expect(reorderColumn(base, 'job', 'job')).toEqual(base);
  });
});

describe('persistence', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('round-trips columns and density per instance', () => {
    const chosen = normaliseColumns(['select', 'status', 'job', 'created', 'actions']);
    writeColumns('inst-a', chosen);
    expect(readColumns('inst-a')).toEqual(chosen);
    expect(readColumns('inst-b')).toEqual(normaliseColumns(DEFAULT_COLUMNS));
    expect(columnsStorageKey('inst-a')).toBe('ajm.inst-a.columns');
  });

  it('falls back to the defaults for corrupt storage', () => {
    window.localStorage.setItem(columnsStorageKey('inst'), 'not json');
    expect(readColumns('inst')).toEqual(normaliseColumns(DEFAULT_COLUMNS));
    window.localStorage.setItem(columnsStorageKey('inst'), '{"a":1}');
    expect(readColumns('inst')).toEqual(normaliseColumns(DEFAULT_COLUMNS));
  });

  it('persists density and defaults to comfortable', () => {
    expect(readDensity('inst')).toBe('comfortable');
    writeDensity('inst', 'compact');
    expect(readDensity('inst')).toBe('compact');
    expect(densityStorageKey('inst')).toBe('ajm.inst.density');
    window.localStorage.setItem(densityStorageKey('inst'), 'giant');
    expect(readDensity('inst')).toBe('comfortable');
  });

  it('survives storage being unavailable', () => {
    const original = window.localStorage.getItem;
    window.localStorage.getItem = (() => {
      throw new Error('denied');
    }) as typeof window.localStorage.getItem;
    expect(readColumns('inst')).toEqual(normaliseColumns(DEFAULT_COLUMNS));
    expect(readDensity('inst')).toBe('comfortable');
    window.localStorage.getItem = original;
  });
});