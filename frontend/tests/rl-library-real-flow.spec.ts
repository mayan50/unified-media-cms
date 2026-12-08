import { test, expect, type Locator } from '@playwright/test'
import { mkdirSync, writeFileSync } from 'fs'

// LIBRARY-01 作业整合后的真实本地 IO 浏览器流程（隔离后端/前端/数据库/样本目录），不 mock 任何 /api 响应。
// 覆盖：设置建库（只决定库归属与正文/原件目录，缓存目录与"长期/仅缓存"已撤下；新建不再出现正式资料位置区块，确有需要建库后在编辑里显式指定）、
// 设置页库管理对话框内目录登记/发起整理（结果进入原处理记录/任务记录）、前台浏览无管理控件、
// 旧链接/刷新/返回、版本组编辑锁定、版本组详情页清单诊断、对话框淘汰回读、全部库聚合；桌面与窄屏截图。
const SOURCE = process.env.RL_SOURCE_ROOT!
// 隔离栈数据库按约定不清理（不清库）：本地资料根有跨库唯一性硬校验，
// META 每次运行取独立子目录并先建目录，保证重复运行可建库而不与历史库冲突。
const META = process.env.RL_META_ROOT!
mkdirSync(META, { recursive: true })
const LIB_NAME = `浏览器验收库A-${META.split('/').at(-1)}`
// 显式正式位置库：正式位置必须与系统安排的缓存区相互隔离，且不与 A 库重叠（后端硬校验）。
const CACHE_LIB_NAME = `浏览器验收正式位库B-${META.split('/').at(-1)}`
const CACHE_FORMAL = `${META}-explicit/formal`
const SHOT_DIR = process.env.RL_SHOT_DIR || ''
// 统一拍视口截图：fullPage 会把 fixed 侧栏/遮罩重复拼接、把超长页面拉伸，
// 产生用户实际看不到的“鬼影”；视口截图即用户真实所见。
async function shot(page: import('@playwright/test').Page, name: string) {
  if (SHOT_DIR) await page.screenshot({ path: `${SHOT_DIR}/${name}.png` })
}

// 窄屏表格横向滚动前先回到首列，保证截图从首列开始展示
async function resetTableScroll(page: import('@playwright/test').Page, testid: string) {
  await page.getByTestId(testid).locator('.v-table__wrapper').evaluate(el => { el.scrollLeft = 0 })
}

// v-dialog 打开有 opacity 过渡，toBeVisible 可能在半透明中途命中；
// 截图前等遮罩内容完全不透明，避免把过渡中间态误拍成“卡片透字”。
async function settleDialog(dialog: Locator) {
  await expect(dialog.locator('xpath=ancestor::div[contains(@class,"v-overlay__content")]'))
    .toHaveCSS('opacity', '1', { timeout: 3000 })
}

// fill 输入框的聚焦点击会顺带打开浏览面板；点击对话框标题属于“菜单外、对话框内”点击，
// 只关菜单不关对话框（Escape 会一路关掉整个对话框，不可用）。
async function dismissBrowserPanels(page: import('@playwright/test').Page, dialog: Locator) {
  if (await page.locator('.browser-panel:visible').count()) {
    await dialog.locator('.v-card-title').click()
    await expect(page.locator('.browser-panel:visible')).toHaveCount(0)
  }
}

// 管理表固定 10 条/页：EU-3 后双视图共享名称排序（升序）与共享页码——上一次定位留下的页码
// 会被下一次定位继承，因此先回到第 1 页再按名逐页向后找，翻到末页为止。
async function adminRowByName(page: import('@playwright/test').Page, name: string) {
  const table = page.getByTestId('rl-admin-table')
  // goto 后 Vue 应用异步挂载：先等管理表渲染完成，否则 count() 在挂载前读到 0 会跳过整个翻页循环，
  // 而测试库数量多（93+）时目标行不在第 1 页，最终只能报“找不到库”。
  await table.waitFor({ state: 'visible', timeout: 10000 })
  const first = table.locator('.v-pagination__first button')
  if (await first.count() && !(await first.isDisabled())) {
    await first.click()
    try { await expect(table.locator('.v-pagination__first button')).toBeDisabled({ timeout: 2000 }) } catch { /* 已在首页 */ }
  }
  const row = table.locator('tbody tr', { hasText: name })
  if (await row.count()) { await expect(row.first()).toBeVisible(); return row }
  const next = table.locator('.v-pagination__next button')
  for (let i = 0; i < 60; i++) {
    if (!(await next.count()) || await next.isDisabled()) break
    await next.click()
    try { await expect(row.first()).toBeVisible({ timeout: 1500 }); return row } catch { /* 本页没有，继续翻页 */ }
  }
  await expect(row.first(), `管理表内找不到库：${name}`).toBeVisible()
  return row
}

// 经现有 StoragePathSelector 浏览面板选择目录：手动输入有 350ms 防抖定位，
// 必须等面板当前路径到达目标后再点“选择此目录”，避免在根目录竞态下误选“/”。
// 调用方须保证进入时无残留面板（fill 会顺带打开面板，用 dismissBrowserPanels 收尾）。
async function chooseDirectoryViaBrowser(page: import('@playwright/test').Page, wrap: Locator, target: string) {
  await wrap.locator('.folder-trigger').click()
  const panel = page.locator('.browser-panel:visible')
  await expect(panel).toHaveCount(1, { timeout: 5000 })
  const input = wrap.locator('input')
  await input.fill(target)
  await expect(panel.locator('.sps-crumbs')).toHaveAttribute('title', target, { timeout: 5000 })
  await panel.locator('.choose-directory').click()
  await expect(input).toHaveValue(target)
  await expect(panel).toBeHidden()
}

test.describe('多存储资源库：设置/工作台/前台三层入口真实流程', () => {
  test('设置建库（无缓存目录＋系统默认正式位）→工作台扫描→前台浏览与版本组→淘汰回读', async ({ page }) => {
    // 真实浏览器多阶段流程（窄屏＋桌面、双视图往返、扫描与淘汰），默认 30s 不够
    test.setTimeout(180_000)
    await page.route('https://fonts.googleapis.com/**', r => r.abort())
    await page.route('https://fonts.gstatic.com/**', r => r.abort())

    // 0前) 隔离栈可能是全新空业务库：管理页的视图切换工具栏只在已有库时渲染，
    // 而本流程第 0 步要用窄屏表格做可读性检查，必须有库作为对象。
    // 经 API 建一个种子库（只作管理页对象，不参与本流程任何业务断言，也不复用其资料目录）。
    const seedNodes = await page.request.get('/api/storage-nodes').then(r => r.json())
    const seedLocal = seedNodes.find((n: any) => n.providerType === 'LOCAL' && !n.isReadonly)
    expect(seedLocal, '隔离栈必须存在可写 LOCAL 节点').toBeTruthy()
    mkdirSync(`${META}-seed-content`, { recursive: true })
    const seeded = await page.request.post('/api/libraries', {
      data: {
        name: `浏览器验收种子库-${Date.now()}`,
        allowedMediaTypes: [],
        contentStorageNodeId: seedLocal.id,
        contentRoot: `${META}-seed-content`,
      },
    })
    expect(seeded.ok(), `种子库创建失败，管理页双视图无从验证：${seeded.status()}`).toBe(true)

    // 0) 窄屏专项：先建立窄视口再导航（真实手机首渲染），避免桌面→窄屏实时缩放
    // 触发 Chromium 对 transform 浮动标签的瞬时合成重绘瑕疵（重排/重开后即恢复）。
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/settings/resource-libraries')
    await expect(page.getByTestId('rl-settings-page')).toBeVisible()
    await page.getByTestId('rl-create-btn').click()
    const narrowDialog = page.getByTestId('rl-create-dialog')
    await expect(narrowDialog).toBeVisible()
    await narrowDialog.getByTestId('rl-form-name').locator('input').fill(LIB_NAME)
    await settleDialog(narrowDialog)
    await shot(page, '03-create-dialog-narrow')
    await narrowDialog.getByRole('button', { name: '取消' }).click()
    await expect(narrowDialog).toBeHidden()
    // 双视图默认卡片；窄屏表格列可读性验证前先切到列表视图
    await page.getByTestId('rl-admin-view-list').click()
    await expect(page.getByTestId('rl-admin-table')).toBeVisible()
    // 窄屏管理表：列保持可读宽度，在表格内横向滚动而非逐字挤压
    await resetTableScroll(page, 'rl-admin-table')
    await shot(page, '01b-settings-list-narrow')
    await page.setViewportSize({ width: 1440, height: 900 })

    // 1) 普通建库：只决定库归属与正文/原件目录；不再出现本地资料目录或长期／仅缓存选择
    await page.goto('/settings/resource-libraries')
    await expect(page.getByTestId('rl-settings-page')).toBeVisible()
    await shot(page, '01-settings-list')
    await page.getByTestId('rl-create-btn').click()
    const dialog = page.getByTestId('rl-create-dialog')
    await expect(dialog).toBeVisible()
    await expect(dialog.getByTestId('rl-form-local-wrap')).toHaveCount(0)
    await expect(dialog.getByTestId('rl-policy-card-longterm')).toHaveCount(0)
    await expect(dialog.getByTestId('rl-policy-card-cache')).toHaveCount(0)
    await expect(dialog.getByTestId('rl-arrangement')).toHaveCount(0)
    // 新建库不再出现正式资料位置区块，确有需要建库后在编辑里显式指定
    await expect(dialog.getByTestId('rl-section-formal')).toHaveCount(0)
    await dialog.getByTestId('rl-form-name').locator('input').fill(LIB_NAME)
    mkdirSync(`${META}-content`, { recursive: true })
    await chooseDirectoryViaBrowser(page, dialog.getByTestId('rl-content-root'), `${META}-content`)
    await dismissBrowserPanels(page, dialog)
    await settleDialog(dialog)
    await shot(page, '02-create-dialog-simplified')
    await dialog.getByTestId('rl-form-submit').click()
    await expect(dialog).toBeHidden()
    const adminRow = await adminRowByName(page, LIB_NAME)
    // 内部枚举与资料策略不再出现在用户界面
    await expect(adminRow).not.toContainText('长期保留')
    await expect(adminRow).not.toContainText('LONG_TERM')
    const adminTable = page.getByTestId('rl-admin-table')
    await expect(adminTable).toContainText('每页条数')
    await expect(adminTable).toContainText(/共\s*\d+\s*条/)
    await expect(adminTable).not.toContainText('Items per page')

    // 1b) 设置库管理双视图——同一批库数据与操作；显式选择记住（刷新恢复）；卡片不展示资料策略
    await page.getByTestId('rl-admin-view-card').click()
    const adminCards = page.getByTestId('rl-admin-cards')
    await expect(adminCards).toBeVisible()
    const adminCard = adminCards.getByTestId('rl-admin-card').filter({ hasText: LIB_NAME })
    await expect(adminCard).toBeVisible()
    await expect(adminCard).not.toContainText('长期保留')
    await adminCard.getByTestId('rl-actions-btn').click()
    await expect(page.getByTestId('rl-edit-btn').first()).toBeVisible()
    // 浏览入口已砍（R10-16）：前台首页自带库切换器，管理页菜单只留配置/扫描/删除
    await expect(page.getByTestId('rl-admin-browse')).toHaveCount(0)
    await page.keyboard.press('Escape')
    await page.reload()
    await expect(page.getByTestId('rl-admin-cards')).toBeVisible() // 卡片选择被记住
    await page.getByTestId('rl-admin-view-list').click()
    await expect(page.getByTestId('rl-admin-table')).toBeVisible()
    const adminRowAfterSwitch = await adminRowByName(page, LIB_NAME)

    // 2) 编辑入口：名称固定；正式位置显示系统默认；未改动直接提示无变化，不触发迁移或目录改写
    await adminRowAfterSwitch.getByTestId('rl-actions-btn').click()
    await page.getByTestId('rl-edit-btn').click()
    await expect(dialog).toBeVisible()
    await expect(page.getByTestId('rl-form-name').locator('input')).toBeDisabled()
    await expect(dialog.getByTestId('rl-form-local-wrap')).toHaveCount(0)
    await expect(dialog.getByTestId('rl-formal-state')).toContainText('系统默认')
    await settleDialog(dialog)
    await shot(page, '04-edit-dialog-echo')
    await dialog.getByTestId('rl-form-submit').click()
    await expect(dialog).toBeHidden()

    // 2b) 新建弹窗已撤下「正式资料位置」区块：先按系统默认建库，确有需要时在编辑里显式指定
    mkdirSync(CACHE_FORMAL, { recursive: true })
    mkdirSync(`${META}-content-2`, { recursive: true })
    await page.getByTestId('rl-create-btn').click()
    await expect(dialog).toBeVisible()
    await expect(dialog.getByTestId('rl-section-formal')).toHaveCount(0)
    await dialog.getByTestId('rl-form-name').locator('input').fill(CACHE_LIB_NAME)
    await chooseDirectoryViaBrowser(page, dialog.getByTestId('rl-content-root'), `${META}-content-2`)
    await dismissBrowserPanels(page, dialog)
    await dialog.getByTestId('rl-form-submit').click()
    await expect(dialog).toBeHidden()

    // 编辑是唯一的显式正式位置入口（区块直接展开，无折叠）：打开“另行指定”→选目录→保存切换
    const bRow = await adminRowByName(page, CACHE_LIB_NAME)
    await bRow.getByTestId('rl-actions-btn').click()
    await page.getByTestId('rl-edit-btn').click()
    await expect(dialog).toBeVisible()
    await expect(dialog.getByTestId('rl-formal-state')).toContainText('系统默认')
    await dialog.getByTestId('rl-formal-explicit-switch').locator('.v-label').click()
    await expect(dialog.getByTestId('rl-formal-wrap')).toBeVisible()
    await chooseDirectoryViaBrowser(page, dialog.getByTestId('rl-formal-wrap').locator('.storage-path-selector'), CACHE_FORMAL)
    await dismissBrowserPanels(page, dialog)
    await settleDialog(dialog)
    await shot(page, '04b-edit-explicit-formal')
    await dialog.getByTestId('rl-form-submit').click()
    await expect(dialog).toBeHidden()
    const cacheRow = await adminRowByName(page, CACHE_LIB_NAME)
    await expect(cacheRow).toContainText(CACHE_FORMAL)

    // 3) R8：整理入口退役（整理回文件管理正主）；扫描是常规行按钮——一键提交、留在本页，任务中心入口在提示条。
    await page.goto('/settings/resource-libraries')
    const libRow = await adminRowByName(page, LIB_NAME)
    await expect(libRow.getByTestId('rl-organize-btn')).toHaveCount(0)
    await expect(page.getByTestId('rl-scan-dialog')).toHaveCount(0)
    const preparedLibrary = (await page.request.get('/api/libraries').then(r => r.json())).find((l:any) => l.name === LIB_NAME)
    const rowScanResponse = page.waitForResponse(r => r.url().endsWith(`/api/libraries/${preparedLibrary.id}/scan`) && r.request().method() === 'POST')
    await libRow.getByTestId('rl-actions-btn').click()
    await page.getByTestId('rl-scan-btn').click()
    await rowScanResponse
    await expect(page.locator('.v-snackbar', { hasText: '扫描任务已提交' })).toBeVisible()
    await expect(page).toHaveURL(/settings\/resource-libraries/)
    await shot(page, '05-scan-row-button')

    // 以下扫描是规范库样本准备（真实后端），与已退役的旧目录登记UI解耦。
    // 原文件整理的提交/输出选择由原 OrganizerSubmissionPanel 链路验收。
    const configuredNodes = await page.request.get('/api/storage-nodes').then(r => r.json())
    const localNode = configuredNodes.find((n:any) => n.providerType === 'LOCAL' && !n.isReadonly)
    const sourceDirResponse = await page.request.post(`/api/libraries/${preparedLibrary.id}/directories`, {data:{storageNodeId:localNode.id,rootPath:SOURCE,role:'SOURCE',displayName:'规范扫描样本'}})
    expect(sourceDirResponse.ok()).toBe(true)
    const sourceDir = await sourceDirResponse.json()
    const submitted = await page.request.post('/api/library-scans', {data:{libraryId:preparedLibrary.id,sourceDirectoryId:sourceDir.id,ingestMode:'IN_PLACE',scopeMode:'LIBRARY'}})
    expect(submitted.status()).toBe(202)
    const submission = await submitted.json()
    await expect.poll(async () => (await page.request.get(`/api/pipeline/runs/${submission.runId}`).then(r => r.json())).status, {timeout:60000}).toBe('SUCCESS')
    await page.goto('/workshop/pipeline/jobs')
    await shot(page, '06-processing-records')

    // 5) 统一首页浏览：库范围自然选择“全部库/具体库”；旧门户链接兼容重定向，不再有独立前台门户
    const librariesList = await page.request.get('/api/libraries').then(r => r.json())
    // 隔离栈累积多轮历史库：必须选中本流程建库（时间戳唯一），否则会断言到旧库的桥接展示
    const library = librariesList.find((l: any) => String(l.name).startsWith(LIB_NAME))
    expect(library, '本流程建库必须已存在').toBeTruthy()
    const libraryId = library.id
    // 旧链接兼容：门户首页→统一首页；指定库→统一首页并选中库范围；刷新不 404
    await page.goto('/resource-libraries')
    await expect(page).not.toHaveURL(/resource-libraries/)
    await page.goto(`/resource-libraries/${libraryId}`)
    await expect(page).toHaveURL(new RegExp(`lib=${libraryId}`))
    await page.reload()
    await expect(page.getByTestId('library-scope-button')).toContainText('浏览器验收库A-')
    // 前台没有任何管理控件（配置/工作台/淘汰/恢复都不在统一浏览）
    for (const adminId of ['rl-create-btn', 'rl-edit-btn', 'rl-dir-submit', 'rl-scan-submit', 'rl-evict-btn', 'rl-restore-btn']) {
      await expect(page.getByTestId(adminId)).toHaveCount(0)
    }
    // 库范围下只见本库登记内容（服务端一致过滤分页，非前端取页过滤）；默认海报卡片。
    // 图书的三套版本集中到一件作品，独立小说和漫画各占一张卡。
    const cards = page.getByTestId('lib-card')
    await expect(cards).toHaveCount(3)
    for (const title of ['孤城落日', '星海游侠', '漫游小册']) {
      await expect(page.locator('.lib-grid')).toContainText(title)
    }
    await shot(page, '07-front-library-cards')
    // 媒体类型筛选作用于当前库范围（侧栏类型导航保留 ?lib=）
    const comicNav = page.locator('.app-sidebar .v-list-item').filter({ hasText: '漫画' })
    if (await comicNav.count()) await comicNav.click()
    else await page.goto(`/?lib=${libraryId}&type=COMIC`)
    await expect(page).toHaveURL(new RegExp(`lib=${libraryId}&type=COMIC`))
    await expect(page.getByTestId('lib-card')).toHaveCount(1)
    await expect(page.getByTestId('lib-card').first()).toContainText('漫游小册')
    await shot(page, '07-front-library-comic-scope')
    await page.goto(`/?lib=${libraryId}`)

    // 6) 版本组详情：统一首页 → 资产详情（收藏版本组入口，同一作品 3 个版本组不合并）→ 组详情；
    //    50 条目、中文同步状态、重排、人工资料加锁、清单可携带
    await page.getByTestId('lib-card').locator('.lib-card-title').filter({ hasText: /^星海游侠$/ }).click()
    await expect(page.locator('.tab-section')).toBeVisible()
    // C03：收藏版本组入口收进作品详情「文件与版本」页签，从该页签进入组详情。
    await page.getByRole('button', { name: /文件与版本|已保存文件/, exact: true }).click()
    await page.getByText('高级管理：版本关联与资源库收藏组').click()
    const versionGroups = page.getByTestId('asset-version-group')
    await expect(versionGroups).toHaveCount(3) // txt/pdf/epub 三版本归属保留
    await versionGroups.filter({ hasText: '50 条目' }).getByTestId('asset-group-link').click()
    await expect(page.getByTestId('rl-group-page')).toBeVisible()
    await expect(page.getByTestId('rl-entry-list').locator('.v-list-item')).toHaveCount(50)
    await expect(page.getByTestId('rl-file-chip').first()).toContainText('.txt')
    await expect(page.getByTestId('rl-sync-chip')).toHaveText('已同步')
    // U2：前台版本详情不再出现独立同步/原始清单诊断等维护控件与技术面板
    for (const adminId of ['rl-sync-btn', 'rl-manifest-btn', 'rl-metadata-read-source', 'rl-manifest-match']) {
      await expect(page.getByTestId(adminId)).toHaveCount(0)
    }
    // 普通资料编辑入口仍在前台保留
    await expect(page.getByTestId('rl-edit-btn')).toBeVisible()
    // 窄屏专项：窄视口下重新加载（原生窄布局），拍完恢复桌面再继续交互
    await page.setViewportSize({ width: 390, height: 844 })
    await page.reload()
    await expect(page.getByTestId('rl-group-page')).toBeVisible()
    await expect(page.getByTestId('rl-entry-list').locator('.v-list-item')).toHaveCount(50)
    // 窄屏下维护/诊断控件同样不出现，编辑入口仍可见可点
    for (const adminId of ['rl-sync-btn', 'rl-manifest-btn', 'rl-metadata-read-source', 'rl-manifest-match']) {
      await expect(page.getByTestId(adminId)).toHaveCount(0)
    }
    await expect(page.getByTestId('rl-edit-btn')).toBeVisible()
    await shot(page, '08-group-detail-narrow')
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.reload()
    await expect(page.getByTestId('rl-group-page')).toBeVisible()

    const firstBefore = await page.getByTestId('rl-entry-list').locator('.v-list-item').first().innerText()
    await page.getByTestId('rl-entry-list').locator('.v-list-item').first()
      .getByRole('button', { name: '下移' }).click()
    await expect(page.getByTestId('rl-entry-list').locator('.v-list-item').first()).not.toContainText(firstBefore.split('\n')[0])

    // 技术编辑面板已从展示页收进“编辑资料”弹窗：先开弹窗，断言可见后再做人工资料与加锁
    await page.getByTestId('rl-edit-btn').click()
    const editDialog = page.getByTestId('rl-edit-dialog')
    await expect(editDialog).toBeVisible()
    await settleDialog(editDialog)
    await shot(page, '08b-edit-dialog')
    // 展示页本体不再直接挂载刮削/锁定等技术面板
    await expect(page.getByTestId('rl-group-page').locator('> .rl-toolbar .rl-toolbar-actions'))
      .not.toContainText('应用锁')

    await editDialog.getByRole('button', { name: '添加字段' }).click()
    const keyInputs = editDialog.locator('.v-field').filter({ hasText: '字段' }).locator('input')
    await keyInputs.last().fill('title')
    const valInputs = editDialog.locator('.v-field').filter({ hasText: '值' }).locator('input')
    await valInputs.last().fill('人工题名-浏览器')
    // EU-1 的前置数据由本流程自己产生（不改用别轮的库）：同一弹窗再采用一位作者，
    // 走的是用户真实路径（人工资料 → 组采用），受控样本作者是固定 fixture，不依赖外部刮削。
    await editDialog.getByRole('button', { name: '添加字段' }).click()
    await keyInputs.last().fill('author')
    await valInputs.last().fill('受控模拟作者甲')
    await editDialog.getByTestId('rl-lock-title').locator('input').check()
    await editDialog.getByTestId('rl-adopt-btn').click()
    await expect(editDialog.getByTestId('rl-locked-chip').filter({ hasText: 'title' })).toBeVisible()
    await editDialog.getByRole('button', { name: '关闭' }).click()
    await expect(editDialog).toBeHidden()

    // LIBRARY-01 作业整合：清单/诊断在版本组详情页工具栏（独立资源库作业页退役）
    const wsGroupsPre: any[] = await page.request.get(`/api/libraries/${libraryId}/groups`).then(r => r.json())
    const chapterGroup = wsGroupsPre.find(g => String(g.groupKey).includes('50章txt'))
    expect(chapterGroup, '50章txt 版本组必须已由主流程扫描生成').toBeTruthy()
    await page.goto(`/resource-libraries/collections/${chapterGroup.id}`)
    await expect(page.getByTestId('rl-group-page')).toBeVisible()
    await expect(page.getByTestId('rl-sync-chip')).toBeVisible()
    await shot(page, '09a-group-detail-toolbar')
    await page.getByTestId('rl-group-diag-btn').click()
    const diagDialog = page.getByTestId('rl-group-diag-dialog')
    await expect(diagDialog).toBeVisible()
    await expect(diagDialog.getByTestId('rl-metadata-read-source')).toBeVisible()
    await expect(diagDialog.getByTestId('rl-manifest-match')).toContainText('清单指纹一致')
    const manifest = diagDialog.getByTestId('rl-manifest-pre')
    await expect(manifest).toContainText('umc-collection-manifest')
    const manifestJson = JSON.parse(await manifest.innerText())
    expect(manifestJson.kind).toBe('umc-collection-manifest')
    const fileRefs: any[] = manifestJson.entries.flatMap((e: any) => e.files)
      .concat(manifestJson.groupFiles ?? [])
    expect(fileRefs.length).toBe(50)
    for (const f of fileRefs) {
      expect(f.rootRelativePath.startsWith('/')).toBe(false)
      expect(f.rootRelativePath).not.toContain(SOURCE)
      expect(f.sha256).toMatch(/^[0-9a-f]{64}$/)
      expect(typeof f.storageName).toBe('string')
    }
    await shot(page, '09b-group-diag-dialog')
    await diagDialog.getByRole('button', { name: '关闭' }).click()
    await expect(diagDialog).toBeHidden()

    // 经应用内导航重入版本组页（与真实用户路径一致：统一首页→资产详情→版本组，保留返回来源记录），
    // 再验证返回箭头回到实际来源（资产详情），不跳出前台。
    // EU-1：上一步人工采用（并加锁）的组题名即时进入统一读模型——列表卡片与详情标题同一资料依据，
    // 不再显示旧流程临时题名（资料在组上，展示/检索走统一摘要与详情补接）
    await page.goto(`/?lib=${libraryId}`)
    await expect(page.getByTestId('lib-card').filter({ hasText: '人工题名' })).toBeVisible()
    await page.getByTestId('lib-card').filter({ hasText: '人工题名' }).locator('.lib-card-title').click()
    await expect(page.locator('.hero-title')).toContainText('人工题名')
    await expect(page.locator('.tab-section')).toBeVisible()
    await page.getByRole('button', { name: /文件与版本|已保存文件/, exact: true }).click()
    await page.getByText('高级管理：版本关联与资源库收藏组').click()
    await page.getByTestId('asset-version-group').filter({ hasText: '50 条目' }).getByTestId('asset-group-link').click()
    await expect(page.getByTestId('rl-group-page')).toBeVisible()
    await page.getByTestId('rl-group-back').click()
    await expect(page.locator('.tab-section')).toBeVisible()
    await expect(page).toHaveURL(new RegExp(`/asset/`))

    // 7) R8：缓存维护走缓存管理页正主（本库行释放）：淘汰后正式位置回读成功，人工资料与锁同样恢复
    // 淘汰对 PENDING_SYNC 组 fail-closed 保护：先等 50章txt 组回到 SYNCED，避免保护跳过时序竞态
    for (let i = 0; i < 30; i++) {
      const d = await page.request.get(`/api/collections/${chapterGroup.id}`).then(r => r.json())
      if (d.syncState === 'SYNCED') break
      await page.waitForTimeout(500)
    }
    await page.goto('/settings/cache-management?tab=libraries')
    const libCacheCard = page.getByTestId('library-cache-panel').getByRole('article').filter({ hasText: String(library.name) })
    await libCacheCard.getByRole('button', { name: '释放缓存', exact: true }).click()
    const [evictResponse] = await Promise.all([
      page.waitForResponse(r => r.url().endsWith(`/api/libraries/${libraryId}/evict`) && r.request().method() === 'POST'),
      page.getByTestId('library-cache-release-confirm').click(),
    ])
    const evictSubmission = await evictResponse.json()
    await expect.poll(async () => (await page.request.get(`/api/pipeline/runs/${evictSubmission.runId}`).then(r => r.json())).status).toBe('SUCCESS')
    // 淘汰后经原 URL 直达版本组详情（分享链接兼容）：正式位置回读
    await page.goto(`/resource-libraries/collections/${chapterGroup.id}`)
    await expect(page.getByTestId('rl-group-page')).toBeVisible()
    await expect(page.getByTestId('rl-entry-list').locator('.v-list-item')).toHaveCount(50)
    await expect(page.getByTestId('rl-sync-chip')).toHaveText('已同步')
    // 锁状态在“编辑资料”弹窗内回显：淘汰后从正式位置回读，人工锁同样恢复
    await page.getByTestId('rl-edit-btn').click()
    const rereadDialog = page.getByTestId('rl-edit-dialog')
    await expect(rereadDialog).toBeVisible()
    await expect(rereadDialog.getByTestId('rl-locked-chip').filter({ hasText: 'title' })).toBeVisible()
    await rereadDialog.getByRole('button', { name: '关闭' }).click()
    await expect(rereadDialog).toBeHidden()

    // 8) 全部库范围在原首页自然选择（不再有独立“聚合浏览（只读）”面板）：窄屏海报墙不横向溢出，
    //    跨库范围逐页翻查也能找到本库版本组资产（服务端一致查询，非前端取页过滤）
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/')
    await expect(page.getByTestId('library-scope-button')).toContainText('全部库')
    const homeGrid = page.locator('.lib-grid')
    await expect(homeGrid.getByTestId('lib-card').first()).toBeVisible()
    // 窄屏卡片水平适配视口，不依赖横向滚动
    const firstCardBox = await homeGrid.getByTestId('lib-card').first().boundingBox()
    expect(firstCardBox).toBeTruthy()
    expect(firstCardBox!.x).toBeGreaterThanOrEqual(0)
    expect(firstCardBox!.x + firstCardBox!.width).toBeLessThanOrEqual(390)
    await shot(page, '09-unified-home-narrow')
    // 逐页翻查（每页30）：跨库范围必须包含本库作品资产（资产级呈现，版本组在详情内区分）；
    // 按资产 ID 定位（历史库存在同名展示资料，不能按题名文本匹配冒充命中）
    const assetId = chapterGroup.assetId
    let foundEverywhere = false
    for (let pageNo = 1; pageNo <= 200; pageNo++) {
      if (await homeGrid.locator(`[data-testid=lib-card][data-asset-id="${assetId}"]`).count() > 0) { foundEverywhere = true; break }
      const nextBtn = page.locator('.v-pagination__next button')
      if ((await nextBtn.count()) === 0 || (await nextBtn.isDisabled())) break
      await nextBtn.click()
      await expect(homeGrid).toBeVisible()
    }
    expect(foundEverywhere, '全部库逐页翻查后必须找到本库版本组资产').toBe(true)
  })

  // U1 回归（原“目录登记三角色＋只读目标拦截”用例）：R8 起整理对话框整体退役，来源选择回到文件管理正主。
  // 本用例守两件事：①只读存储仍可以作为整理来源（文件管理存储连接列表可见可选，不因只读被整体排除）；
  // ②库管理页不再出现整理入口与整理对话框，避免旧交互悄悄回流。
  test('U1 只读存储可作为整理来源（文件管理正主），整理对话框不再回流', async ({ page, request }) => {
    await page.route('https://fonts.googleapis.com/**', r => r.abort())
    await page.route('https://fonts.gstatic.com/**', r => r.abort())

    const libs = await request.get('/api/libraries').then(r => r.json())
    const lib = libs.find((l: any) => String(l.name).startsWith(LIB_NAME))
    expect(lib, '主流程建库必须已存在（同文件顺序执行）').toBeTruthy()
    const realNodes: any[] = await request.get('/api/storage-nodes').then(r => r.json())
    const localNode = realNodes.find((n: any) =>
      n.providerType === 'LOCAL' && !n.isReadonly && !n.isMaintaining)
    expect(localNode, '隔离栈必须存在可写 LOCAL 节点').toBeTruthy()

    const READONLY_ID = '00000000-0000-4000-8000-0000000000a1'
    const READONLY_NAME = '只读本地节点-U1探针'
    await page.route('**/api/storage-nodes', async route => {
      const resp = await route.fetch()
      const data = await resp.json()
      if (!data.some((n: any) => n.id === READONLY_ID)) {
        data.push({ ...localNode, id: READONLY_ID, name: READONLY_NAME, isReadonly: true, isMaintaining: false })
      }
      await route.fulfill({ response: resp, json: data })
    })
    await page.route(`**/api/storage-nodes/${READONLY_ID}/browse**`, route =>
      route.continue({ url: route.request().url().replace(READONLY_ID, localNode.id) }))

    // ② 整理对话框不再回流：库管理行只有常规按钮，无 rl-organize-btn／扫描对话框
    await page.goto('/settings/resource-libraries')
    // U1 是独立用例（新浏览器上下文）：双视图默认卡片，先切到列表视图再按名定位
    await page.getByTestId('rl-admin-view-list').click()
    const u1Row = await adminRowByName(page, String(lib.name))
    await expect(u1Row.getByTestId('rl-organize-btn')).toHaveCount(0)
    await expect(page.getByTestId('rl-scan-dialog')).toHaveCount(0)

    // ① 只读节点仍可作为整理来源：文件管理正主的存储连接列表可见、可选，浏览正常、不因只读被排除
    await page.goto('/workshop/files')
    const storageSelect = page.locator('.storage-select')
    await storageSelect.click()
    await page.getByRole('option', { name: READONLY_NAME }).click()
    await expect(storageSelect).toContainText(READONLY_NAME)
    await shot(page, '10-u1-readonly-source-selectable')
  })

  // EU 返工回归（docs/reviews/LIBRARY-ENTRY-UNIFIED-REVIEW-20261111）：真实后端链路上验证
  // EU-1 组采用资料进入统一查询与详情、EU-2 最近浏览库范围、EU-3 双视图共享排序分页、EU-4 旧链接上下文。
  test('EU 返工回归：组资料进统一查询与详情、最近浏览范围、双视图共享分页、旧链接上下文', async ({ page, request }) => {
    await page.route('https://fonts.googleapis.com/**', r => r.abort())
    await page.route('https://fonts.gstatic.com/**', r => r.abort())

    // ── EU-1：隔离栈受控样本《星海游侠》组采用作者 → 统一摘要、作者检索、详情同一依据
    const AUTHOR = '受控模拟作者甲'
    const found = await request.get(`/api/assets/query?author=${encodeURIComponent(AUTHOR)}&page=0&size=10`).then(r => r.json())
    expect(found.total, '组采用作者必须经统一查询命中（EU-1 主断言，Codex 复现为 total=0）').toBeGreaterThanOrEqual(1)
    const bridged = found.items[0]
    expect(bridged.authorNames).toContain(AUTHOR)
    const groups: any[] = await request.get(`/api/collections/by-asset/${bridged.id}`).then(r => r.json())
    expect(groups.length).toBeGreaterThanOrEqual(1)
    const libId = groups[0].libraryId
    const libsList: any[] = await request.get('/api/libraries').then(r => r.json())
    expect(String(libsList.find((l: any) => l.id === libId)?.name)).toContain('浏览器验收库A-')
    // 作者 + 库范围一致：归属库内命中、其他库范围不冒充（跨库隔离）
    const inLib = await request.get(`/api/assets/query?author=${encodeURIComponent(AUTHOR)}&library=${libId}&page=0&size=10`).then(r => r.json())
    expect(inLib.total).toBeGreaterThanOrEqual(1)
    const otherLib = libsList.find((l: any) => l.id !== libId)
    const notInOther = await request.get(`/api/assets/query?author=${encodeURIComponent(AUTHOR)}&library=${otherLib.id}&page=0&size=10`).then(r => r.json())
    expect(notInOther.total, '作者资料不得跨库冒充命中').toBe(0)
    // 详情页与列表同一资料依据（后端补接，不靠前端临时补作者）
    await page.goto(`/asset/${bridged.id}`)
    await expect(page.locator('.hero-title')).toContainText(bridged.title.slice(0, 4))
    await expect(page.locator('.author-highlight')).toContainText(AUTHOR)

    // ── EU-2：最近浏览遵守当前库范围（历史项不在当前结果第一页；服务端过滤请求断言）
    // 记录一个其他库资产的历史（真实打开详情）：隔离栈各库均已登记，取非本库资产验证跨库范围
    const all: any = await request.get('/api/assets/query?page=0&size=100').then(r => r.json())
    const assetLibraries = new Map<string, string>()
    for (const lib of libsList) {
      for (const g of await request.get(`/api/libraries/${lib.id}/groups`).then(r => r.json())) {
        if (g.assetId) assetLibraries.set(String(g.assetId), lib.id)
      }
    }
    let outside = all.items.find((a: any) => assetLibraries.get(a.id) && assetLibraries.get(a.id) !== libId && a.id !== bridged.id)
    if (!outside) {
      const libraryB = libsList.find((library: any) => library.name === CACHE_LIB_NAME)
      const source = `${META}-source-b`
      mkdirSync(source, { recursive: true })
      writeFileSync(`${source}/库外范围样本.txt`, '库外范围样本\n\n第一章\n这个作品只在另一个库中。')
      const directoryResponse = await request.post(`/api/libraries/${libraryB.id}/directories`, {
        data: { storageNodeId: libraryB.contentStorageNodeId, rootPath: source, role: 'SOURCE', displayName: '范围隔离样本' },
      })
      expect(directoryResponse.ok(), await directoryResponse.text()).toBe(true)
      const directory = await directoryResponse.json()
      const scan = await request.post('/api/library-scans', {
        data: { libraryId: libraryB.id, sourceDirectoryId: directory.id, ingestMode: 'IN_PLACE', scopeMode: 'LIBRARY' },
      })
      expect(scan.status()).toBe(202)
      const { runId } = await scan.json()
      await expect.poll(async () => (await (await request.get(`/api/pipeline/runs/${runId}`)).json()).status,
        { timeout: 60_000 }).toBe('SUCCESS')
      const result = await (await request.get(`/api/assets/query?library=${libraryB.id}`)).json()
      outside = result.items.find((a: any) => a.title === '库外范围样本')
    }
    expect(outside, '隔离栈必须存在其他库资产').toBeTruthy()
    await page.goto(`/asset/${outside.id}`)
    await expect(page.locator('.hero-title')).toBeVisible()
    const backfillUrls: string[] = []
    await page.on('request', r => { if (r.url().includes('ids=')) backfillUrls.push(r.url()) })
    await page.goto(`/?lib=${libId}`)
    await expect(page.getByTestId('library-scope-button')).toContainText('浏览器验收库A-')
    // 库范围首页的补查请求与主列表同一库范围（历史项不在当前第一页时按 ID 补齐；
    // 库外历史由服务端库过滤自然排除，不混入指定库首页）
    await expect.poll(() => backfillUrls.some(u => u.includes(`library=${libId}`)),
      { message: '最近浏览补查与主列表同一库范围参数', timeout: 10000 }).toBe(true)
    const scopedShortcuts = page.locator('.home-browsing-shortcuts')
    if (await scopedShortcuts.count()) {
      const hrefs = await scopedShortcuts.locator('a').evaluateAll(els => els.map(e => e.getAttribute('href')))
      expect(hrefs.some(h => h === `/asset/${outside.id}`), '库范围首页不得混入库外最近浏览').toBe(false)
    }
    // 全部库：历史可见（快捷入口或主列表）；补查在主列表返回后异步完成，断言重试等待
    await page.goto('/')
    await expect(async () => {
      const rail = page.locator('.home-browsing-shortcuts')
      const railHrefs = (await rail.count()) ? await rail.locator('a').evaluateAll(els => els.map(e => e.getAttribute('href'))) : []
      const homeCards = await page.locator('[data-testid=lib-card]').evaluateAll(els => els.map(e => e.getAttribute('data-asset-id')))
      expect([...railHrefs, ...homeCards].some(x => x === `/asset/${outside.id}` || x === outside.id)).toBe(true)
    }, '全部库历史可见（快捷入口或主列表）').toPass({ timeout: 10000 })

    // ── EU-4：旧指定库链接保留 type/sort/dir；页码按真实结果数量收敛
    await page.goto(`/resource-libraries/${libId}?type=BOOK&sort=title&dir=desc&page=9`)
    await page.waitForURL(new RegExp(`lib=${libId}`))
    await expect(page.getByTestId('library-scope-button')).toContainText('浏览器验收库A-')
    await expect.poll(() => new URL(page.url()).searchParams.get('page'), { message: '页码按真实结果数量收敛' }).toBeNull()
    const ctx = new URL(page.url())
    expect(ctx.searchParams.get('type')).toBe('BOOK')
    expect(ctx.searchParams.get('sort')).toBe('title')
    expect(ctx.searchParams.get('dir')).toBe('desc')
    // 旧链接 → 统一首页 → 详情 → 返回：返回语义不变、上下文保留、无历史循环
    await page.getByTestId('lib-card').first().locator('.lib-card-title').click()
    await expect(page).toHaveURL(/\/asset\//)
    await page.goBack()
    await expect.poll(() => new URL(page.url()).searchParams.get('sort')).toBe('title')
    expect(new URL(page.url()).pathname).toBe('/')
    expect(new URL(page.url()).searchParams.get('lib')).toBe(libId)
    // 已撤下参数明确丢弃
    await page.goto(`/resource-libraries/${libId}?sort=entryCount&size=50&view=list&browse=all`)
    await expect.poll(() => new URL(page.url()).searchParams.get('sort')).toBeNull()
    expect(new URL(page.url()).searchParams.get('view')).toBeNull()
    expect(new URL(page.url()).searchParams.get('browse')).toBeNull()

    // ── EU-3：设置管理双视图共享名称排序/页大小/页码（真实库数量 >1 页）
    const sortedNames = libsList.map((l: any) => String(l.name)).sort((a, b) => a.localeCompare(b, 'zh') || a.localeCompare(b))
    if (sortedNames.length <= 10) {
      test.info().annotations.push({ type: 'note', description: '隔离栈库数量不足一页，共享分页由 GET 夹具回归覆盖' })
      return
    }
    await page.goto('/settings/resource-libraries')
    await page.getByTestId('rl-settings-page').waitFor()
    await page.getByTestId('rl-admin-view-list').click()
    const table = page.getByTestId('rl-admin-table')
    await table.waitFor()
    await table.getByLabel('Next page').click()
    await expect(table).toContainText(sortedNames[10])
    expect(await table.locator('tbody tr').count()).toBeGreaterThan(0)
    await page.getByTestId('rl-admin-view-card').click()
    const adminCards = page.getByTestId('rl-admin-cards')
    await expect(adminCards).toBeVisible()
    const cardText = await adminCards.locator('.rl-admin-card-name').allInnerTexts()
    expect(cardText.join('|'), '卡片视图与列表共享同一排序/页码切片').toContain(sortedNames[10])
    expect(cardText.join('|')).toContain(sortedNames[19])
    expect(cardText.length).toBe(10)
    await page.getByTestId('rl-admin-view-list').click()
    await table.waitFor()
    await expect(table).toContainText(sortedNames[10])
  })

  // U5 回归：本地资料目录撤下后，"默认目录提案迟到响应覆盖用户手动选择"的竞态源头已不存在。
  // 用例保留原名作为契约守门：普通建库既不出现本地资料目录字段，也不再请求默认资料目录提案。
  test('U5 普通建库不再请求默认资料目录提案（竞态源头已移除）', async ({ page }) => {
    await page.route('https://fonts.googleapis.com/**', r => r.abort())
    await page.route('https://fonts.gstatic.com/**', r => r.abort())
    const proposals: string[] = []
    await page.route('**/api/libraries/default-local-root**', route => {
      proposals.push(route.request().url())
      return route.continue()
    })

    await page.goto('/settings/resource-libraries')
    await expect(page.getByTestId('rl-settings-page')).toBeVisible()
    await page.getByTestId('rl-create-btn').click()
    const dialog = page.getByTestId('rl-create-dialog')
    await expect(dialog).toBeVisible()
    await expect(dialog.getByTestId('rl-form-local-wrap')).toHaveCount(0)
    await expect(dialog.getByTestId('rl-arrangement')).toHaveCount(0)
    await dialog.getByTestId('rl-form-name').locator('input').fill(`${LIB_NAME}-U5`)
    // 覆盖旧实现的迟到响应到达点（原用例延迟 1.5s）：等过后仍不得出现提案请求
    await page.waitForTimeout(1800)
    expect(proposals, '普通建库不应再请求默认资料目录提案').toHaveLength(0)
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(dialog).toBeHidden()
  })
})
