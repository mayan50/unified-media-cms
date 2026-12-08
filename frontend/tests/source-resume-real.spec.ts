import {installButtonAuditCapture} from './support/button-audit-capture'
installButtonAuditCapture()
import {test,expect} from '@playwright/test'
import fs from 'node:fs/promises'

test('同一任务在真实后端连续两次裁决，再保存正文', async ({ page, request }) => {
  const taskId = process.env.CMS_TWO_DECISION_TASK_ID
  test.skip(!taskId, '需要连续裁决隔离夹具')
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  const taskEndpoint = `/api/pipeline/tasks/${taskId}`
  const readTask = async () => (await request.get(taskEndpoint)).json()
  const initial = await readTask()
  expect(initial.organizationOutcome.waiting.kind).toBe('SOURCE')
  await page.goto(`/workshop/pipeline/tasks/${taskId}`)
  const sourceDialog = page.getByRole('dialog')
  await sourceDialog.getByRole('button', { name: '跳过此来源', exact: true }).click()
  const metadata = page.locator('[data-test="metadata-arbitration-panel"]')
  await expect(metadata).toBeVisible()
  await expect(sourceDialog).toHaveCount(0)
  expect((await readTask()).organizationOutcome.waiting.kind).toBe('METADATA')
  await metadata.getByRole('textbox', { name: /简介/ }).fill('连续两次裁决后确认的简介。')
  await metadata.locator('[data-test="metadata-supply-submit"]').click()
  await expect(metadata).toHaveCount(0)
  await expect.poll(async () => (await readTask()).status, { timeout: 15000 }).toMatch(/^(SUCCESS|WARN)$/)
  const saved = await readTask()
  expect(saved.runId).toBe(initial.runId)
  expect(saved.contentVersionId).toBeTruthy()
})

test('真实来源跳过快速关窗，后台仍运行，只恢复一次且保存正文',async({page,request})=>{
  const task=process.env.CMS_RESUME_TASK_ID,failedTask=process.env.CMS_RESUME_FAILED_TASK_ID,observed=process.env.CMS_RESUME_OBSERVED,screenshot=process.env.CMS_RESUME_SCREENSHOT
  if(!task||!observed||!screenshot)throw new Error('Needs the isolated Spring/PG fixture; never use the user preview')
  await page.route('https://fonts.googleapis.com/**',route=>route.abort());await page.route('https://fonts.gstatic.com/**',route=>route.abort())
  const commands:string[]=[]
  page.on('request',r=>{if(r.method()==='POST'&&/\/scrape\/tasks\/.*\/(skip|resume)/.test(r.url()))commands.push(r.url())})
  await page.goto(`/workshop/pipeline/tasks/${task}`)
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByRole('button',{name:'跳过此来源',exact:true})).toBeEnabled()
  const response=page.waitForResponse(r=>r.url().endsWith(`/scrape/tasks/${task}/skip`))
  await dialog.getByRole('button',{name:'跳过此来源',exact:true}).click()
  expect((await response).status()).toBe(200)
  await expect(dialog).toHaveCount(0)
  await expect.poll(async()=>(await (await request.get(`/api/pipeline/tasks/${task}`)).json()).status).toBe('RUNNING')
  const decisions=await (await request.get(`/api/scrape/tasks/${task}/source-arbitrations`)).json()
  expect(decisions).toMatchObject([{source:'source-a',status:'SKIPPED'}]);expect(commands).toHaveLength(1)
  await page.screenshot({path:screenshot,animations:'disabled'})
  await fs.writeFile(observed,'Dialog closed with the resumed task still RUNNING; no business API mocks.\n')
  await expect.poll(async()=>(await (await request.get(`/api/pipeline/tasks/${task}`)).json()).status,{timeout:20000}).toBe('SUCCESS')
  if(failedTask)expect((await (await request.get(`/api/pipeline/tasks/${failedTask}`)).json()).status).toBe('FAILED')
  await page.reload();await expect(dialog).toHaveCount(0)
  const savedTask = await (await request.get(`/api/pipeline/tasks/${task}`)).json()
  expect(savedTask.contentVersionId).toBeTruthy()
  await page.screenshot({path:screenshot.replace('.png','-completed.png'),animations:'disabled'})
  expect(commands).toHaveLength(1)
})
