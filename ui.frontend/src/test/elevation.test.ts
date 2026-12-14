import { describe, expect, it } from 'vitest';
import { ticketMatches } from '../lib/elevation';

/**
 * The rule the dialog mirrors. The server compiles the pattern and returns TICKET_INVALID; this only
 * has to agree with it for the cases an operator can type, and never block on a pattern it cannot
 * read.
 */
describe('ticketMatches', () => {
  const pattern = '^(INC|CHG)-[0-9]+$';

  it('accepts anything when no rule is configured', () => {
    expect(ticketMatches(null, '')).toBe(true);
    expect(ticketMatches(undefined, 'anything')).toBe(true);
    expect(ticketMatches('   ', 'anything')).toBe(true);
  });

  it('accepts a ticket that matches and refuses one that does not', () => {
    expect(ticketMatches(pattern, 'INC-1')).toBe(true);
    expect(ticketMatches(pattern, 'CHG-1234')).toBe(true);
    expect(ticketMatches(pattern, 'oops')).toBe(false);
    expect(ticketMatches(pattern, 'INC-')).toBe(false);
    expect(ticketMatches(pattern, 'inc-1')).toBe(false);
  });

  it('defers to the server when the configured pattern does not compile', () => {
    // A broken expression is a configuration problem: the dialog must not become the wall.
    expect(ticketMatches('([', 'whatever')).toBe(true);
  });
});
