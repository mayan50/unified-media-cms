import { test, expect } from '@playwright/test';

const FRONTEND = 'http://localhost:5173';
const WEBDAV = {
  url: process.env.E2E_WEBDAV_URL ?? '',
  username: process.env.E2E_WEBDAV_USERNAME ?? '',
  password: process.env.E2E_WEBDAV_PASSWORD ?? '',
};
const MINIO = {
  endpoint: process.env.E2E_MINIO_ENDPOINT ?? 'http://localhost:9000',
  accessKey: process.env.E2E_MINIO_ACCESS_KEY ?? '',
  secretKey: process.env.E2E_MINIO_SECRET_KEY ?? '',
  bucket: process.env.E2E_MINIO_BUCKET ?? 'e2e-llm-test',
};

test.setTimeout(120_000);

// ─── 1. 设置页添加 WebDAV 存储节点 ───
test('设置页 — 添加 WebDAV 只读存储节点', async ({ page }) => {
  test.skip(!WEBDAV.url || !WEBDAV.username || !WEBDAV.password, 'WebDAV E2E credentials are not configured');
  await page.goto(`${FRONTEND}/settings/storage`);
  await page.waitForTimeout(2000);

  await page.locator('button:has-text("创建")').click();
  await page.waitForTimeout(1000);

  // 名称 (input[0])
  await page.locator('.v-dialog:visible input:visible').nth(0).fill('E2E-WebDAV-只读');

  // 类型 → WEBDAV (input[1] 是 select)
  await page.locator('.v-dialog:visible .v-select').first().click();
  await page.waitForTimeout(500);
  await page.locator('.v-menu .v-list-item:has-text("WEBDAV")').click();
  await page.waitForTimeout(800);

  // URL (input[2]), 用户名 (input[3]), 密码 (input[4])
  await page.locator('.v-dialog:visible input:visible').nth(2).fill(WEBDAV.url);
  await page.locator('.v-dialog:visible input:visible').nth(3).fill(WEBDAV.username);
  await page.locator('.v-dialog:visible input:visible').nth(4).fill(WEBDAV.password);

  // 提交
  await page.locator('.v-dialog:visible button:has-text("创建")').click();
  await page.waitForTimeout(2000);

  await expect(page.locator('text=E2E-WebDAV-只读')).toBeVisible({ timeout: 5000 });
});

// ─── 2. 设置页添加 MinIO 存储节点 ───
test('设置页 — 添加 MinIO 输出存储节点', async ({ page }) => {
  test.skip(!MINIO.accessKey || !MINIO.secretKey, 'MinIO E2E credentials are not configured');
  await page.goto(`${FRONTEND}/settings/storage`);
  await page.waitForTimeout(2000);

  await page.locator('button:has-text("创建")').click();
  await page.waitForTimeout(1000);

  // 名称
  await page.locator('.v-dialog:visible input:visible').nth(0).fill('E2E-MinIO-输出');

  // 类型 → MINIO
  await page.locator('.v-dialog:visible .v-select').first().click();
  await page.waitForTimeout(500);
  await page.locator('.v-menu .v-list-item:has-text("MINIO")').click();
  await page.waitForTimeout(800);

  // MINIO 表单结构：按位置填（跳过 number/checkbox）
  // 截图确认：input[0]=名称, input[2]=Endpoint, input[3]=AccessKey, input[4]=SecretKey, input[5]=Bucket
  // 注意：number 和 checkbox 要跳过
  const dialogInputs = page.locator('.v-dialog:visible input:visible');
  const count = await dialogInputs.count();
  const fillMap: Record<number, string> = {};
  
  // 先探测每个 input 的 type 和 label
  for (let i = 1; i < count; i++) {
    const input = dialogInputs.nth(i);
    const type = await input.getAttribute('type').catch(() => 'text');
    if (type === 'checkbox' || type === 'number') continue;
    const label = await page.locator('.v-dialog:visible .v-label').nth(i).textContent().catch(() => '');
    if (label?.includes('Endpoint') || label?.includes('URL')) fillMap[i] = MINIO.endpoint;
    else if (label?.includes('Access') || label?.includes('用户名')) fillMap[i] = MINIO.accessKey;
    else if (label?.includes('Secret') || label?.includes('密码')) fillMap[i] = MINIO.secretKey;
    else if (label?.includes('Bucket') || label?.includes('桶')) fillMap[i] = MINIO.bucket;
  }
  
  for (const [idx, val] of Object.entries(fillMap)) {
    await dialogInputs.nth(parseInt(idx)).fill(val);
  }

  // 提交
  await page.locator('.v-dialog:visible button:has-text("创建")').click();
  await page.waitForTimeout(2000);

  await expect(page.locator('text=E2E-MinIO-输出')).toBeVisible({ timeout: 5000 });
});

// ─── 3. Library 资产详情 — AI 分析按钮 ───
test('Library — AI 分析按钮可见且弹出弹窗', async ({ page }) => {
  await page.goto(`${FRONTEND}/`);
  await page.waitForTimeout(2000);

  // 点第一个资产卡片进入详情
  const cards = page.locator('.asset-card, .lib-card, [class*="card"]');
  if (await cards.count() > 0) {
    await cards.first().click();
  } else {
    const resp = await page.request.get('http://localhost:8090/api/assets/summaries');
    const assets = await resp.json();
    const book = assets.find((a: any) => a.mediaType === 'BOOK');
    if (book) await page.goto(`${FRONTEND}/asset/${book.id}`);
  }
  await page.waitForTimeout(3000);

  // AI 分析按钮
  const aiBtn = page.locator('button[title="AI 分析"]');
  await expect(aiBtn).toBeVisible({ timeout: 8000 });
  await aiBtn.click();

  // 弹窗
  const dialog = page.locator('.v-dialog:visible');
  await expect(dialog).toBeVisible({ timeout: 10000 });
  await expect(dialog.locator('.v-card-title')).toContainText('AI', { timeout: 5000 });

  await page.keyboard.press('Escape');
});

// ─── 4. 设置页 — LLM 配置 ───
test('设置页 — LLM 配置切换', async ({ page }) => {
  await page.goto(`${FRONTEND}/settings/llm`);
  await page.waitForTimeout(1500);

  const radios = page.locator('.v-radio');
  await expect(radios.first()).toBeVisible({ timeout: 5000 });
  expect(await radios.count()).toBeGreaterThanOrEqual(2);

  // 切换到 OpenAI
  const openai = page.locator('.v-radio:has-text("OpenAI") input');
  if (await openai.count() > 0) {
    await openai.click();
    await page.waitForTimeout(500);
    await expect(page.locator('input[type="password"]')).toBeVisible({ timeout: 3000 });
  }

  // 切换回 Ollama
  const ollama = page.locator('.v-radio:has-text("Ollama") input');
  if (await ollama.count() > 0) {
    await ollama.click();
  }
});

// ─── 5. 清理 ───
test('清理 — 删除测试存储节点', async ({ page }) => {
  await page.goto(`${FRONTEND}/settings/storage`);
  await page.waitForTimeout(2000);

  for (const name of ['E2E-WebDAV-只读', 'E2E-MinIO-输出']) {
    const el = page.locator(`text=${name}`);
    if (await el.count() > 0) {
      // 找到删除按钮（同一行的 mdi-delete）
      const parent = el.first().locator('xpath=ancestor::*[self::div or self::tr][1]');
      const del = parent.locator('button:has(.mdi-delete)').first();
      if (await del.count() > 0) {
        await del.click();
        await page.waitForTimeout(500);
        const confirm = page.locator('.v-dialog:visible button:has-text("确认"), .v-dialog:visible button:has-text("删除")');
        if (await confirm.count() > 0) {
          await confirm.click();
          await page.waitForTimeout(1000);
        }
      }
    }
  }
});
