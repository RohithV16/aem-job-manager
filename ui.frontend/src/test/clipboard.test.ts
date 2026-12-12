import { afterEach, describe, expect, it } from 'vitest';
import { copyText } from '../lib/clipboard';

/**
 * M8: a clipboard write must never throw on an origin that has no Clipboard API (plain HTTP on a
 * non-localhost host is the common case for an author instance).
 */
describe('copyText', () => {
  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('uses the Clipboard API when the origin is secure enough to have it', async () => {
    let written = '';
    const ok = await copyText('https://author.example/content/dashboard.html?scope=all', {
      clipboard: { writeText: async (value: string) => { written = value; } },
    });
    expect(ok).toBe(true);
    expect(written).toContain('dashboard.html');
  });

  it('falls back to a textarea + execCommand when navigator.clipboard is absent', async () => {
    let copied = '';
    const ok = await copyText('http://author:4502/x', {
      clipboard: undefined,
      document,
      execCommand: (command: string) => {
        const holder = document.querySelector('textarea');
        copied = `${command}:${holder?.value ?? ''}`;
        return true;
      },
    });
    expect(ok).toBe(true);
    expect(copied).toBe('copy:http://author:4502/x');
    // The temporary node must not survive the attempt.
    expect(document.querySelector('textarea')).toBeNull();
  });

  it('does not reject when the Clipboard API refuses (permission or insecure origin)', async () => {
    const ok = await copyText('http://author:4502/x', {
      clipboard: { writeText: async () => { throw new Error('NotAllowedError'); } },
      document,
      execCommand: () => false,
    });
    expect(ok).toBe(false);
    expect(document.querySelector('textarea')).toBeNull();
  });

  it('resolves false rather than throwing when neither path exists', async () => {
    await expect(copyText('x', { clipboard: undefined, document, execCommand: () => false })).resolves.toBe(false);
    await expect(copyText('x', { clipboard: undefined, document: undefined })).resolves.toBe(false);
  });

  it('recovers through the legacy path after a Clipboard rejection', async () => {
    const ok = await copyText('http://author:4502/y', {
      clipboard: { writeText: async () => { throw new Error('denied'); } },
      document,
      execCommand: () => true,
    });
    expect(ok).toBe(true);
  });
});
