import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import type { Capabilities, Summary, Topic } from '../api/types';
import { FiltersBar } from '../components/Filters';
import { defaultFilters, filtersToQuery, type Filters } from '../lib/urlState';

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, readOnlyMode: false, writable: true,
};

const topics: Topic[] = [
  { topic: 'com/acme/payments/import', label: 'Payments Import' },
  { topic: 'com/acme/catalog/sync', label: 'Catalog Sync' },
  { topic: 'org/apache/sling/event', label: 'Platform Notification' },
];

/** A controlled host: the bar is stateless, so a change has to be echoed back for the next click. */
function Harness({
  initial = defaultFilters,
  caps = capabilities,
  counts,
}: {
  initial?: Filters;
  caps?: Capabilities;
  counts?: Summary;
}) {
  const [filters, setFilters] = useState<Filters>(initial);
  return (
    <>
      <FiltersBar
        filters={filters}
        onChange={setFilters}
        topics={topics}
        capabilities={caps}
        counts={counts}
      />
      <output data-testid="state">{filtersToQuery(filters)}</output>
    </>
  );
}

const state = () => screen.getByTestId('state').textContent ?? '';

describe('the status chips', () => {
  it('reports which states are filtered through aria-pressed', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    const group = screen.getByRole('group', { name: 'Status' });
    expect(within(group).getByRole('button', { name: /^Failed\b/ })).toHaveAttribute('aria-pressed', 'true');
    expect(within(group).getByRole('button', { name: /^Active\b/ })).toHaveAttribute('aria-pressed', 'false');
  });

  it('adds a state without disturbing the ones already chosen', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    fireEvent.click(screen.getByRole('button', { name: /^Stopped\b/ }));
    const query = new URLSearchParams(state());
    expect(query.getAll('state')).toEqual(['FAILED', 'STOPPED']);
  });

  it('removes only the chip that was clicked', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED', 'ACTIVE', 'QUEUED'] }} />);
    fireEvent.click(screen.getByRole('button', { name: /^Active\b/ }));
    const query = new URLSearchParams(state());
    expect(query.getAll('state')).toEqual(['FAILED', 'QUEUED']);
  });

  it('tracks raw Sling states in rawStates and renders persisted ones as pressed', () => {
    render(<Harness initial={{ ...defaultFilters, rawStates: ['DROPPED'] }} />);
    expect(screen.getByRole('button', { name: 'Filter by the raw Sling state Dropped' }))
      .toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: /All states/ })).toHaveAttribute('aria-pressed',
      'false');
    expect(screen.getByText(/state filter/)).toHaveTextContent('1 state filter applied');

    fireEvent.click(screen.getByRole('button', { name: 'Filter by the raw Sling state Given up' }));
    expect(new URLSearchParams(state()).getAll('raw')).toEqual(['DROPPED', 'GIVEN_UP']);
    expect(new URLSearchParams(state()).getAll('state')).toEqual([]);
  });

  it('clears persisted rawStates from All states', () => {
    render(<Harness initial={{ ...defaultFilters, rawStates: ['GIVEN_UP'] }} />);
    fireEvent.click(screen.getByRole('button', { name: /All states/ }));
    expect(new URLSearchParams(state()).getAll('raw')).toEqual([]);
    expect(screen.getByRole('button', { name: /All states/ })).toHaveAttribute('aria-pressed',
      'true');
  });

  it('shows each state count on its chip and describes it accessibly', () => {
    render(
      <Harness
        counts={{ total: 9, active: 2, queued: 3, succeeded: 1, failed: 2, stopped: 1 }}
      />,
    );

    const failed = screen.getByRole('button', { name: /^Failed\b/ });
    expect(failed).toHaveTextContent('2');
    expect(failed).toHaveAccessibleName('Failed 2, in this window');
    const succeeded = screen.getByRole('button', { name: /^Succeeded\b/ });
    expect(succeeded).toHaveTextContent('1');
    expect(succeeded).toHaveAccessibleName('Succeeded 1, in this window');
  });

  it('marks the row as the status control with a visible legend, not an aria-only name', () => {
    render(<Harness />);
    const group = screen.getByRole('group', { name: 'Status' });
    expect(within(group).getByText('Status')).toBeInTheDocument();
    // Every chip is a toggle, so every chip reports its own pressed state.
    for (const chip of within(group).getAllByRole('button')) {
      expect(chip).toHaveAttribute('aria-pressed');
    }
  });

  it('labels All as the clear rather than leaving a bare “All”', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    const all = screen.getByRole('button', { name: /All states/ });
    expect(all).toHaveTextContent('All');
    expect(all).toHaveAttribute('aria-pressed', 'false');
  });

  it('clears the state set from All and leaves every other filter alone', () => {
    render(<Harness initial={{
      ...defaultFilters,
      states: ['FAILED', 'GIVEN_UP'],
      topics: ['com/acme/payments/import'],
      q: 'import',
      range: '7d',
    }} />);
    fireEvent.click(screen.getByRole('button', { name: /All states/ }));

    const query = new URLSearchParams(state());
    expect(query.getAll('state')).toEqual([]);
    // All is the clear for the state set only: the other filters stay where the operator put them.
    expect(query.getAll('topic')).toEqual(['com/acme/payments/import']);
    expect(query.get('q')).toBe('import');
    expect(query.get('range')).toBe('7d');
  });

  it('anchors the search icon in the same control wrapper as the input', () => {
    render(<Harness />);
    const input = screen.getByPlaceholderText(/Search id, topic, queue or result/);
    const control = input.closest('.ajm-field__control');
    expect(control).not.toBeNull();
    expect(control?.querySelector('svg.ajm-field__icon')).not.toBeNull();
    // The label names the input by id; the Clear button is not wrapped by it.
    expect(screen.getByLabelText('Search')).toBe(input);
    expect(input.closest('label')).toBeNull();
  });

  it('puts the raw Sling states under the Failed family instead of beside Active and Queued', () => {
    render(<Harness />);
    const status = screen.getByRole('group', { name: 'Status' });
    const family = within(status).getByRole('group', { name: 'Failed family' });

    expect(within(family).getByText('Failed family')).toBeInTheDocument();
    expect(within(family).getAllByRole('button').map((chip) => chip.getAttribute('aria-label')))
      .toEqual(['Filter by the raw Sling state Given up', 'Filter by the raw Sling state Dropped']);
    // The buckets themselves are not inside the family.
    expect(within(family).queryByRole('button', { name: /^Failed\b/ })).toBeNull();
  });

  it('does not render the raw-state hint text', () => {
    render(<Harness />);
    const status = screen.getByRole('group', { name: 'Status' });
    expect(screen.queryByText(/narrow the Failed bucket by raw Sling state/)).toBeNull();

    for (const name of ['Filter by the raw Sling state Given up', 'Filter by the raw Sling state Dropped']) {
      const chip = within(status).getByRole('button', { name });
      expect(chip).not.toHaveAttribute('aria-describedby');
      expect(chip).not.toHaveAttribute('title');
    }
  });
});

describe('the filter summary', () => {
  it('counts the states being filtered, in the singular when there is one', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    // The matching total is printed by the list heading and the table footer; the bar only adds
    // what neither of them shows.
    expect(screen.getByText(/state filter/)).toHaveTextContent('1 state filter applied');
    expect(screen.queryByText(/Showing/)).toBeNull();
  });

  it('pluralises the state count and never prints a bare zero', () => {
    const { container } = render(<Harness initial={{ ...defaultFilters, states: ['FAILED', 'ACTIVE'] }} />);
    expect(screen.getByText(/state filters/)).toHaveTextContent('2 state filters applied');
    expect(container.textContent).not.toContain('0 state filters');
  });

  it('keeps Reset filters visible but inert until something is off its default', () => {
    const { unmount } = render(<Harness />);
    expect(screen.getByRole('button', { name: 'Reset filters' })).toBeDisabled();
    unmount();

    render(<Harness initial={{ ...defaultFilters, range: '7d' }} />);
    expect(screen.getByRole('button', { name: 'Reset filters' })).toBeEnabled();
  });

  it('enables Reset filters for a sort-only change too', () => {
    const { unmount } = render(<Harness initial={{ ...defaultFilters, sort: 'created', order: 'desc' }} />);
    expect(screen.getByRole('button', { name: 'Reset filters' })).toBeEnabled();
    unmount();

    render(<Harness initial={{ ...defaultFilters, order: 'desc' }} />);
    expect(screen.getByRole('button', { name: 'Reset filters' })).toBeEnabled();
  });

  it('puts every filter back to its default in one move', () => {
    render(<Harness initial={{
      ...defaultFilters, states: ['FAILED'], topics: ['com/acme/payments/import'], q: 'import', range: '7d',
    }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Reset filters' }));
    expect(state()).toBe(filtersToQuery(defaultFilters));
  });

  it('says a frozen console is read-only rather than blaming the role', () => {
    render(<Harness caps={{ ...capabilities, writable: false, readOnlyMode: true }} />);
    expect(screen.getByText('Writes are off (read-only mode)')).toBeInTheDocument();
    expect(screen.queryByText('Your role is read-only')).toBeNull();
  });

  it('names an insufficient role when the console is writable', () => {
    render(<Harness caps={{ ...capabilities, canStop: false, canRetry: false }} />);
    expect(screen.getByText('Your role is read-only')).toBeInTheDocument();
  });

  it('prints no notice when the operator may write', () => {
    render(<Harness />);
    expect(screen.queryByText(/read-only/)).toBeNull();
  });
});

describe('scope, search, window and sort', () => {
  it('drops the topics of the old scope when the scope changes', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    fireEvent.change(screen.getByLabelText(/Scope/), { target: { value: 'ootb' } });

    const query = new URLSearchParams(state());
    expect(query.get('scope')).toBe('ootb');
    expect(query.get('vendor')).toBeNull();
    // A topic from another scope would filter the new list down to nothing.
    expect(query.getAll('topic')).toEqual([]);
  });

  it('writes the search box into `q` after the debounce, and clears it at once', async () => {
    render(<Harness />);
    fireEvent.change(screen.getByPlaceholderText(/Search id, topic/), { target: { value: 'import' } });
    // The input is debounced: no request per keystroke.
    expect(new URLSearchParams(state()).get('q')).toBeNull();
    await waitFor(() => expect(new URLSearchParams(state()).get('q')).toBe('import'));

    fireEvent.click(screen.getByRole('button', { name: 'Clear search' }));
    expect(new URLSearchParams(state()).get('q')).toBeNull();
    // The control disappears once there is nothing to clear.
    expect(screen.queryByRole('button', { name: 'Clear search' })).toBeNull();
  });

  it('cancels a pending search debounce when an external filter/view is applied', () => {
    vi.useFakeTimers();
    try {
      const onChange = vi.fn();
      const { rerender } = render(
        <FiltersBar
          filters={defaultFilters}
          onChange={onChange}
          topics={topics}
          capabilities={capabilities}
        />,
      );
      fireEvent.change(screen.getByPlaceholderText(/Search id, topic/), { target: { value: 'invoice' } });
      // A view with a different scope/state lands before the 300 ms debounce fires.
      const view = { ...defaultFilters, scope: 'all' as const, states: ['FAILED' as const] };
      rerender(
        <FiltersBar
          filters={view}
          onChange={onChange}
          topics={topics}
          capabilities={capabilities}
        />,
      );
      vi.advanceTimersByTime(400);
      expect(onChange).not.toHaveBeenCalled();
      expect(screen.getByPlaceholderText(/Search id, topic/)).toHaveValue('');
    } finally {
      vi.useRealTimers();
    }
  });

  it('reads the window and the sort as one value each', () => {
    render(<Harness />);
    fireEvent.change(screen.getByLabelText('Window'), { target: { value: '7d' } });
    expect(new URLSearchParams(state()).get('range')).toBe('7d');
    expect(screen.getByLabelText('Sort')).toHaveValue('state:asc');

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'created:desc' } });
    let query = new URLSearchParams(state());
    expect(query.get('sort')).toBe('created');
    expect(query.get('order')).toBe('desc');

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'started:desc' } });
    query = new URLSearchParams(state());
    expect(query.get('sort')).toBe('started');
    expect(query.get('order')).toBe('desc');
    expect(screen.getByLabelText('Sort')).toHaveValue('started:desc');
    expect(screen.getByRole('option', { name: 'Recently started' })).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'finished:desc' } });
    query = new URLSearchParams(state());
    expect(query.get('sort')).toBe('finished');
    expect(query.get('order')).toBe('desc');
    expect(screen.getByLabelText('Sort')).toHaveValue('finished:desc');
    expect(screen.getByRole('option', { name: 'Recently finished' })).toBeInTheDocument();

    // Choosing the default Status order again drops the parameters rather than writing them.
    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'state:asc' } });
    query = new URLSearchParams(state());
    expect(query.get('sort')).toBeNull();
    expect(query.get('order')).toBeNull();
    // The sort option speaks the same Status vocabulary as the column and chip legend.
    expect(screen.getByRole('option', { name: 'Status' })).toBeInTheDocument();
  });
});

describe('the topic picker', () => {
  const open = () => fireEvent.click(screen.getByRole('button', { name: /Topics/ }));

  it('reports whether it is open and lists the topics as a multi-select listbox', () => {
    render(<Harness />);
    const trigger = screen.getByRole('button', { name: /Topics/ });
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(trigger).toHaveAttribute('aria-haspopup', 'dialog');
    open();
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('dialog', { name: 'Topics' })).toBeInTheDocument();
    expect(screen.getByRole('listbox')).toHaveAttribute('aria-multiselectable', 'true');
    expect(within(screen.getByRole('listbox')).getAllByRole('option')).toHaveLength(topics.length);
  });

  it('shows the selection and full topic path, then a count once more than one is chosen', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    const trigger = screen.getByRole('button', { name: /Topics/ });
    expect(trigger).toHaveTextContent('Payments Import');
    expect(trigger).toHaveTextContent('com/acme/payments/import');
    expect(trigger).toHaveAttribute('title', 'com/acme/payments/import');

    open();
    fireEvent.click(screen.getByRole('option', { name: /Catalog Sync/ }));
    expect(screen.getByRole('button', { name: /Topics/ })).toHaveTextContent('2 selected');
  });

  it('narrows the list as the operator types, and says when nothing matches', () => {
    render(<Harness />);
    open();
    // The search field and "All topics" are siblings of the listbox now: only options are its
    // children, which is what axe's aria-required-children rule asks for.
    const popover = document.querySelector('.ajm-popover') as HTMLElement;
    const search = screen.getByPlaceholderText('Filter topics…');
    expect(search).toHaveFocus();

    fireEvent.change(search, { target: { value: 'catalog' } });
    expect(within(popover).getAllByRole('option')).toHaveLength(1);

    fireEvent.change(search, { target: { value: 'nothing here' } });
    expect(within(popover).queryAllByRole('option')).toHaveLength(0);
    // The empty-state copy is outside the listbox, not an invalid non-option child of it.
    const empty = screen.getByText('No topics match.');
    expect(empty).toBeInTheDocument();
    expect(empty.closest('[role="listbox"]')).toBeNull();
  });

  it('moves from the search field to the last option with ArrowUp', () => {
    render(<Harness />);
    open();
    const search = screen.getByPlaceholderText('Filter topics…');
    fireEvent.keyDown(search, { key: 'ArrowUp' });
    expect(within(screen.getByRole('listbox')).getAllByRole('option').at(-1)).toHaveFocus();
  });

  it('moves between options with Arrow keys, Home and End', () => {
    render(<Harness />);
    open();
    const listbox = screen.getByRole('listbox');
    const options = () => within(listbox).getAllByRole('option');
    const search = screen.getByPlaceholderText('Filter topics…');

    fireEvent.keyDown(search, { key: 'ArrowDown' });
    expect(options()[0]).toHaveFocus();
    fireEvent.keyDown(options()[0], { key: 'ArrowDown' });
    expect(options()[1]).toHaveFocus();
    fireEvent.keyDown(options()[1], { key: 'End' });
    expect(options().at(-1)).toHaveFocus();
    fireEvent.keyDown(options().at(-1)!, { key: 'ArrowUp' });
    expect(options()[1]).toHaveFocus();
    fireEvent.keyDown(options()[1], { key: 'Home' });
    expect(options()[0]).toHaveFocus();
    fireEvent.keyDown(options()[0], { key: 'ArrowUp' });
    expect(options().at(-1)).toHaveFocus();
  });

  it('toggles a topic off again and clears them all with “All topics”', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    open();
    fireEvent.click(screen.getByRole('option', { name: /Payments Import/ }));
    expect(new URLSearchParams(state()).getAll('topic')).toEqual([]);

    fireEvent.click(screen.getByRole('option', { name: /Catalog Sync/ }));
    expect(new URLSearchParams(state()).getAll('topic')).toEqual(['com/acme/catalog/sync']);

    const allTopics = screen.getByRole('button', { name: 'All topics' });
    expect(allTopics.querySelector(':scope > .ajm-checkbox')).not.toBeNull();
    expect(allTopics.querySelector(':scope > .ajm-popover__option-label')).toHaveTextContent('All topics');
    fireEvent.click(allTopics);
    expect(new URLSearchParams(state()).getAll('topic')).toEqual([]);
  });

  it('closes on Escape and on a click elsewhere in the page', () => {
    render(<Harness />);
    open();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('listbox')).toBeNull();

    open();
    fireEvent.mouseDown(document.body);
    expect(screen.queryByRole('listbox')).toBeNull();
  });
});
