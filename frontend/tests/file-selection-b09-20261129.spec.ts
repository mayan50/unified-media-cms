/**
 * B09 文件全选上限与部分选中说明（全模拟 API，独立端口 5236）。
 * 只验证“选了多少、范围是什么、能否取消/清空”，不触碰真实存储。
 */
import {test, expect, type Page} from '@playwright/test'

const json = (route: any, body: unknown, status = 200) => route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

const files = Array.from({length: 250}, (_, index) => {
  const name = `f-${String(index + 1).padStart(3, '0')}.txt`
  return {name, path: `/books/${name}`, is_dir: false, size: 1000, modifiedAt: 1000}
})

async function mockFiles(page: Page, submits: any[]) {
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/storage-nodes') {
      return json(route, [{id: 'local', name: '测试存储', providerType: 'LOCAL', isReadonly: false, isMaintaining: false, sourceFileOperationsSupported: true, sourceDirectoryOperationsSupported: true}])
    }
    if (path.endsWith('/default-policy')) return json(route, {inputFormats: ['TXT']})
    if (path.endsWith('/browse')) return json(route, files)
    if (path === '/api/files/operations/submit') {
      const body = JSON.parse(route.request().postData() ?? '{}')
      submits.push(body)
      return json(route, {items: (body.paths ?? []).map((value: string) => ({path: value, completed: true, reason: null, destination: null, name: null}))})
    }
    return json(route, [])
  })
}

test('B09 全选到 200 上限时说明已选数量与范围，可取消或清空', async ({page}) => {
  const submits: any[] = []
  await mockFiles(page, submits)
  await page.goto('/workshop/files?node=local&path=/books')

  const header = page.getByLabel('选择当前筛选中的文件')
  // 250 项里只能选 200，表头不会变成“已全选”，点击后应是半选。
  await header.click()

  const summary = page.getByTestId('selection-summary')
  await expect(summary).toContainText('已选 200 项')
  await expect(summary).toContainText('当前目录的文件（不含子文件夹）')
  // 上限必须直说：选了多少、还差多少，而不是静默截断。
  await expect(page.getByTestId('selection-limit')).toContainText('已达 200 项上限')
  await expect(page.getByTestId('selection-limit')).toContainText('还有 50 项未选中')
  // 部分选中状态：表头为半选，未选中项不可再勾。
  await expect(header).toHaveJSProperty('indeterminate', true)
  await expect(page.getByLabel('选择f-201.txt')).toBeDisabled()

  // 随手取消一项：上限提示消失，数量同步。
  await page.getByLabel('选择f-001.txt').uncheck()
  await expect(summary).toContainText('已选 199 项')
  await expect(page.getByTestId('selection-limit')).toHaveCount(0)

  // 一键清空，回到未选状态。
  await page.getByTestId('selection-clear').click()
  await expect(page.getByTestId('selection-summary')).toHaveCount(0)
  await expect(header).not.toBeChecked()
  await expect(header).toHaveJSProperty('indeterminate', false)

  // 重新全选后提交：请求范围就是当前目录的前 200 项，不含第 201 项及以后。
  await header.click()
  await page.getByRole('button', {name: '删除所选（200）'}).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText('确认要删除这 200 个源文件吗？')
  await dialog.getByRole('button', {name: '删除', exact: true}).click()
  await expect.poll(() => submits.length).toBe(1)
  expect(submits[0].action).toBe('DELETE')
  expect(submits[0].paths).toHaveLength(200)
  expect(submits[0].paths[0]).toBe('/books/f-001.txt')
  expect(submits[0].paths[199]).toBe('/books/f-200.txt')
  await expect(page.getByTestId('selection-summary')).toHaveCount(0)
})
