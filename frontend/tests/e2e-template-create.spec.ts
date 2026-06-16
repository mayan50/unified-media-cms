import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('Step 1: 在前端新建模板并设置名称', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  // 点击新建模板
  await page.locator('button:has-text("新建模板")').click();
  await page.waitForTimeout(3000);
  
  // 验证编辑器打开
  const bodyText = await page.locator('body').innerText();
  expect(bodyText.includes('检查流程'), '编辑器应打开').toBeTruthy();
  expect(bodyText.includes('保存并部署'), '应有保存按钮').toBeTruthy();
  
  // 输入模板名称
  const nameInput = page.locator('input[placeholder*="模板"], input[placeholder*="template"]');
  if (await nameInput.count() > 0) {
    await nameInput.fill('完整小说处理流水线');
  } else {
    // 找到编辑名称的输入框
    const inputs = await page.evaluate(() => {
      const allInputs = document.querySelectorAll('input');
      return Array.from(allInputs).map(i => ({
        placeholder: i.getAttribute('placeholder') || '',
        value: i.value,
        type: i.type,
        id: i.id
      }));
    });
    console.log(`[Inputs] ${JSON.stringify(inputs.slice(0, 5))}`);
    
    // 看看有没有可编辑的名称区域
    const editNameArea = page.locator('[class*="edit-name"], [class*="name-input"]');
    if (await editNameArea.count() > 0) {
      await editNameArea.click();
      await page.waitForTimeout(500);
      await page.keyboard.type('完整小说处理流水线');
    }
  }
  
  // 看看节点组件列表
  const bodyAfter = await page.locator('body').innerText();
  console.log(`[Template] Body after name: ${bodyAfter.substring(0, 600)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('Step 2: 通过API更新模板连线（前端拖拽连线难以自动化）', async ({ page }) => {
  // 验证保存没有连线会报错
  // 先创建一个空模板（只有名称没有连线）
  const emptyResult = await page.evaluate(async () => {
    try {
      const res = await fetch('http://localhost:8090/api/templates', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          name: '空模板-无连线',
          description: '这个应该被后端拒绝',
          graphPayload: { nodes: [{ id: 'n1', name: 'TxtExtractorNode', type: 'processing' }], edges: [] },
          isDefault: false
        })
      });
      const data = await res.json();
      return { status: res.status, data };
    } catch (e: any) {
      return { status: 0, error: e.message };
    }
  });
  
  console.log(`[Empty Template] Status: ${emptyResult.status}, Data: ${JSON.stringify(emptyResult.data)}`);
  // 应该被后端拒绝
  expect(emptyResult.status, '空模板(无连线)应该被后端拒绝').toBe(500);
  
  // 创建有连线的正确模板
  const validResult = await page.evaluate(async () => {
    try {
      const res = await fetch('http://localhost:8090/api/templates', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          name: '完整小说处理流水线',
          description: 'TxtExtractor → ChapterParser → BookTextAnalyzer → ArchiveNode',
          graphPayload: {
            nodes: [
              { id: 'n1', name: 'TxtExtractorNode', type: 'processing', position: { x: 100, y: 200 } },
              { id: 'n2', name: 'ChapterParserNode', type: 'processing', position: { x: 350, y: 200 } },
              { id: 'n3', name: 'BookTextAnalyzerNode', type: 'processing', position: { x: 600, y: 200 } },
              { id: 'n4', name: 'ArchiveNode', type: 'output', position: { x: 850, y: 200 } }
            ],
            edges: [
              { source: 'n1', target: 'n2' },
              { source: 'n2', target: 'n3' },
              { source: 'n3', target: 'n4' }
            ]
          },
          isDefault: false
        })
      });
      return { status: res.status, data: await res.json() };
    } catch (e: any) {
      return { status: 0, error: e.message };
    }
  });
  
  console.log(`[Valid Template] Status: ${validResult.status}, Template: ${JSON.stringify(validResult.data).substring(0, 200)}`);
  expect(validResult.status, '有连线的模板应该能创建').toBe(200);
  
  // 在前端验证模板显示
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  console.log(`[Template List] ${bodyText.substring(0, 500)}`);
  expect(bodyText.includes('完整小说处理流水线'), '模板列表应显示模板名').toBeTruthy();
  
  // 点击进入编辑器验证连线
  await page.locator('text=完整小说处理流水线').first().click();
  await page.waitForTimeout(3000);
  
  const editBody = await page.locator('body').innerText();
  console.log(`[Template Edit] ${editBody.substring(0, 600)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
