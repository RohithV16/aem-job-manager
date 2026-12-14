import type { StateFilter } from '../api/types';

/**
 * Toggle one state in a status selection.
 *
 * The filter bar's chip row and the count strip are two surfaces of one control: both read
 * `filters.states` and both write it through this function, so a cell and its chip can never
 * disagree about what is selected. Selection lives here, not in either component — which is what
 * makes a click on a cell survive a re-render and a poll.
 */
export function toggleState(states: readonly StateFilter[], state: StateFilter): StateFilter[] {
  return states.includes(state) ? states.filter((value) => value !== state) : [...states, state];
}
