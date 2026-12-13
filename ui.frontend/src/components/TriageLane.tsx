import { AlertTriangle, Clock3, HelpCircle, TimerOff } from 'lucide-react';
import type { TriageCount, TriageId } from '../lib/triage';

/**
 * The triage lane (F3.2): four counts above the table, each a one-click filter.
 *
 * The counts cover the rows the console has loaded, so the lane says so. A
 * count is never presented as a repository total — the server's own summary is
 * in the KPI strip next to it.
 */
const ICONS = {
  failed: AlertTriangle,
  exhausted: TimerOff,
  'no-progress': HelpCircle,
  'stalled-queue': Clock3,
} as const;

export function TriageLane({
  counts,
  total,
  loaded,
  available,
  active,
  onFocus,
  onClear,
}: {
  counts: TriageCount[];
  /** Distinct jobs across the buckets, not the sum of the counts. */
  total: number;
  loaded: number;
  available: number;
  /** The client-side refinement currently applied, if any. */
  active: TriageId | null;
  onFocus: (id: TriageId) => void;
  onClear: () => void;
}) {
  return (
    <section className="ajm-triage" aria-label="Triage">
      <div className="ajm-triage__head">
        <h2>
          Needs triage
          <span className="ajm-triage__total">{total}</span>
        </h2>
        <p>
          {/* The loaded and available counts are printed by the table footer; repeating them here
              put the same number on screen three times. What only this lane knows is that its
              counts are a window, not a repository total. */}
          Counts cover the loaded window
          {available > loaded ? ' · load more to widen them' : ''}
        </p>
        {active ? (
          <button type="button" className="ajm-link" onClick={onClear}>
            Clear refinement
          </button>
        ) : null}
      </div>
      <ul className="ajm-triage__grid">
        {counts.map((count) => {
          const Icon = ICONS[count.id];
          const pressed = active === count.id;
          return (
            <li key={count.id}>
              <button
                type="button"
                className={`ajm-triage__card ajm-triage__card--${count.tone}${pressed ? ' is-active' : ''}${
                  count.count === 0 ? ' is-empty' : ''
                }`}
                aria-pressed={pressed}
                data-triage={count.id}
                onClick={() => onFocus(count.id)}
                title={`${count.detail} — narrows the list to these jobs`}
              >
                <Icon size={15} aria-hidden="true" />
                <span className="ajm-triage__count">{count.count}</span>
                <span className="ajm-triage__label">
                  {count.label}
                  {/* A subset is counted in its parent too; naming the parent is what stops the
                      four cards from looking like they should add up to the headline. */}
                  {count.bucket.subsetOf ? (
                    <span className="ajm-triage__subset"> · of Failed</span>
                  ) : null}
                </span>
                <span className="ajm-sr-only">{count.detail}</span>
              </button>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
