import { describe, expect, it } from 'vitest';
import { mockJobs } from '../api/mock';

describe('the mock job sorter', () => {
  it('orders started and finished like the server, with nulls last descending', async () => {
    for (const sort of ['started', 'finished'] as const) {
      const page = await mockJobs({ sort, order: 'desc', limit: 100 });
      const field = sort === 'started' ? 'started' : 'finished';
      const values = page.jobs.map((job) => job[field]);
      const dated = values.filter((value): value is string => Boolean(value));
      // Descending: newest timestamp first.
      expect(dated).toEqual([...dated].sort().reverse());
      // Nulls sort last descending, so no undated job may precede a dated one.
      const firstNull = values.findIndex((value) => !value);
      if (firstNull !== -1) {
        expect(values.slice(firstNull).every((value) => !value)).toBe(true);
      }
    }
  });
});
