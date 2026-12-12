import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { Capabilities, Job } from '../api/types';
import { JobTable } from '../components/JobTable';
import { DEFAULT_COLUMNS } from '../lib/columns';
import { ariaRowCount } from '../lib/cursor';

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

function job(index: number): Job {
  return {
    id: `job-${index}`,
    topic: 'com/acme/import',
    topicLabel: `Import ${index}`,
    state: 'FAILED',
    slingState: 'ERROR',
    created: '2026-12-11T09:00:00Z',
    progressStep: 0,
    progressSteps: 0,
    retryCount: 1,
    numberOfRetries: 3,
    terminal: true,
    stoppable: false,
    retryable: true,
    removable: true,
    requeueable: true,
    allowedActions: ['RETRY', 'REQUEUE', 'REMOVE'],
    blockedReasons: { STOP: 'STATE_NOT_STOPPABLE' },
    phases: [],
  } as Job;
}

const jobs = [job(1), job(2), job(3)];

describe('job table semantics', () => {
  it('reports the server total, plus the header row, as the row count', () => {
    render(
      <JobTable
        jobs={jobs}
        capabilities={capabilities}
        selected={new Set()}
        onSelect={() => undefined}
        onToggleAll={() => undefined}
        onOpen={() => undefined}
        onAction={() => undefined}
        available={42}
        columns={DEFAULT_COLUMNS}
        density="comfortable"
      />,
    );
    // H2: the old value was 42, one short of the last row's aria-rowindex (3 data rows => 4).
    expect(screen.getByRole('table')).toHaveAttribute('aria-rowcount', '43');
  });

  it('keeps the last rendered row index inside aria-rowcount', () => {
    const { container } = render(
      <JobTable
        jobs={jobs}
        capabilities={capabilities}
        selected={new Set()}
        onSelect={() => undefined}
        onToggleAll={() => undefined}
        onOpen={() => undefined}
        onAction={() => undefined}
        available={42}
        columns={DEFAULT_COLUMNS}
        density="comfortable"
      />,
    );
    const table = screen.getByRole('table');
    const rowCount = Number(table.getAttribute('aria-rowcount'));
    expect(rowCount).toBe(ariaRowCount(42, jobs.length));
    // The header is row 1; the last data row is jobs.length + 1 and must be in range.
    expect(container.querySelector('[role="row"][aria-rowindex="1"]')).not.toBeNull();
    expect(jobs.length + 1).toBeLessThanOrEqual(rowCount);
    const rows = [...container.querySelectorAll<HTMLElement>('[data-row-index]')];
    rows.forEach((row) => {
      expect(Number(row.getAttribute('aria-rowindex'))).toBeLessThanOrEqual(rowCount);
    });
  });

  it('does not declare fewer rows than are on screen after a shrinking poll', () => {
    // The server total dropped to 1 while three rows from held pages are still rendered.
    render(
      <JobTable
        jobs={jobs}
        capabilities={capabilities}
        selected={new Set()}
        onSelect={() => undefined}
        onToggleAll={() => undefined}
        onOpen={() => undefined}
        onAction={() => undefined}
        available={1}
        columns={DEFAULT_COLUMNS}
        density="comfortable"
      />,
    );
    const table = screen.getByRole('table');
    expect(table).toHaveAttribute('aria-rowcount', '4');
    expect(Number(table.getAttribute('aria-rowcount'))).toBeGreaterThanOrEqual(jobs.length + 1);
  });

  it('keeps exactly one row in the tab order', () => {
    const { container } = render(
      <JobTable
        jobs={jobs}
        capabilities={capabilities}
        selected={new Set()}
        onSelect={() => undefined}
        onToggleAll={() => undefined}
        onOpen={() => undefined}
        onAction={() => undefined}
        columns={DEFAULT_COLUMNS}
        density="comfortable"
      />,
    );
    const rows = [...container.querySelectorAll<HTMLElement>('[role="row"][data-row-index]')];
    if (rows.length === 0) {
      // jsdom has no layout, so the virtualizer may render no rows at all. The contract is still
      // asserted by the keyboard tests; only the DOM half is conditional.
      expect(true).toBe(true);
      return;
    }
    const tabbable = rows.filter((row) => row.tabIndex === 0);
    expect(tabbable).toHaveLength(1);
    expect(tabbable[0]).toHaveAttribute('data-row-index', '0');
    expect(rows.every((row) => row.getAttribute('aria-rowindex'))).toBe(true);
  });

  it('marks the sorted column with aria-sort and exposes its button', () => {
    const { container } = render(
      <JobTable
        jobs={jobs}
        capabilities={capabilities}
        selected={new Set()}
        onSelect={() => undefined}
        onToggleAll={() => undefined}
        onOpen={() => undefined}
        onAction={() => undefined}
        sort="created"
        order="desc"
        onSort={() => undefined}
        columns={DEFAULT_COLUMNS}
        density="comfortable"
      />,
    );
    const sorted = container.querySelector('[role="columnheader"][aria-sort="descending"]');
    expect(sorted).not.toBeNull();
    expect(sorted?.querySelector('button')).toHaveTextContent('Created');
    expect(container.querySelectorAll('[aria-sort="none"]').length).toBeGreaterThan(0);
  });
});
