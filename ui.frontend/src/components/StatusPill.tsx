import { stateLabel } from '../lib/format';

const tones: Record<string, string> = {
  ACTIVE: 'active',
  QUEUED: 'queued',
  SUCCEEDED: 'succeeded',
  FAILED: 'failed',
  STOPPED: 'stopped',
  // Raw Sling states under the FAILED bucket carry the failure tone instead of a neutral
  // "stopped" fallback that made GIVEN_UP/DROPPED/ERROR look like a deliberate cancellation.
  GIVEN_UP: 'failed',
  DROPPED: 'failed',
  ERROR: 'failed',
  UNKNOWN: 'neutral',
};

/** A state pill. */
export function StatusPill({
  state,
  compact = false,
  title,
}: Readonly<{
  state: string;
  compact?: boolean;
  title?: string;
}>) {
  return (
    <span
      className={`ajm-pill ajm-pill--${tones[state] ?? 'neutral'}${compact ? ' ajm-pill--compact' : ''}`}
      title={title}
      data-pill={tones[state] ?? 'neutral'}
    >
      <span className="ajm-pill__dot" aria-hidden="true" />
      {stateLabel(state)}
    </span>
  );
}
