import type { JobState } from '../api/types';
import { stateLabel } from '../lib/format';

const tones: Record<string, string> = {
  ACTIVE: 'active',
  QUEUED: 'queued',
  SUCCEEDED: 'succeeded',
  FAILED: 'failed',
  STOPPED: 'stopped',
};

export function StatusPill({ state, compact = false }: { state: JobState | string; compact?: boolean }) {
  return (
    <span className={`ajm-pill ajm-pill--${tones[state] ?? 'stopped'}${compact ? ' ajm-pill--compact' : ''}`}>
      <span className="ajm-pill__dot" aria-hidden="true" />
      {stateLabel(state)}
    </span>
  );
}
