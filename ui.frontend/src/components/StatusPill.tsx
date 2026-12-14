import type { JobState } from '../api/types';
import { stateLabel } from '../lib/format';

const tones: Record<string, string> = {
  ACTIVE: 'active',
  QUEUED: 'queued',
  SUCCEEDED: 'succeeded',
  FAILED: 'failed',
  STOPPED: 'stopped',
  /** T8.4: an annotation pill, not a state. Its own tone keeps it from reading as a status. */
  ORPHAN: 'orphan',
};

/**
 * A state pill. `title` exists for the annotations that reuse it (ORPHAN): the label says what was
 * observed, the title says why, and neither pretends to be a job state the server reports.
 */
export function StatusPill({
  state,
  compact = false,
  title,
}: {
  state: JobState | string;
  compact?: boolean;
  title?: string;
}) {
  return (
    <span
      className={`ajm-pill ajm-pill--${tones[state] ?? 'stopped'}${compact ? ' ajm-pill--compact' : ''}`}
      title={title}
      data-pill={tones[state] ?? 'stopped'}
    >
      <span className="ajm-pill__dot" aria-hidden="true" />
      {stateLabel(state)}
    </span>
  );
}
