import { fireEvent, render, screen, within } from '@testing-library/react';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import type { Capabilities, Summary, Topic, Vendor } from '../api/types';
import { FiltersBar } from '../components/Filters';
import { defaultFilters, filtersToQuery, type Filters } from '../lib/urlState';

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

const summary: Summary = { total: 42, active: 3, queued: 2, succeeded: 30, failed: 7, stopped: 0 };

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
  total = summary.total,
}: {
  initial?: Filters;
  caps?: Capabilities;
  total?: number;
}) {
  const [filters, setFilters] = useState<Filters>(initial);
  return (
    <>
      <FiltersBar
        filters={filters}
        onChange={setFilters}
        topics={topics}
        vendors={vendors}
        summary={{ ...summary, total }}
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
    fireEvent.click(screen.getByRole('button', { name: 'Given up' }));
    expect(new URLSearchParams(state()).getAll('state')).toEqual(['FAILED', 'GIVEN_UP']);
  });
});

describe('the filter summary', () => {
  it('counts the states being filtered, in the singular when there is one', () => {
    render(<Harness initial={{ ...defaultFilters, states: ['FAILED'] }} />);
    expect(screen.getByText(/Showing/)).toHaveTextContent('Showing 42 matching jobs · 1 state filter');
  });

  it('pluralises the state count and never prints a bare zero', () => {
    const { container } = render(<Harness initial={{ ...defaultFilters, states: ['FAILED', 'ACTIVE'] }} />);
    expect(screen.getByText(/Showing/)).toHaveTextContent('2 state filters');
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

  it('writes the search box into `q` and offers a way to clear it', () => {
    render(<Harness />);
    fireEvent.change(screen.getByPlaceholderText(/Search id, topic/), { target: { value: 'import' } });
    expect(new URLSearchParams(state()).get('q')).toBe('import');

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
    const search = within(screen.getByRole('listbox')).getByPlaceholderText('Filter topics…');
    expect(search).toHaveFocus();

    fireEvent.change(search, { target: { value: 'catalog' } });
    expect(within(screen.getByRole('listbox')).getAllByRole('option')).toHaveLength(1);

    fireEvent.change(search, { target: { value: 'nothing here' } });
    expect(within(screen.getByRole('listbox')).queryAllByRole('option')).toHaveLength(0);
    expect(screen.getByText('No topics match.')).toBeInTheDocument();
  });

  it('toggles a topic off again and clears them all with “All topics”', () => {
    render(<Harness initial={{ ...defaultFilters, topics: ['com/acme/payments/import'] }} />);
    open();
    fireEvent.click(screen.getByRole('option', { name: /Payments Import/ }));
    expect(new URLSearchParams(state()).getAll('topic')).toEqual([]);

    fireEvent.click(screen.getByRole('option', { name: /Catalog Sync/ }));
    expect(new URLSearchParams(state()).getAll('topic')).toEqual(['com/acme/catalog/sync']);

    fireEvent.click(within(screen.getByRole('listbox')).getByRole('button', { name: 'All topics' }));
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
