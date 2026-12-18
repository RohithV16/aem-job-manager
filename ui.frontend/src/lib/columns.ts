/**
 * Columns, density and the row grid (F3.8).
 *
 * The row is a CSS grid whose template is a custom property built from this
 * list, so hiding a column removes it from the grid instead of leaving a gap.
 * Job and Actions are structural and cannot be hidden; everything else
 * is the operator's choice, stored per instance. This list is also the render order: the row
 * mounts its cells straight from it, so the DOM order always matches the template (F6).
 */

export type ColumnId =
  | 'status'
  | 'sling'
  | 'job'
  | 'topic'
  | 'queue'
  | 'created'
  | 'duration'
  | 'retries'
  | 'progress'
  | 'actions';

export interface ColumnDef {
  id: ColumnId;
  label: string;
  /**
   * A grid track: a fixed width, or `minmax(…, 1fr)` for a column that absorbs slack.
   *
   * The fixed columns carry a `minmax(min, nominal)` pair rather than one pixel figure. At a
   * desktop width the grid gives them the nominal track; on a 1280 laptop, where the eight
   * default columns would otherwise overflow the table box, they compress toward the measured minimum
   * that still holds their content (a `Status` pill, `failed at 1/4 · Replication`, three 30 px
   * action buttons). The card layout takes over below that, in `styles.css`.
   */
  width: string;
  /** Structural columns are always visible. */
  required?: boolean;
  /** Only offered when the payload has something to say in it. */
  conditional?: 'sling';
  /**
   * Server sort key (#4) when the list endpoint can sort by this column, with the order a
   * first click applies (the Sort select's presets). Columns without it stay inert headers —
   * a page-local sort would claim to order the whole list while ordering one page.
   */
  sort?: { key: string; order: 'asc' | 'desc' };
  /**
   * Available in the column picker but not shown by default. The default set has to fit a laptop
   * table box (~1340 px at 1440 and ~1000 px at 1280) without forcing a horizontal scroll; retries
   * is useful, not load-bearing, so it starts hidden and the picker offers it.
   */
  optional?: boolean;
}

export const COLUMNS: readonly ColumnDef[] = [
  { id: 'job', label: 'Job', width: 'minmax(200px, 1fr)', required: true },
  // F6: the list is a *time window* of recent jobs, so age is a default column and it sits
  // immediately after the job it belongs to. Hiding it stays allowed; a fresh browser gets it.
  { id: 'created', label: 'Created', width: 'minmax(96px, 120px)', sort: { key: 'created', order: 'desc' } },
  { id: 'status', label: 'Status', width: 'minmax(100px, 116px)', required: true, sort: { key: 'state', order: 'asc' } },
  { id: 'sling', label: 'Sling state', width: '104px', conditional: 'sling' },
  { id: 'topic', label: 'Topic', width: 'minmax(120px, 1fr)', sort: { key: 'topic', order: 'asc' } },
  { id: 'queue', label: 'Queue', width: 'minmax(78px, 110px)' },
  { id: 'duration', label: 'Duration', width: 'minmax(72px, 88px)', sort: { key: 'duration', order: 'desc' } },
  { id: 'retries', label: 'Retries', width: '84px', optional: true },
  // F8: a terminal row prints `failed at 1/4 · Replication` where it used to print a bar, so the
  // track has to hold a phrase rather than two digits and a percentage. The phrase measures 140 px;
  // 148 px keeps it whole when the grid compresses.
  { id: 'progress', label: 'Progress', width: 'minmax(148px, 164px)' },
  // Three 30 px icon buttons plus their 1 px gaps need 92 px; the old 52 px track clipped the
  // third control into a horizontal scroll on every row. 96 px is the compressed minimum; the
  // nominal 104 px leaves the sticky cell breathing on a wide desktop.
  { id: 'actions', label: 'Actions', width: 'minmax(96px, 104px)', required: true },
];

export const ALL_COLUMN_IDS: ColumnId[] = COLUMNS.map((column) => column.id);
/** What a fresh browser shows: every column except the conditional one. */
export const DEFAULT_COLUMNS: ColumnId[] = COLUMNS
  .filter((column) => !column.conditional && !column.optional)
  .map((column) => column.id);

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
 * Keep only known, available columns, in the operator's stored order, and add back every
 * structural one. A stored list that predates a column still renders correctly: missing visible
 * columns are inserted at their canonical position relative to the stored order.
 */
export function normaliseColumns(ids: readonly string[], available: readonly ColumnId[] = ALL_COLUMN_IDS): ColumnId[] {
  const availableSet = new Set(available);
  const wanted = new Set(ids.filter((id): id is ColumnId => ALL_COLUMN_IDS.includes(id as ColumnId)));
  const visible = new Set(
    COLUMNS
      .filter((column) => availableSet.has(column.id))
      .filter((column) => column.required || wanted.has(column.id))
      .map((column) => column.id),
  );
  const ordered: ColumnId[] = [];
  for (const raw of ids) {
    const id = raw as ColumnId;
    if (visible.has(id) && !ordered.includes(id)) ordered.push(id);
  }
  for (const column of COLUMNS) {
    if (!visible.has(column.id) || ordered.includes(column.id)) continue;
    const canonicalIndex = ALL_COLUMN_IDS.indexOf(column.id);
    const insertAt = ordered.findIndex((existing) => ALL_COLUMN_IDS.indexOf(existing) > canonicalIndex);
    if (insertAt === -1) ordered.push(column.id);
    else ordered.splice(insertAt, 0, column.id);
  }
  pinEdges(ordered);
  return ordered;
}

/** The row actions stay trailing. */
function pinEdges(ordered: ColumnId[]): void {
  const actions = ordered.indexOf('actions');
  if (actions !== -1 && actions !== ordered.length - 1) ordered.push(...ordered.splice(actions, 1));
}

export function toggleColumn(ids: readonly ColumnId[], id: ColumnId, available?: readonly ColumnId[]): ColumnId[] {
  const availableIds = available ?? ALL_COLUMN_IDS;
  if (isRequiredColumn(id)) return normaliseColumns(ids, availableIds);
  const next = ids.includes(id) ? ids.filter((value) => value !== id) : [...ids, id];
  return normaliseColumns(next, availableIds);
}

/** Move one visible column one slot up (-1) or down (+1) in the operator's order. */
export function moveColumn(
  ids: readonly ColumnId[],
  id: ColumnId,
  direction: -1 | 1,
  available?: readonly ColumnId[],
): ColumnId[] {
  const current = normaliseColumns(ids, available);
  if (id === 'actions') return current;
  const index = current.indexOf(id);
  const target = index + direction;
  if (index === -1 || target < 0 || target >= current.length) return current;
  if (current[target] === 'actions') return current;
  const next = [...current];
  [next[index], next[target]] = [next[target], next[index]];
  return next;
}

/** Move one middle column to the slot occupied by another, keeping the pinned edges fixed. */
export function reorderColumn(
  ids: readonly ColumnId[],
  from: ColumnId,
  to: ColumnId,
  available?: readonly ColumnId[],
): ColumnId[] {
  const current = normaliseColumns(ids, available);
  if (from === to) return current;
  if (from === 'actions' || to === 'actions') return current;
  const fromIndex = current.indexOf(from);
  const toIndex = current.indexOf(to);
  if (fromIndex === -1 || toIndex === -1) return current;
  const next = [...current];
  next.splice(fromIndex, 1);
  next.splice(toIndex, 0, from);
  return next;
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
