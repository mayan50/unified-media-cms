import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('后端校验：无连线模板被拒绝', async ({ page }) => {
  const result = await page.evaluate(async () => {
    const res = await fetch('http://localhost:8090/api/templates', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        name: '空模板',
        description: '无连线',
        graphPayload: { nodes: [{ id: 'n1', name: 'TxtExtractorNode', type: 'processing' }], edges: [] },
        isDefault: false
      })
    });
    return { status: res.status, data: await res.json() };
  });
  
  console.log(`[Reject] Status: ${result.status}, Message: ${result.data?.message}`);
  expect([400, 500], '无连线模板应被拒绝').toContain(result.status);
  expect(result.data?.message, '错误信息应提到连线').toContain('连线');
});

test('后端校验：有连线的正确模板能创建', async ({ page }) => {
  const result = await page.evaluate(async () => {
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
  });
  
  console.log(`[Create] Status: ${result.status}, Name: ${result.data?.name}`);
  expect(result.status, '有连线的模板应能创建').toBe(200);
  expect(result.data?.name).toBe('完整小说处理流水线');
  
  // 验证前端显示
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  const bodyText = await page.locator('body').innerText();
  expect(bodyText.includes('完整小说处理流水线'), '模板列表应显示新模板').toBeTruthy();
  expect(bodyText.includes('4') || bodyText.includes('TxtExtractor'), '模板卡片应显示节点数').toBeTruthy();
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});

test('前端：打开模板编辑器验证连线', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/templates');
  await page.waitForTimeout(3000);
  
  // 点击模板卡片进入编辑
  await page.locator('text=完整小说处理流水线').first().click();
  await page.waitForTimeout(3000);
  
  const url = page.url();
  console.log(`[Template Editor] URL: ${url}`);
  
  // 检查是否有 VueFlow 画布和节点
  const flowInfo = await page.evaluate(() => {
    const nodes = document.querySelectorAll('.vue-flow__node');
    const edges = document.querySelectorAll('.vue-flow__edge');
    const nodeTexts: string[] = [];
    nodes.forEach(n => nodeTexts.push(n.textContent?.trim()?.substring(0, 30) || ''));
    return {
      nodeCount: nodes.length,
      edgeCount: edges.length,
      nodeTexts: nodeTexts.slice(0, 5)
    };
  });
  
  console.log(`[Template Editor] Nodes: ${flowInfo.nodeCount}, Edges: ${flowInfo.edgeCount}`);
  console.log(`[Template Editor] Node texts: ${JSON.stringify(flowInfo.nodeTexts)}`);
  
  expect(flowInfo.nodeCount, '画布上应有4个节点').toBe(4);
  expect(flowInfo.edgeCount, '画布上应有3条连线').toBe(3);
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
