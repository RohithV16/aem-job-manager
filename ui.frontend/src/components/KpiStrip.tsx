import { useEffect, useRef, useState } from 'react';
import type { JobState, Summary } from '../api/types';
import { stateLabel } from '../lib/format';
import { MOTION_MS } from '../lib/motion';

/**
 * The status strip: one facet per state, and no Total cell (F4).
 *
 * Every number here is a facet count over the window *before* the state filter is applied
 * (`stateCounts`), so selecting Failed cannot blank Active/Queued/Succeeded. That is also why no
 * cell is captioned: "20% of tracked" and "matching the current filters" turned a facet into a
 * claim about the queue, and the claim was wrong exactly when someone was triaging it (F2).
 *
 * The Total cell is gone rather than relabelled. It printed a fourth copy of the row count, and it
 * was the unlabelled "clear every status filter" button wearing a metric — an irreversible control
 * shaped like a number (F22). The list heading and the footer range own the count; the filter bar's
 * "All" chip is the labelled way to clear the status filters.
 */
const FACETS: ReadonlyArray<{ state: JobState; key: keyof Summary }> = [
  { state: 'ACTIVE', key: 'active' },
  { state: 'QUEUED', key: 'queued' },
  { state: 'SUCCEEDED', key: 'succeeded' },
  { state: 'FAILED', key: 'failed' },
  { state: 'STOPPED', key: 'stopped' },
];

/** A stable empty value: retiring a marker must not re-render when there is nothing marked. */
const NO_CHANGES: ReadonlySet<JobState> = new Set<JobState>();

export function KpiStrip({
  summary,
}: {
  /** The per-state counts for this window, counted *before* the state filter. */
  summary: Summary;
}) {
  /**
   * F4.4 on the strip: a poll that moves a count says so, once, on the cell that moved.
   *
   * The marker is `data-changed` on the cell itself so the CSS can reuse the row-change tint
   * grammar. Three rules matter more than the tint:
   *  - the first render is not a change, so nothing flashes on arrival;
   *  - a poll that changes nothing sets nothing, so a quiet queue is a quiet strip;
   *  - every cell that moved is marked in the *same* render, so five moving counts are one event
   *    and never a stagger.
   */
  const previous = useRef<Summary | null>(null);
  const timer = useRef<number | null>(null);
  const [changed, setChanged] = useState<ReadonlySet<JobState>>(NO_CHANGES);

  useEffect(() => {
    const before = previous.current;
    previous.current = summary;
    if (!before) return;

    const stop = () => {
      if (timer.current === null) return;
      window.clearTimeout(timer.current);
      timer.current = null;
    };

    // The marker is data, not motion: it is written at every motion level and the stylesheet decides
    // whether it animates (no preference) or just tints (reduced). Suppressing it here as well would
    // make "this number moved" a signal only some operators get.
    //
    // A different total means the *window* changed — someone typed a query, picked a topic, or the
    // poll crossed into a new 24 hours. Every facet is new then, by construction, and tinting the
    // whole strip to acknowledge an action the operator just took is noise, not feedback. The tint
    // is for the other case: the same window, counted again, and one job moved.
    if (before.total !== summary.total) return;
    const moved = FACETS.filter((facet) => before[facet.key] !== summary[facet.key]).map((facet) => facet.state);
    if (!moved.length) return;

    stop();
    setChanged(new Set(moved));
    timer.current = window.setTimeout(() => {
      setChanged(NO_CHANGES);
      timer.current = null;
    }, MOTION_MS.flash);
  }, [summary]);

  // A strip that unmounts mid-flash must not leave a timer behind.
  useEffect(() => () => {
    if (timer.current !== null) window.clearTimeout(timer.current);
    timer.current = null;
  }, []);

  return (
    <section className="ajm-kpis" aria-label="Job summary">
      {FACETS.map((facet) => {
        const label = stateLabel(facet.state);
        const value = summary[facet.key];
        // Read-only context, not a control (F3): the status chips are the one place a state filter
        // is set, so a cell here is a count and nothing else. It was a button with aria-pressed,
        // which made fourteen ways to set one filter and invited a click that could not persist.
        return (
          <div
            key={facet.state}
            className={`ajm-kpi ajm-kpi--${facet.state.toLowerCase()}`}
            // The accessible name states the fact and nothing else: a facet count, in this window.
            aria-label={`${label}: ${value} in this window`}
            role="group"
            title={`${label}: ${value} in this window`}
            data-changed={changed.has(facet.state) ? 'true' : undefined}
          >
            <span className="ajm-kpi__value">{value}</span>
            <span className="ajm-kpi__label">
              <span className={`ajm-dot ajm-dot--${facet.state.toLowerCase()}`} aria-hidden="true" />
              {label}
            </span>
          </div>
        );
      })}
    </section>
  );
}
