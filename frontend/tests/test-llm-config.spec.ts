import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('LLM 配置 - Ollama 模型下拉', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/llm');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[LLM] Initial page: ${bodyText.substring(0, 500)}`);
  
  // 选择 Ollama
  const ollamaRadio = page.locator('input[value="ollama"]');
  if (await ollamaRadio.count() > 0) {
    await ollamaRadio.click();
    await page.waitForTimeout(500);
  }
  
  // 填写 Ollama 地址
  const urlInput = page.locator('input').filter({ hasText: '' }).nth(1);
  // 找到 Base URL 输入框
  const inputs = await page.locator('input[type="text"], input:not([type])').all();
  for (const inp of inputs) {
    const placeholder = await inp.getAttribute('placeholder');
    if (placeholder && placeholder.includes('11434')) {
      await inp.clear();
      await inp.fill('http://192.168.0.121:11434');
      break;
    }
  }
  await page.waitForTimeout(500);
  
  // 点击加载模型列表
  const loadBtn = page.locator('button:has-text("加载模型列表"), button:has-text("刷新模型列表")');
  if (await loadBtn.count() > 0) {
    await loadBtn.click();
    await page.waitForTimeout(3000);
    
    const bodyAfter = await page.locator('body').innerText();
    console.log(`[LLM] After loading models: ${bodyAfter.substring(0, 800)}`);
    
    // 应该能看到模型列表
    const hasModels = bodyAfter.includes('deepseek') || bodyAfter.includes('qwen');
    console.log(`[LLM] Has model names: ${hasModels}`);
  }
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('保存 Ollama 配置', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/llm');
  await page.waitForTimeout(3000);
  
  // 选择 Ollama
  await page.locator('input[value="ollama"]').click().catch(() => {});
  await page.waitForTimeout(500);
  
  // 找地址输入框并填写
  const inputs = await page.locator('input').all();
  for (const inp of inputs) {
    const ph = await inp.getAttribute('placeholder') || '';
    const label = await inp.getAttribute('aria-label') || '';
    if (ph.includes('11434') || label.includes('Ollama')) {
      await inp.clear();
      await inp.fill('http://192.168.0.121:11434');
      break;
    }
  }
  
  // 填写模型名
  const modelInput = page.locator('input[placeholder*="qwen"]');
  if (await modelInput.count() > 0) {
    await modelInput.clear();
    await modelInput.fill('qwen3.5:9b');
  }
  
  // 点击保存
  const saveBtn = page.locator('button:has-text("保存")');
  await saveBtn.click();
  await page.waitForTimeout(2000);
  
  // 验证配置已保存
  const config = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/settings/llm');
    return res.json();
  });
  console.log(`[LLM] Saved config: ${JSON.stringify(config)}`);
  
  expect(config.provider).toBe('ollama');
  expect(config.baseUrl).toBe('http://192.168.0.121:11434');
  expect(config.modelName).toBeTruthy();
});
