import { beforeEach, describe, expect, it } from 'vitest';
import {
  ALL_COLUMN_IDS,
  DEFAULT_COLUMNS,
  availableColumns,
  columnsStorageKey,
  densityStorageKey,
  gridFor,
  isRequiredColumn,
  normaliseColumns,
  readColumns,
  readDensity,
  toggleColumn,
  writeColumns,
  writeDensity,
} from '../lib/columns';

describe('column definitions', () => {
  it('never lets a structural column be hidden', () => {
    expect(isRequiredColumn('job')).toBe(true);
    expect(isRequiredColumn('select')).toBe(true);
    expect(isRequiredColumn('actions')).toBe(true);
    expect(isRequiredColumn('vendor')).toBe(false);
    // Toggling a structural column is a no-op, not a removal.
    expect(toggleColumn(['job', 'status', 'vendor', 'select', 'actions'], 'job')).toEqual(
      ['select', 'status', 'job', 'vendor', 'actions'],
    );
    expect(toggleColumn(['select', 'status', 'job', 'actions'], 'actions')).toContain('actions');
  });

  it('starts without the conditional Sling column', () => {
    expect(DEFAULT_COLUMNS).not.toContain('sling');
    expect(DEFAULT_COLUMNS).toContain('job');
    expect(availableColumns(false)).not.toContain('sling');
    expect(availableColumns(true)).toContain('sling');
  });
});

describe('normalising a stored list', () => {
  it('drops unknown ids, restores required columns and keeps canonical order', () => {
    expect(normaliseColumns(['vendor', 'nope', 'actions', 'job']))
      .toEqual(['select', 'status', 'job', 'vendor', 'actions']);
  });

  it('filters columns this payload cannot fill', () => {
    const available = availableColumns(false);
    expect(normaliseColumns(['sling', 'job', 'created'], available))
      .toEqual(['select', 'status', 'job', 'created', 'actions']);
  });

  it('builds a grid with no gap for a hidden column', () => {
    const withVendor = gridFor(['select', 'status', 'job', 'vendor', 'actions']);
    const withoutVendor = gridFor(['select', 'status', 'job', 'actions']);
    expect(withVendor).toBe('28px 116px minmax(250px, 1fr) 140px 52px');
    expect(withoutVendor).toBe('28px 116px minmax(250px, 1fr) 52px');
    expect(gridFor(['select', 'job', 'actions'])).toBe('28px minmax(250px, 1fr) 52px');
  });

  it('toggling adds a column back in its canonical position', () => {
    const base = normaliseColumns(DEFAULT_COLUMNS);
    const withDuration = toggleColumn(base.filter((id) => id !== 'duration'), 'duration');
    expect(withDuration).toEqual(ALL_COLUMN_IDS.filter((id) => id !== 'sling'));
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
