import type { CSSProperties } from 'react';
import { columnDef, gridFor, rowHeightVar, type ColumnId, type Density } from '../lib/columns';

/**
 * Shape-matched skeleton rows (F4.6).
 *
 * The point of a skeleton is to predict the layout that is about to arrive, so
 * this renders the *real* table chrome: same `role="grid"` semantics, same
 * column set, same grid (`--ajm-cols`), same row-height variable as the live
 * table. When the data lands, nothing jumps.
 *
 * It is only ever rendered for the first load of a list. A background refetch
 * leaves the rows on screen — replacing readable data with boxes would be a
 * downgrade, not a loading state. The loading status lives outside the busy
 * grid, so assistive technology announces it instead of deferring it inside a
 * region marked busy.
 */
export function TableSkeleton({
  columns,
  density,
  rows = 8,
}: Readonly<{
  columns: ColumnId[];
  density: Density;
  rows?: number;
}>) {
  const rowHeight = rowHeightVar(density);
  const rowIds = Array.from({ length: rows }, (_, index) => `skeleton-row-${index}`);
  return (
    <>
      <output className="ajm-sr-only" aria-live="polite">Loading jobs</output>
      <div
        className="ajm-table ajm-table--jobs ajm-table--reflow ajm-table--skeleton"
        role="grid"
        aria-label="Jobs"
        aria-busy="true"
        aria-rowcount={rows + 1}
        aria-colcount={columns.length}
        data-density={density}
        data-skeleton="rows"
        style={{ '--ajm-cols': gridFor(columns), '--ajm-row-h': rowHeight } as CSSProperties}
      >
        <div className="ajm-table__header" role="row" aria-rowindex={1}>
          {columns.map((id, index) => (
            <div
              key={id}
              role="columnheader"
              data-col={id}
              aria-colindex={index + 1}
              aria-label={columnDef(id)?.label}
            >
              <span className="ajm-skeleton__bar ajm-skeleton__bar--header" aria-hidden="true" />
            </div>
          ))}
        </div>
        <div className="ajm-table__scroll">
          {rowIds.map((rowId, index) => (
            <div
              key={rowId}
              className="ajm-table__row ajm-table__row--skeleton"
              role="row"
              aria-rowindex={index + 2}
              data-row-index={index}
            >
              {columns.map((id, columnIndex) => (
                <div
                  key={id}
                  role="gridcell"
                  aria-colindex={columnIndex + 1}
                  data-col={id}
                  className={id === 'job' ? 'ajm-table__topic' : undefined}
                >
                  <span
                    className={`ajm-skeleton__bar${id === 'job' ? ' ajm-skeleton__bar--wide' : ''}${id === 'actions' ? ' ajm-skeleton__bar--dot' : ''}`}
                    aria-hidden="true"
                  />
                  {id === 'job' ? <span className="ajm-skeleton__bar ajm-skeleton__bar--short" aria-hidden="true" /> : null}
                </div>
              ))}
              {/* Same card shape as the live row below 1020 px. */}
              <div data-col="break" aria-hidden="true" />
            </div>
          ))}
        </div>
      </div>
    </>
  );
}
