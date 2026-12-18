import { expect, type Page } from '@playwright/test';
import { openMockConsole, openTab, settle, test } from '../support';

/**
 * Tablet and laptop layout checks against the mock fixtures.
 *
 * The jobs table is virtualized: a row's card height is measured by `measureElement`, and the
 * virtualizer positions the next row at the previous row's measured end. Before the remeasure fix
 * the card rows were 68–104 px tall while the virtualizer still spaced them every 56 px, so they
 * overlapped. These checks read real geometry, not CSS declarations.
 */

async function rowGeometry(page: Page) {
  return page.evaluate(() => {
    const rows = [...document.querySelectorAll<HTMLElement>('#ajm-jobs-table [role="row"][data-job-id]')]
      .map((row) => {
        const box = row.getBoundingClientRect();
        return { top: box.top, bottom: box.bottom, height: box.height };
      })
      .sort((a, b) => a.top - b.top);
    const scroll = document.querySelector<HTMLElement>('#ajm-jobs-table .ajm-table__scroll');
    return {
      rows,
      docScrollWidth: document.documentElement.scrollWidth,
      viewportWidth: window.innerWidth,
      scrollClientWidth: scroll?.clientWidth ?? 0,
      scrollWidth: scroll?.scrollWidth ?? 0,
      headerDisplay: getComputedStyle(
        document.querySelector<HTMLElement>('#ajm-jobs-table .ajm-table__header')!,
      ).display,
    };
  });
}

const TABLETS = [
  { name: 'tablet portrait', width: 768, height: 1024 },
  { name: 'tablet landscape', width: 1024, height: 768 },
  { name: 'tablet 887', width: 887, height: 804 },
];

test.describe('mock responsive layout', () => {
  for (const viewport of TABLETS) {
    test(`jobs rows are non-overlapping cards at ${viewport.name}`, async ({ page }) => {
      await page.setViewportSize({ width: viewport.width, height: viewport.height });
      await openMockConsole(page);
      await settle(page);
      await expect.poll(async () => {
        const geometry = await rowGeometry(page);
        return geometry.rows.length >= 2
          && geometry.rows.every((row, index) => {
            const next = geometry.rows[index + 1];
            return row.height >= 60 && (!next || row.bottom <= next.top + 1);
          });
      }).toBe(true);

      const geometry = await rowGeometry(page);
      expect(geometry.headerDisplay).toBe('none');
      expect(geometry.docScrollWidth).toBeLessThanOrEqual(geometry.viewportWidth);
      expect(geometry.scrollWidth).toBeLessThanOrEqual(geometry.scrollClientWidth);
    });
  }

  test('the audit trail reflows without clipped columns at tablet widths', async ({ page }) => {
    await page.setViewportSize({ width: 768, height: 1024 });
    await openMockConsole(page);
    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: 'Audit trail' })).toBeVisible();
    await settle(page);
    for (const viewport of [{ width: 768, height: 1024 }, { width: 1024, height: 768 }]) {
      await page.setViewportSize(viewport);
      await expect(page.getByRole('heading', { name: 'Audit trail' })).toBeVisible();
      const audit = await page.evaluate(() => {
        const table = document.querySelector<HTMLElement>('.ajm-table--audit')!;
        const header = document.querySelector<HTMLElement>('.ajm-table--audit .ajm-table__header')!;
        const rows = [...document.querySelectorAll<HTMLElement>('.ajm-table--audit .ajm-table__row')];
        return {
          tableOverflow: table.scrollWidth > table.clientWidth + 1,
          headerDisplay: getComputedStyle(header).display,
          rowOverflow: rows.some((row) => row.scrollWidth > row.clientWidth + 1),
          message: rows[0]?.querySelector('[data-col="message"]')?.textContent?.trim() ?? '',
          request: rows[0]?.querySelector('[data-col="request"]')?.textContent?.trim() ?? '',
        };
      });
      expect(audit.headerDisplay).toBe('none');
      expect(audit.tableOverflow).toBe(false);
      expect(audit.rowOverflow).toBe(false);
      expect(audit.message).not.toBe('');
      expect(audit.request).not.toBe('');
    }
  });

  test('phone width keeps cards and audit fields readable', async ({ page }) => {
    await page.setViewportSize({ width: 360, height: 780 });
    await openMockConsole(page);
    await settle(page);
    const cards = await rowGeometry(page);
    expect(cards.headerDisplay).toBe('none');
    expect(cards.docScrollWidth).toBeLessThanOrEqual(cards.viewportWidth);
    expect(cards.scrollWidth).toBeLessThanOrEqual(cards.scrollClientWidth);
    expect(cards.rows.length).toBeGreaterThanOrEqual(2);
    expect(cards.rows.every((row, index) => {
      const next = cards.rows[index + 1];
      return row.height >= 60 && (!next || row.bottom <= next.top + 1);
    })).toBe(true);

    await openTab(page, 'Audit');
    await expect(page.getByRole('heading', { name: 'Audit trail' })).toBeVisible();
    await settle(page);
    const audit = await page.evaluate(() => {
      const table = document.querySelector<HTMLElement>('.ajm-table--audit')!;
      const bounds = table.getBoundingClientRect();
      const cells = [...document.querySelectorAll<HTMLElement>('.ajm-table--audit .ajm-table__row:first-child td')];
      return {
        docOverflow: document.documentElement.scrollWidth > window.innerWidth,
        rowOverflow: [...document.querySelectorAll<HTMLElement>('.ajm-table--audit .ajm-table__row')]
          .some((row) => row.scrollWidth > row.clientWidth + 1),
        cellsHaveWidth: cells.length === 8 && cells.every((cell) => {
          const box = cell.getBoundingClientRect();
          return box.width > 0 && box.left >= bounds.left - 1 && box.right <= bounds.right + 1;
        }),
      };
    });
    expect(audit.docOverflow).toBe(false);
    expect(audit.rowOverflow).toBe(false);
    expect(audit.cellsHaveWidth).toBe(true);
  });

  test('1280 desktop fits the default columns without horizontal scroll', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 });
    await openMockConsole(page);
    await settle(page);
    const geometry = await rowGeometry(page);
    expect(geometry.headerDisplay).not.toBe('none');
    expect(geometry.scrollWidth).toBeLessThanOrEqual(geometry.scrollClientWidth);
    expect(geometry.docScrollWidth).toBeLessThanOrEqual(geometry.viewportWidth);
  });
});
