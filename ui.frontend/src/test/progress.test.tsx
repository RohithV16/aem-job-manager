import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ProgressBar } from '../components/ProgressBar';

describe('progress truthfulness (F4.5)', () => {
  it('is determinate only when the job reports steps', () => {
    const { container } = render(<ProgressBar step={3} steps={4} state="ACTIVE" />);
    const bar = screen.getByRole('progressbar');
    expect(container.querySelector('[data-progress="determinate"]')).not.toBeNull();
    expect(bar).toHaveAttribute('value', '75');
    expect(bar).toHaveAttribute('aria-valuetext', '3 of 4 steps, 75%');
    expect(container.querySelector('.ajm-progress')).toHaveTextContent('75%');
  });

  it('omits aria-valuenow and the percentage when there is no progress data', () => {
    const { container } = render(<ProgressBar step={0} steps={0} percent={40} state="ACTIVE" />);
    const bar = screen.getByRole('progressbar');
    // A percentage with no steps is not evidence; the bar refuses to print it.
    expect(container.querySelector('[data-progress="indeterminate"]')).not.toBeNull();
    expect(bar).not.toHaveAttribute('value');
    expect(bar).not.toHaveAttribute('aria-valuetext');
    expect(container.querySelector('.ajm-progress')).not.toHaveTextContent('%');
    expect(container.querySelector('.ajm-progress__fill--sweep')).not.toBeNull();
  });

  it('marks a terminal job terminal, so nothing sweeps after it finished', () => {
    const { container } = render(<ProgressBar step={0} steps={0} state="SUCCEEDED" />);
    const visual = container.querySelector('[data-terminal="true"]');
    expect(visual?.className).toContain('ajm-progress--terminal');
    expect(screen.getByRole('progressbar')).not.toHaveAttribute('value');
  });

  it('uses a scaleX fill on a full-width track, not a width, so a poll does not thrash layout', () => {
    const { container } = render(<ProgressBar step={1} steps={2} state="ACTIVE" />);
    const fill = container.querySelector<HTMLElement>('.ajm-progress__fill');
    // P2: the fill is always the whole track and the fraction lives in the transform, so the CSS
    // transition on `transform` has something to advance and no frame re-lays-out the row.
    expect(fill?.style.transform).toBe('scaleX(0.5)');
    // The full-width base lives in the stylesheet; the component only writes the dynamic transform.
    expect(fill?.style.width).toBe('');
    expect(fill).toHaveClass('ajm-progress__fill');
  });

  it('keeps a full-width fill for the indeterminate bar too', () => {
    const { container } = render(<ProgressBar step={0} steps={0} state="ACTIVE" />);
    // The sweep is the same element shape at every width; only its class adds the stripes.
    expect(container.querySelector('.ajm-progress__fill--sweep')).not.toBeNull();
    expect(container.querySelector<HTMLElement>('.ajm-progress__fill')?.style.transform).toBe('');
  });
});
