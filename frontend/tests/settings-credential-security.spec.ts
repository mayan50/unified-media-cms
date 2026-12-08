import { test, expect, type Page, type Route } from '@playwright/test'
import { extractApiError } from '../src/utils/apiError'

type StorageNode = {
  id: string
  name: string
  providerType: string
  connectionConfig: Record<string, unknown>
  credentialStates: Record<string, boolean>
  isReadonly: boolean
  isMaintaining: boolean
  autoSwitchThreshold: number
  createdAt: string
}

type MockState = {
  nodes: StorageNode[]
  storageSaves: Array<Record<string, unknown>>
}

const WEB_DAV_ID = '11111111-1111-1111-1111-111111111111'

function initialState(): MockState {
  return {
    nodes: [{
      id: WEB_DAV_ID,
      name: '安全 WebDAV',
      providerType: 'WEBDAV',
      connectionConfig: {
        url: 'https://dav.example.invalid/root',
        username: 'example-user',
      },
      credentialStates: { password: true },
      isReadonly: true,
      isMaintaining: false,
      autoSwitchThreshold: 5368709120,
      createdAt: '2026-09-24T00:00:00',
    }],
    storageSaves: [],
  }
}

async function json(route: Route, body: unknown, status = 200) {
  await route.fulfill({
    status,
    contentType: 'application/json',
    body: JSON.stringify(body),
  })
}

async function installApiMocks(page: Page, state: MockState) {
  // These are isolated API contracts, not live WebSocket or font-CDN checks.
  await page.routeWebSocket('**/ws', socket => socket.close())
  await page.route('https://fonts.googleapis.com/**', route => route.abort())
  await page.route('https://fonts.gstatic.com/**', route => route.abort())
  await page.route('**/api/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname

    if (path === '/api/settings/resource-location') {
      const selection = { storageNodeId: WEB_DAV_ID, path: '/managed-fixture', overridden: false }
      return json(route, { current: selection, deploymentDefault: selection })
    }

    if (path === '/api/system/dictionaries') {
      return json(route, {
        StorageProviderType: [
          { value: 'LOCAL', label: '本地存储' },
          { value: 'WEBDAV', label: 'WebDAV' },
          { value: 'S3', label: 'S3' },
          { value: 'MINIO', label: 'MinIO' },
        ],
      })
    }
    if (path === '/api/storage-nodes' && request.method() === 'GET') {
      return json(route, state.nodes)
    }
    if (path === '/api/storage-nodes/stats') {
      return json(route, [])
    }
    if (path === '/api/storage-nodes/' + WEB_DAV_ID && request.method() === 'PUT') {
      const body = request.postDataJSON() as Record<string, unknown>
      state.storageSaves.push(body)
      const updates = (body.credentialUpdates ?? {}) as Record<string, { action?: string }>
      const old = state.nodes[0]
      const credentialStates = { ...old.credentialStates }
      for (const [key, update] of Object.entries(updates)) {
        credentialStates[key] = update.action !== 'CLEAR'
      }
      const updated: StorageNode = {
        ...old,
        name: String(body.name ?? old.name),
        providerType: String(body.providerType ?? old.providerType),
        connectionConfig: (body.connectionConfig ?? {}) as Record<string, unknown>,
        credentialStates,
      }
      state.nodes[0] = updated
      return json(route, updated)
    }

    if (request.method() === 'GET') return json(route, [])
    return json(route, {})
  })
}

async function openStorage(page: Page, state: MockState) {
  await installApiMocks(page, state)
  await page.goto('/settings/storage')
  await expect(page.locator('.page-card-name').filter({hasText:'安全 WebDAV'})).toBeVisible()
  await page.getByRole('button', {name: '连接配置', exact: true}).click()
  await expect(page.getByRole('dialog')).toBeVisible()
}

test.describe.serial('SEC-02 Settings credential security', () => {
  test('17. 连接未知容量不伪装成零使用率，编辑不再配置根目录', async ({ page }) => {
    await installApiMocks(page, initialState())
    await page.goto('/settings/storage')
    await expect(page.getByText('服务未提供容量', { exact: true })).toBeVisible()
    await expect(page.locator('.storage-capacity .v-progress-linear')).toHaveCount(0)
    await expect(page.locator('.storage-capacity-footer')).not.toContainText('0%')
    await page.getByRole('button', { name: '连接配置', exact: true }).click()
    await expect(page.getByRole('dialog')).toBeVisible()
    await expect(page.getByLabel('根路径', { exact: true })).toHaveCount(0)
  })

  test('7. Storage 编辑时已保存 password 不回填，只显示配置状态', async ({ page }) => {
    const state = initialState()
    state.nodes[0].connectionConfig.password =
      { $secretRef: 'managed:00000000-0000-0000-0000-000000000001' }
    await openStorage(page, state)
    await expect(page.getByLabel('密码')).toHaveValue('')
    await expect(page.locator('.v-dialog')).toContainText('已配置')
    await expect(page.locator('body')).not.toContainText('$secretRef')
  })

  test('8. Storage 只改普通字段默认 KEEP password', async ({ page }) => {
    const state = initialState()
    await openStorage(page, state)
    await page.getByLabel('WebDAV URL').fill('https://dav.example.invalid/changed')
    await page.getByRole('button', { name: '更新' }).click()
    await expect.poll(() => state.storageSaves.length).toBe(1)
    const updates = state.storageSaves[0].credentialUpdates as Record<string, unknown>
    expect(updates.password).toEqual({ action: 'KEEP' })
  })

  test('存储连接保存失败在编辑框内说明原因，原输入可直接重试', async ({ page }) => {
    const state = initialState()
    await openStorage(page, state)
    let attempts = 0
    await page.route(`**/api/storage-nodes/${WEB_DAV_ID}`, route => {
      if (route.request().method() === 'PUT' && ++attempts === 1)
        return json(route, {message: '连接名称已被占用'}, 409)
      return route.fallback()
    })
    const dialog = page.getByRole('dialog')
    const url = dialog.getByLabel('WebDAV URL')
    await url.fill('https://dav.example.invalid/changed')
    await dialog.getByRole('button', {name: '更新', exact: true}).click()
    await expect(dialog.getByRole('alert').filter({hasText: '连接名称已被占用'})).toBeVisible()
    await expect(url).toHaveValue('https://dav.example.invalid/changed')
    await dialog.getByRole('button', {name: '更新', exact: true}).click()
    await expect(dialog).toHaveCount(0)
    expect(attempts).toBe(2)
    expect(state.storageSaves[0].credentialUpdates).toMatchObject({password: {action: 'KEEP'}})
  })

  test('9. Storage 输入新 password 发送 REPLACE', async ({ page }) => {
    const state = initialState()
    await openStorage(page, state)
    await page.getByLabel('密码').fill('fixture-new-webdav-password')
    await page.getByRole('button', { name: '更新' }).click()
    await expect.poll(() => state.storageSaves.length).toBe(1)
    const updates = state.storageSaves[0].credentialUpdates as Record<string, unknown>
    expect(updates.password).toEqual({
      action: 'REPLACE',
      value: 'fixture-new-webdav-password',
    })
  })

  test('10. provider 切换清空临时旧凭据，不跨 provider 串用', async ({ page }) => {
    const state = initialState()
    await openStorage(page, state)
    await page.getByLabel('密码').fill('fixture-webdav-transient')
    await page.locator('.v-select').filter({ hasText: '类型' }).locator('.v-field').click()
    await page.getByRole('option', { name: 'S3' }).click()
    await expect(page.getByLabel('Access Key')).toHaveValue('')
    await expect(page.getByLabel('Secret Key')).toHaveValue('')
    await page.getByLabel('Endpoint').fill('https://s3.example.invalid')
    await page.getByLabel('Bucket').fill('example-bucket')
    await page.getByLabel('Access Key').fill('example-access-key')
    await page.getByLabel('Secret Key').fill('example-secret-key')
    await page.getByRole('button', { name: '更新' }).click()
    await expect.poll(() => state.storageSaves.length).toBe(1)
    const body = state.storageSaves[0]
    expect(JSON.stringify(body)).not.toContain('fixture-webdav-transient')
    const updates = body.credentialUpdates as Record<string, unknown>
    expect(updates).not.toHaveProperty('password')
    expect(updates.accessKey).toEqual({ action: 'REPLACE', value: 'example-access-key' })
    expect(updates.secretKey).toEqual({ action: 'REPLACE', value: 'example-secret-key' })
  })

  test('11. 成功响应即使误带内部 secretRef，页面也不直接展示', async ({ page }) => {
    const state = initialState()
    state.nodes[0].connectionConfig.password =
      { $secretRef: 'managed:bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb' }
    await installApiMocks(page, state)
    await page.goto('/settings/storage')
    await expect(page.locator('.page-card-name').filter({hasText:'安全 WebDAV'})).toBeVisible()
    await expect(page.locator('body')).not.toContainText('managed:bbbbbbbb')
  })
})

test.describe('SEC-02 apiError trust boundary', () => {
  const fallback = '安全回退文案'

  test('12. 普通 Error 中的 apiKey 不回显', () => {
    const info = extractApiError(new Error('apiKey=fixture-secret-not-real'), fallback)
    expect(info.status).toBeNull()
    expect(info.message).toBe(fallback)
    expect(info.message).not.toContain('fixture-secret-not-real')
  })

  test('13. 普通网络错误不回显原始 message', () => {
    const info = extractApiError(new Error('connect ECONNREFUSED 127.0.0.1:65535'), fallback)
    expect(info.status).toBeNull()
    expect(info.message).toBe(fallback)
    expect(info.message).not.toContain('ECONNREFUSED')
  })

  test('14. Axios 400 安全业务文案允许显示', () => {
    const info = extractApiError({
      isAxiosError: true,
      response: { status: 400, data: { message: '输入参数不完整' } },
    }, fallback)
    expect(info.status).toBe(400)
    expect(info.message).toBe('输入参数不完整')
  })

  test('15. Axios 500 即使包含 message 也只显示 fallback', () => {
    const info = extractApiError({
      isAxiosError: true,
      response: { status: 500, data: { message: 'internal detail fixture-secret-not-real' } },
    }, fallback)
    expect(info.status).toBe(500)
    expect(info.message).toBe(fallback)
  })

  test('16. Axios 4xx secretRef / Authorization 消息被拦截', () => {
    for (const message of [
      'bad $secretRef managed:00000000-0000-0000-0000-000000000123',
      'Authorization: Bearer fixture-secret-not-real',
    ]) {
      const info = extractApiError({
        isAxiosError: true,
        response: { status: 400, data: { message } },
      }, fallback)
      expect(info.message).toBe(fallback)
      expect(info.message).not.toContain('fixture-secret-not-real')
      expect(info.message).not.toContain('$secretRef')
    }
  })
})

test.describe('Managed resource location settings contracts', () => {
  test('default location can be saved without touching credentials', async ({ page }) => {
    const state = initialState()
    await installApiMocks(page, state)
    const writes: unknown[] = []
    await page.route('**/api/settings/resource-location', async route => {
      if (route.request().method() === 'PUT') writes.push(route.request().postDataJSON())
      const selection = { storageNodeId: WEB_DAV_ID, path: '/managed-fixture', overridden: false }
      await json(route, { current: selection, deploymentDefault: selection })
    })
    await page.goto('/settings/storage')
    const card = page.locator('[data-test="resource-location-settings"]')
    await expect(card).toContainText('/managed-fixture')
    await card.getByRole('button', { name: '保存', exact: true }).click()
    await expect(page.getByText('资源保存位置已更新；已有文件未移动。',{exact:true})).toBeVisible()
    expect(writes).toEqual([{ useDefault: true, storageNodeId: null, path: null }])
    expect(state.storageSaves).toEqual([])
  })

  test('invalid saved location has an explicit recovery action', async ({ page }) => {
    await installApiMocks(page, initialState())
    const writes: unknown[] = []
    await page.route('**/api/settings/resource-location', async route => {
      if (route.request().method() === 'GET') return json(route, { message: '资源位置读取失败，请检查存储配置' }, 409)
      writes.push(route.request().postDataJSON())
      const selection = { storageNodeId: WEB_DAV_ID, path: '/managed-fixture', overridden: false }
      return json(route, { current: selection, deploymentDefault: selection })
    })
    await page.goto('/settings/storage')
    const card = page.locator('[data-test="resource-location-settings"]')
    await card.getByRole('button', { name: '恢复部署默认位置' }).click()
    await expect(card).toContainText('/managed-fixture')
    expect(writes).toEqual([{ useDefault: true, storageNodeId: null, path: null }])
  })
})

test('存储插件缺失时保留连接并禁用编辑与连接测试',async({page})=>{
 const state=initialState();Object.assign(state.nodes[0]!,{providerType:'MISSING_DRIVER',providerAvailable:false,connectionConfig:{},credentialStates:{}})
 await installApiMocks(page,state);await page.goto('/settings/storage')
 const card=page.locator('.storage-card').filter({has:page.getByText('安全 WebDAV',{exact:true})})
 await expect(card.getByText('存储插件不可用',{exact:true})).toBeVisible();await expect(card.getByRole('button',{name:'连接配置',exact:true})).toBeDisabled();await expect(card.getByRole('button',{name:'测试连接',exact:true})).toBeDisabled()
 expect(state.storageSaves).toHaveLength(0)
})

async function openLoginProvider(page:Page,handler:(route:Route)=>Promise<void>){
 await installApiMocks(page,initialState())
 await page.route('**/api/system/dictionaries',r=>json(r,{StorageProviderType:[{value:'LOGIN_TEST',label:'测试登录存储',ext:{storage:{type:'LOGIN_TEST',configuration:{fields:[{key:'accountId',label:'账号',type:'text',sensitive:false},{key:'cookie',label:'Cookie',type:'secret',sensitive:true}],required:['accountId','cookie']},capabilities:['LIST','READ'],login:{methods:['qr','cookie'],managedFields:['accountId','cookie'],scanHint:'测试扫码说明'}}}}]}))
 await page.route('**/api/storage-login**',handler)
 await page.goto('/settings/storage');await page.getByRole('button',{name:'创建',exact:true}).click()
 const form=page.getByRole('dialog').first();await form.getByLabel('名称',{exact:true}).fill('登录测试')
 await form.getByRole('combobox',{name:'类型',exact:true}).press('Enter');await page.getByRole('option',{name:'测试登录存储',exact:true}).click()
 return form
}

test('登录票据到期后不能保存，也不回填Cookie',async({page})=>{
 const cancelled:string[]=[]
 const form=await openLoginProvider(page,async r=>{
  if(r.request().method()==='DELETE'){cancelled.push(new URL(r.request().url()).pathname);return json(r,{})}
  return json(r,{id:'expiry-ticket',state:'AUTHORIZED',account:'12345',qrAvailable:false,expiresAt:new Date(Date.now()+1800).toISOString()})
 })
 await form.getByRole('button',{name:'填写 Cookie',exact:true}).click();const login=page.getByRole('dialog').last()
 await login.getByLabel('Cookie',{exact:true}).fill('fixture-transient-cookie');await login.getByRole('button',{name:'连接',exact:true}).click()
 await expect(form.getByText('账号 12345 · 待保存',{exact:true})).toBeVisible();await expect(form.getByRole('button',{name:'创建',exact:true})).toBeEnabled()
 await expect(form).not.toContainText('fixture-transient-cookie');await expect(form.getByRole('button',{name:'创建',exact:true})).toBeDisabled({timeout:5000})
 await form.getByRole('button',{name:'取消',exact:true}).click();await expect.poll(()=>cancelled.length).toBe(1)
})

test('关闭扫码弹框后取消会话并停止轮询',async({page})=>{
 let polls=0,cancelled=0
 const form=await openLoginProvider(page,async r=>{
  if(r.request().method()==='DELETE'){cancelled++;return json(r,{})}
  if(r.request().url().endsWith('/poll'))polls++
  return json(r,{id:'waiting-ticket',state:'WAITING',account:null,qrAvailable:false,expiresAt:new Date(Date.now()+180000).toISOString()})
 })
 await form.getByRole('button',{name:'扫码登录',exact:true}).click();await expect(page.getByText('等待扫码',{exact:true})).toBeVisible()
 await page.getByRole('dialog').last().getByRole('button',{name:'关闭',exact:true}).click();await expect.poll(()=>cancelled).toBe(1)
 await page.waitForTimeout(2800);expect(polls).toBe(0);await expect(form.getByRole('button',{name:'创建',exact:true})).toBeDisabled()
})

test('关闭后迟到的登录结果不能重新打开弹框或保留票据',async({page})=>{
 let release:()=>void=()=>{};const pending=new Promise<void>(resolve=>{release=resolve});let started=false,cancelled=0
 const form=await openLoginProvider(page,async r=>{
  if(r.request().method()==='DELETE'){cancelled++;return json(r,{})}
  started=true;await pending;return json(r,{id:'late-ticket',state:'AUTHORIZED',account:'12345',qrAvailable:false,expiresAt:new Date(Date.now()+180000).toISOString()})
 })
 await form.getByRole('button',{name:'扫码登录',exact:true}).click();await expect.poll(()=>started).toBe(true)
 await page.getByRole('dialog').last().getByRole('button',{name:'关闭',exact:true}).click();release();await expect.poll(()=>cancelled).toBe(1)
 await expect(page.getByRole('dialog')).toHaveCount(1);await expect(form.getByText('账号 12345 · 待保存',{exact:true})).toHaveCount(0)
 await expect(form.getByRole('button',{name:'创建',exact:true})).toBeDisabled()
})


test('扫码连接异常时隐藏旧等待提示，用户可重新获取',async({page})=>{
 let starts=0
 const form=await openLoginProvider(page,async r=>{
  if(r.request().method()==='DELETE')return json(r,{})
  if(r.request().url().endsWith('/poll'))return json(r,{message:'Unavailable'},503)
  starts++;return json(r,{id:'retry-ticket-'+starts,state:'WAITING',account:null,qrAvailable:false,expiresAt:new Date(Date.now()+180000).toISOString()})
 })
 await form.getByRole('button',{name:'扫码登录',exact:true}).click();const login=page.getByRole('dialog').last()
 await expect(login.getByText('等待扫码',{exact:true})).toBeVisible();await expect(login.getByRole('alert')).toBeVisible({timeout:7000});await expect(login.getByText('等待扫码',{exact:true})).toHaveCount(0)
 await login.getByRole('button',{name:'重新获取二维码',exact:true}).click();await expect.poll(()=>starts).toBe(2);await expect(login.getByText('等待扫码',{exact:true})).toBeVisible()
})
