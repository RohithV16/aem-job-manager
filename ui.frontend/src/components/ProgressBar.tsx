import type { JobState } from '../api/types';
import { stateLabel } from '../lib/format';

/**
 * Progress, exposed as a real `progressbar` (F3.7) and made truthful (F4.5).
 *
 * The rule the bar obeys: **it only shows a number it actually has.**
 *
 * - A job with a step count (`progressSteps > 0`) is determinate: `aria-valuenow`
 *   is the true percentage, and the fill is a `scaleX` transform so a poll never
 *   re-lays-out the row.
 * - A job without one is indeterminate: a striped sweep, no percentage, and
 *   `aria-valuenow`/`aria-valuetext` are omitted entirely — which is how a screen
 *   reader hears "working, amount unknown" instead of "0%".
 * - A terminal job does not animate at all. A finished bar that keeps sweeping
 *   reads as "still running", which is worse than no bar.
 * - `percent` never overrides a missing step count: a percentage with no steps is
 *   an unexplained number, and unexplained numbers are what this console exists
 *   not to print.
 */
export function ProgressBar({
  step,
  steps,
  percent,
  state,
  label,
}: Readonly<{
  step: number;
  steps: number;
  percent?: number;
  state: JobState;
  /** Overrides the default accessible name. */
  label?: string;
}>) {
  const terminal = state === 'SUCCEEDED' || state === 'FAILED' || state === 'STOPPED';
  const determinate = steps > 0;
  const rawPercent = percent ?? (step / steps) * 100;
  const value = determinate && Number.isFinite(rawPercent)
    ? Math.max(0, Math.min(100, Math.round(rawPercent)))
    : undefined;
  const accessibleLabel = label ?? `${stateLabel(state)} job progress`;

  if (value === undefined) {
    return (
      <>
        <progress
          className="ajm-sr-only"
          aria-label={accessibleLabel}
          max={100}
        />
        <span
          className={`ajm-progress ajm-progress--indeterminate${terminal ? ' ajm-progress--terminal' : ''}`}
          aria-hidden="true"
          data-progress="indeterminate"
          data-terminal={terminal ? 'true' : 'false'}
          title={terminal ? stateLabel(state) : 'Working — this job reports no step count'}
        >
          <span className="ajm-progress__track">
            <span className="ajm-progress__fill ajm-progress__fill--sweep" aria-hidden="true" />
          </span>
          {/* No percentage here: there is no honest one to print. */}
          <span className="ajm-progress__label" aria-hidden="true">
            {terminal ? stateLabel(state) : '—'}
          </span>
        </span>
      </>
    );
  }

  const valueText = `${step} of ${steps} steps, ${value}%`;
  return (
    <>
      <progress
        className="ajm-sr-only"
        aria-label={accessibleLabel}
        aria-valuetext={valueText}
        max={100}
        value={value}
      />
      <span
        className={`ajm-progress ajm-progress--${state.toLowerCase()}${terminal ? ' ajm-progress--terminal' : ''}`}
        aria-hidden="true"
        data-progress="determinate"
        data-terminal={terminal ? 'true' : 'false'}
        title={`${step} of ${steps} steps`}
      >
        <span className="ajm-progress__track">
          {/* scaleX, not width: a poll animation must not thrash layout. The width stays 100% so the
              fill always scales against the whole track — a percentage width would be re-laid-out. */}
          <span
            className="ajm-progress__fill"
            aria-hidden="true"
            style={{ transform: `scaleX(${value / 100})` }}
          />
        </span>
        <span className="ajm-progress__label">{value}%</span>
      </span>
    </>
  );
}
