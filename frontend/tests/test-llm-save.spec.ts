import { test, expect } from '@playwright/test';

test('保存 Ollama 配置', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/llm');
  await page.waitForTimeout(3000);
  
  // 选择 Ollama（点击 label 而不是 input）
  await page.locator('text=Ollama').first().click();
  await page.waitForTimeout(500);
  
  // 找 Ollama 地址输入框 - 用 label 定位
  const urlField = page.locator('label:has-text("Ollama 地址") + input, label:has-text("Ollama 地址") ~ input').first();
  if (await urlField.count() > 0) {
    await urlField.clear();
    await urlField.fill('http://192.168.0.121:11434');
  } else {
    // 换种方式：找到有 Ollama 地址 label 的输入框
    const allInputs = await page.evaluate(() => {
      const labels = document.querySelectorAll('label');
      const results: {text: string, forId: string}[] = [];
      labels.forEach(l => {
        if (l.textContent?.includes('Ollama') || l.textContent?.includes('Base URL')) {
          results.push({ text: l.textContent?.trim() || '', forId: l.getAttribute('for') || '' });
        }
      });
      return results;
    });
    console.log(`Label info: ${JSON.stringify(allInputs)}`);
    
    // 直接用 Vuetify 的 v-text-field 方式
    await page.fill('input[placeholder*="11434"]', 'http://192.168.0.121:11434');
  }
  
  await page.waitForTimeout(500);
  
  // 点击加载模型列表
  await page.locator('button:has-text("加载"), button:has-text("刷新")').first().click();
  await page.waitForTimeout(3000);
  
  // 选择 qwen3.5:9b 模型
  await page.locator('text=qwen3.5:9b').first().click();
  await page.waitForTimeout(500);
  
  // 保存
  await page.locator('button:has-text("保存配置")').click();
  await page.waitForTimeout(2000);
  
  // 验证
  const config = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/settings/llm');
    return res.json();
  });
  console.log(`Saved config: ${JSON.stringify(config)}`);
  
  expect(config.provider).toBe('ollama');
  expect(config.baseUrl).toBe('http://192.168.0.121:11434');
  expect(config.modelName).toContain('qwen3.5');
});
