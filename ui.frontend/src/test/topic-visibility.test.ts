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
    // The picker's single-line value/path is the deliberate exception (uniform control height):
    // the full path remains in the title and the picker popover list wraps fully.
    for (const selector of ['.ajm-field__value', '.ajm-jobdetail__topic', '.ajm-jobdetail__head h1', '.ajm-modal__body h2']) {
      const body = rule(selector);
      expect(body).toContain('overflow-wrap: anywhere');
      if (selector !== '.ajm-jobdetail__head h1' && selector !== '.ajm-modal__body h2') {
        expect(body).toContain('white-space: normal');
      }
      expect(body).not.toContain('text-overflow: ellipsis');
      expect(body).not.toContain('white-space: nowrap');
    }
    // The picker control stays one line so its box matches the neighbouring filter controls.
    expect(rule('.ajm-topic-picker .ajm-field__value')).toContain('white-space: nowrap');
    expect(rule('.ajm-topic-picker__path')).toContain('text-overflow: ellipsis');
    expect(rule('.ajm-topic-picker__path')).not.toContain('overflow-wrap: anywhere');
  });

  it('does not clip topic paths in the picker list or card mode', () => {
    const option = rule('.ajm-popover__option small');
    expect(option).toContain('white-space: normal');
    expect(option).not.toContain('text-overflow: ellipsis');
    expect(option).not.toContain('max-width');

    // Only the text wrapper stretches; the checkbox stays 14px instead of becoming a full-width bar.
    const label = rule('.ajm-popover__option > .ajm-popover__option-label');
    expect(label).toContain('flex: 1');
    expect(label).toContain('min-width: 0');
    expect(css).not.toContain('.ajm-popover__option > span:last-child');

    const card = rule('.ajm-table__row [data-col="job"] span');
    expect(card).toContain('white-space: normal');
    expect(card).not.toContain('text-overflow: ellipsis');
  });
});
