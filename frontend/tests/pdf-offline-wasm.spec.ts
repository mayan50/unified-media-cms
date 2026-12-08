import { test, expect, type Page } from '@playwright/test'
import fs from 'node:fs'
import { fileURLToPath } from 'node:url'

const ORIGIN = 'http://127.0.0.1:5209'
const fixturePath = (name: string) => fileURLToPath(new URL(`./fixtures/${name}`, import.meta.url))

async function mountOfflineOfficialReader(
  page: Page,
  opts: { assetId: string; fileId: string; fileName: string; title: string; pdfBytes: Buffer; progress?: object },
) {
  const blockedExternal: string[] = []
  const localWasmResponses: Array<{ url: string; status: number }> = []
  const consoleErrors: string[] = []
  const consoleWarnings: string[] = []

  page.on('console', msg => {
    const text = msg.text()
    if (msg.type() === 'error') consoleErrors.push(text)
    if (msg.type() === 'warning') consoleWarnings.push(text)
  })
  page.on('pageerror', err => consoleErrors.push(String(err)))
  page.on('response', resp => {
    const url = resp.url()
    if (url.includes('/pdfjs/wasm/')) {
      localWasmResponses.push({ url, status: resp.status() })
    }
  })

  // 严格阻断所有外网请求，模拟纯离线内网环境
  await page.route('**/*', async route => {
    const url = route.request().url()
    if (url.startsWith('data:') || url.startsWith('blob:')) {
      await route.continue()
      return
    }
    if (!url.startsWith(ORIGIN)) {
      blockedExternal.push(url)
      await route.abort('internetdisconnected')
      return
    }
    if (url.includes(`/api/assets/${opts.assetId}/detail`)) {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          asset: {
            id: opts.assetId,
            title: opts.title,
            mediaType: 'BOOK',
            createdAt: '2026-11-29T00:00:00Z',
            updatedAt: '2026-11-29T00:00:00Z',
          },
          effectiveTitle: opts.title,
          contentVersionId: 'ver-a09-1',
          creators: [{ name: '扫描件测试作者', role: 'AUTHOR' }],
          displayCreators: [{ name: '扫描件测试作者', role: 'AUTHOR' }],
          files: [
            {
              id: opts.fileId,
              fileName: opts.fileName,
              mediaFormat: 'PDF',
              publicationPurpose: 'ORIGINAL_SOURCE',
              contentVersionId: 'ver-a09-1',
              fileSize: opts.pdfBytes.length,
              contentHash: `hash-${opts.fileId}`,
              // C04 文件选择走 canReadFileOnline：需要节点与路径才判为可在线阅读。
              remotePath: `/scans/${opts.fileName}`,
              storageNode: { id: 'node-a09', name: '本地夹具', providerType: 'LOCAL' },
            },
          ],
          attachments: [],
          tags: [],
          categories: [],
        }),
      })
      return
    }
    if (url.includes(`/api/assets/${opts.assetId}/reader-source/${opts.fileId}/`)) {
      const rangeHeader = route.request().headers()['range']
      if (rangeHeader && rangeHeader.startsWith('bytes=')) {
        const [startStr, endStr] = rangeHeader.replace('bytes=', '').split('-')
        const start = Number(startStr || 0)
        const end = endStr ? Math.min(Number(endStr), opts.pdfBytes.length - 1) : opts.pdfBytes.length - 1
        const slice = opts.pdfBytes.subarray(start, end + 1)
        await route.fulfill({
          status: 206,
          headers: {
            'Content-Type': 'application/pdf',
            'Accept-Ranges': 'bytes',
            'Content-Range': `bytes ${start}-${end}/${opts.pdfBytes.length}`,
            'Content-Length': String(slice.length),
          },
          body: slice,
        })
      } else {
        await route.fulfill({
          status: 200,
          headers: {
            'Content-Type': 'application/pdf',
            'Accept-Ranges': 'bytes',
            'Content-Length': String(opts.pdfBytes.length),
          },
          body: opts.pdfBytes,
        })
      }
      return
    }
    if (url.startsWith(`${ORIGIN}/api/reader-progress`)) {
      if (opts.progress && url.includes(`/reader-progress/${opts.fileId}?`) && route.request().method() === 'GET') {
        await route.fulfill({ json: opts.progress })
      } else await route.fulfill({ status: 204 })
      return
    }
    // 屏蔽其他后台轮询 API，避免无关 404/代理报错
    if (url.startsWith(`${ORIGIN}/api/`)) {
      await route.fulfill({ status: 200, contentType: 'application/json', body: '{}' })
      return
    }
    await route.continue()
  })

  await page.goto(`${ORIGIN}/asset/${opts.assetId}/reader`, { waitUntil: 'domcontentloaded' })
  return { blockedExternal, localWasmResponses, consoleErrors, consoleWarnings }
}

test('offline JPX PDF renders using local OpenJPEG even with a malformed saved position', async ({ page }) => {
  const pdfBytes = fs.readFileSync(fixturePath('a09-jpx-scanned.pdf'))
  const obs = await mountOfflineOfficialReader(page, {
    assetId: 'asset-a09-jpx',
    fileId: 'file-a09-jpx',
    fileName: 'a09-jpx-scanned.pdf',
    title: 'A09 JPX 离线扫描件样本',
    pdfBytes,
    progress: {},
  })

  await expect(page.getByRole('region', { name: '第 1 页' })).toBeVisible({ timeout: 15_000 })

  // 等待正式阅读器内 vue-pdfz canvas 真正渲染出非空白像素（绿色中心区域 ~(30, 180, 75)、左侧蓝色、右侧橙色）
  await expect
    .poll(
      async () => {
        return await page.evaluate(() => {
          const canvases = Array.from(document.querySelectorAll('canvas'))
          for (const c of canvases) {
            if (c.width < 20 || c.height < 20) continue
            const ctx = c.getContext('2d')
            if (!ctx) continue
            const mid = ctx.getImageData(Math.floor(c.width / 2), Math.floor(c.height / 2), 1, 1).data
            const left = ctx.getImageData(Math.floor(c.width * 0.08), Math.floor(c.height / 2), 1, 1).data
            const right = ctx.getImageData(Math.floor(c.width * 0.92), Math.floor(c.height / 2), 1, 1).data
            // 中心绿色 (g > r && g > b)、左侧蓝色 (b > r)、右侧橙色 (r > b)
            if (mid[3] > 0 && mid[1] > mid[0] + 40 && left[2] > left[0] + 40 && right[0] > right[2] + 40) {
              return { width: c.width, height: c.height, mid: Array.from(mid), left: Array.from(left), right: Array.from(right) }
            }
          }
          return null
        })
      },
      { timeout: 15_000, message: 'JPXDecode scanned PDF did not render expected decoded pixels on canvas' },
    )
    .not.toBeNull()

  // PDF/WASM 资源零外网请求（index.html 字体外链已被 route 阻断模拟纯离线环境）
  expect(obs.blockedExternal.filter(u => !u.startsWith('https://fonts.googleapis.com/'))).toEqual([])
  expect(obs.localWasmResponses.some(r => r.url.endsWith('/pdfjs/wasm/openjpeg.wasm') && r.status === 200)).toBe(true)
  expect(obs.consoleWarnings.filter(w => /wasmUrl|nullopenjpeg|nulljbig2|OpenJPEG failed|JpxError|#instantiateWasm/i.test(w))).toEqual([])
  expect(obs.consoleErrors.filter(e => /wasm|openjpeg|jbig2|pdf/i.test(e))).toEqual([])
})

test('official /asset/:id/reader renders JBIG2Decode scanned PDF completely offline using local jbig2.wasm', async ({ page }) => {
  const pdfBytes = fs.readFileSync(fixturePath('a09-jbig2-scanned.pdf'))
  const obs = await mountOfflineOfficialReader(page, {
    assetId: 'asset-a09-jbig2',
    fileId: 'file-a09-jbig2',
    fileName: 'a09-jbig2-scanned.pdf',
    title: 'A09 JBIG2 离线扫描件样本',
    pdfBytes,
  })

  await expect(page.getByRole('region', { name: '第 1 页' })).toBeVisible({ timeout: 15_000 })

  // 等待正式阅读器内 vue-pdfz canvas 真正渲染出中心黑色方块（64x64 居中）与外圈白色底色
  await expect
    .poll(
      async () => {
        return await page.evaluate(() => {
          const canvases = Array.from(document.querySelectorAll('canvas'))
          for (const c of canvases) {
            if (c.width < 20 || c.height < 20) continue
            const ctx = c.getContext('2d')
            if (!ctx) continue
            const mid = ctx.getImageData(Math.floor(c.width / 2), Math.floor(c.height / 2), 1, 1).data
            const corner = ctx.getImageData(Math.floor(c.width * 0.08), Math.floor(c.height * 0.08), 1, 1).data
            // 中心为黑色 (rgb < 40)，四角为白色 (rgb > 220)
            if (mid[3] > 0 && mid[0] < 40 && mid[1] < 40 && mid[2] < 40 && corner[0] > 220 && corner[1] > 220 && corner[2] > 220) {
              return { width: c.width, height: c.height, mid: Array.from(mid), corner: Array.from(corner) }
            }
          }
          return null
        })
      },
      { timeout: 15_000, message: 'JBIG2Decode scanned PDF did not render expected decoded black-on-white bitmap' },
    )
    .not.toBeNull()

  expect(obs.blockedExternal.filter(u => !u.startsWith('https://fonts.googleapis.com/'))).toEqual([])
  expect(obs.localWasmResponses.some(r => r.url.endsWith('/pdfjs/wasm/jbig2.wasm') && r.status === 200)).toBe(true)
  expect(obs.consoleWarnings.filter(w => /wasmUrl|nullopenjpeg|nulljbig2|Jbig2Error|#instantiateWasm/i.test(w))).toEqual([])
  expect(obs.consoleErrors.filter(e => /wasm|openjpeg|jbig2|pdf/i.test(e))).toEqual([])
})
