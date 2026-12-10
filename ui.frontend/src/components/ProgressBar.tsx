import type { JobState } from '../api/types';

export function ProgressBar({
  step,
  steps,
  percent,
  state,
}: {
  step: number;
  steps: number;
  percent?: number;
  state: JobState;
}) {
  const value = percent ?? (steps > 0 ? Math.round((step / steps) * 100) : undefined);
  if (value === undefined) {
    return <span className="ajm-progress ajm-progress--empty">—</span>;
  }
  return (
    <span className={`ajm-progress ajm-progress--${state.toLowerCase()}`} title={`${step} of ${steps || '?'} steps`}>
      <span className="ajm-progress__track">
        <span className="ajm-progress__fill" style={{ width: `${value}%` }} />
      </span>
      <span className="ajm-progress__label">{value}%</span>
    </span>
  );
}
