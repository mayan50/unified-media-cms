/**
 * C03 作品详情「文件与版本」：作品、内容版本、收藏库组与实际文件按真实归属集中展示。
 * 覆盖：单版本多格式、多版本+多库组、无可读文件、指定文件阅读、桌面与 390px 窄屏。
 * 另覆盖 C04：从服务器恢复上次的版本和位置，保留明确指定的文件。
 * 全模拟 API，不触碰 5297 主预览、真实库与真实书。
 */
import {test, expect, type Page, type Route} from '@playwright/test'
import {readFileSync} from 'node:fs'

const json = (route: Route, body: unknown, status = 200) =>
  route.fulfill({status, contentType: 'application/json', body: JSON.stringify(body)})

const ASSET = 'aaaaaaaa-0000-4000-8000-000000000001'
const V1 = 'vvvvvvvv-0000-4000-8000-000000000001'
const V2 = 'vvvvvvvv-0000-4000-8000-000000000002'
const NODE = {id: 'node-1', name: '本地书库', providerType: 'LOCAL'}

const file = (id: string, fileName: string, format: string, size: number, extra: Partial<{
  contentVersionId: string | null, publicationPurpose: string | null, storageNode: typeof NODE | null, sourceNodeName: string
}> = {}) => ({
  id, fileName, remotePath: `/books/${fileName}`, fileSize: size, mimeType: null, mediaFormat: format,
  mediaCategory: null, mediaDetails: extra.sourceNodeName ? {sourceNodeName: extra.sourceNodeName} : {},
  contentHash: `sha-${id}`, storageNode: extra.storageNode === undefined ? NODE : extra.storageNode,
  contentVersionId: extra.contentVersionId ?? null, publicationPurpose: extra.publicationPurpose ?? null,
})

const version = (id: string, logicalName: string, selected: boolean, extra: Partial<Record<string, unknown>> = {}) => ({
  id, logicalName, title: null, publisher: null, language: null, translator: null, isbn: null,
  characterCount: 120000, chapterCount: 12, selected, createdAt: '2026-11-20T10:00:00Z',
  titleOverride: null, summaryOverride: null, coverAttachmentId: null, rowVersion: 1,
  conversionRefresh: null, generatedCover: null, bodyState: 'AVAILABLE', sourceFormat: 'TXT', ...extra,
})

const group = (id: string, title: string, libraryName: string, mode: string, entries: number) => ({
  id, libraryId: `lib-${id}`, assetId: ASSET, title, workKey: 'w', groupKey: `g-${id}`, mediaType: 'BOOK',
  organizationMode: mode, syncState: 'SYNCED', status: 'ACTIVE', entryCount: entries, fileCount: entries,
  revision: 1, versionTraits: {}, libraryName, author: '蓝汐', hasCover: false,
})

type Fixture = {
  versions: unknown[]
  files: unknown[]
  groups?: unknown[]
  workMembers?: unknown[]
}

/** 模拟详情页所需的全部接口；unhandled 记录下来便于发现缺漏。 */
async function mockAsset(page: Page, fx: Fixture) {
  const unhandled: string[] = []
  const detail = (requestedVersion: string | null) => ({
    contentVersionId: requestedVersion ?? (fx.versions.find(v => (v as any).selected) as any)?.id ?? null,
    contentVersionRevision: 1,
    effectiveTitle: '双城样本', effectiveSummary: '同版本多格式与多版本归属的样本书。', effectivePublishYear: 2020,
    displayCreators: [{id: 'c1', name: '蓝汐', role: 'AUTHOR'}], displayTags: [], displayCategories: [], displaySources: null,
    asset: {id: ASSET, title: '双城样本', mediaType: 'BOOK', readingStatus: 'none', coverUrl: null, tagline: null, aliases: [], originalTitle: null},
    files: fx.files, bookDetail: {language: 'zh-CN', publisher: '样本社', pages: 300, wordCount: 120000, chapterCount: 12},
    creators: [{id: 'c1', name: '蓝汐', role: 'AUTHOR'}], tags: [], categories: [], externalIds: [],
    mediaTracks: [], mediaReviews: [], attachments: [], coverProxyUrl: null,
  })
  const versions = () => [...fx.versions]
  await page.route('https://fonts.googleapis.com/**', r => r.abort())
  await page.route('https://fonts.gstatic.com/**', r => r.abort())
  await page.routeWebSocket('**/ws', ws => ws.close())
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const url = new URL(route.request().url())
    const path = url.pathname
    if (path === `/api/assets/${ASSET}/detail`) return json(route, detail(url.searchParams.get('contentVersionId')))
    if (path === `/api/assets/${ASSET}/content-versions/${V2}/formats/EPUB/prepare`)
      return json(route, {status: 'READY', fileId: 'f-epub2'})
    if (path === `/api/assets/${ASSET}/content-versions` && route.request().method() === 'GET') return json(route, versions())
    const source = path.match(/^\/api\/assets\/[^/]+\/reader-source\/([^/]+)\//)
    if (source) return route.fulfill({status: 200, contentType: 'application/epub+zip', body: readFileSync('tests/fixtures/p2a-multi-anchor.epub')})
    if (path === `/api/assets/${ASSET}/content-versions/${V2}/selection` && route.request().method() === 'PUT') {
      fx.versions = fx.versions.map(v => ({...(v as object), selected: (v as {id: string}).id === V2}))
      return json(route, versions())
    }
    if (path === `/api/assets/${ASSET}/work-group`) return json(route, {id: null, revision: 0, selectedAssetId: ASSET, members: fx.workMembers ?? [{id: ASSET, title: '双城样本', authors: '蓝汐', publisher: null, isbn: null}]})
    if (path === `/api/assets/${ASSET}/work-group/suggestions`) return json(route, [])
    if (path === `/api/assets/${ASSET}/duplicates`) return json(route, [])
    if (path === `/api/assets/${ASSET}/recommendations`) return json(route, [])
    if (path === `/api/collections/by-asset/${ASSET}`) return json(route, fx.groups ?? [])
    if (path === '/api/system/dictionaries') return json(route, {})
    if (path.startsWith('/api/reader-progress/')) return route.fulfill({status: 204})
    if (path === '/api/languages' || path === '/api/creators' || path === '/api/categories' || path === '/api/tags') return json(route, [])
    if (path === '/api/processing-records') return json(route, {items: [], total: 0, page: 0, size: 20})
    if (path === '/api/assets/facets') return json(route, {formats: [], categories: [], completionStatuses: [], mediaTypes: ['BOOK']})
    if (path === `/api/assets/${ASSET}/series`) return json(route, {name: null, evidence: '', authorQualified: false, members: [], total: 0, page: 0, size: 20})
    unhandled.push(`${route.request().method()} ${path}`)
    return json(route, {message: 'not mocked'}, 404)
  })
  return {unhandled, fixture: fx}
}

test('C06 从作品返回后焦点只恢复一次，键盘可重开同一作品', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await mockAsset(page, {versions: [version(V1, '样本版本', true)], files: []})
  await page.route(/\/api\/assets\/query(?:\?.*)?$/, route =>
    json(route, {items: [{id: ASSET, title: '双城样本', mediaType: 'BOOK'}], total: 1}))
  const shelf = '/?q=双城'
  await page.goto(shelf)
  const card = page.getByTestId('lib-card')
  await card.press('Enter')
  await expect(page).toHaveURL(new RegExp(`/asset/${ASSET}`))
  await page.goBack()
  await expect(card).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(page).toHaveURL(new RegExp(`/asset/${ASSET}`))
  await page.goBack()
  await expect(card).toBeFocused()
  await page.reload()
  await expect(card).toBeVisible()
  await expect(card).not.toBeFocused()
})

test('C06 普通书卡勾选不占 Tab 顺序，鼠标悬停可直接勾选', async ({page}) => {
  await mockAsset(page, {versions: [], files: []})
  await page.route(/\/api\/assets\/query(?:\?.*)?$/, route =>
    json(route, {items: [{id: ASSET, title: '双城样本', mediaType: 'BOOK'}], total: 1}))
  await page.goto('/?q=双城')
  const card = page.getByTestId('lib-card')
  await card.hover()
  const checkbox = card.getByRole('checkbox')
  await checkbox.click()
  await expect(card).toHaveClass(/lib-card-selected/)
  await expect(checkbox).toHaveAttribute('tabindex', '0')
  await page.getByRole('button', {name: '取消选择'}).click()
  await expect(checkbox).toHaveAttribute('tabindex', '-1')
  await card.focus()
  await page.keyboard.press('Tab')
  await expect(checkbox).not.toBeFocused()
  await card.press('Space')
  await expect(checkbox).toBeChecked()
  await card.press('Space')
  await expect(checkbox).not.toBeChecked()
})

test('C06 书库区分慢加载、空库和筛选零结果，超时重试保留页码与排序', async ({page}) => {
  await mockAsset(page, {versions: [], files: []})
  await page.route('**/api/libraries', route => json(route, []))
  const asset = {id: ASSET, title: '双城样本', mediaType: 'BOOK'}
  let scenario: 'loading' | 'empty' | 'filter' | 'timeout' | 'loaded' = 'loading'
  let release!: () => void
  const delay = new Promise<void>(resolve => { release = resolve })
  await page.route(/\/api\/assets\/query(?:\?.*)?$/, async route => {
    if (scenario === 'loading') await delay
    if (scenario === 'timeout') {
      scenario = 'loaded'
      return json(route, {}, 504)
    }
    const setFormat = new URL(route.request().url()).searchParams.has('format')
    const empty = scenario === 'empty' || (scenario === 'filter' && setFormat)
    return json(route, {items: empty ? [] : [asset], total: empty ? 0 : 65})
  })

  await page.goto('/?type=BOOK', {waitUntil: 'domcontentloaded'})
  await expect(page.locator('.lib-page .v-progress-linear')).toBeVisible()
  await expect(page.locator('.lib-empty')).toHaveCount(0)
  release()
  await expect(page.getByTestId('lib-card')).toHaveCount(1)

  scenario = 'empty'
  await page.goto('/?type=BOOK')
  await expect(page.getByRole('button', {name: '前往工作台'})).toBeVisible()

  scenario = 'filter'
  await page.goto('/?type=BOOK&format=EPUB')
  await page.getByTestId('library-empty-clear-filters').click()
  await expect(page).toHaveURL(/\?type=BOOK$/)
  await expect(page.getByTestId('lib-card')).toHaveCount(1)

  scenario = 'timeout'
  await page.goto('/?type=BOOK&sort=title&page=2')
  const retry = page.getByRole('button', {name: '重试', exact: true})
  await expect(retry).toBeVisible()
  await expect(page.locator('.lib-empty')).toHaveCount(0)
  await retry.click()
  await expect(page.getByTestId('lib-card')).toHaveCount(1)
  await expect(page).toHaveURL(/\?type=BOOK&sort=title&page=2$/)
})

test('C04 从首页恢复上次阅读的版本，重开后保留位置，指定文件仍优先', async ({page}) => {
  const recentFile = 'f-last-read'
  await mockAsset(page, {
    versions: [version(V1, '默认.epub', true), version(V2, '上次.epub', false)],
    files: [file('f-default', '默认.epub', 'EPUB', 900, {contentVersionId: V1}),
      file(recentFile, '上次.epub', 'EPUB', 900, {contentVersionId: V2})],
  })
  const title = '双城样本'
  let location: Record<string, unknown> | null = null
  let saves = 0
  await page.route(/\/api\/assets\/query(?:\?.*)?$/, route => json(route, {items: [{id: ASSET, title, mediaType: 'BOOK'}], total: 1}))
  await page.route('**/api/libraries', route => json(route, []))
  await page.route(`**/api/assets/${ASSET}`, route => json(route, {id: ASSET}))
  await page.route(`**/api/reader-progress/${recentFile}?*`, async route => {
    expect(new URL(route.request().url()).searchParams.get('versionId')).toBe(V2)
    if (route.request().method() === 'PUT') {
      location = route.request().postDataJSON()
      saves++
      return route.fulfill({status: 204})
    }
    return location ? json(route, location) : route.fulfill({status: 204})
  })
  await page.route(/\/api\/reader-progress(?:\?.*)?$/, route => json(route, location ? [{
    assetId: ASSET, fileId: recentFile, versionId: V2, title, format: 'EPUB', location,
  }] : []))

  await page.goto(`/asset/${ASSET}/reader?fileId=${recentFile}&versionId=${V2}&returnTo=/`)
  await page.getByTestId('rs-open-toc').click()
  await page.locator('.rs-toc-item', {hasText:'卷二 独立章节'}).click()
  await expect.poll(() => saves).toBe(1)
  await page.getByTestId('rs-back').click()
  const continueReading = page.getByRole('region', {name: '继续阅读'})
  await expect(continueReading.getByRole('link', {name: /双城样本/})).toBeVisible()
  await page.evaluate(() => Object.keys(localStorage).filter(key => key.startsWith('cms.reader.v2.')).forEach(key => localStorage.removeItem(key)))
  await page.reload()
  await continueReading.getByRole('link', {name: /双城样本/}).click()
  await expect(page).toHaveURL(new RegExp(`fileId=${recentFile}&versionId=${V2}`))
  await page.getByTestId('rs-open-toc').click()
  await expect(page.locator('.rs-toc-item.is-active')).toContainText('卷二 独立章节')

  const resumed = page.waitForRequest(r => r.url().includes(`/reader-source/${recentFile}/`))
  await page.goto(`/asset/${ASSET}/reader`)
  await resumed
  const specified = page.waitForRequest(r => r.url().includes('/reader-source/f-default/'))
  await page.goto(`/asset/${ASSET}/reader?fileId=f-default&versionId=${V1}`)
  await specified
})

if (process.env.CMS_C04_ASSET) {
  test('C04 真实浏览器从隔离后端继续阅读', async ({browser, baseURL}) => {
    const {CMS_C04_ASSET: asset, CMS_C04_FILE: file, CMS_C04_VERSION: versionId,
      CMS_C04_OTHER_FILE: otherFile, CMS_C04_OTHER_VERSION: otherVersion} = process.env
    const first = await browser.newPage({baseURL})
    let epubFile!: string
    try {
      const source = first.waitForRequest(request => request.url().includes('/reader-source/'))
      await first.goto(`/asset/${asset}/reader?fileId=${file}&versionId=${versionId}`)
      const match = new URL((await source).url()).pathname.match(/reader-source\/([^/]+)\/[^/]+\.epub$/)
      expect(match?.[1]).toBeTruthy()
      epubFile = match![1]!
      expect(epubFile).not.toBe(file)
      await first.getByTestId('rs-open-toc').click()
      await first.locator('.rs-toc-item', {hasText:'第二章 继续阅读'}).click()
      await expect(first.getByTestId('rs-location-label')).toContainText('第二章 继续阅读')

      const scroller = first.locator('.rs-epub-host .epub-container')
      const scrollTop = () => scroller.evaluate(element => element.scrollTop)
      const start = await scrollTop()
      await scroller.hover()
      await first.mouse.wheel(0, 260)
      await expect.poll(scrollTop).toBeGreaterThan(start)
      const afterWheel = await scrollTop()

      await first.getByRole('button', {name:'下一页', exact:true}).click()
      await expect.poll(scrollTop).toBeGreaterThan(afterWheel)
      const afterNext = await scrollTop()
      const saved = first.waitForResponse(response => response.url().includes(`/api/reader-progress/${epubFile}?`)
        && response.request().method() === 'PUT' && response.status() === 204)
      await first.getByRole('button', {name:'上一页', exact:true}).click()
      await expect.poll(scrollTop).toBeLessThan(afterNext)
      const stored = (await saved).request().postDataJSON()
      expect(stored.position.kind).toBe('epub-cfi')
    } finally {
      await first.close()
    }

    const fresh = await browser.newPage({baseURL, viewport: {width: 390, height: 844}})
    try {
      await fresh.goto('/')
      const resume = fresh.getByRole('region', {name: '继续阅读'}).locator(`a[href*="fileId=${epubFile}"]`)
      await expect(resume).toHaveAttribute('href', new RegExp(`fileId=${epubFile}&versionId=${versionId}`))
      await resume.click()
      await fresh.getByTestId('rs-open-toc').click()
      await expect(fresh.locator('.rs-toc-item.is-active')).toContainText('第二章 继续阅读')
      await fresh.reload()
      await fresh.getByTestId('rs-open-toc').click()
      await expect(fresh.locator('.rs-toc-item.is-active')).toContainText('第二章 继续阅读')
      await fresh.goto(`/asset/${asset}/reader?fileId=${otherFile}&versionId=${otherVersion}`)
      await expect(fresh.getByTestId('rs-open-toc')).toBeEnabled()
      await fresh.getByTestId('rs-open-toc').click()
      await expect(fresh.locator('.rs-toc-item.is-active')).toContainText('第一章')
    } finally {
      await fresh.close()
    }
  })
}

async function openFilesTab(page: Page) {
  await page.goto(`/asset/${ASSET}`, {waitUntil: 'networkidle'})
  await page.locator('.tab-btn', {hasText: '文件与版本'}).first().click()
  await expect(page.locator('[data-testid="asset-files-tab"]')).toBeVisible()
}

test('单版本多格式：版本身份、逐文件格式与未归属原件各自呈现，指定文件阅读带版本', async ({page}) => {
  const {unhandled} = await mockAsset(page, {
    versions: [version(V1, '双城样本.txt', true, {title: '正式版'})],
    files: [
      file('f-orig', '双城样本.txt', 'TXT', 900_000, {sourceNodeName: '旧硬盘'}),
      file('f-doc', '双城样本.txt', 'TXT', 850_000, {contentVersionId: V1, publicationPurpose: 'BOOK_DOCUMENT'}),
      file('f-epub', '双城样本.epub', 'EPUB', 1_200_000, {contentVersionId: V1, publicationPurpose: 'CONVERSION'}),
      file('f-pdf', '双城样本.pdf', 'PDF', 2_400_000, {contentVersionId: V1, publicationPurpose: 'CONVERSION'}),
    ],
  })
  await openFilesTab(page)
  const tab = page.locator('[data-testid="asset-files-tab"]')

  // 版本身份常显：即使只有一个版本，也能看出当前版本是什么。
  const row = tab.locator('.version-item').first()
  await expect(row).toContainText('正式版')
  await expect(row).toContainText('双城样本.txt')
  await expect(row).toContainText('120,000 字 · 12 章')

  // 同一版本的多格式文件逐行列出，带格式、大小、节点与来源。
  const fileList = row.locator('.version-file-row')
  await expect(fileList).toHaveCount(2)
  await expect(fileList.nth(0)).toContainText('双城样本.epub')
  await expect(fileList.nth(0)).toContainText('EPUB')
  await expect(fileList.nth(0)).toContainText('本地书库')
  await expect(fileList.nth(1)).toContainText('双城样本.pdf')

  // 受管正文不出现在文件列表，但提供逐版本阅读入口。
  await expect(row.locator('.version-file-row', {hasText: '双城样本.txt'})).toHaveCount(0)
  await expect(row.locator('[aria-label^="阅读"]')).toHaveCount(1)

  // 未归属版本的原件单独列出，来源如实显示。
  const unversioned = tab.locator('.overview-card', {hasText: '未关联版本的文件'})
  await expect(unversioned).toBeVisible()
  await expect(unversioned).toContainText('双城样本.txt')
  await expect(unversioned).toContainText('旧硬盘')

  // 指定 EPUB 文件阅读：打开该文件并携带其所属版本。
  await row.locator('.version-file-row', {hasText: '双城样本.epub'}).locator('[title="在线阅读"]').click()
  await page.waitForURL(/\/reader\?/)
  const url = page.url()
  expect(url).toContain('fileId=f-epub')
  expect(url).toContain(`versionId=${V1}`)
  expect(unhandled.filter(p => !p.includes('/reader-source/'))).toEqual([])
  await page.goBack()
  await expect(unversioned).toBeVisible()
  await unversioned.getByTestId('read-online').click()
  await page.waitForURL(/\/reader\?/)
  expect(new URL(page.url()).searchParams.get('fileId')).toBe('f-orig')
  expect(new URL(page.url()).searchParams.has('versionId')).toBe(false)
})

test('多版本与多库组：当前版本、逐版本阅读与两个库的独立归属', async ({page}) => {
  const {unhandled, fixture} = await mockAsset(page, {
    versions: [
      version(V1, '双城样本.txt', true, {title: '简体版'}),
      version(V2, '双城样本_tw.txt', false, {title: '台版'}),
    ],
    files: [
      file('f-orig', '双城样本.txt', 'TXT', 900_000),
      file('f-doc1', '双城样本.txt', 'TXT', 850_000, {contentVersionId: V1, publicationPurpose: 'BOOK_DOCUMENT'}),
      file('f-doc2', '双城样本_tw.txt', 'TXT', 860_000, {contentVersionId: V2, publicationPurpose: 'BOOK_DOCUMENT'}),
      file('f-epub2', '双城样本_tw.epub', 'EPUB', 1_100_000, {contentVersionId: V2, publicationPurpose: 'CONVERSION'}),
    ],
    groups: [group('g-1', '双城样本', '甲库', 'SINGLE', 1), group('g-2', '雙城樣本', '乙库', 'VOLUMES', 3)],
  })
  await openFilesTab(page)
  const tab = page.locator('[data-testid="asset-files-tab"]')

  await expect(tab.locator('.version-item')).toHaveCount(2)
  const current = tab.locator('.version-item', {hasText: '简体版'})
  const other = tab.locator('.version-item', {hasText: '台版'})
  await expect(current.locator('.v-chip')).toContainText('当前选用')
  await expect(other.locator('[aria-label^="选用"]')).toBeVisible()

  // 台版有 EPUB 转换文件 + 受管正文：文件行与逐版本阅读都在自己版本下。
  await expect(other.locator('.version-file-row')).toHaveCount(1)
  await expect(other.locator('.version-file-row')).toContainText('双城样本_tw.epub')
  await expect(current.locator('.version-file-row')).toHaveCount(0)

  // 逐版本阅读：台版阅读打开台版自己的文件与版本，不跨版本借用。
  await other.locator('[aria-label^="阅读"]').click()
  await page.waitForURL(/\/reader\?/)
  expect(page.url()).toContain('fileId=f-doc2')
  expect(page.url()).toContain(`versionId=${V2}`)
  await expect(page.getByTestId('rs-open-toc')).toBeEnabled()
  await page.goBack()
  await page.locator('.tab-btn', {hasText: '文件与版本'}).first().click()
  await expect(tab.locator('.version-item', {hasText: '台版'})).toBeVisible()

  // 同一作品的两个库组保持独立归属，各自显示库与组织方式。
  const groups = tab.locator('[data-testid="asset-version-group"]')
  await expect(groups).toHaveCount(2)
  await expect(groups.first()).toContainText('甲库')
  await expect(groups.first()).toContainText('单文件')
  await expect(groups.nth(1)).toContainText('乙库')
  await expect(groups.nth(1)).toContainText('3 条目')
  await expect(groups.first().locator('[data-testid="asset-group-link"]')).toHaveAttribute('href', '/resource-libraries/collections/g-1')

  // 切换当前版本：提交后当前标记移动，详情按新版本重载。
  await other.locator('[aria-label^="选用"]').click()
  await expect(current.locator('.v-chip')).toBeHidden()
  await expect(tab.locator('.version-item', {hasText: '台版'}).locator('.v-chip')).toContainText('当前选用')
  expect(fixture.versions.find(v => (v as {selected: boolean}).selected && (v as {id: string}).id === V2)).toBeTruthy()
  expect(unhandled).toEqual([])
})

test('无可读文件：如实无阅读入口，下载与说明保留', async ({page}) => {
  await mockAsset(page, {
    versions: [version(V1, '样本.azw3', true, {title: 'azw3 版', sourceFormat: 'AZW3'})],
    files: [
      file('f-azw3', '样本.azw3', 'AZW3', 900_000),
      file('f-doc', '样本.azw3', 'AZW3', 850_000, {contentVersionId: V1, publicationPurpose: 'BOOK_DOCUMENT'}),
      file('f-noarch', '缺少位置.txt', 'TXT', 300_000, {storageNode: null}),
    ],
  })
  await page.goto(`/asset/${ASSET}`, {waitUntil: 'networkidle'})
  // 首屏主操作不出现阅读按钮。
  await expect(page.locator('[data-testid="open-reader"]')).toHaveCount(0)
  await page.locator('.tab-btn', {hasText: '文件与版本'}).first().click()
  const tab = page.locator('[data-testid="asset-files-tab"]')

  await expect(tab.locator('[data-testid="read-online"]')).toHaveCount(0)
  await expect(tab.locator('[aria-label^="阅读"]')).toHaveCount(0)
  const unversioned = tab.locator('.overview-card', {hasText: '未关联版本的文件'})
  await expect(unversioned).toBeVisible()
  // 有节点与路径的文件可下载；无节点的文件如实标不可直接下载。
  await expect(unversioned.locator('.file-premium-item', {hasText: '样本.azw3'}).locator('[title="下载"]')).toHaveCount(1)
  const noNode = unversioned.locator('.file-premium-item', {hasText: '缺少位置.txt'})
  await expect(noNode.locator('[title="下载"]')).toHaveCount(0)
  await expect(noNode.locator('[title*="暂不支持直接下载"]')).toBeVisible()
})

test('390px 窄屏：文件与版本不横向溢出，操作按钮可点', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await mockAsset(page, {
    versions: [
      version(V1, '双城样本.txt', true, {title: '简体版'}),
      version(V2, '双城样本_tw.epub', false, {title: '台版', sourceFormat: 'EPUB'}),
    ],
    files: [
      file('f-orig', '双城样本.txt', 'TXT', 900_000, {sourceNodeName: '旧硬盘的很长很长的来源名称'}),
      file('f-epub', '双城样本_tw.epub', 'EPUB', 1_100_000, {contentVersionId: V2, publicationPurpose: 'CONVERSION'}),
    ],
    groups: [group('g-1', '双城样本', '甲库', 'SINGLE', 1)],
  })
  await openFilesTab(page)
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
  expect(overflow).toBeLessThanOrEqual(0)
  // 版本行与文件行可读，操作可触达。
  const other = page.locator('.version-item', {hasText: '台版'})
  await expect(other).toBeVisible()
  await expect(other.locator('.version-file-row')).toContainText('双城样本_tw.epub')
  await other.locator('[aria-label^="选用"]').click({trial: true})
  await other.locator('[aria-label^="阅读"], [title="在线阅读"]').first().click({trial: true})
})

test('C06/G02 书卡直达阅读：有可读文件悬停显示直达按钮并带 fileId，无可读文件不渲染入口', async ({page}) => {
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    const path = url.pathname
    if (path === '/api/libraries') return route.fulfill({status: 200, contentType: 'application/json', body: '[]'})
    if (path === '/api/assets/facets') return route.fulfill({status: 200, contentType: 'application/json', body: JSON.stringify({categories: [], tags: [], completionStatuses: [], mediaTypes: ['BOOK'], formats: ['TXT']})})
    if (path === '/api/assets/query') {
      return route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({
          items: [
            {id: 'a-readable', title: '可读样本', mediaType: 'BOOK', coverUrl: null, coverProxyUrl: null, authors: '作者甲', wordCount: 12000, completionStatus: null, categoryNames: [], tagNames: [], readableFile: {fileId: 'f-read-1', format: 'EPUB'}},
            {id: 'a-unreadable', title: '无可读文件样本', mediaType: 'BOOK', coverUrl: null, coverProxyUrl: null, authors: '作者乙', wordCount: 8000, completionStatus: null, categoryNames: [], tagNames: [], readableFile: null},
          ],
          total: 2, page: 0, size: 30,
        }),
      })
    }
    return route.fulfill({status: 200, contentType: 'application/json', body: '{}'})
  })
  await page.goto('/')
  const readableCard = page.locator('.lib-card', {hasText: '可读样本'})
  const unreadableCard = page.locator('.lib-card', {hasText: '无可读文件样本'})
  await expect(readableCard).toBeVisible()
  await expect(unreadableCard).toBeVisible()
  await expect(unreadableCard.getByTestId('lib-card-read-btn')).toHaveCount(0)
  await readableCard.hover()
  const readBtn = readableCard.getByTestId('lib-card-read-btn')
  await expect(readBtn).toBeVisible()
  await readBtn.click()
  await expect(page).toHaveURL(/\/asset\/a-readable\/reader\?.*fileId=f-read-1/)
})
