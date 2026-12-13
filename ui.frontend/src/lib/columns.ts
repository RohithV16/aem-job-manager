/**
 * Columns, density and the row grid (F3.8).
 *
 * The row is a CSS grid whose template is a custom property built from this
 * list, so hiding a column removes it from the grid instead of leaving a gap.
 * Select, Job and Actions are structural and cannot be hidden; everything else
 * is the operator's choice, stored per instance.
 */

export type ColumnId =
  | 'select'
  | 'status'
  | 'sling'
  | 'job'
  | 'topic'
  | 'vendor'
  | 'queue'
  | 'created'
  | 'duration'
  | 'retries'
  | 'progress'
  | 'actions';

export type SortKey = 'created' | 'topic' | 'state' | 'duration';

export interface ColumnDef {
  id: ColumnId;
  label: string;
  /** A grid track: a fixed width, or `minmax(…, 1fr)` for the column that absorbs slack. */
  width: string;
  /** The server sort key this column's header sorts by, when it sorts at all. */
  sort?: SortKey;
  /** Structural columns are always visible. */
  required?: boolean;
  /** Only offered when the payload has something to say in it. */
  conditional?: 'sling';
}

export const COLUMNS: readonly ColumnDef[] = [
  { id: 'select', label: 'Select', width: '28px', required: true },
  { id: 'status', label: 'Status', width: '116px', sort: 'state', required: true },
  { id: 'sling', label: 'Sling state', width: '104px', conditional: 'sling' },
  { id: 'job', label: 'Job', width: 'minmax(250px, 1fr)', sort: 'topic', required: true },
  { id: 'topic', label: 'Topic', width: 'minmax(180px, 320px)' },
  { id: 'vendor', label: 'Vendor', width: '140px' },
  { id: 'queue', label: 'Queue', width: '110px' },
  { id: 'created', label: 'Created', width: '160px', sort: 'created' },
  { id: 'duration', label: 'Duration', width: '88px', sort: 'duration' },
  { id: 'retries', label: 'Retries', width: '84px' },
  { id: 'progress', label: 'Progress', width: '132px' },
  { id: 'actions', label: 'Actions', width: '52px', required: true },
];

export const ALL_COLUMN_IDS: ColumnId[] = COLUMNS.map((column) => column.id);
/** What a fresh browser shows: every column except the conditional one. */
export const DEFAULT_COLUMNS: ColumnId[] = COLUMNS.filter((column) => !column.conditional).map((column) => column.id);

export function columnDef(id: ColumnId): ColumnDef | undefined {
  return COLUMNS.find((column) => column.id === id);
}

export function isRequiredColumn(id: ColumnId): boolean {
  return Boolean(columnDef(id)?.required);
}

/** The columns this payload can actually fill: the Sling column needs a differing raw state. */
export function availableColumns(hasSlingState: boolean): ColumnId[] {
  return COLUMNS.filter((column) => column.conditional !== 'sling' || hasSlingState).map((column) => column.id);
}

/**
 * Keep only known, available columns, in canonical order, and add back every
 * structural one. A stored list that predates a column still renders correctly.
 */
export function normaliseColumns(ids: readonly string[], available: readonly ColumnId[] = ALL_COLUMN_IDS): ColumnId[] {
  const availableSet = new Set(available);
  const wanted = new Set(ids.filter((id): id is ColumnId => ALL_COLUMN_IDS.includes(id as ColumnId)));
  return COLUMNS
    .filter((column) => availableSet.has(column.id))
    .filter((column) => column.required || wanted.has(column.id))
    .map((column) => column.id);
}

export function toggleColumn(ids: readonly ColumnId[], id: ColumnId, available?: readonly ColumnId[]): ColumnId[] {
  const availableIds = available ?? ALL_COLUMN_IDS;
  if (isRequiredColumn(id)) return normaliseColumns(ids, availableIds);
  const next = ids.includes(id) ? ids.filter((value) => value !== id) : [...ids, id];
  return normaliseColumns(next, availableIds);
}

/** The `grid-template-columns` value for the visible columns, in order. */
export function gridFor(ids: readonly ColumnId[]): string {
  const tracks = ids
    .map((id) => columnDef(id))
    .filter((column): column is ColumnDef => Boolean(column))
    .map((column) => column.width);
  return tracks.join(' ');
}

export function columnsStorageKey(instanceId: string | undefined): string {
  return `ajm.${instanceId?.trim() || 'unknown'}.columns`;
}

export function readColumns(instanceId: string | undefined, available: readonly ColumnId[] = ALL_COLUMN_IDS): ColumnId[] {
  try {
    const raw = window.localStorage.getItem(columnsStorageKey(instanceId));
    if (!raw) return normaliseColumns(DEFAULT_COLUMNS, available);
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return normaliseColumns(DEFAULT_COLUMNS, available);
    return normaliseColumns(parsed.filter((value): value is string => typeof value === 'string'), available);
  } catch {
    return normaliseColumns(DEFAULT_COLUMNS, available);
  }
}

export function writeColumns(instanceId: string | undefined, ids: readonly ColumnId[]): void {
  try {
    window.localStorage.setItem(columnsStorageKey(instanceId), JSON.stringify(ids));
  } catch {
    // A layout preference that cannot be persisted is not worth breaking the console over.
  }
}

/* ── density ──────────────────────────────────────────────────────────────── */

export type Density = 'comfortable' | 'compact';

export const DENSITIES: readonly Density[] = ['comfortable', 'compact'];

/** Estimated row height per density; the virtualizer measures the real one. */
export const ROW_HEIGHT: Record<Density, number> = { comfortable: 56, compact: 44 };

/**
 * The row-height custom property, in `rem` so browser zoom and a larger default
 * font scale the row with the text instead of clipping it. This is the one knob
 * the density control turns; the virtualizer then re-measures.
 */
export function rowHeightVar(density: Density): string {
  return density === 'compact' ? '2.75rem' : '3.5rem';
}

export function isDensity(value: unknown): value is Density {
  return value === 'comfortable' || value === 'compact';
}

export function densityStorageKey(instanceId: string | undefined): string {
  return `ajm.${instanceId?.trim() || 'unknown'}.density`;
}

export function readDensity(instanceId: string | undefined): Density {
  try {
    const raw = window.localStorage.getItem(densityStorageKey(instanceId));
    return isDensity(raw) ? raw : 'comfortable';
  } catch {
    return 'comfortable';
  }
}

export function writeDensity(instanceId: string | undefined, density: Density): void {
  try {
    window.localStorage.setItem(densityStorageKey(instanceId), density);
  } catch {
    // Ignored: the current session still has the density in state.
  }
}
