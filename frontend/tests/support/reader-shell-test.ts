import { test as base, expect } from '@playwright/test'
import type { Page } from '@playwright/test'

// reader-shell 三套件（P1 mock / P2a 真实引擎 / 边界）共用夹具：把外部 Google Fonts
// 依赖在测试上下文内化掉。实测全量长轮次中 fonts.googleapis.com 连接会被外部网络重置，
// 表现为两类环境抖动：截图 page.screenshot 卡在 “waiting for fonts to load” 直至 120s
// 超时，以及零控制台错误用例收到 net::ERR_CONNECTION_CLOSED（trace 显示失败资源 time=-1）。
// 返回空 CSS 后字体请求立即完成、回退系统字体，截图不做像素比对故无断言变化；
// 不延长任何超时、不改产品代码。gstatic 仅在样式表含 @font-face 时才会请求，留兜底短路。
export const test = base.extend({
  page: async ({ page }, use) => {
    await page.route('**/fonts.googleapis.com/**', (route) => route.fulfill({
      status: 200,
      contentType: 'text/css; charset=utf-8',
      body: '/* external font stubbed in tests */',
    }))
    await page.route('**/fonts.gstatic.com/**', (route) => route.fulfill({
      status: 200,
      contentType: 'text/css; charset=utf-8',
      body: '',
    }))
    await use(page)
  },
})

export { expect }
export type { Page }
