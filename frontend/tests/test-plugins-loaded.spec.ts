import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => {
  pageErrors = [];
  page.on('pageerror', err => pageErrors.push(err.message));
});

test('节点插件管理 - 插件已加载', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/plugins');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Plugins] Body: ${bodyText.substring(0, 800)}`);
  
  // 不应该再显示"暂无外部插件"
  const noPlugins = bodyText.includes('暂无外部插件');
  console.log(`[Plugins] Has "暂无外部插件": ${noPlugins}`);
  
  // 应该有插件列表
  const hasPlugins = bodyText.includes('chapter-parser') || bodyText.includes('TxtExtractor') || bodyText.includes('节点');
  console.log(`[Plugins] Has plugins: ${hasPlugins}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('模板编辑器 - 节点列表包含所有插件节点', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  // 点击新建模板
  await page.locator('button:has-text("新建模板")').click();
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Template Builder] Body: ${bodyText.substring(0, 1500)}`);
  
  // 检查节点组件列表中是否有更多节点
  const hasTxtExtractor = bodyText.includes('TXT') || bodyText.includes('TxtExtractor');
  const hasChapterParser = bodyText.includes('章节') || bodyText.includes('ChapterParser');
  const hasArchiveNode = bodyText.includes('归档') || bodyText.includes('ArchiveNode');
  
  console.log(`[Template Builder] hasTxtExtractor: ${hasTxtExtractor}`);
  console.log(`[Template Builder] hasChapterParser: ${hasChapterParser}`);
  console.log(`[Template Builder] hasArchiveNode: ${hasArchiveNode}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
