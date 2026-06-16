import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('创建作业 - 完整交互', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 点击创建作业
  await page.locator('button:has-text("创建作业")').click();
  await page.waitForTimeout(2000);
  
  // 1. 填写作业名称
  const nameInput = page.getByRole('textbox', { name: '作业名称' });
  await nameInput.fill('WebDAV小说处理-本地输出');
  await page.waitForTimeout(500);
  
  // 2. 选择模板 - 通过 label 文本定位
  const templateSelect = page.getByRole('combobox', { name: '流水线模板' });
  await templateSelect.click();
  await page.waitForTimeout(1000);
  await page.getByText('完整小说处理流水线').click();
  await page.waitForTimeout(500);
  
  // 3. 选择输入存储节点 - StoragePathSelector 组件
  // 先点击输入路径区域
  const inputNodeSelect = page.getByRole('combobox', { name: /输入目录|存储节点/ });
  if (await inputNodeSelect.count() > 0) {
    await inputNodeSelect.click();
    await page.waitForTimeout(1000);
    await page.getByText('WebDAV-只读源').click();
    await page.waitForTimeout(500);
  }
  
  // 填写输入路径
  const inputPathInput = page.getByRole('textbox', { name: /路径/ });
  if (await inputPathInput.count() > 0) {
    await inputPathInput.fill('/');
  }
  
  // 4. 选择输出存储节点
  const outputNodeSelect = page.getByRole('combobox', { name: /输出目录|存储节点/ });
  if (await outputNodeSelect.count() > 0) {
    await outputNodeSelect.click();
    await page.waitForTimeout(1000);
    await page.getByText('本地存储').click();
    await page.waitForTimeout(500);
  }
  
  // 填写输出路径
  if (await inputPathInput.count() > 0) {
    await inputPathInput.fill('/');
  }
  
  // 截取当前状态
  const formState = await page.evaluate(() => {
    const dialog = document.querySelector('.v-dialog');
    if (!dialog) return 'No dialog';
    // 获取所有表单值
    const inputs = dialog.querySelectorAll('input');
    const values: Record<string, string> = {};
    inputs.forEach(i => {
      const label = i.getAttribute('aria-label') || i.getAttribute('placeholder') || i.id;
      values[label] = i.value;
    });
    return JSON.stringify(values);
  });
  console.log(`[Form State] ${formState}`);
  
  // 5. 提交
  // 在 dialog 内部找创建按钮
  const dialog = page.locator('.v-dialog');
  const submitBtn = dialog.locator('button:has-text("创建作业")');
  await submitBtn.click();
  await page.waitForTimeout(3000);
  
  // 验证
  const afterSubmit = await page.locator('body').innerText();
  console.log(`[After Submit] ${afterSubmit.substring(0, 500)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
