import { test, expect, Page, ConsoleMessage } from '@playwright/test';

/**
 * button-scan.spec.ts
 *
 * Comprehensive UI scan across all pages of the application.
 * For each page:
 *   1. Navigate and wait for the page to be stable
 *   2. Dynamically discover all visible <button> elements
 *   3. Click each button one by one, logging before/after
 *   4. Capture console.error messages triggered by clicks
 *   5. Close any overlays/dialogs after each click (Escape key)
 *   6. Test table/list row interactions (click first row if present)
 *   7. Test detail navigation (if applicable)
 *
 * The test is diagnostic – it passes regardless, but logs all errors found.
 * To make it fail on errors, set the FAIL_ON_ERRORS env var.
 */

// Override the default 30s timeout – this test scans many buttons across pages
test.setTimeout(300_000);

// Run all tests in this file serially (one at a time) to avoid browser resource exhaustion
test.describe.configure({ mode: 'serial', retries: 0 });

const BASE = 'http://localhost:5173';

const FAIL_ON_ERRORS = !!process.env.FAIL_ON_ERRORS;

interface PageSpec {
  name: string;
  path: string;
  /** Extra wait (ms) after networkidle for heavy components */
  settleMs?: number;
  /** Selectors to click for "detail" navigation – empty = skip */
  detailClickSelector?: string;
}

const pages: PageSpec[] = [
  // ── Library ──
  { name: 'Library', path: '/', settleMs: 1500 },
  // ── Settings sub-pages ──
  { name: 'Settings-Storage', path: '/settings/storage', settleMs: 1000 },
  { name: 'Settings-Routing', path: '/settings/routing', settleMs: 1000 },
  { name: 'Settings-LLM', path: '/settings/llm', settleMs: 800 },
  { name: 'Settings-CategoriesTags', path: '/settings/categories-tags', settleMs: 1000 },
  { name: 'Settings-Plugins', path: '/settings/plugins', settleMs: 1000 },
  { name: 'Settings-Ops', path: '/settings/ops', settleMs: 1000 },
  // ── Workshop sub-pages ──
  { name: 'Workshop-Templates', path: '/workshop/templates', settleMs: 1500 },
  { name: 'Workshop-Jobs', path: '/workshop/pipeline/jobs', settleMs: 1200 },
  { name: 'Workshop-Tasks', path: '/workshop/pipeline/tasks', settleMs: 1200 },
];

// ──────────────────────────────────────────────────
// Helpers
// ──────────────────────────────────────────────────

function buttonLabel(text: string, aria: string | null, title: string | null, icon: string | null): string {
  return text?.trim() || aria || title || icon || '<icon-only>';
}

/** Collect console.error messages on a page, return the collector array and a disposer. */
function collectConsoleErrors(page: Page, errors: string[]) {
  const handler = (msg: ConsoleMessage) => {
    if (msg.type() === 'error') errors.push(msg.text());
  };
  page.on('console', handler);
  return () => page.off('console', handler);
}

// ──────────────────────────────────────────────────
// Per-page test
// ──────────────────────────────────────────────────

for (const spec of pages) {
  test.describe(`Page scan – ${spec.name}`, () => {
    const consoleErrors: string[] = [];

    test.beforeEach(async ({ page }) => {
      consoleErrors.length = 0;
      collectConsoleErrors(page, consoleErrors);
      await page.goto(`${BASE}${spec.path}`, { waitUntil: 'domcontentloaded' });
      // Let Vuetify / dynamic data settle
      await page.waitForTimeout(spec.settleMs ?? 1000);
    });

    test(`scan buttons on ${spec.name}`, async ({ page }) => {
      // Collect buttons only from the page content area, not the global
      // header / sidebar (those are tested separately in the "App header
      // navigation" section below).
      const contentArea = page.locator('.page-view, .lib-page, .app-main').first();
      const buttons = await contentArea.locator('button:visible').all();
      const count = buttons.length;

      console.log(`\n${'═'.repeat(50)}`);
      console.log(`[${spec.name}] Found ${count} content-area button(s) on ${spec.path}`);
      console.log(`${'═'.repeat(50)}\n`);

      if (count === 0) {
        console.log(`[${spec.name}] No content-area buttons – nothing to click.`);
        return;
      }

      const errorSummary: { label: string; errors: string[] }[] = [];

      for (let i = 0; i < count; i++) {
        const btn = buttons[i];

        // ---- Safely check button state (handles stale elements) ----
        let isDisabled: boolean;
        try {
          isDisabled = await btn.isDisabled({ timeout: 3000 });
        } catch {
          continue;
        }
        let isVisible: boolean;
        try {
          isVisible = await btn.isVisible();
        } catch {
          continue;
        }

        if (isDisabled || !isVisible) {
          const label = await btn.innerText().catch(() => '<icon-only>');
          console.log(`[${spec.name}] #${i + 1}/${count} SKIPPED (disabled=${isDisabled}, visible=${isVisible}): "${label}"`);
          continue;
        }

        // Build a human-readable label
        let text = '', ariaLabel: string | null = '', titleAttr: string | null = '', iconAttr: string | null = '';
        try { text = await btn.innerText() || ''; } catch { /* stale */ }
        try { ariaLabel = await btn.getAttribute('aria-label'); } catch { /* stale */ }
        try { titleAttr = await btn.getAttribute('title'); } catch { /* stale */ }
        try { iconAttr = await btn.getAttribute('icon'); } catch { /* stale */ }
        const label = buttonLabel(text, ariaLabel, titleAttr, iconAttr);

        consoleErrors.length = 0;
        console.log(`[${spec.name}] #${i + 1}/${count} BEFORE click: "${label}"`);

        const urlBefore = page.url();

        try {
          await btn.scrollIntoViewIfNeeded({ timeout: 3000 }).catch(() => {});
          await btn.click({ timeout: 5000, force: true });
        } catch (clickErr: any) {
          console.log(`[${spec.name}] #${i + 1}/${count} CLICK FAILED: ${clickErr.message}`);
          errorSummary.push({ label, errors: [`Click failed: ${clickErr.message}`] });
          continue;
        }

        // Wait for side-effects
        await page.waitForTimeout(500);

        // Dismiss any overlay / dialog / dropdown
        await page.keyboard.press('Escape').catch(() => {});
        await page.waitForTimeout(200);

        // Also try clicking overlay backdrop
        try {
          const overlay = page.locator('.v-overlay__scrim:visible').first();
          if (await overlay.count() > 0) {
            await overlay.click({ timeout: 2000 }).catch(() => {});
            await page.waitForTimeout(200);
          }
        } catch { /* overlay check stale */ }

        if (consoleErrors.length > 0) {
          console.log(`[${spec.name}] #${i + 1}/${count} AFTER click: "${label}" → ⚠️  ${consoleErrors.length} console.error(s)`);
          consoleErrors.forEach(e => console.log(`    → ${e}`));
          errorSummary.push({ label, errors: [...consoleErrors] });
        } else {
          console.log(`[${spec.name}] #${i + 1}/${count} AFTER click: "${label}" → ✅ no console errors`);
        }

        // Navigate back if we left the target page
        const urlAfter = page.url();
        if (urlBefore !== urlAfter || !page.url().includes(spec.path)) {
          await page.goto(`${BASE}${spec.path}`, { waitUntil: 'domcontentloaded' });
          await page.waitForTimeout(spec.settleMs ?? 1000);
        }
      }

      // ── Summary ──
      console.log(`\n${'─'.repeat(50)}`);
      console.log(`[${spec.name}] Button scan complete. ${count} button(s) examined.`);
      if (errorSummary.length > 0) {
        console.log(`[${spec.name}] ⚠️  ${errorSummary.length} button(s) produced console.error(s):`);
        errorSummary.forEach(e => {
          console.log(`  "${e.label}":`);
          e.errors.forEach(err => console.log(`    → ${err}`));
        });
      } else {
        console.log(`[${spec.name}] ✅ No console errors triggered by any button.`);
      }
      console.log(`${'─'.repeat(50)}\n`);

      if (FAIL_ON_ERRORS) {
        expect(errorSummary, `No button should trigger console.error on ${spec.name}`).toEqual([]);
      }
    });

    // ── Table / list interactions ──
    test(`scan table/list rows on ${spec.name}`, async ({ page }) => {
      const tables = await page.locator('table:visible').count();
      const dataTables = await page.locator('.v-data-table:visible').count();
      const cards = await page.locator('.page-card:visible').count();

      console.log(`\n[${spec.name}] Tables: ${tables}, Data-tables: ${dataTables}, Cards: ${cards}`);

      // Click first table row (not header)
      if (tables > 0) {
        const firstRow = page.locator('table tbody tr:visible').first();
        if (await firstRow.count() > 0) {
          consoleErrors.length = 0;
          console.log(`[${spec.name}] Clicking first table row…`);
          try {
            await firstRow.click({ timeout: 3000 });
            await page.waitForTimeout(600);
            await page.keyboard.press('Escape').catch(() => {});
            await page.waitForTimeout(250);
          } catch (e: any) {
            console.log(`[${spec.name}] Table row click failed: ${e.message}`);
          }
          if (consoleErrors.length > 0) {
            console.log(`[${spec.name}] ⚠️  Table row click produced console.error(s):`);
            consoleErrors.forEach(e => console.log(`    → ${e}`));
          } else {
            console.log(`[${spec.name}] ✅ Table row click – no console errors.`);
          }
        }
      }

      // Click first card
      if (cards > 0) {
        const firstCard = page.locator('.page-card:visible').first();
        if (await firstCard.count() > 0) {
          consoleErrors.length = 0;
          console.log(`[${spec.name}] Clicking first card…`);
          try {
            await firstCard.click({ timeout: 3000 });
            await page.waitForTimeout(600);
            await page.keyboard.press('Escape').catch(() => {});
            await page.waitForTimeout(250);
          } catch (e: any) {
            console.log(`[${spec.name}] Card click failed: ${e.message}`);
          }
          if (consoleErrors.length > 0) {
            console.log(`[${spec.name}] ⚠️  Card click produced console.error(s):`);
            consoleErrors.forEach(e => console.log(`    → ${e}`));
          } else {
            console.log(`[${spec.name}] ✅ Card click – no console errors.`);
          }
        }
      }
    });

    // ── View-toggle (card ↔ table) ──
    test(`toggle view mode (card/table) on ${spec.name}`, async ({ page }) => {
      const viewToggleBtns = page.locator('.view-toggle button:visible');
      const count = await viewToggleBtns.count();

      if (count < 2) {
        console.log(`[${spec.name}] No view-toggle buttons found – skipping.`);
        return;
      }

      console.log(`[${spec.name}] Found ${count} view-toggle buttons`);

      // Click the second toggle (table view)
      consoleErrors.length = 0;
      const tableToggle = viewToggleBtns.nth(1);
      console.log(`[${spec.name}] Switching to table view…`);
      try {
        await tableToggle.click({ timeout: 3000 });
        await page.waitForTimeout(500);
      } catch (e: any) {
        console.log(`[${spec.name}] Table toggle click failed: ${e.message}`);
      }

      if (consoleErrors.length > 0) {
        console.log(`[${spec.name}] ⚠️  Table toggle produced console.error(s):`);
        consoleErrors.forEach(e => console.log(`    → ${e}`));
      } else {
        console.log(`[${spec.name}] ✅ Table toggle – no console errors.`);
      }

      // Click the first toggle (card view)
      consoleErrors.length = 0;
      const cardToggle = viewToggleBtns.nth(0);
      console.log(`[${spec.name}] Switching back to card view…`);
      try {
        await cardToggle.click({ timeout: 3000 });
        await page.waitForTimeout(500);
      } catch (e: any) {
        console.log(`[${spec.name}] Card toggle click failed: ${e.message}`);
      }

      if (consoleErrors.length > 0) {
        console.log(`[${spec.name}] ⚠️  Card toggle produced console.error(s):`);
        consoleErrors.forEach(e => console.log(`    → ${e}`));
      } else {
        console.log(`[${spec.name}] ✅ Card toggle – no console errors.`);
      }
    });

    // ── Sidebar nav (for Settings and Workshop layouts) ──
    test(`sidebar navigation on ${spec.name}`, async ({ page }) => {
      const sidebarBtns = page.locator('.sl-nav .v-btn:visible, .ws-nav .v-btn:visible');
      const count = await sidebarBtns.count();

      if (count === 0) {
        console.log(`[${spec.name}] No sidebar nav buttons – skipping.`);
        return;
      }

      console.log(`[${spec.name}] Found ${count} sidebar nav buttons`);

      for (let i = 0; i < count; i++) {
        const btn = sidebarBtns.nth(i);
        const text = await btn.innerText().catch(() => '');
        consoleErrors.length = 0;
        console.log(`[${spec.name}] Clicking sidebar nav #${i + 1}: "${text.trim()}"`);
        try {
          await btn.click({ timeout: 3000 });
          await page.waitForTimeout(800);
        } catch (e: any) {
          console.log(`[${spec.name}] Sidebar nav click failed: ${e.message}`);
        }

        if (consoleErrors.length > 0) {
          console.log(`[${spec.name}] ⚠️  Sidebar nav click produced console.error(s):`);
          consoleErrors.forEach(e => console.log(`    → ${e}`));
        } else {
          console.log(`[${spec.name}] ✅ Sidebar nav click – no console errors.`);
        }

        // Navigate back to the original page
        await page.goto(`${BASE}${spec.path}`, { waitUntil: 'domcontentloaded' });
        await page.waitForTimeout(spec.settleMs ?? 1000);
      }
    });
  });
}

// ──────────────────────────────────────────────────
// Cross-page navigation via App header
// ──────────────────────────────────────────────────
test.describe('App header navigation', () => {
  const consoleErrors: string[] = [];

  test.beforeEach(async ({ page }) => {
    consoleErrors.length = 0;
    collectConsoleErrors(page, consoleErrors);
    await page.goto(BASE, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1000);
  });

  test('navigate to Workshop via header button', async ({ page }) => {
    const workshopBtn = page.locator('.header-right button:has(.mdi-tools), .header-right .v-btn').nth(0);
    consoleErrors.length = 0;
    console.log('[Header] Clicking Workshop button…');
    await workshopBtn.click({ timeout: 5000 });
    await page.waitForTimeout(1000);

    if (consoleErrors.length > 0) {
      console.log(`[Header] ⚠️  Workshop nav produced console.error(s):`);
      consoleErrors.forEach(e => console.log(`    → ${e}`));
    } else {
      console.log(`[Header] ✅ Workshop nav – no console errors.`);
    }

    // Verify we landed on a Workshop page
    await expect(page).toHaveURL(/\/workshop/);
  });

  test('navigate to Settings via header button', async ({ page }) => {
    const settingsBtn = page.locator('.header-right button:has(.mdi-cog), .header-right .v-btn').nth(1);
    consoleErrors.length = 0;
    console.log('[Header] Clicking Settings button…');
    await settingsBtn.click({ timeout: 5000 });
    await page.waitForTimeout(1000);

    if (consoleErrors.length > 0) {
      console.log(`[Header] ⚠️  Settings nav produced console.error(s):`);
      consoleErrors.forEach(e => console.log(`    → ${e}`));
    } else {
      console.log(`[Header] ✅ Settings nav – no console errors.`);
    }

    await expect(page).toHaveURL(/\/settings/);
  });

  test('toggle theme', async ({ page }) => {
    const themeBtn = page.locator('.theme-toggle-btn');
    if (await themeBtn.count() === 0) {
      console.log('[Header] No theme toggle button – skipping.');
      return;
    }

    consoleErrors.length = 0;
    console.log('[Header] Toggling theme…');
    await themeBtn.click({ timeout: 3000 });
    await page.waitForTimeout(500);

    if (consoleErrors.length > 0) {
      console.log(`[Header] ⚠️  Theme toggle produced console.error(s):`);
      consoleErrors.forEach(e => console.log(`    → ${e}`));
    } else {
      console.log(`[Header] ✅ Theme toggle – no console errors.`);
    }

    // Toggle back
    await themeBtn.click({ timeout: 3000 });
    await page.waitForTimeout(300);
  });

  test('toggle language', async ({ page }) => {
    const langBtn = page.locator('.locale-toggle-btn');
    if (await langBtn.count() === 0) {
      console.log('[Header] No language toggle button – skipping.');
      return;
    }

    consoleErrors.length = 0;
    console.log('[Header] Clicking language dropdown…');
    await langBtn.click({ timeout: 3000 });
    await page.waitForTimeout(500);

    // Click the second language option
    const langOptions = page.locator('.v-menu .v-list-item:visible');
    const optionCount = await langOptions.count();
    if (optionCount >= 2) {
      console.log('[Header] Selecting second language option…');
      await langOptions.nth(1).click({ timeout: 3000 });
      await page.waitForTimeout(500);

      // Switch back
      await langBtn.click({ timeout: 3000 });
      await page.waitForTimeout(300);
      if (await langOptions.count() >= 1) {
        await langOptions.first().click({ timeout: 3000 });
      }
    } else {
      console.log('[Header] Language dropdown opened but not enough options – pressing Escape.');
      await page.keyboard.press('Escape');
    }

    if (consoleErrors.length > 0) {
      console.log(`[Header] ⚠️  Language toggle produced console.error(s):`);
      consoleErrors.forEach(e => console.log(`    → ${e}`));
    } else {
      console.log(`[Header] ✅ Language toggle – no console errors.`);
    }
  });
});
