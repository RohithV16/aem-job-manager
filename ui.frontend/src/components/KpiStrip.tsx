import type { JobState, StateFilter, Summary } from '../api/types';

const cards: Array<{ key: keyof Summary; state?: JobState; label: string }> = [
  { key: 'total', label: 'Total' },
  { key: 'active', state: 'ACTIVE', label: 'Active' },
  { key: 'queued', state: 'QUEUED', label: 'Queued' },
  { key: 'succeeded', state: 'SUCCEEDED', label: 'Succeeded' },
  { key: 'failed', state: 'FAILED', label: 'Failed' },
  { key: 'stopped', state: 'STOPPED', label: 'Stopped' },
];

export function KpiStrip({
  summary,
  states,
  onToggleState,
  onClearStates,
}: {
  summary: Summary;
  states: StateFilter[];
  onToggleState: (state: JobState) => void;
  onClearStates: () => void;
}) {
  return (
    <section className="ajm-kpis" aria-label="Job summary">
      {cards.map((card) => {
        const selected = card.state ? states.includes(card.state) : false;
        const value = summary[card.key];
        const note = card.state && summary.total > 0
          ? `${Math.round((value / summary.total) * 100)}% of tracked`
          : 'matching the current filters';
        return (
          <button
            key={card.key}
            type="button"
            className={`ajm-kpi ${card.state ? `ajm-kpi--${card.state.toLowerCase()}` : 'ajm-kpi--total'} ${selected ? 'ajm-kpi--selected' : ''}`}
            aria-pressed={selected}
            aria-label={`${card.label}: ${value}. ${card.state ? `Filter by ${card.label}` : 'Clear status filters'}`}
            title={`${card.label}: ${value} — ${note}`}
            onClick={() => (card.state ? onToggleState(card.state) : onClearStates())}
          >
            <span className="ajm-kpi__label">
              {card.state ? <span className={`ajm-dot ajm-dot--${card.state.toLowerCase()}`} aria-hidden="true" /> : null}
              {card.label}
            </span>
            <span className="ajm-kpi__value">{value}</span>
            <span className="ajm-sr-only">{note}</span>
          </button>
        );
      })}
    </section>
  );
}
