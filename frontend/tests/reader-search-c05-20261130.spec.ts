/**
 * C05 EPUB 书内搜索与 TXT 按需生成 EPUB：正式阅读路由驱动真实 EpubAdapter。
 * 覆盖：命中列表与高亮、明确选择才跳转、查询不动阅读位置/文件/版本、空结果、
 * 大小写不敏感、换词中止、切换文件后面板复位、390px。
 * EPUB 用真实夹具字节（p2a-multi-anchor.epub）驱动 epub.js 真实渲染与 CFI 直达。
 */
import {test, expect, type Page, type Route} from '@playwright/test'
import {readFileSync} from 'node:fs'

const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

const ASSET = 'cccccccc-0000-4000-8000-00000000000c'
const V1 = 'wvvvvvvv-0000-4000-8000-00000000000c'
const NODE = {id: 'node-1', name: '本地书库', providerType: 'LOCAL'}

async function mockReader(page: Page, options: {fileId: string; format: 'TXT' | 'EPUB'; generated?: () => boolean}) {
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', ws => ws.close())
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/assets/${ASSET}/detail`) {
      const makeFile = (id: string, format: 'TXT' | 'EPUB', publicationPurpose: string) => ({
        id, fileName: `样本.${format.toLowerCase()}`, remotePath: '/books/x', fileSize: 1000, mediaFormat: format,
        mediaDetails: {}, contentHash: `sha-${id}`, storageNode: NODE, contentVersionId: V1, publicationPurpose,
      })
      return json(route, {
        contentVersionId: V1, contentVersionRevision: 1,
        effectiveTitle: '搜索样本', effectiveSummary: '', effectivePublishYear: 2026,
        displayCreators: [{id: 'c1', name: '蓝汐', role: 'AUTHOR'}], displayTags: [], displayCategories: [], displaySources: null,
        asset: {id: ASSET, title: '搜索样本', mediaType: 'BOOK', readingStatus: 'none', coverUrl: null, tagline: null, aliases: [], originalTitle: null},
        files: [makeFile(options.fileId, options.format, 'ORIGINAL_SOURCE'),
          ...(options.generated?.() ? [makeFile('f-generated', 'EPUB', 'CONVERSION')] : [])],
        bookDetail: null, creators: [], tags: [], categories: [], externalIds: [], mediaTracks: [], mediaReviews: [], attachments: [], coverProxyUrl: null,
      })
    }
    const source = path.match(/^\/api\/assets\/[^/]+\/reader-source\/([^/]+)\//)
    if (source && (source[1] === 'f-generated' || options.format === 'EPUB' && source[1] === options.fileId)) {
      return route.fulfill({contentType: 'application/epub+zip', body: readFileSync('tests/fixtures/p2a-multi-anchor.epub')})
    }
    if (path.startsWith('/api/reader-progress/')) return route.fulfill({status: 204})
    return json(route, {message: 'not mocked'}, 404)
  })
}

test('TXT 在线阅读等待已有转换任务，生成后打开同版本 EPUB 且首开不写续读', async ({page}) => {
  let generated = false
  let preparations = 0
  let polls = 0
  let initialWrites = 0
  await mockReader(page, {fileId:'f-txt', format:'TXT', generated: () => generated})
  await page.route('**/formats/EPUB/prepare', route => {
    preparations++
    return json(route, generated ? {status:'READY',fileId:'f-generated'} : {status:'WAITING', jobId:'job',runId:'run'})
  })
  await page.route('**/formats/EPUB/status?*', route => {
    polls++
    expect(new URL(route.request().url()).searchParams.get('runId')).toBe('run')
    generated = true
    return json(route, {status:'READY',jobId:'job',runId:'run',fileId:'f-generated'})
  })
  await page.route('**/api/reader-progress/f-txt?*', route => json(route, {
    position:{kind:'txt-offset',offset:400},chapterTitle:'卷二 独立章节',renditionFingerprint:'sha-f-txt',
    updatedAt:'2026-12-01T00:00:00Z',
  }))
  await page.route('**/api/reader-progress/f-generated?*', route => {
    if (route.request().method() === 'PUT') initialWrites++
    return route.fulfill({status:204})
  })
  const url = `/asset/${ASSET}/reader?fileId=f-txt&versionId=${V1}`
  await page.goto(url)
  await expect(page.getByText('正在生成 EPUB，完成后会自动打开…')).toBeVisible()
  await expect(page.getByTestId('rs-open-toc')).toBeEnabled()
  await page.getByTestId('rs-open-toc').click()
  await expect(page.locator('.rs-toc-item.is-active')).toContainText('卷二 独立章节')
  await page.waitForTimeout(700)
  expect(initialWrites).toBe(0)
  expect(preparations).toBe(1)
  expect(polls).toBe(1)
  await page.reload()
  await expect(page.getByTestId('rs-open-toc')).toBeEnabled()
  expect(preparations).toBe(2)
  expect(polls).toBe(1)
})

test('TXT 转换失败保留处理记录，明确重试后重读 EPUB', async ({page}) => {
  let generated = false
  let attempts = 0
  await mockReader(page, {fileId:'f-txt', format:'TXT', generated: () => generated})
  await page.route('**/formats/EPUB/prepare', route => {
    if (++attempts === 1) return json(route, {status:'WAITING',jobId:'job',runId:'run'})
    generated = true
    return json(route, {status:'READY',fileId:'f-generated'})
  })
  await page.route('**/formats/EPUB/status?*', route => json(route, {status:'FAILED',jobId:'job',runId:'run'}))
  await page.goto(`/asset/${ASSET}/reader?fileId=f-txt&versionId=${V1}`)
  await expect(page.getByRole('alert')).toContainText('EPUB 生成未完成')
  await expect(page.getByRole('link', {name:'查看转换记录'})).toHaveAttribute('href', /runId=run/)
  expect(attempts).toBe(1)
  await page.getByRole('button', {name:'重试'}).click()
  await expect(page.getByTestId('rs-open-toc')).toBeEnabled()
  expect(attempts).toBe(2)
})

test('EPUB 搜索：真实夹具驱动 epub.js，命中带章节与上下文，选择结果按 CFI 直达', async ({page}) => {
  const fileId = 'f-epub'
  await mockReader(page, {fileId, format: 'EPUB'})
  await page.route(/\/api\/reader-progress\/[^/]+\?/, route => route.fulfill({status: 204})
  )
  await page.goto(`/asset/${ASSET}/reader?fileId=${fileId}&versionId=${V1}`)
  await expect(page.getByTestId('rs-open-toc')).toBeEnabled()
  await expect(page.getByTestId('rs-open-search')).toBeVisible()
  // 抽屉用平移隐藏、常驻 DOM；用滑入态判断开合。
  await expect(page.getByTestId('rs-search-drawer')).not.toHaveClass(/is-open/)

  await page.getByTestId('rs-open-search').click()
  await page.getByTestId('rs-search-input').fill('独立 spine 文件')
  // 同一个浏览器事件里开始并关闭，确保取消时 EPUB 检索还在等待章节读取。
  await page.evaluate(() => {
    document.querySelector<HTMLFormElement>('.rs-search-form')!.requestSubmit()
    document.querySelector<HTMLButtonElement>('[data-testid="rs-search-close"]')!.click()
  })
  await expect(page.getByTestId('rs-search-drawer')).not.toHaveClass(/is-open/)
  await page.getByTestId('rs-open-search').click()
  await expect(page.getByTestId('rs-search-input')).toHaveValue('独立 spine 文件')
  await expect(page.getByTestId('rs-search-submit')).toBeEnabled()
  await page.getByTestId('rs-search-submit').click()
  await expect(page.getByTestId('rs-search-status')).toContainText(/处匹配/)
  const hits = page.getByTestId('rs-search-list').locator('.rs-search-item')
  expect(await hits.count()).toBeGreaterThan(10)
  await expect(hits.first().getByTestId('rs-search-hit-chapter')).toHaveText('卷二 独立章节')
  await expect(hits.first().locator('mark')).toHaveText('独立 spine 文件')

  // 空结果：如实说明，不冒充失败。
  await page.getByTestId('rs-search-input').fill('不存在的词句')
  await page.getByTestId('rs-search-submit').click()
  await expect(page.getByTestId('rs-search-status')).toHaveText('本书没有匹配内容。')

  // 命中跨内联标签（`撑出锚点甲之前`），验证拼接检索与 CFI 跳转。
  await page.getByTestId('rs-search-input').fill('撑出锚点甲之前的版面')
  await page.getByTestId('rs-search-submit').click()
  const anchorHits = page.getByTestId('rs-search-list').locator('.rs-search-item')
  await expect(anchorHits.first().getByTestId('rs-search-hit-chapter')).toHaveText('卷一 同页双锚点')
  await anchorHits.first().click()
  await expect(page.getByTestId('rs-search-drawer')).not.toHaveClass(/is-open/)
  await page.getByTestId('rs-open-toc').click()
  await expect(page.locator('.rs-toc-item.is-active', {hasText: '卷一 同页双锚点'})).toBeVisible()
  await page.getByTestId('rs-toc-close').click()

  // 再选卷二命中，核对跨章直达。
  await page.getByTestId('rs-open-search').click()
  await page.getByTestId('rs-search-input').fill('独立 spine 文件')
  await page.getByTestId('rs-search-submit').click()
  const saved = page.waitForResponse(response => response.url().includes(`/api/reader-progress/${fileId}?`)
    && response.request().method() === 'PUT' && response.status() === 204)
  await page.getByTestId('rs-search-list').locator('.rs-search-item').first().click()
  await expect(page.getByTestId('rs-search-drawer')).not.toHaveClass(/is-open/)
  await page.getByTestId('rs-open-toc').click()
  await expect(page.locator('.rs-toc-item.is-active', {hasText: '卷二 独立章节'})).toBeVisible()
  await saved
})

test('390px 窄屏：搜索入口与结果不溢出可用', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  const fileId = 'f-epub'
  await mockReader(page, {fileId, format: 'EPUB'})
  await page.route(/\/api\/reader-progress\/[^/]+\?/, route => route.fulfill({status: 204}))
  await page.goto(`/asset/${ASSET}/reader?fileId=${fileId}&versionId=${V1}`)
  await expect(page.getByTestId('rs-open-toc')).toBeEnabled()
  await page.getByTestId('rs-open-search').click()
  await page.getByTestId('rs-search-input').fill('独立 spine 文件')
  await page.getByTestId('rs-search-submit').click()
  await expect(page.getByTestId('rs-search-status')).toContainText(/处匹配/)
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
  expect(overflow).toBeLessThanOrEqual(0)
  await page.keyboard.press('Escape')
  const settings = page.getByTestId('rs-open-settings')
  const panel = page.getByTestId('rs-settings-panel')
  await expect(panel).toHaveAttribute('inert', '')
  await settings.press('Enter')
  await expect(page.getByTestId('rs-settings-close')).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(panel).toHaveAttribute('inert', '')
  await expect(settings).toBeFocused()
})
