import type { Summary } from '../api/types';

export function Sparkline({ values, tone = 'active' }: { values: number[]; tone?: string }) {
  if (values.length < 2) {
    return <span className="ajm-sparkline ajm-sparkline--empty" aria-hidden="true" />;
  }
  const max = Math.max(...values, 1);
  const min = Math.min(...values, 0);
  const range = max - min || 1;
  const points = values.map((value, index) => {
    const x = (index / (values.length - 1)) * 100;
    const y = 26 - ((value - min) / range) * 22;
    return `${x.toFixed(1)},${y.toFixed(1)}`;
  });
  return (
    <svg className={`ajm-sparkline ajm-sparkline--${tone}`} viewBox="0 0 100 30" preserveAspectRatio="none" aria-hidden="true">
      <polyline points={points.join(' ')} fill="none" stroke="currentColor" strokeWidth="2" vectorEffect="non-scaling-stroke" />
    </svg>
  );
}

export function TrendChart({
  history,
  metric,
  label,
}: {
  history: Array<{ t: number; active: number; queued: number; failed: number; finished: number }>;
  metric: 'active' | 'queued' | 'failed';
  label: string;
}) {
  if (history.length < 2) {
    return <div className="ajm-chart-placeholder">Collecting samples…</div>;
  }
  const values = history.map((point) => point[metric]);
  const max = Math.max(...values, 1);
  const width = 640;
  const height = 180;
  const padding = 18;
  const points = values.map((value, index) => {
    const x = padding + (index / (values.length - 1)) * (width - padding * 2);
    const y = height - padding - (value / max) * (height - padding * 2);
    return { x, y, value };
  });
  const path = points.map((point, index) => `${index === 0 ? 'M' : 'L'}${point.x.toFixed(1)} ${point.y.toFixed(1)}`).join(' ');
  const area = `${path} L${points[points.length - 1].x.toFixed(1)} ${height - padding} L${points[0].x.toFixed(1)} ${height - padding} Z`;
  return (
    <figure className="ajm-chart">
      <figcaption>
        <span>{label}</span>
        <strong>{values[values.length - 1]}</strong>
      </figcaption>
      <svg viewBox={`0 0 ${width} ${height}`} role="img" aria-label={`${label} trend`}>
        {[0.25, 0.5, 0.75].map((fraction) => (
          <line
            key={fraction}
            x1={padding}
            x2={width - padding}
            y1={padding + fraction * (height - padding * 2)}
            y2={padding + fraction * (height - padding * 2)}
            className="ajm-chart__grid"
          />
        ))}
        <path d={area} className={`ajm-chart__area ajm-chart__area--${metric}`} />
        <path d={path} className={`ajm-chart__line ajm-chart__line--${metric}`} />
        <text x={padding} y={height - 3} className="ajm-chart__axis">
          {new Date(history[0].t).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
        </text>
        <text x={width - padding} y={height - 3} textAnchor="end" className="ajm-chart__axis">
          now
        </text>
        <text x={padding} y={12} className="ajm-chart__axis">
          {max}
        </text>
      </svg>
    </figure>
  );
}

export function StateDonut({ summary }: { summary: Summary }) {
  const segments = [
    { key: 'succeeded', value: summary.succeeded, className: 'succeeded' },
    { key: 'failed', value: summary.failed, className: 'failed' },
    { key: 'active', value: summary.active, className: 'active' },
    { key: 'queued', value: summary.queued, className: 'queued' },
    { key: 'stopped', value: summary.stopped, className: 'stopped' },
  ];
  const total = segments.reduce((sum, segment) => sum + segment.value, 0);
  let offset = 0;
  const radius = 42;
  const circumference = 2 * Math.PI * radius;
  return (
    <div className="ajm-donut">
      <svg viewBox="0 0 120 120" role="img" aria-label="Jobs by state">
        <circle cx="60" cy="60" r={radius} className="ajm-donut__track" />
        {total > 0
          ? segments.map((segment) => {
              if (segment.value === 0) return null;
              const length = (segment.value / total) * circumference;
              const element = (
                <circle
                  key={segment.key}
                  cx="60"
                  cy="60"
                  r={radius}
                  className={`ajm-donut__segment ajm-donut__segment--${segment.className}`}
                  strokeDasharray={`${length} ${circumference - length}`}
                  strokeDashoffset={-offset}
                />
              );
              offset += length;
              return element;
            })
          : null}
        <text x="60" y="56" textAnchor="middle" className="ajm-donut__value">
          {total}
        </text>
        <text x="60" y="72" textAnchor="middle" className="ajm-donut__label">
          jobs
        </text>
      </svg>
    </div>
  );
}
