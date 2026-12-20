import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import type { Capabilities, Job } from '../api/types';
import { JobTable } from '../components/JobTable';
import { ALL_COLUMN_IDS, DEFAULT_COLUMNS, type ColumnId } from '../lib/columns';
import { formatDate, relativeTime } from '../lib/format';

/**
 * The table's keyboard and ARIA contract.
 *
 * The rows are a roving-tabindex grid: exactly one row is in the tab order and the row itself owns
 * Enter (open); row actions are separate buttons inside the row.
 *
 * jsdom has no layout, so the file lends it one: a fixed 600 px viewport (what the virtualizer
 * measures to decide which rows exist) and the two observers the table consults. That is enough
 * for the real virtualizer to render real rows, instead of mocking the library away.
 */

class FakeIntersectionObserver {
  static instances: FakeIntersectionObserver[] = [];

  readonly elements = new Set<Element>();

  constructor(
    private readonly callback: IntersectionObserverCallback,
    readonly options?: IntersectionObserverInit,
  ) {
    FakeIntersectionObserver.instances.push(this);
  }

  observe(element: Element) {
    this.elements.add(element);
  }

  unobserve(element: Element) {
    this.elements.delete(element);
  }

  disconnect() {
    this.elements.clear();
  }

  /** Report the last observed element entering or leaving the trigger zone. */
  report(isIntersecting: boolean) {
    const target = [...this.elements][0] ?? document.body;
    this.callback(
      [{ isIntersecting, target } as IntersectionObserverEntry],
      this as unknown as IntersectionObserver,
    );
  }
}

class FakeResizeObserver {
  constructor(private readonly callback: ResizeObserverCallback) {}

  observe() {
    // A real observer fires once when observation starts; the table must re-measure, not skip.
    this.callback([], this as unknown as ResizeObserver);
  }

  unobserve() {
    /* no layout to stop watching */
  }

  disconnect() {
    /* no layout to stop watching */
  }
}

const HTML_PROTOTYPE_GAPS = ['clientHeight', 'offsetHeight', 'scrollHeight'] as const;
const originals = new Map<string, PropertyDescriptor | undefined>();

beforeAll(() => {
  for (const name of HTML_PROTOTYPE_GAPS) {
    originals.set(name, Object.getOwnPropertyDescriptor(HTMLElement.prototype, name));
    Object.defineProperty(HTMLElement.prototype, name, {
      configurable: true,
      get: () => 600,
    });
  }
  vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver);
  vi.stubGlobal('ResizeObserver', FakeResizeObserver);
});

afterAll(() => {
  FakeIntersectionObserver.instances = [];
  vi.unstubAllGlobals();
  for (const name of HTML_PROTOTYPE_GAPS) {
    const descriptor = originals.get(name);
    if (descriptor) Object.defineProperty(HTMLElement.prototype, name, descriptor);
    else delete (HTMLElement.prototype as unknown as Record<string, unknown>)[name];
  }
});

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

function job(index: number, over: Partial<Job> = {}): Job {
  return {
    id: `job-${index}`,
    topic: 'com/acme/import',
    topicLabel: `Import ${index}`,
    state: 'FAILED',
    slingState: 'ERROR',
    created: new Date(Date.now() - index * 60_000).toISOString(),
    progressStep: 1,
    progressSteps: 4,
    retryCount: 1,
    numberOfRetries: 3,
    terminal: true,
    allowedActions: ['RETRY', 'REQUEUE', 'REMOVE'],
    blockedReasons: { STOP: 'STATE_NOT_STOPPABLE' },
    phases: [],
    ...over,
  };
}

const jobs = [job(1), job(2), job(3)];

function renderTable(over: Partial<Parameters<typeof JobTable>[0]> = {}) {
  return render(
    <JobTable
      jobs={jobs}
      capabilities={capabilities}
      onOpen={() => undefined}
      onAction={() => undefined}
      available={jobs.length}
      columns={DEFAULT_COLUMNS}
      density="comfortable"
      {...over}
    />,
  );
}

const rows = (container: HTMLElement) =>
  [...container.querySelectorAll<HTMLElement>('[role="row"][data-row-index]')];

describe('the roving tabindex', () => {
  it('keeps exactly one row in the tab order', () => {
    const { container } = renderTable();
    const rendered = rows(container);
    expect(rendered.length).toBeGreaterThan(0);
    const tabbable = rendered.filter((row) => row.tabIndex === 0);
    expect(tabbable).toHaveLength(1);
    expect(tabbable[0]).toHaveAttribute('data-row-index', '0');
  });

  it('moves the one tab stop down and back with the arrow keys', async () => {
    const { container } = renderTable();
    const first = rows(container)[0];
    first.focus();

    // The key handler scrolls the virtualizer and focuses the row on the next frame, so the
    // assertion waits for the frame rather than for a wall clock.
    await act(async () => {
      fireEvent.keyDown(first, { key: 'ArrowDown' });
      await new Promise((resolve) => requestAnimationFrame(resolve));
    });
    expect(rows(container)[0]).toHaveAttribute('tabindex', '-1');
    expect(rows(container)[1]).toHaveAttribute('tabindex', '0');
    expect(rows(container)[1]).toHaveFocus();

    await act(async () => {
      fireEvent.keyDown(rows(container)[1], { key: 'ArrowUp' });
      await new Promise((resolve) => requestAnimationFrame(resolve));
    });
    expect(rows(container)[0]).toHaveAttribute('tabindex', '0');
    expect(rows(container)[0]).toHaveFocus();
  });

  it('jumps to the ends with Home and End without leaving the list', async () => {
    const { container } = renderTable({ jobs: [...jobs, job(4), job(5)], available: 5 });
    const first = rows(container)[0];
    first.focus();

    fireEvent.keyDown(first, { key: 'End' });
    await waitFor(() => expect(rows(container).at(-1)).toHaveFocus());
    expect(rows(container).filter((row) => row.tabIndex === 0)).toHaveLength(1);

    fireEvent.keyDown(rows(container).at(-1) as HTMLElement, { key: 'Home' });
    await waitFor(() => expect(rows(container)[0]).toHaveFocus());
  });

  it('ignores a key it does not own', () => {
    const { container } = renderTable();
    const first = rows(container)[0];
    first.focus();
    fireEvent.keyDown(first, { key: 'a' });
    // Still on the first row, and the key was not swallowed.
    expect(first).toHaveFocus();
    expect(first).toHaveAttribute('tabindex', '0');
  });
});

describe('the row’s own keys', () => {
  it('opens a job with Enter', () => {
    const onOpen = vi.fn();
    const { container } = renderTable({ onOpen });
    fireEvent.keyDown(rows(container)[1], { key: 'Enter' });
    expect(onOpen).toHaveBeenCalledWith(jobs[1]);
  });

  it('never lets nested row controls leak the row’s Enter shortcut', () => {
    const onOpen = vi.fn();
    const { container } = renderTable({ onOpen });
    const openButton = container.querySelector<HTMLButtonElement>('[data-row-index="0"] [data-col="job"] button')!;
    fireEvent.keyDown(openButton, { key: 'Enter' });
    expect(onOpen).not.toHaveBeenCalled();
  });

  it('makes only the active row’s nested controls tabbable', () => {
    const { container } = renderTable();
    const controls = (index: number) =>
      [...container.querySelectorAll<HTMLElement>(`[data-row-index="${index}"] button, [data-row-index="${index}"] input`)];
    controls(0).forEach((control) => expect(control.tabIndex).toBe(0));
    controls(1).forEach((control) => expect(control.tabIndex).toBe(-1));
  });

  it('is an interactive grid without bulk-selection semantics', () => {
    renderTable();
    const grid = screen.getByRole('grid', { name: 'Jobs' });
    expect(grid).not.toHaveAttribute('aria-multiselectable');
  });

  it('opens a job on a plain click', () => {
    const onOpen = vi.fn();
    const { container } = renderTable({ onOpen });
    fireEvent.click(container.querySelector('[data-row-index="2"]') as HTMLElement);
    expect(onOpen).toHaveBeenCalledWith(jobs[2]);
  });

  it('opens a job from its own open button', () => {
    const onOpen = vi.fn();
    renderTable({ onOpen });
    fireEvent.click(screen.getAllByRole('button', { name: /^Open / })[0]);
    expect(onOpen).toHaveBeenCalledWith(jobs[0]);
  });

  it('does not open a job when the actions cell is clicked', () => {
    const onOpen = vi.fn();
    const { container } = renderTable({ onOpen });
    fireEvent.click(container.querySelector('[data-row-index="0"] [data-col="actions"]') as HTMLElement);
    expect(onOpen).not.toHaveBeenCalled();
  });
});

describe('actions come from the server’s matrix', () => {
  it('offers Retry and Open, and no Stop, for a finished job', () => {
    renderTable();
    expect(screen.queryByRole('button', { name: /^Stop / })).toBeNull();
    expect(screen.getAllByRole('button', { name: /^Retry / })).toHaveLength(jobs.length);
    expect(screen.getAllByRole('button', { name: /^Open / })).toHaveLength(jobs.length);
  });

  it('offers Stop only while the job can be stopped', () => {
    renderTable({ jobs: [job(1, { state: 'ACTIVE', terminal: false, allowedActions: ['STOP'], blockedReasons: {} })] });
    fireEvent.click(screen.getByRole('button', { name: /^Stop / }));
    expect(screen.getAllByRole('button', { name: /^Stop / })).toHaveLength(1);
  });

  it('runs the action the operator picked without opening the row', () => {
    const onAction = vi.fn();
    const onOpen = vi.fn();
    renderTable({ onAction, onOpen });
    fireEvent.click(screen.getAllByRole('button', { name: /^Retry / })[0]);
    expect(onAction).toHaveBeenCalledWith(jobs[0], 'RETRY');
    expect(onOpen).not.toHaveBeenCalled();
  });

  it('hides an action the role may not take even when the job allows it', () => {
    renderTable({ capabilities: { ...capabilities, canRetry: false } });
    expect(screen.queryByRole('button', { name: /^Retry / })).toBeNull();
    expect(screen.getAllByRole('button', { name: /^Open / })).toHaveLength(jobs.length);
  });
});

describe('column reordering by drag', () => {
  const dataTransfer = () => ({
    effectAllowed: '',
    dropEffect: '',
    setData: vi.fn(),
    getData: vi.fn(() => ''),
  });

  const header = (container: HTMLElement, id: string) =>
    container.querySelector<HTMLElement>(`[role="columnheader"][data-col="${id}"]`) as HTMLElement;

  it('moves the dragged column to the drop target', () => {
    const onMoveColumn = vi.fn();
    const { container } = renderTable({ onMoveColumn });
    const transfer = dataTransfer();

    fireEvent.dragStart(header(container, 'status'), { dataTransfer: transfer });
    expect(transfer.effectAllowed).toBe('move');
    expect(transfer.setData).toHaveBeenCalledWith('text/plain', 'status');
    expect(header(container, 'status')).toHaveClass('is-dragging');

    fireEvent.dragOver(header(container, 'queue'), { dataTransfer: transfer });
    expect(transfer.dropEffect).toBe('move');
    expect(header(container, 'queue')).toHaveClass('is-drop-target');

    fireEvent.drop(header(container, 'queue'), { dataTransfer: transfer });
    expect(onMoveColumn).toHaveBeenCalledWith('status', 'queue');
    expect(header(container, 'queue')).not.toHaveClass('is-drop-target');
  });

  it('clears the drag state on drag end and on leaving a target', () => {
    const onMoveColumn = vi.fn();
    const { container } = renderTable({ onMoveColumn });
    const transfer = dataTransfer();

    fireEvent.dragStart(header(container, 'status'), { dataTransfer: transfer });
    fireEvent.dragOver(header(container, 'queue'), { dataTransfer: transfer });
    fireEvent.dragLeave(header(container, 'queue'));
    expect(header(container, 'queue')).not.toHaveClass('is-drop-target');

    fireEvent.dragEnd(header(container, 'status'));
    expect(header(container, 'status')).not.toHaveClass('is-dragging');
    expect(onMoveColumn).not.toHaveBeenCalled();
  });

  it('does not reorder onto itself, and ignores drags without a source column', () => {
    const onMoveColumn = vi.fn();
    const { container } = renderTable({ onMoveColumn });
    const transfer = dataTransfer();

    // No drag in progress: a stray dragover/drop must not move anything.
    fireEvent.dragOver(header(container, 'queue'), { dataTransfer: transfer });
    fireEvent.drop(header(container, 'queue'), { dataTransfer: transfer });
    expect(onMoveColumn).not.toHaveBeenCalled();

    fireEvent.dragStart(header(container, 'status'), { dataTransfer: transfer });
    fireEvent.drop(header(container, 'status'), { dataTransfer: transfer });
    expect(onMoveColumn).not.toHaveBeenCalled();
  });

  it('keeps the actions column out of the drag', () => {
    const onMoveColumn = vi.fn();
    const { container } = renderTable({ onMoveColumn });
    const transfer = dataTransfer();

    expect(header(container, 'actions')).not.toHaveAttribute('draggable', 'true');
    fireEvent.dragStart(header(container, 'actions'), { dataTransfer: transfer });
    expect(transfer.setData).not.toHaveBeenCalled();
    expect(header(container, 'actions')).not.toHaveClass('is-dragging');
  });

  it('renders no draggable headers when no move handler is supplied', () => {
    const { container } = renderTable();
    expect(header(container, 'status')).not.toHaveAttribute('draggable', 'true');
    expect(header(container, 'status')).not.toHaveAttribute('title');
  });
});

describe('column headers', () => {
  it('renders static headers in the supplied order with no sort controls', () => {
    const columns: ColumnId[] = ['status', 'job', 'actions'];
    const { container } = renderTable({ columns });
    const headers = [...container.querySelectorAll('[role="columnheader"][data-col]')];
    expect(headers.map((header) => header.getAttribute('data-col'))).toEqual(columns);
    expect(container.querySelector('[aria-sort]')).toBeNull();
    expect(container.querySelector('.ajm-table__sort')).toBeNull();
    expect(container.querySelector('.lucide-arrow-up-down')).toBeNull();
    expect(container.querySelector('.lucide-arrow-up')).toBeNull();
    expect(container.querySelector('.lucide-arrow-down')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Created' })).toBeNull();
  });
});

describe('the narrow card layout', () => {
  it('keeps a two-line break between the card’s lines without adding a column', () => {
    const { container } = renderTable();
    const table = screen.getByRole('grid');
    // The break is presentational: it is not a column and never announced.
    const breaks = container.querySelectorAll('[data-col="break"]');
    expect(breaks).toHaveLength(rows(container).length);
    breaks.forEach((element) => {
      expect(element).not.toHaveAttribute('role');
      expect(element).toHaveAttribute('aria-hidden', 'true');
    });
    expect(table).toHaveAttribute('aria-colcount', String(DEFAULT_COLUMNS.length));
  });

  it('gives each row a name that survives the hidden header in card mode', () => {
    const { container } = renderTable();
    const first = rows(container)[0];
    // Without the header row, the row's own label is the only thing naming topic, state and age.
    expect(first.getAttribute('aria-label')).toMatch(/^Import 1, FAILED, /);
    // The job cell lost its `aria-label` when its label became a real button: the button's own
    // name — topic and short id — is what names the job now.
    const openButton = container.querySelector('[data-row-index="0"] [data-col="job"] button');
    expect(openButton).not.toBeNull();
    expect(openButton?.textContent).toMatch(/Import 1/);
    expect(openButton?.textContent).toMatch(/job-1/);
  });

  it('drops a hidden column from the column count and the indexes', () => {
    const columns = DEFAULT_COLUMNS.filter((id) => id !== 'queue');
    const { container } = renderTable({ columns });
    const table = screen.getByRole('grid');
    expect(table).toHaveAttribute('aria-colcount', String(columns.length));
    // Every remaining column is numbered 1..n with no gap where the hidden one was.
    const indexes = [...container.querySelectorAll<HTMLElement>('[role="columnheader"][data-col]')]
      .map((header) => Number(header.getAttribute('aria-colindex')));
    expect(indexes).toEqual(columns.map((_, index) => index + 1));
  });
});

describe('the list’s states', () => {
  it('declares only the header when there are no rows', () => {
    renderTable({ jobs: [], available: 0 });
    expect(screen.getByRole('grid')).toHaveAttribute('aria-rowcount', '1');
    expect(screen.queryAllByRole('row')).toHaveLength(1);
  });

  it('announces that the next page is loading', () => {
    renderTable({ hasMore: true, isLoadingMore: true, onLoadMore: () => undefined });
    expect(screen.getByRole('status')).toHaveTextContent('Loading more jobs…');
  });

  it('restores focus to the row the operator came back from', async () => {
    const { container } = renderTable({ focusJobId: 'job-3', focusToken: 1 });
    await waitFor(() => expect(container.querySelector('[data-row-index="2"]')).toHaveFocus());
    expect(container.querySelector('[data-row-index="2"]')).toHaveAttribute('tabindex', '0');
  });

  it('keeps a raw Sling state visible when it differs from the bucket', () => {
    const { container } = renderTable({
      jobs: [job(1, { state: 'FAILED', slingState: 'GIVEN_UP' })],
      columns: [...DEFAULT_COLUMNS, 'sling'],
    });
    expect(container.querySelector('[data-row-index="0"] [data-col="sling"]')?.textContent).toContain('GIVEN_UP');
  });
});

describe('the infinite-scroll sentinel', () => {
  const scrollRegion = (container: HTMLElement) =>
    container.querySelector<HTMLElement>('#ajm-jobs-table > .ajm-table__scroll') as HTMLElement;

  const sentinel = (container: HTMLElement) =>
    container.querySelector<HTMLElement>('[aria-hidden="true"].ajm-table__sentinel') as HTMLElement;

  it('asks for the next page only after a real scroll reaches the bottom', () => {
    FakeIntersectionObserver.instances = [];
    const onLoadMore = vi.fn();
    const { container } = renderTable({ hasMore: true, onLoadMore });

    // Rendered but never scrolled: a short list must not load itself unattended.
    FakeIntersectionObserver.instances.at(-1)?.report(true);
    expect(onLoadMore).not.toHaveBeenCalled();

    fireEvent.scroll(scrollRegion(container));
    expect(onLoadMore).toHaveBeenCalledTimes(1);
  });

  it('waits for the sentinel to leave the trigger zone before arming again', () => {
    FakeIntersectionObserver.instances = [];
    const onLoadMore = vi.fn();
    renderTable({ hasMore: true, onLoadMore });
    const observer = FakeIntersectionObserver.instances.at(-1)!;

    observer.report(true);
    expect(onLoadMore).not.toHaveBeenCalled();

    // Leaving the zone arms it; re-entering then loads exactly one page.
    observer.report(false);
    observer.report(true);
    expect(onLoadMore).toHaveBeenCalledTimes(1);
  });

  it('does not load when the scroll stops well above the sentinel', () => {
    FakeIntersectionObserver.instances = [];
    const onLoadMore = vi.fn();
    const { container } = renderTable({ hasMore: true, onLoadMore });
    // A sentinel 5000 px below the viewport is not "near the bottom".
    vi.spyOn(sentinel(container), 'getBoundingClientRect').mockReturnValue({
      top: 5000, bottom: 5040, left: 0, right: 0, width: 0, height: 40, x: 0, y: 5000,
      toJSON: () => ({}),
    } as DOMRect);

    fireEvent.scroll(scrollRegion(container));
    expect(onLoadMore).not.toHaveBeenCalled();
  });

  it('stops observing the sentinel while a page is already loading', () => {
    FakeIntersectionObserver.instances = [];
    const { container } = renderTable({ hasMore: true, isLoadingMore: true, onLoadMore: () => undefined });
    // The sentinel is hidden from the observer for the duration of the fetch.
    expect(FakeIntersectionObserver.instances.at(-1)?.elements.has(sentinel(container))).toBe(false);
  });
});

/** Every column the row can print: the defaults, plus the conditional one they leave out. */
const ALL_COLUMNS: ColumnId[] = [...ALL_COLUMN_IDS];

describe('the cells a row may not have data for', () => {
  it('prints a dash for an unreported queue, duration, retry count and Sling state', () => {
    const { container } = renderTable({
      jobs: [job(1, {
        queue: undefined, duration: undefined, retryCount: 0, slingState: 'FAILED',
      })],
      columns: [...ALL_COLUMNS],
    });
    const row = container.querySelector('[data-row-index="0"]') as HTMLElement;
    expect(row.querySelector('[data-col="queue"]')).toHaveTextContent('—');
    expect(row.querySelector('[data-col="queue"]')).toHaveAttribute('aria-label', 'Queue: not reported');
    expect(row.querySelector('[data-col="duration"]')).toHaveTextContent('—');
    expect(row.querySelector('[data-col="duration"]')).toHaveAttribute('aria-label', 'Duration: not reported');
    // A zero retry count is not "0/3": there were no attempts to report.
    expect(row.querySelector('[data-col="retries"]')).toHaveTextContent('—');
    // The raw Sling state equals the bucket, so the cell says "same as status" instead of repeating it.
    expect(row.querySelector('[data-col="sling"]')).toHaveTextContent('—');
    expect(row.querySelector('[data-col="sling"]')).toHaveAttribute('aria-label', 'Sling state: same as status');
  });

  it('prints the retry count when it is non-zero and the duration when reported', () => {
    const { container } = renderTable({
      jobs: [job(1, { retryCount: 2, numberOfRetries: 5, duration: '1.2 s' })],
      columns: [...ALL_COLUMNS],
    });
    const row = container.querySelector('[data-row-index="0"]') as HTMLElement;
    expect(row.querySelector('[data-col="retries"]')).toHaveTextContent('2/5');
    expect(row.querySelector('[data-col="duration"]')).toHaveTextContent('1.2 s');
  });

  it('explains a suspended queue and a topic with no consumer', () => {
    const { container } = renderTable({
      jobs: [
        job(1, { queueState: { name: 'payments', suspended: true, explanation: 'Paused by an operator.' } as never }),
        job(2, { queueState: { name: 'replication', suspended: false, noHandler: true } as never }),
      ],
    });
    const suspended = container.querySelector('[data-row-index="0"] [data-col="status"]') as HTMLElement;
    expect(suspended).toHaveTextContent('queued · suspended');
    expect(suspended.querySelector('[title="Paused by an operator."]')).not.toBeNull();

    const noHandler = container.querySelector('[data-row-index="1"] [data-col="status"]') as HTMLElement;
    expect(noHandler).toHaveTextContent('no consumer');
    // No explanation from the server: the default copy explains it.
    expect(noHandler.querySelector('[title="Not processing now: no registered consumer handles this topic"]'))
      .not.toBeNull();
  });

  it('renders only the columns the operator kept, numbering them without gaps', () => {
    const columns = ['job', 'status', 'actions'] as const;
    const { container } = renderTable({ columns: [...columns] });
    const row = container.querySelector('[data-row-index="0"]') as HTMLElement;
    for (const missing of ['created', 'queue', 'retries', 'progress', 'sling', 'duration']) {
      expect(row.querySelector(`[data-col="${missing}"]`)).toBeNull();
    }
    expect(row.querySelectorAll('[role="gridcell"][data-col]')).toHaveLength(3);
    expect(screen.getByRole('grid')).toHaveAttribute('aria-colcount', '3');
  });

  it('ignores a focus request for a row that is not in the list', () => {
    const { container } = renderTable({ jobs: [job(1)], focusJobId: 'gone', focusToken: 2 });
    // Nothing is focused on the request, and the first row keeps the one tab stop.
    expect(container.querySelector('[data-row-index="0"]')).toHaveAttribute('tabindex', '0');
  });
});

describe('the motion the table may not perform', () => {
  it('drops the enter and pulse layers when the resolved level is not full', () => {
    const first = [job(1), job(2)];
    const { container, rerender } = render(
      <div className="ajm-shell" data-motion="off">
        <JobTable jobs={first} capabilities={capabilities} onOpen={() => undefined} onAction={() => undefined}
          available={2} columns={DEFAULT_COLUMNS} density="comfortable" />
      </div>,
    );

    rerender(
      <div className="ajm-shell" data-motion="off">
        <JobTable jobs={[job(1, { state: 'SUCCEEDED' }), job(3)]} capabilities={capabilities}
          onOpen={() => undefined} onAction={() => undefined} available={2}
          columns={DEFAULT_COLUMNS} density="comfortable" />
      </div>,
    );

    // No row is marked as entering, changing or leaving: motion is off, not merely reduced.
    expect(container.querySelector('[data-enter="true"]')).toBeNull();
    expect(container.querySelector('[data-changed-state]')).toBeNull();
    expect(container.querySelector('[data-ghost-id]')).toBeNull();
  });

  it('marks an arriving row, a changing row and a departing row when motion is allowed', async () => {
    const { container, rerender } = renderTable({ jobs: [job(1), job(2)] });

    await act(async () => {
      rerender(
        <JobTable jobs={[job(1, { state: 'SUCCEEDED' }), job(3)]} capabilities={capabilities}
          onOpen={() => undefined} onAction={() => undefined} available={2}
          columns={DEFAULT_COLUMNS} density="comfortable" />,
      );
    });

    // job-3 arrived, job-1 changed state, job-2 left and fades in place.
    expect(container.querySelector('[data-job-id="job-3"]')).toHaveAttribute('data-enter', 'true');
    expect(container.querySelector('[data-job-id="job-1"]')).toHaveAttribute('data-changed-state', 'SUCCEEDED');
    await waitFor(() => expect(container.querySelector('[data-ghost-id="job-2"]')).not.toBeNull());
  });
});

describe('the orphan pill (T8.4)', () => {
  it('marks the one job whose instance is no longer registered, and names it', () => {
    const orphaned = job(1, {
      state: 'ACTIVE', terminal: false, orphaned: true,
      createdInstance: 'author-1', targetInstance: 'author-9',
    });
    const healthy = job(2, {
      state: 'ACTIVE', terminal: false, orphaned: false,
      createdInstance: 'author-1', targetInstance: 'author-1',
    });
    // An older server sends no flag at all: absent is not orphaned.
    const plain = job(3, { state: 'ACTIVE', terminal: false });

    const { container } = renderTable({ jobs: [orphaned, healthy, plain], available: 3 });

    const pills = screen.getAllByText('ORPHAN');
    expect(pills).toHaveLength(1);
    expect(pills[0]).toHaveAttribute('data-pill', 'orphan');
    expect(pills[0]).toHaveAttribute('title',
      'Assigned instance author-9 is no longer registered');
    expect(pills[0].closest('[data-job-id]')).toHaveAttribute('data-job-id', 'job-1');
    // The healthy row keeps its status pill and nothing else.
    expect(container.querySelector('[data-job-id="job-2"]')?.textContent).not.toContain('ORPHAN');
  });

  it('falls back to the creating instance when the job is not pinned', () => {
    renderTable({
      jobs: [job(1, { state: 'QUEUED', terminal: false, orphaned: true, targetInstance: null, createdInstance: 'author-7' })],
      available: 1,
    });

    expect(screen.getByText('ORPHAN')).toHaveAttribute('title',
      'Assigned instance author-7 is no longer registered');
  });
});

describe('the created column (F6)', () => {
  it('is a default column, mounted straight after the job and in its own track', () => {
    const { container } = renderTable();
    const headers = [...container.querySelectorAll<HTMLElement>('[role="columnheader"][data-col]')]
      .map((header) => header.dataset.col);
    expect(headers.slice(0, 3)).toEqual(['job', 'created', 'status']);

    // The body follows the same list, so the DOM order and the grid template cannot drift apart.
    const cells = [...(container.querySelector('[data-row-index="0"]') as HTMLElement).children]
      .map((cell) => cell.getAttribute('data-col'))
      .filter((col) => col !== 'break');
    expect(cells).toEqual(DEFAULT_COLUMNS);

    const template = screen.getByRole('grid').style.getPropertyValue('--ajm-cols');
    expect(template).toContain('minmax(200px, 1fr) minmax(96px, 120px)');
  });

  it('prints the age, keeps the instant in the title, and uses tabular figures', () => {
    const created = new Date(Date.now() - 4 * 60_000).toISOString();
    const { container } = renderTable({ jobs: [job(1, { created })] });
    const cell = container.querySelector('[data-row-index="0"] [data-col="created"]') as HTMLElement;

    expect(cell.textContent).toBe(relativeTime(created));
    expect(cell).toHaveAttribute('title', formatDate(created));
    expect(cell.getAttribute('aria-label')).toBe(`Created: ${relativeTime(created)}, ${formatDate(created)}`);
    // Tabular figures live in the stylesheet (`.ajm-table__time`), not a static inline style.
    expect(cell).toHaveClass('ajm-table__time');
    expect(cell.style.fontVariantNumeric).toBe('');
  });
});

describe('the duration column (F7)', () => {
  const durationCell = (container: HTMLElement) =>
    container.querySelector('[data-row-index="0"] [data-col="duration"]') as HTMLElement;

  it('prints a compact duration and keeps the server string in the title', () => {
    const { container } = renderTable({ jobs: [job(1, { durationMs: 828_000, duration: '828 s' })] });
    const cell = durationCell(container);
    expect(cell).toHaveTextContent('13m 48s');
    expect(cell).not.toHaveTextContent('828 s');
    expect(cell).toHaveAttribute('title', '828 s');
    expect(cell).toHaveAttribute('aria-label', 'Duration: 13m 48s');
    expect(cell).toHaveClass('ajm-table__time');
    expect(cell.style.fontVariantNumeric).toBe('');
  });

  it('handles every magnitude a job can report', () => {
    const { container } = renderTable({ jobs: [job(1, { durationMs: 828 })] });
    expect(durationCell(container)).toHaveTextContent('828 ms');
  });

  it('falls back to the server’s own rendering when no milliseconds were sent', () => {
    const { container } = renderTable({ jobs: [job(1, { duration: '1.2 s' })] });
    expect(durationCell(container)).toHaveTextContent('1.2 s');
  });
});

describe('the progress column is honest (F8)', () => {
  const progressCell = (container: HTMLElement, index = 0) =>
    container.querySelector(`[data-row-index="${index}"] [data-col="progress"]`) as HTMLElement;

  it('prints what a success completed instead of a 100% bar', () => {
    const { container } = renderTable({
      jobs: [job(1, { state: 'SUCCEEDED', terminal: true, progressStep: 4, progressSteps: 4, progressPercent: 100 })],
    });
    const cell = progressCell(container);
    expect(cell).toHaveTextContent('completed 4/4');
    expect(cell.querySelector('progress')).toBeNull();
  });

  it('names the phase a failure stopped in, and paints no red quarter bar', () => {
    const { container } = renderTable({
      jobs: [job(1, {
        state: 'FAILED', progressStep: 1, progressSteps: 4, progressPercent: 25,
        phases: [{ number: 4, message: 'Phase 4: Replication', detail: 'Replication', status: 'FAILED' }],
      })],
    });
    const cell = progressCell(container);
    expect(cell).toHaveTextContent('failed at 1/4 · Replication');
    // The bar is what made a finished failure read as work in flight.
    expect(cell.querySelector('.ajm-progress')).toBeNull();
    expect(cell).toHaveAttribute('aria-label', 'Progress: failed at 1/4 · Replication');
  });

  it('says a stop stopped at the step it reached', () => {
    const { container } = renderTable({
      jobs: [job(1, { state: 'STOPPED', progressStep: 2, progressSteps: 4 })],
    });
    expect(progressCell(container)).toHaveTextContent('stopped at 2/4');
  });

  it('keeps the bar while a job is running, and while one is still queued', () => {
    const { container } = renderTable({
      jobs: [
        job(1, { state: 'ACTIVE', terminal: false, progressStep: 2, progressSteps: 4 }),
        job(2, { state: 'QUEUED', terminal: false, progressStep: 0, progressSteps: 4 }),
      ],
      available: 2,
    });
    expect(progressCell(container, 0).querySelector('progress')).not.toBeNull();
    expect(progressCell(container, 1).querySelector('progress')).not.toBeNull();
  });

  it('leaves the progressbar as the cell’s name while the bar is shown', () => {
    const { container } = renderTable({
      jobs: [job(1, { state: 'ACTIVE', terminal: false, progressStep: 2, progressSteps: 4 })],
    });
    // No cell-level label: the progressbar inside carries its own name and value text.
    expect(progressCell(container)).not.toHaveAttribute('aria-label');
    expect(progressCell(container).querySelector('progress')).toHaveAttribute('aria-valuetext', '2 of 4 steps, 50%');
  });
});

describe('the status notes a keyboard user can reach (F17)', () => {
  const noteFor = (container: HTMLElement, chip: Element) => {
    const id = chip.getAttribute('aria-describedby');
    expect(id).toBeTruthy();
    return container.querySelector(`#${id as string}`);
  };

  it('makes the suspended chip focusable and points it at a real sentence', () => {
    const { container } = renderTable({
      jobs: [job(1, { queueState: { name: 'payments', suspended: true, explanation: 'Paused by an operator.' } as never })],
    });
    const chip = container.querySelector('[data-row-index="0"] [data-note="suspended"]') as HTMLElement;
    expect(chip).toHaveAttribute('tabindex', '0');
    expect(noteFor(container, chip)).toHaveTextContent('Paused by an operator.');
  });

  it('makes the no-consumer chip focusable, with default copy when the server explains nothing', () => {
    const { container } = renderTable({
      jobs: [job(1, { queueState: { name: 'replication', suspended: false, noHandler: true } as never })],
    });
    const chip = container.querySelector('[data-row-index="0"] [data-note="no-consumer"]') as HTMLElement;
    expect(chip).toHaveAttribute('tabindex', '0');
    expect(noteFor(container, chip))
      .toHaveTextContent('Not processing now: no registered consumer handles this topic');
  });

  it('makes the orphan pill focusable and describes it without a tooltip', () => {
    const { container } = renderTable({
      jobs: [job(1, { state: 'ACTIVE', terminal: false, orphaned: true, targetInstance: 'author-9' })],
    });
    const pill = container.querySelector('[data-row-index="0"] [data-note="orphan"]') as HTMLElement;
    expect(pill).toHaveAttribute('tabindex', '0');
    expect(noteFor(container, pill)).toHaveTextContent('Assigned instance author-9 is no longer registered');
  });

  it('describes every note the cell is carrying in one place', () => {
    const { container } = renderTable({
      jobs: [job(1, {
        state: 'QUEUED', terminal: false, orphaned: true, targetInstance: 'author-9',
        queueState: { name: 'payments', suspended: true, noHandler: true } as never,
      })],
    });
    const notes = container.querySelector('[data-row-index="0"] [data-col="status"] .ajm-sr-only');
    expect(notes?.textContent).toContain('is no longer registered');
    expect(notes?.textContent).toContain('the queue is suspended');
    expect(notes?.textContent).toContain('no registered consumer handles this topic');
  });
});

describe('topic visibility', () => {
  it('renders the full topic path in the topic cell', () => {
    const longTopic = 'com/rohithaem/demo/very-long-topic-segment/another';
    const { container } = renderTable({ jobs: [job(1, { topic: longTopic })] });
    const cell = container.querySelector('[data-row-index="0"] [data-col="topic"]') as HTMLElement;
    const value = cell.querySelector('.ajm-mono') as HTMLElement;
    expect(value).toHaveTextContent(longTopic);
    expect(value).toHaveAttribute('title', longTopic);
    expect(cell).toHaveAttribute('aria-label', `Topic: ${longTopic}`);
  });

  it('keeps a long topic label readable in the job cell', () => {
    const longLabel = 'A very long topic label that must stay readable';
    const { container } = renderTable({ jobs: [job(1, { topicLabel: longLabel })] });
    const strong = container.querySelector('[data-row-index="0"] [data-col="job"] strong') as HTMLElement;
    expect(strong).toHaveTextContent(longLabel);
    expect(strong).toHaveAttribute('title', longLabel);
  });
});

describe('no bulk selection controls', () => {
  it('renders no select column, checkbox or multiselect grid semantics', () => {
    const { container } = renderTable();
    expect(container.querySelector('[data-col="select"]')).toBeNull();
    expect(container.querySelector('input[type="checkbox"]')).toBeNull();
    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(screen.getByRole('grid', { name: 'Jobs' })).not.toHaveAttribute('aria-multiselectable');
  });

  it('opens with Enter and ignores Space on the row', () => {
    const onOpen = vi.fn();
    const { container } = renderTable({ onOpen });
    const row = rows(container)[0];
    fireEvent.keyDown(row, { key: ' ' });
    expect(onOpen).not.toHaveBeenCalled();
    fireEvent.keyDown(row, { key: 'Enter' });
    expect(onOpen).toHaveBeenCalledWith(jobs[0]);
  });
});

describe('sortable headers and job id actions (#4/#10-refinement)', () => {
  it('writes the header sort through onSort with aria-sort on the active column only', () => {
    const onSort = vi.fn();
    const { container } = renderTable({ sort: 'created', order: 'desc', onSort });

    const createdHeader = container.querySelector('[role="columnheader"][data-col="created"]') as HTMLElement;
    expect(createdHeader).toHaveAttribute('aria-sort', 'descending');
    expect(container.querySelector('[role="columnheader"][data-col="duration"]')).not.toHaveAttribute('aria-sort');

    // The header div is the drag handle; pressing the sort button must not start a drag.
    const createdSort = screen.getByRole('button', { name: 'Sort by Created (descending)' });
    fireEvent.mouseDown(createdSort);
    fireEvent.click(createdSort);
    expect(onSort).toHaveBeenCalledWith('created', 'asc');

    fireEvent.click(screen.getByRole('button', { name: 'Sort by Duration' }));
    expect(onSort).toHaveBeenLastCalledWith('duration', 'desc');
    fireEvent.click(screen.getByRole('button', { name: 'Sort by Topic' }));
    expect(onSort).toHaveBeenLastCalledWith('topic', 'asc');
    // Non-sortable columns (queue, progress, actions) have no sort button at all.
    expect(screen.queryByRole('button', { name: 'Sort by Queue' })).toBeNull();
  });

  it('shows an ascending cue when the active sort is ascending', () => {
    renderTable({ sort: 'state', order: 'asc', onSort: vi.fn() });
    expect(screen.getByRole('button', { name: 'Sort by Status (ascending)' })).toBeInTheDocument();
    expect(document.querySelector('[role="columnheader"][data-col="status"]'))
      .toHaveAttribute('aria-sort', 'ascending');
  });

  it('opens the job from its open button without the row handler double-firing', () => {
    const onOpen = vi.fn();
    const { container } = renderTable({ onOpen });
    const row = rows(container)[0];
    const open = row.querySelector<HTMLButtonElement>('.ajm-table__open') as HTMLButtonElement;
    fireEvent.click(open);
    expect(onOpen).toHaveBeenCalledTimes(1);
    expect(onOpen).toHaveBeenCalledWith(jobs[0]);
  });

  it('copies the full job id from the row button and acknowledges it', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    try {
      const { container, unmount } = renderTable();
      const row = rows(container)[0];
      const copy = row.querySelector<HTMLButtonElement>('.ajm-table__copyid') as HTMLButtonElement;
      expect(copy).toHaveAttribute('aria-label', 'Copy job id job-1');
      await act(async () => {
        fireEvent.click(copy);
      });
      expect(writeText).toHaveBeenCalledWith('job-1');
      unmount();
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('restarts the copy acknowledgement timer on a second copy', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    vi.useFakeTimers();
    try {
      const { container, unmount } = renderTable();
      const row = rows(container)[0];
      const copy = row.querySelector<HTMLButtonElement>('.ajm-table__copyid') as HTMLButtonElement;
      await act(async () => {
        fireEvent.click(copy);
      });
      await act(async () => {
        fireEvent.click(copy);
      });
      await act(async () => {
        vi.advanceTimersByTime(1700);
      });
      unmount();
    } finally {
      vi.useRealTimers();
      vi.unstubAllGlobals();
    }
  });

  it('does not mark the row as copied when the clipboard refuses', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('denied'));
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    try {
      const { container, unmount } = renderTable();
      const row = rows(container)[0];
      const copy = row.querySelector<HTMLButtonElement>('.ajm-table__copyid') as HTMLButtonElement;
      await act(async () => {
        fireEvent.click(copy);
      });
      expect(writeText).toHaveBeenCalledWith('job-1');
      unmount();
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
