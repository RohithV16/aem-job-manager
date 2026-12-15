import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import type { Capabilities, Topic, Vendor } from '../api/types';
import { FiltersBar } from '../components/Filters';
import { defaultFilters, filtersToQuery, type Filters } from '../lib/urlState';

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

const topics: Topic[] = [
  { topic: 'com/acme/payments/import', label: 'Payments Import', vendorId: 'acme' },
  { topic: 'com/acme/catalog/sync', label: 'Catalog Sync', vendorId: 'acme' },
  { topic: 'org/apache/sling/event', label: 'Platform Notification' },
];

const vendors: Vendor[] = [
  { id: 'acme', name: 'Acme Payments', slaMinutes: 60, topicPatterns: ['com/acme/*'] },
];

/** A controlled host: the bar is stateless, so a change has to be echoed back for the next click. */
function Harness({
  initial = defaultFilters,
  caps = capabilities,
}: {
  initial?: Filters;
  caps?: Capabilities;
}) {
  const [filters, setFilters] = useState<Filters>(initial);
  return (
    <>
      <FiltersBar
        filters={filters}
        onChange={setFilters}
        topics={topics}
        vendors={vendors}
        capabilities={caps}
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
    expect(within(group).getByRole('button', { name: 'Failed' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(group).getByRole('button', { name: 'Active' })).toHaveAttribute('aria-pressed', 'false');
  });

  it('adds a state without disturbing the ones already chosen', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Stopped' }));
    const query = new URLSearchParams(state());
    expect(query.getAll('state')).toEqual(['FAILED', 'STOPPED']);
  });

  it('removes only the chip that was clicked', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED', 'ACTIVE', 'QUEUED'] }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Active' }));
    const query = new URLSearchParams(state());
    expect(query.getAll('state')).toEqual(['FAILED', 'QUEUED']);
  });

  it('sends a raw Sling state through the same list as the buckets', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Filter by the raw Sling state Given up' }));
    expect(new URLSearchParams(state()).getAll('state')).toEqual(['FAILED', 'GIVEN_UP']);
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

  it('puts the raw Sling states under the Failed family instead of beside Active and Queued', () => {
    render(<Harness />);
    const status = screen.getByRole('group', { name: 'Status' });
    const family = within(status).getByRole('group', { name: 'Failed family' });

    expect(within(family).getByText('Failed family')).toBeInTheDocument();
    expect(within(family).getAllByRole('button').map((chip) => chip.getAttribute('aria-label')))
      .toEqual(['Filter by the raw Sling state Given up', 'Filter by the raw Sling state Dropped']);
    // The buckets themselves are not inside the family.
    expect(within(family).queryByRole('button', { name: 'Failed' })).toBeNull();
  });

  it('explains the raw states in visible text reachable from the chips, not in a title', () => {
    render(<Harness />);
    const status = screen.getByRole('group', { name: 'Status' });
    const hint = screen.getByText(/narrow the Failed bucket by raw Sling state/);
    expect(hint).toBeVisible();
    expect(hint.id).not.toBe('');

    for (const name of ['Filter by the raw Sling state Given up', 'Filter by the raw Sling state Dropped']) {
      const chip = within(status).getByRole('button', { name });
      expect(chip.getAttribute('aria-describedby')).toBe(hint.id);
      // A tooltip is no longer the only carrier of the explanation.
      expect(chip).not.toHaveAttribute('title');
    }
    for (const chip of within(status).getAllByRole('button')) {
      expect(chip).not.toHaveAttribute('title');
    }
  });
});

describe('the filter summary', () => {
  it('counts the states being filtered, in the singular when there is one', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    // The matching total is printed by the KPI strip and the table footer; the bar only adds what
    // neither of them shows.
    expect(screen.getByText(/state filter/)).toHaveTextContent('1 state filter applied');
    expect(screen.queryByText(/Showing/)).toBeNull();
  });

  it('pluralises the state count and never prints a bare zero', () => {
    const { container } = render(<Harness initial={{ ...defaultFilters, states: ['FAILED', 'ACTIVE'] }} />);
    expect(screen.getByText(/state filters/)).toHaveTextContent('2 state filters applied');
    expect(container.textContent).not.toContain('0 state filters');
  });

  it('offers to clear nothing until something is off its default', () => {
    const { unmount } = render(<Harness />);
    expect(screen.queryByRole('button', { name: 'Clear filters' })).toBeNull();
    unmount();

    render(<Harness initial={{ ...defaultFilters, range: '7d' }} />);
    expect(screen.getByRole('button', { name: 'Clear filters' })).toBeInTheDocument();
  });

  it('puts every filter back to its default in one move', () => {
    render(<Harness initial={{
      ...defaultFilters, states: ['FAILED'], topics: ['com/acme/payments/import'], q: 'import', range: '7d',
    }} />);
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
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
  it('keeps the scope and its vendor parameter in step, and drops the topics of the old scope', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    fireEvent.change(screen.getByLabelText(/Scope/), { target: { value: 'vendor:acme' } });

    const query = new URLSearchParams(state());
    expect(query.get('scope')).toBe('vendor:acme');
    expect(query.get('vendor')).toBe('acme');
    // A topic from another scope would filter the new vendor's list down to nothing.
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

  it('reads the window and the sort as one value each', () => {
    render(<Harness />);
    fireEvent.change(screen.getByLabelText('Window'), { target: { value: '7d' } });
    expect(new URLSearchParams(state()).get('range')).toBe('7d');

    fireEvent.change(screen.getByLabelText('Sort'), { target: { value: 'state:asc' } });
    const query = new URLSearchParams(state());
    expect(query.get('sort')).toBe('state');
    expect(query.get('order')).toBe('asc');
  });
});

describe('the topic picker', () => {
  const open = () => fireEvent.click(screen.getByRole('button', { name: /Topics/ }));

  it('reports whether it is open and lists the topics as a multi-select listbox', () => {
    render(<Harness />);
    const trigger = screen.getByRole('button', { name: /Topics/ });
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    open();
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('listbox')).toHaveAttribute('aria-multiselectable', 'true');
    expect(within(screen.getByRole('listbox')).getAllByRole('option')).toHaveLength(topics.length);
  });

  it('shows the selection, then a count once more than one is chosen', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    expect(screen.getByRole('button', { name: /Topics/ })).toHaveTextContent('Payments Import');

    open();
    fireEvent.click(screen.getByRole('option', { name: /Catalog Sync/ }));
    expect(screen.getByRole('button', { name: /Topics/ })).toHaveTextContent('2 selected');
  });

  it('offers only the topics of the vendor in scope', () => {
    render(<Harness initial={{ ...defaultFilters, scope: 'vendor:acme', vendor: 'acme' }} />);
    open();
    const options = within(screen.getByRole('listbox')).getAllByRole('option').map((option) => option.textContent);
    expect(options.some((label) => label?.includes('Payments Import'))).toBe(true);
    expect(options.some((label) => label?.includes('Platform Notification'))).toBe(false);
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
    expect(screen.getByText('No topics match.')).toBeInTheDocument();
  });

  it('toggles a topic off again and clears them all with “All topics”', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    open();
    fireEvent.click(screen.getByRole('option', { name: /Payments Import/ }));
    expect(new URLSearchParams(state()).getAll('topic')).toEqual([]);

    fireEvent.click(screen.getByRole('option', { name: /Catalog Sync/ }));
    expect(new URLSearchParams(state()).getAll('topic')).toEqual(['com/acme/catalog/sync']);

    fireEvent.click(screen.getByRole('button', { name: 'All topics' }));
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
