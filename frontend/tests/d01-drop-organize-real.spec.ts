import { test, expect } from '@playwright/test'
import { readFile, truncate, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'

test('D01 拖入 EPUB 和 PDF，真实整理后从任务打开两种成品', async ({ page, request }) => {
  const root = process.env.CMS_D01_REAL_ROOT
  if (!root) throw new Error('D01 requires the isolated acceptance stack')

  const nodes = await (await request.get('/api/storage-nodes')).json()
  const local = nodes.find((node: { providerType: string; isReadonly: boolean }) =>
    node.providerType === 'LOCAL' && !node.isReadonly)
  expect(local).toBeTruthy()
  const library = await request.post('/api/libraries', {
    data: { name: 'D01 成品验收库', allowedMediaTypes: ['BOOK'], contentStorageNodeId: local.id, contentRoot: root },
  })
  expect(library.ok(), await library.text()).toBe(true)
  const settings = await request.put('/api/products/novel-organizer/settings', {
    data: { capabilities: { 'analysis.ai': false, 'metadata.jjwxc': false, 'metadata.douban': false }, retries: 0, exhausted: 'continue' },
  })
  expect(settings.ok(), await settings.text()).toBe(true)

  const samples = await Promise.all([
    { name: '多锚点目录夹具.epub', type: 'application/epub+zip', fixture: 'p2a-multi-anchor.epub' },
    { name: '扫描页验收样本.pdf', type: 'application/pdf', fixture: 'a09-jpx-scanned.pdf' },
  ].map(async sample => ({
    name: sample.name,
    type: sample.type,
    base64: (await readFile(resolve('tests/fixtures', sample.fixture))).toString('base64'),
  })))

  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.goto('/workshop/files')
  const dropZone = page.getByTestId('organizer-drop-zone')
  await expect(page.getByTestId('organizer-drop-input')).toHaveAttribute('accept', '.txt,.epub,.pdf')
  const staged = page.waitForResponse(response => response.url().endsWith('/staged-upload') &&
    response.request().method() === 'POST')
  await dropZone.evaluate((element, files) => {
    const transfer = new DataTransfer()
    for (const file of files) {
      const bytes = Uint8Array.from(atob(file.base64), character => character.charCodeAt(0))
      transfer.items.add(new File([bytes], file.name, { type: file.type }))
    }
    element.dispatchEvent(new DragEvent('drop', { dataTransfer: transfer, bubbles: true, cancelable: true }))
  }, samples)
  const staging = await staged
  expect(staging.ok(), await staging.text()).toBe(true)
  expect((await staging.json()).files).toHaveLength(2)
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByTestId('organizer-confirm-summary')).toContainText('已勾选 2 个文件')
  const details = dialog.getByTestId('selection-details')
  await details.locator('summary').click()
  for (const sample of samples) {
    await expect(details).toContainText(sample.name)
  }
  await expect(dialog).toContainText('D01 成品验收库')
  const submitted = page.waitForResponse(response => response.url().endsWith('/novel-organizer/start') &&
    response.request().method() === 'POST')
  await dialog.getByRole('button', { name: '开始整理', exact: true }).click()
  const submission = await submitted
  expect(submission.ok(), await submission.text()).toBe(true)
  const { jobId, runId } = await submission.json()
  await expect(page).toHaveURL(new RegExp(`/workshop/pipeline/jobs/${jobId}\\?runId=${runId}`))

  const runUrl = page.url()
  await expect.poll(async () => {
    const response = await request.get(`/api/pipeline/runs/${runId}`)
    expect(response.ok()).toBe(true)
    return (await response.json()).status
  }, { timeout: 100_000 }).toMatch(/^(SUCCESS|WARN)$/)

  for (const sample of samples) {
    await page.goto(runUrl)
    const row = page.getByRole('row').filter({ hasText: sample.name })
    await row.locator('.rt-link').click()
    await page.getByRole('link', { name: '阅读本次版本' }).click()
    await expect(page).toHaveURL(/\/reader/)
    if (sample.type === 'application/epub+zip') {
      const epub = page.frameLocator('.epub-reader iframe').first()
      await expect(epub.getByRole('heading', { name: '卷一 同页双锚点' })).toBeVisible()
      await expect(epub.getByText(/^卷一开场段落 1：/)).toBeVisible()
    } else {
      await expect(page.locator('canvas').first()).toBeVisible()
    }
  }
})

test('D01 浏览器暂存接近单文件和整批上传上限的本地样本', async ({ page }) => {
  test.skip(process.env.CMS_D01_LARGE !== '1', '仅在上传预算专项验收时生成大样本')
  const root = process.env.CMS_D01_REAL_ROOT!
  const files = await Promise.all([199, 199, 99].map(async (size, index) => {
    const path = resolve(root, `限额样本-${index}.txt`)
    await writeFile(path, '上传预算验收样本')
    await truncate(path, size * 1024 * 1024)
    return path
  }))

  await page.goto('/workshop/files')
  const picker = page.getByTestId('organizer-drop-pick')
  const input = page.getByTestId('organizer-drop-input')
  await expect(picker).toBeEnabled()
  const before = performance.now()
  const staged = page.waitForResponse(response => response.url().endsWith('/staged-upload') &&
    response.request().method() === 'POST', { timeout: 90_000 })
  await input.setInputFiles(files)
  const upload = await staged
  expect(upload.ok(), await upload.text()).toBe(true)
  const expectedBytes = 497 * 1024 * 1024
  const result = await upload.json()
  expect(result.files.reduce((sum: number, file: { size: number }) => sum + file.size, 0)).toBe(expectedBytes)
  console.log(`D01_BROWSER_STAGED: bytes=${expectedBytes}, elapsedMs=${Math.round(performance.now() - before)}`)
  const release = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/staged-upload') &&
    response.request().method() === 'DELETE')
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  expect((await release).ok()).toBe(true)
  await expect(dialog).toBeHidden()
})
