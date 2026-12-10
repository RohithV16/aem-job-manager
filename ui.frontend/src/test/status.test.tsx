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
});
