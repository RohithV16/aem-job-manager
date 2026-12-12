import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { StatusPill } from '../components/StatusPill';
import { ProgressBar } from '../components/ProgressBar';

describe('status primitives', () => {
  it('renders a human-readable state', () => {
    render(<StatusPill state="FAILED" />);
    expect(screen.getByText('Failed')).toBeInTheDocument();
  });

  it('renders progress from steps', () => {
    render(<ProgressBar step={2} steps={4} state="ACTIVE" />);
    expect(screen.getByText('50%')).toBeInTheDocument();
  });

  it('does not invent progress when none is reported', () => {
    render(<ProgressBar step={0} steps={0} state="QUEUED" />);
    expect(screen.getByText('—')).toBeInTheDocument();
  });

  it('exposes progress as a progressbar with a value and a value text', () => {
    render(<ProgressBar step={2} steps={4} state="ACTIVE" />);
    const bar = screen.getByRole('progressbar');
    expect(bar).toHaveAttribute('aria-valuenow', '50');
    expect(bar).toHaveAttribute('aria-valuemin', '0');
    expect(bar).toHaveAttribute('aria-valuemax', '100');
    expect(bar).toHaveAttribute('aria-valuetext', '2 of 4 steps, 50%');
    expect(bar).toHaveAttribute('aria-label', 'Active job progress');
  });

  it('omits the value attributes when the bar is indeterminate', () => {
    render(<ProgressBar step={0} steps={0} state="QUEUED" />);
    const bar = screen.getByRole('progressbar');
    expect(bar).not.toHaveAttribute('aria-valuenow');
    expect(bar).not.toHaveAttribute('aria-valuetext');
    expect(bar).toHaveAttribute('aria-label', 'Queued job progress');
  });
});
