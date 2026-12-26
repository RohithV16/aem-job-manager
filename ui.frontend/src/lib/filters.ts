import type { StateFilter } from '../api/types';

/**
 * Toggle one state in a status selection.
 *
 * The filter bar's chip row is the single status control: each chip reads `filters.states`,
 * writes it through this function, and carries that window's pre-filter facet count. Selection
 * lives here, not in a component — which is what makes a click survive a re-render and a poll.
 */
export function toggleState(states: readonly StateFilter[], state: StateFilter): StateFilter[] {
  return states.includes(state) ? states.filter((value) => value !== state) : [...states, state];
}
