
/**
 * The ticket rule the console shows before the server refuses one.
 *
 * <p>`elevationTicketPattern` is optional configuration (`^(INC|CHG)-[0-9]+$` and the like). The
 * server is the authority — it compiles the pattern and returns `TICKET_INVALID` — but learning the
 * shape of a valid ticket from a 400 after submitting is a poor way to find out. This mirrors the
 * rule in the dialog, and defers to the server when the pattern cannot be compiled here.</p>
 */
export function ticketMatches(pattern: string | null | undefined, ticket: string): boolean {
  if (!pattern?.trim()) {
    return true;
  }
  try {
    // Java's Matcher.matches() is a full-string match; JS RegExp.test is not. Anchor the
    // configured pattern (grouped, so a top-level alternation cannot escape the anchors).
    return new RegExp(`^(?:${pattern})$`).test(ticket);
  } catch {
    // An unparsable pattern is a configuration problem, not an operator error: never block on it.
    return true;
  }
}
