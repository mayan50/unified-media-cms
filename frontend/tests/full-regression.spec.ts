/**
 * 全流程回归测试 v3 — 2026-06-15
 * 修正路由、选择器，覆盖所有页面和功能
 */
import { test, expect, type Page } from '@playwright/test';

const BASE = 'http://localhost:5173';
const API = 'http://localhost:8090';

async function apiGet(path: string): Promise<any> {
  const res = await fetch(`${API}${path}`);
  return res.json();
}

function collectErrors(page: Page) {
  const errors: string[] = [];
  page.on('pageerror', e => errors.push(e.message));
  page.on('console', msg => { if (msg.type() === 'error') errors.push(msg.text()); });
  return errors;
}

function realErrors(errors: string[]) {
  return errors.filter(e =>
    !e.includes('favicon') &&
    !e.includes('STOMP') &&
    !e.includes('stomp') &&
    !e.includes('sockjs') &&
    !e.includes('ERR_CONNECTION_CLOSED')
  );
}

// ═══ Step 0: 环境 ═══
test.describe('Step 0: 环境就绪', () => {
  test('后端 API 可达', async () => {
    const data = await apiGet('/api/storage-nodes');
    expect(data.length).toBeGreaterThan(0);
  });
  test('Ollama 可达', async () => {
    const res = await fetch('http://192.168.0.121:11434/api/tags');
    const data = await res.json();
    expect(data.models.length).toBeGreaterThan(0);
  });
  test('前端页面可加载', async ({ page }) => {
    await page.goto(BASE);
    await page.waitForLoadState('networkidle');
  });
});

// ═══ Step 1: Settings — 存储节点 ═══
test.describe.serial('Step 1: Settings — 存储节点', () => {
  // 每个 test 自己导航，避免 beforeEach 在并发时的时序问题
  async function gotoStorage(page: Page) {
    await page.goto(`${BASE}/settings/storage`);
    // 等数据加载：直接等页面文本中出现"本地存储"
    await page.waitForFunction(() => document.body.textContent?.includes('本地存储'), { timeout: 20000 });
  }

  test('5个存储节点卡片', async ({ page }) => {
    await gotoStorage(page);
    const cards = page.locator('.page-card');
    await expect(cards).toHaveCount(5, { timeout: 10000 });
  });

  test('providerType 标签显示', async ({ page }) => {
    await gotoStorage(page);
    const body = await page.locator('body').textContent();
    expect(body).toContain('LOCAL');
    expect(body).toContain('WEBDAV');
    expect(body).toContain('MINIO');
  });

  test('测试连接按钮可见', async ({ page }) => {
    await gotoStorage(page);
    const btns = page.locator('button[title="测试连接"]');
    await expect(btns).toHaveCount(5, { timeout: 10000 });
  });

  test('容量进度条可见', async ({ page }) => {
    await gotoStorage(page);
    const bars = page.locator('.v-progress-linear');
    expect(await bars.count()).toBeGreaterThanOrEqual(1);
  });

  test('点击测试连接显示结果', async ({ page }) => {
    await gotoStorage(page);
    const btns = page.locator('button[title="测试连接"]');
    await expect(btns.first()).toBeVisible({ timeout: 10000 });
    await btns.first().click();
    await page.waitForTimeout(3000);
    const result = page.locator('.storage-test-result');
    await expect(result.first()).toBeVisible({ timeout: 10000 });
  });

  test('页面无功能性 JS 报错', async ({ page }) => {
    const errors = collectErrors(page);
    await gotoStorage(page);
    await page.waitForTimeout(3000);
    expect(realErrors(errors)).toHaveLength(0);
  });
});

// ═══ Step 2: Settings — AI ═══
test.describe('Step 2: Settings — AI', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/settings/llm`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('Ollama 地址和模型显示', async ({ page }) => {
    await page.goto(`${BASE}/settings/llm`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const inputs = page.locator('input[type="text"]');
    const count = await inputs.count();
    let hasOllamaUrl = false;
    for (let i = 0; i < count; i++) {
      const val = await inputs.nth(i).inputValue();
      if (val.includes('192.168.0.121')) hasOllamaUrl = true;
    }
    expect(hasOllamaUrl).toBeTruthy();
  });
});

// ═══ Step 3: Settings — 路由 ═══
test.describe('Step 3: Settings — 路由', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/settings/routing`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('路由规则显示', async ({ page }) => {
    await page.goto(`${BASE}/settings/routing`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).toContain('路径模板');
  });
});

// ═══ Step 4: Settings — 分类标签 ═══
test.describe('Step 4: Settings — 分类标签', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/settings/categories-tags`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('分类列表不为空', async ({ page }) => {
    await page.goto(`${BASE}/settings/categories-tags`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).toContain('仙侠');
    expect(body).toContain('爱情');
  });
});

// ═══ Step 5: Settings — 插件 ═══
test.describe('Step 5: Settings — 插件', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/settings/plugins`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('插件列表不为空', async ({ page }) => {
    await page.goto(`${BASE}/settings/plugins`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).toContain('chapter-parser');
    expect(body).toContain('txt-extractor');
  });
});

// ═══ Step 6: Settings — 运维 ═══
test.describe('Step 6: Settings — 运维', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/settings/ops`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('存储节点信息显示', async ({ page }) => {
    await page.goto(`${BASE}/settings/ops`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).toContain('本地存储');
  });
});

// ═══ Step 7: Workshop — 模板 ═══
test.describe('Step 7: Workshop — 模板', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/workshop/templates`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('模板列表不为空', async ({ page }) => {
    await page.goto(`${BASE}/workshop/templates`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).toContain('E2E');
  });
});

// ═══ Step 8: Workshop — Jobs ═══
test.describe('Step 8: Workshop — Jobs', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/workshop/pipeline/jobs`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('Job 列表有数据', async ({ page }) => {
    await page.goto(`${BASE}/workshop/pipeline/jobs`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(3000);
    const body = await page.locator('body').textContent();
    // 至少应该有 Job 名称
    const hasJob = body.includes('MinIO') || body.includes('测试') || body.includes('格式');
    expect(hasJob).toBeTruthy();
  });
});

// ═══ Step 9: Workshop — 任务列表 ═══
test.describe('Step 9: Workshop — 任务列表', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/workshop/pipeline/tasks`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('任务列表有数据', async ({ page }) => {
    await page.goto(`${BASE}/workshop/pipeline/tasks`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(3000);
    const body = await page.locator('body').textContent();
    // 应该有任务文件名
    expect(body.includes('.txt')).toBeTruthy();
  });
});

// ═══ Step 10: Library — 资产列表 ═══
test.describe('Step 10: Library — 资产列表', () => {
  test('页面加载无报错', async ({ page }) => {
    const errors = collectErrors(page);
    await page.goto(`${BASE}/`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('资产卡片可见', async ({ page }) => {
    await page.goto(`${BASE}/`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(3000);
    const cards = page.locator('.lib-card');
    expect(await cards.count()).toBeGreaterThanOrEqual(5);
  });

  test('点击卡片进入详情', async ({ page }) => {
    await page.goto(`${BASE}/`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(3000);
    const cards = page.locator('.lib-card');
    if (await cards.count() > 0) {
      await cards.first().click();
      await page.waitForTimeout(2000);
      expect(page.url()).toContain('/asset/');
    }
  });
});

// ═══ Step 11: 资产详情 ═══
test.describe('Step 11: 资产详情', () => {
  let assetId: string | null = null;

  test.beforeAll(async () => {
    // 找一个有文件的资产
    const assets = await apiGet('/api/assets/summaries');
    for (const a of assets) {
      const d = await apiGet(`/api/assets/${a.id}/detail`);
      if ((d.files || []).length > 0) {
        assetId = a.id;
        break;
      }
    }
  });

  test('详情页无功能性报错', async ({ page }) => {
    if (!assetId) { test.skip(); return; }
    const errors = collectErrors(page);
    await page.goto(`${BASE}/asset/${assetId}`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('标题显示', async ({ page }) => {
    if (!assetId) { test.skip(); return; }
    await page.goto(`${BASE}/asset/${assetId}`);
    await page.waitForLoadState('networkidle');
    const title = page.locator('.hero-title');
    await expect(title).not.toBeEmpty();
  });

  test('文件格式不为 UNKNOWN', async ({ page }) => {
    if (!assetId) { test.skip(); return; }
    await page.goto(`${BASE}/asset/${assetId}`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).not.toContain('UNKNOWN');
  });

  test('文件大小显示', async ({ page }) => {
    if (!assetId) { test.skip(); return; }
    await page.goto(`${BASE}/asset/${assetId}`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    // 应该有文件大小（KB 或 MB）
    expect(body).toMatch(/\d+(\.\d+)?\s*(KB|MB)/);
  });

  test('存储节点名称显示', async ({ page }) => {
    if (!assetId) { test.skip(); return; }
    await page.goto(`${BASE}/asset/${assetId}`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(2000);
    const body = await page.locator('body').textContent();
    expect(body).toContain('本地存储');
  });

  test('选项卡可切换', async ({ page }) => {
    if (!assetId) { test.skip(); return; }
    await page.goto(`${BASE}/asset/${assetId}`);
    await page.waitForLoadState('networkidle');
    const tabs = page.locator('.tab-btn');
    const tabCount = await tabs.count();
    expect(tabCount).toBeGreaterThanOrEqual(2);
    if (tabCount >= 2) {
      await tabs.nth(1).click();
      await page.waitForTimeout(500);
    }
  });

  test('文件大小不为空（API 验证）', async () => {
    if (!assetId) { test.skip(); return; }
    const detail = await apiGet(`/api/assets/${assetId}/detail`);
    for (const f of detail.files || []) {
      if (['EPUB', 'TXT'].includes(f.mediaFormat)) {
        expect(f.fileSize).not.toBeNull();
        expect(f.fileSize).toBeGreaterThan(0);
      }
    }
  });

  test('mediaFormat 不为 UNKNOWN（API 验证）', async () => {
    if (!assetId) { test.skip(); return; }
    const detail = await apiGet(`/api/assets/${assetId}/detail`);
    for (const f of detail.files || []) {
      expect(f.mediaFormat).not.toBe('UNKNOWN');
    }
  });
});

// ═══ Step 12: Job 详情 ═══
test.describe('Step 12: Job 详情', () => {
  let jobId: string | null = null;

  test.beforeAll(async () => {
    const data = await apiGet('/api/pipeline/jobs?page=1&size=1');
    const jobs = data.items || [];
    if (jobs.length > 0) jobId = jobs[0].id;
  });

  test('Job 详情页无功能性报错', async ({ page }) => {
    if (!jobId) { test.skip(); return; }
    const errors = collectErrors(page);
    await page.goto(`${BASE}/workshop/pipeline/jobs/${jobId}`);
    await page.waitForLoadState('networkidle');
    expect(realErrors(errors)).toHaveLength(0);
  });

  test('Job 详情有任务列表', async ({ page }) => {
    if (!jobId) { test.skip(); return; }
    await page.goto(`${BASE}/workshop/pipeline/jobs/${jobId}`);
    await page.waitForLoadState('networkidle');
    await page.waitForTimeout(3000);
    const body = await page.locator('body').textContent();
    // 应该有任务文件名
    expect(body).toContain('.txt');
  });
});

// ═══ Step 13: 国际化 ═══
test.describe('Step 13: 国际化', () => {
  const testPages = [
    { path: '/', name: 'Library' },
    { path: '/settings/storage', name: 'Storage' },
    { path: '/settings/llm', name: 'AI' },
    { path: '/workshop/templates', name: 'Templates' },
  ];

  for (const p of testPages) {
    test(`${p.name} 无未翻译 key`, async ({ page }) => {
      await page.goto(`${BASE}${p.path}`);
      await page.waitForLoadState('networkidle');
      const body = await page.locator('body').textContent();
      const rawKeys = body?.match(/\b[a-zA-Z]+\.[a-zA-Z]+\.[a-zA-Z]+\b/g) || [];
      const suspicious = rawKeys.filter(k =>
        k.startsWith('settings.') || k.startsWith('llm.') ||
        k.startsWith('scrape.') || k.startsWith('workshop.') ||
        k.startsWith('assetDetail.') || k.startsWith('common.')
      );
      expect(suspicious).toHaveLength(0);
    });
  }
});

// ═══ Step 14: 后端数据完整性 ═══
test.describe('Step 14: 后端数据完整性', () => {
  test('所有 asset_files mediaFormat 不为 UNKNOWN', async () => {
    const assets = await apiGet('/api/assets/summaries');
    const unknowns: string[] = [];
    for (const a of assets) {
      const d = await apiGet(`/api/assets/${a.id}/detail`);
      for (const f of d.files || []) {
        if (f.mediaFormat === 'UNKNOWN') unknowns.push(`${a.title}/${f.fileName}`);
      }
    }
    expect(unknowns).toHaveLength(0);
  });

  test('EPUB/TXT 文件都有 fileSize', async () => {
    const assets = await apiGet('/api/assets/summaries');
    const bad: string[] = [];
    for (const a of assets) {
      const d = await apiGet(`/api/assets/${a.id}/detail`);
      for (const f of d.files || []) {
        if (['EPUB', 'TXT'].includes(f.mediaFormat) && (f.fileSize === null || f.fileSize === 0))
          bad.push(`${a.title}/${f.fileName}=${f.fileSize}`);
      }
    }
    expect(bad).toHaveLength(0);
  });

  test('资产都有 title', async () => {
    const assets = await apiGet('/api/assets/summaries');
    const noTitle = assets.filter((a: any) => !a.title || a.title.trim() === '');
    expect(noTitle).toHaveLength(0);
  });

  test('LLM 调用可用', async () => {
    const res = await fetch(`${API}/api/llm/analyze`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        assetId: '00000000-0000-0000-0000-000000000000',
        fields: ['title'],
        text: '《测试书籍》作者：测试作者。第一章 开端。'
      })
    });
    const data = await res.json();
    // 不应该返回 Spring AI 400 错误
    expect(data.error || '').not.toContain('missing request body');
  });
});

// ═══ Step 15: 导航完整性 ═══
test.describe('Step 15: 导航', () => {
  const routes = [
    { path: '/', name: 'Library' },
    { path: '/settings/storage', name: 'Storage' },
    { path: '/settings/llm', name: 'AI' },
    { path: '/settings/routing', name: 'Routing' },
    { path: '/settings/categories-tags', name: 'CategoriesTags' },
    { path: '/settings/plugins', name: 'Plugins' },
    { path: '/settings/ops', name: 'Ops' },
    { path: '/workshop/templates', name: 'Templates' },
    { path: '/workshop/pipeline/jobs', name: 'Jobs' },
    { path: '/workshop/pipeline/tasks', name: 'Tasks' },
  ];
  for (const route of routes) {
    test(`${route.name} 无功能性报错`, async ({ page }) => {
      const errors = collectErrors(page);
      await page.goto(`${BASE}${route.path}`);
      await page.waitForLoadState('networkidle');
      expect(realErrors(errors)).toHaveLength(0);
    });
  }
});
