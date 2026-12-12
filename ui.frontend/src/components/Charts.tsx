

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
