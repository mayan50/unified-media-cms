import { test, expect } from '@playwright/test';
let pageErrors: string[] = [];
test.beforeEach(async ({ page }) => { page.on('pageerror', err => pageErrors.push(err.message)); });

test('创建作业 - force click', async ({ page }) => {
  await page.goto('http://localhost:5173/workshop/pipeline/jobs');
  await page.waitForTimeout(3000);
  
  // 点击创建作业
  await page.locator('button:has-text("创建作业")').click();
  await page.waitForTimeout(2000);
  
  // 1. 填写作业名称
  await page.getByLabel('作业名称').fill('WebDAV小说处理-本地输出');
  await page.waitForTimeout(300);
  
  // 2. 选择模板 - 点击模板 select 的 label/activator 区域
  // Vuetify v-select 需要点击 .v-field__input 或 .v-field 来激活
  const dialog = page.locator('.v-dialog');
  
  // 点击模板 select 的外层容器
  const templateLabel = dialog.locator('label:has-text("流水线模板")');
  if (await templateLabel.count() > 0) {
    // 点击对应的 select field
    const forId = await templateLabel.getAttribute('for');
    if (forId) {
      const selectField = dialog.locator(`#${forId}`);
      await selectField.click({ force: true });
    } else {
      // 直接点击 label 旁边的 field
      await templateLabel.click();
    }
    await page.waitForTimeout(1000);
    
    // 选择模板项
    await page.locator('.v-list-item-title:has-text("完整小说处理流水线")').click();
    await page.waitForTimeout(500);
  }
  
  // 3. StoragePathSelector 组件 - 输入目录
  // 需要点击存储节点选择
  const inputNodeLabel = dialog.locator('text=输入目录').first();
  if (await inputNodeLabel.count() > 0) {
    // 找到输入目录附近的 select
    const inputSection = inputNodeLabel.locator('..');
    const inputSelect = inputSection.locator('.v-select').first();
    if (await inputSelect.count() > 0) {
      await inputSelect.click({ force: true });
      await page.waitForTimeout(1000);
      await page.getByText('WebDAV-只读源').click();
      await page.waitForTimeout(500);
    }
  }
  
  // 4. StoragePathSelector - 输出目录
  const outputNodeLabel = dialog.locator('text=输出目录').first();
  if (await outputNodeLabel.count() > 0) {
    const outputSection = outputNodeLabel.locator('..');
    const outputSelect = outputSection.locator('.v-select').first();
    if (await outputSelect.count() > 0) {
      await outputSelect.click({ force: true });
      await page.waitForTimeout(1000);
      await page.getByText('本地存储').click();
      await page.waitForTimeout(500);
    }
  }
  
  // 5. 点击创建
  const createBtn = dialog.locator('button:has-text("创建作业")');
  await createBtn.click({ force: true });
  await page.waitForTimeout(3000);
  
  const afterCreate = await page.locator('body').innerText();
  console.log(`[After Create] ${afterCreate.substring(0, 500)}`);
  
  expect(pageErrors.length, `Page errors: ${pageErrors.join('; ')}`).toBe(0);
});
