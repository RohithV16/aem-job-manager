import { useEffect, useRef, useState } from 'react';
import { Check } from 'lucide-react';
import type { JobState, StateFilter, Summary } from '../api/types';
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
 * A cell is also a status filter: pressing it toggles that state in `filters.states`, the same
 * selection the chip row writes, through the same `toggleState`. Two surfaces, one owner — the
 * filter state — so a click here persists across polls and re-renders. This was five buttons with
 * their own `aria-pressed` once, which made a click on a cell set nothing the rest of the console
 * could see; the fix is a shared state, not an inert cell.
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
  selected,
  onToggleState,
}: Readonly<{
  /** The per-state counts for this window, counted *before* the state filter. */
  summary: Summary;
  /** The states the status filter currently holds; a cell is pressed when its state is in here. */
  selected: readonly StateFilter[];
  /** Toggle one state in that selection — the same call the chip row makes. */
  onToggleState: (state: StateFilter) => void;
}>) {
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
        const pressed = selected.includes(facet.state);
        // A toggle for this state: the same selection the chip row writes, so pressing a cell and
        // pressing its chip are one action with one result. `aria-pressed` reports the selection
        // rather than a private copy of it.
        return (
          <button
            key={facet.state}
            type="button"
            className={`ajm-kpi ajm-kpi--${facet.state.toLowerCase()}`}
            // The accessible name states the fact in the order it is printed (value, then label),
            // so voice control can say what it sees; `aria-pressed` says whether it is selected.
            aria-label={`${value} ${label} in this window`}
            aria-pressed={pressed}
            title={`${label}: ${value} in this window`}
            onClick={() => onToggleState(facet.state)}
            data-changed={changed.has(facet.state) ? 'true' : undefined}
          >
            <span className="ajm-kpi__value">{value}</span>{' '}
            <span className="ajm-kpi__label">
              <span className={`ajm-dot ajm-dot--${facet.state.toLowerCase()}`} aria-hidden="true" />
              {label}
              {/* A pressed cell used to be told apart by its tint alone — about 1.11:1 against the
                  unpressed surface, which is not a difference every eye can see. */}
              {pressed ? <Check size={12} className="ajm-kpi__check" aria-hidden="true" /> : null}
            </span>
          </button>
        );
      })}
    </section>
  );
}
