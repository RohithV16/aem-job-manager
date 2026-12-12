import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { TableSkeleton } from '../components/TableSkeleton';
import { DEFAULT_COLUMNS } from '../lib/columns';

describe('table skeleton (F4.6)', () => {
  it('is a busy table with the real column shape and an announced loading state', () => {
    const { container } = render(<TableSkeleton columns={DEFAULT_COLUMNS} density="comfortable" rows={5} />);
    const table = screen.getByRole('table', { name: 'Jobs' });
    expect(table).toHaveAttribute('aria-busy', 'true');
    expect(table).toHaveAttribute('aria-colcount', String(DEFAULT_COLUMNS.length));
    expect(table).toHaveAttribute('aria-rowcount', '6');
    expect(container.querySelectorAll('[role="row"][data-row-index]')).toHaveLength(5);
    expect(screen.getByText('Loading jobs')).toBeInTheDocument();
  });

  it('carries the density row height so the live table replaces it without a jump', () => {
    const { container, rerender } = render(
      <TableSkeleton columns={DEFAULT_COLUMNS} density="comfortable" rows={2} />,
    );
    const table = container.querySelector<HTMLElement>('.ajm-table--skeleton')!;
    expect(table.style.getPropertyValue('--ajm-row-h')).toBe('3.5rem');
    expect(table.style.getPropertyValue('--ajm-cols')).not.toBe('');

    rerender(<TableSkeleton columns={DEFAULT_COLUMNS} density="compact" rows={2} />);
    expect(container.querySelector<HTMLElement>('.ajm-table--skeleton')!.style.getPropertyValue('--ajm-row-h')).toBe('2.75rem');
  });
});
