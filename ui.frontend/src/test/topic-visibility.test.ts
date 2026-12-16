import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';

const css = readFileSync(resolve(process.cwd(), 'src/styles.css'), 'utf8');

function rule(selector: string): string {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const match = css.match(new RegExp(`${escaped}\\s*\\{([^}]*)\\}`));
  expect(match, `missing CSS rule for ${selector}`).not.toBeNull();
  return match?.[1] ?? '';
}

describe('topic visibility', () => {
  it('wraps table topic paths and labels instead of clipping them', () => {
    for (const selector of [
      '.ajm-table__row > [data-col="topic"]',
      '.ajm-table__row > [data-col="topic"] > .ajm-mono',
      '.ajm-table__topic strong',
      '.ajm-table__topic span',
    ]) {
      const body = rule(selector);
      expect(body).toContain('overflow-wrap: anywhere');
      if (selector !== '.ajm-jobdetail__head h1' && selector !== '.ajm-modal__body h2') {
        expect(body).toContain('white-space: normal');
      }
      expect(body).not.toContain('text-overflow: ellipsis');
      expect(body).not.toContain('white-space: nowrap');
    }
  });

  it('wraps the filter picker value, topic path and job-detail topic', () => {
    for (const selector of ['.ajm-field__value', '.ajm-topic-picker__path', '.ajm-jobdetail__topic', '.ajm-jobdetail__head h1', '.ajm-modal__body h2']) {
      const body = rule(selector);
      expect(body).toContain('overflow-wrap: anywhere');
      if (selector !== '.ajm-jobdetail__head h1' && selector !== '.ajm-modal__body h2') {
        expect(body).toContain('white-space: normal');
      }
      expect(body).not.toContain('text-overflow: ellipsis');
      expect(body).not.toContain('white-space: nowrap');
    }
  });

  it('does not clip topic paths in the picker list or card mode', () => {
    const option = rule('.ajm-popover__option small');
    expect(option).toContain('white-space: normal');
    expect(option).not.toContain('text-overflow: ellipsis');
    expect(option).not.toContain('max-width');

    const card = rule('.ajm-table__row [data-col="job"] span');
    expect(card).toContain('white-space: normal');
    expect(card).not.toContain('text-overflow: ellipsis');
  });
});
