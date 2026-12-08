<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import QRCode from 'qrcode'
import {
  beginTwoFactorSetup,
  changeAuthPassword,
  disableTwoFactor,
  enableTwoFactor,
  listAuthSessions,
  regenerateRecoveryCodes,
  revokeAuthSession,
  revokeOtherAuthSessions,
  type AuthSessionView,
  type TotpSetupPayload,
} from '../../api/auth'
import { useAuthStore } from '../../stores/auth'
import { useToast } from '../../composables/useToast'
import { extractApiError } from '../../utils/apiError'
import { formatDate } from '../../utils/format'

const auth = useAuthStore()
const { toast } = useToast()

// 1. 修改密码
const currentPassword = ref('')
const newPassword = ref('')
const confirmPassword = ref('')
const passwordSaving = ref(false)
const passwordError = ref('')

const newPasswordValid = computed(() =>
  newPassword.value.length >= 10 && /[A-Za-z]/.test(newPassword.value) && /\d/.test(newPassword.value),
)
const canChangePassword = computed(() =>
  !passwordSaving.value && Boolean(currentPassword.value) && newPasswordValid.value && newPassword.value === confirmPassword.value,
)

async function submitChangePassword() {
  if (!canChangePassword.value) return
  passwordSaving.value = true
  passwordError.value = ''
  try {
    await changeAuthPassword(currentPassword.value, newPassword.value)
    currentPassword.value = ''
    newPassword.value = ''
    confirmPassword.value = ''
    toast.success('密码已更新，其他已登录设备已自动注销')
    await loadSessions()
  } catch (e) {
    passwordError.value = extractApiError(e, '修改密码失败').message
  } finally {
    passwordSaving.value = false
  }
}

// 2. 两步验证（TOTP 2FA）
const setupDialog = ref(false)
const setupPassword = ref('')
const setupPayload = ref<TotpSetupPayload | null>(null)
const setupQrDataUrl = ref('')
const setupCode = ref('')
const setupBusy = ref(false)
const setupError = ref('')

const recoveryCodesModal = ref(false)
const freshRecoveryCodes = ref<string[]>([])

const disableDialog = ref(false)
const disablePassword = ref('')
const disableCode = ref('')
const disableUseRecovery = ref(false)
const disableBusy = ref(false)
const disableError = ref('')

const regenDialog = ref(false)
const regenPassword = ref('')
const regenBusy = ref(false)
const regenError = ref('')

function openSetup2fa() {
  setupPassword.value = ''
  setupPayload.value = null
  setupQrDataUrl.value = ''
  setupCode.value = ''
  setupError.value = ''
  setupDialog.value = true
}

async function startTotpSetup() {
  if (!setupPassword.value || setupBusy.value) return
  setupBusy.value = true
  setupError.value = ''
  try {
    const { data } = await beginTwoFactorSetup(setupPassword.value)
    setupPayload.value = data
    setupQrDataUrl.value = await QRCode.toDataURL(data.otpAuthUri, { width: 220, margin: 2 })
  } catch (e) {
    setupError.value = extractApiError(e, '生成两步验证二维码失败').message
  } finally {
    setupBusy.value = false
  }
}

async function confirmTotpEnable() {
  if (!setupCode.value.trim() || setupBusy.value) return
  setupBusy.value = true
  setupError.value = ''
  try {
    const { data } = await enableTwoFactor(setupCode.value.trim())
    setupDialog.value = false
    freshRecoveryCodes.value = data.recoveryCodes
    recoveryCodesModal.value = true
    await auth.refresh()
    toast.success('两步验证已开启，请妥善保存备用恢复码')
  } catch (e) {
    setupError.value = extractApiError(e, '验证码校验失败').message
  } finally {
    setupBusy.value = false
  }
}

async function submitDisable2fa() {
  if (!disablePassword.value || !disableCode.value.trim() || disableBusy.value) return
  disableBusy.value = true
  disableError.value = ''
  try {
    await disableTwoFactor(disablePassword.value, disableCode.value.trim(), disableUseRecovery.value)
    disableDialog.value = false
    await auth.refresh()
    toast.success('两步验证已关闭')
  } catch (e) {
    disableError.value = extractApiError(e, '关闭两步验证失败').message
  } finally {
    disableBusy.value = false
  }
}

async function submitRegenerateCodes() {
  if (!regenPassword.value || regenBusy.value) return
  regenBusy.value = true
  regenError.value = ''
  try {
    const { data } = await regenerateRecoveryCodes(regenPassword.value)
    regenDialog.value = false
    freshRecoveryCodes.value = data.recoveryCodes
    recoveryCodesModal.value = true
    await auth.refresh()
  } catch (e) {
    regenError.value = extractApiError(e, '重新生成恢复码失败').message
  } finally {
    regenBusy.value = false
  }
}

async function copyText(value: string, label: string) {
  try {
    await navigator.clipboard.writeText(value)
    toast.success(`已复制${label}`)
  } catch {
    toast.error('复制失败，请手动选中复制')
  }
}

function downloadRecoveryCodes() {
  const content = [
    `墨卷 Unified Media - 两步验证备用恢复码（账号：${auth.user?.username ?? 'admin'}）`,
    '每个恢复码仅可使用一次，请离线妥善保存。',
    '',
    ...freshRecoveryCodes.value,
    '',
  ].join('\n')
  const blob = new Blob([content], { type: 'text/plain;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `unified-media-cms-recovery-codes-${auth.user?.username ?? 'admin'}.txt`
  a.click()
  URL.revokeObjectURL(url)
}

// 3. 已登录会话管理
const sessions = ref<AuthSessionView[]>([])
const sessionsLoading = ref(false)

async function loadSessions() {
  if (!auth.authEnabled || !auth.authenticated) return
  sessionsLoading.value = true
  try {
    const { data } = await listAuthSessions()
    sessions.value = data
  } catch {
    sessions.value = []
  } finally {
    sessionsLoading.value = false
  }
}

async function handleRevokeSession(id: string) {
  try {
    await revokeAuthSession(id)
    toast.success('已注销该设备会话')
    await loadSessions()
  } catch (e) {
    toast.error(extractApiError(e, '注销会话失败').message)
  }
}

async function handleRevokeOthers() {
  try {
    const { data } = await revokeOtherAuthSessions()
    toast.success(data.revoked > 0 ? `已注销其他 ${data.revoked} 台设备` : '没有其他在线设备')
    await loadSessions()
  } catch (e) {
    toast.error(extractApiError(e, '操作失败').message)
  }
}

function deviceLabel(ua: string | null): string {
  if (!ua) return '未知设备'
  if (/iPhone|iPad/i.test(ua)) return 'iOS 设备'
  if (/Android/i.test(ua)) return 'Android 设备'
  if (/Macintosh|Mac OS/i.test(ua)) return 'macOS 浏览器'
  if (/Windows/i.test(ua)) return 'Windows 浏览器'
  if (/Linux/i.test(ua)) return 'Linux 浏览器'
  return ua.slice(0, 48)
}

onMounted(() => {
  void auth.refresh().then(loadSessions)
})
</script>

<template>
  <div class="page-view">
    <div class="page-toolbar">
      <div class="sec-toolbar-head">
        <h3>账号与安全</h3>
        <p class="sec-toolbar-sub">管理管理员密码、两步验证（TOTP 2FA）与已登录设备会话。</p>
      </div>
    </div>

    <div class="page-body sec-body">
      <v-alert v-if="!auth.authEnabled" type="info" variant="tonal" class="mb-4">
        当前实例处于本机免登录模式（<code>CMS_AUTH_ENABLED=false</code>）。线上部署时设置 <code>CMS_AUTH_ENABLED=true</code> 即可启用账号登录与两步验证。
      </v-alert>

      <template v-else-if="auth.user">
        <div class="sec-grid">
          <!-- 1. 两步验证（2FA） -->
          <section class="sec-card" data-testid="security-2fa-card">
            <div class="sec-card-head">
              <div>
                <h2>两步验证（TOTP 2FA）</h2>
                <p class="sec-desc">使用 Apple 密码、Google Authenticator、1Password 或 Bitwarden 扫码生成 6 位动态码，显著提升公网部署安全性。</p>
              </div>
              <v-chip class="sec-status-chip" :color="auth.user.totpEnabled ? 'success' : 'default'" size="small" variant="tonal">
                {{ auth.user.totpEnabled ? '已开启' : '未开启' }}
              </v-chip>
            </div>

          <div v-if="auth.user.totpEnabled" class="sec-2fa-meta">
            <span>剩余可用备用恢复码：<strong>{{ auth.user.remainingRecoveryCodes }}</strong> 个</span>
            <div class="sec-actions">
              <v-btn size="small" variant="tonal" @click="regenPassword = ''; regenError = ''; regenDialog = true">
                重新生成恢复码
              </v-btn>
              <v-btn size="small" variant="text" color="error" @click="disablePassword = ''; disableCode = ''; disableUseRecovery = false; disableError = ''; disableDialog = true">
                关闭两步验证
              </v-btn>
            </div>
          </div>
          <div v-else class="sec-actions">
            <v-btn color="primary" variant="flat" prepend-icon="mdi-shield-lock-outline" data-testid="security-enable-2fa" @click="openSetup2fa">
              开启两步验证
            </v-btn>
          </div>
        </section>

        <!-- 2. 修改密码 -->
        <section class="sec-card" data-testid="security-password-card">
          <div class="sec-card-head">
            <div>
              <h2>修改登录密码</h2>
              <p class="sec-desc">当前管理员账号：<strong>{{ auth.user.username }}</strong>。修改密码后将自动注销其他设备会话。</p>
            </div>
          </div>
          <v-alert v-if="passwordError" type="error" variant="tonal" density="compact" class="mb-3">{{ passwordError }}</v-alert>
          <form class="sec-form" @submit.prevent="submitChangePassword">
            <v-text-field v-model="currentPassword" label="当前密码" type="password" autocomplete="current-password" density="compact" variant="outlined" hide-details />
            <v-text-field v-model="newPassword" label="新密码（至少 10 位，含字母与数字）" type="password" autocomplete="new-password" density="compact" variant="outlined" hide-details />
            <v-text-field v-model="confirmPassword" label="确认新密码" type="password" autocomplete="new-password" density="compact" variant="outlined" hide-details
              :error="Boolean(confirmPassword) && newPassword !== confirmPassword" />
            <div>
              <v-btn type="submit" color="primary" variant="tonal" :loading="passwordSaving" :disabled="!canChangePassword">
                更新密码
              </v-btn>
            </div>
          </form>
        </section>
      </div>

      <!-- 3. 已登录设备会话 -->
      <section class="sec-card mt-4" data-testid="security-sessions-card">
        <div class="sec-card-head">
          <div>
            <h2>已登录设备会话</h2>
            <p class="sec-desc">所有会话均在服务端保存状态，注销后立即失效。</p>
          </div>
          <v-btn v-if="sessions.length > 1" size="small" variant="tonal" color="warning" @click="handleRevokeOthers">
            注销其他全部设备
          </v-btn>
        </div>
        <v-progress-linear v-if="sessionsLoading" indeterminate class="mb-2" />
        <div v-else class="sec-session-list">
          <div v-for="s in sessions" :key="s.id" class="sec-session-row">
            <div class="sec-session-main">
              <div class="sec-session-title">
                <strong>{{ deviceLabel(s.userAgent) }}</strong>
                <v-chip v-if="s.current" size="x-small" color="primary" variant="tonal">当前设备</v-chip>
                <v-chip v-if="s.rememberMe" size="x-small" variant="outlined">30 天信任</v-chip>
              </div>
              <div class="sec-session-meta">
                <span>IP：{{ s.ipAddress || '-' }}</span>
                <span>最近活跃：{{ formatDate(s.lastSeenAt, 'full') }}</span>
                <span>有效期至：{{ formatDate(s.expiresAt, 'full') }}</span>
              </div>
            </div>
            <v-btn v-if="!s.current" size="small" variant="text" color="error" @click="handleRevokeSession(s.id)">
              踢下线
            </v-btn>
          </div>
        </div>
      </section>
      </template>
    </div>

    <!-- 开启 2FA 弹窗 -->
    <v-dialog v-model="setupDialog" max-width="480" :persistent="setupBusy">
      <v-card>
        <v-card-title>开启两步验证（TOTP 2FA）</v-card-title>
        <v-card-text>
          <v-alert v-if="setupError" type="error" variant="tonal" density="compact" class="mb-3">{{ setupError }}</v-alert>
          <template v-if="!setupPayload">
            <p class="sec-desc mb-3">请先验证当前管理员密码以生成绑定二维码。</p>
            <v-text-field v-model="setupPassword" label="当前密码" type="password" density="compact" variant="outlined" hide-details
              autofocus @keyup.enter="startTotpSetup" />
          </template>
          <template v-else>
            <p class="sec-desc mb-3">用验证器 App 扫描下方二维码（本地离线生成），然后输入生成的 6 位动态码完成绑定：</p>
            <div class="sec-qr-wrap">
              <img v-if="setupQrDataUrl" :src="setupQrDataUrl" alt="TOTP 二维码" class="sec-qr-img" />
              <div class="sec-secret-box">
                <span class="sec-secret-label">或手动输入密钥</span>
                <code>{{ setupPayload.secret }}</code>
                <v-btn size="x-small" variant="text" @click="copyText(setupPayload.secret, '密钥')">复制</v-btn>
              </div>
            </div>
            <v-text-field v-model="setupCode" label="输入 6 位动态验证码" inputmode="numeric" density="compact" variant="outlined"
              hide-details class="mt-4" autofocus @keyup.enter="confirmTotpEnable" />
          </template>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn :disabled="setupBusy" @click="setupDialog = false">取消</v-btn>
          <v-btn v-if="!setupPayload" color="primary" :loading="setupBusy" :disabled="!setupPassword" @click="startTotpSetup">下一步</v-btn>
          <v-btn v-else color="primary" :loading="setupBusy" :disabled="!setupCode.trim()" @click="confirmTotpEnable">验证并启用</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- 一次性展示 8 个备用恢复码 -->
    <v-dialog v-model="recoveryCodesModal" max-width="480" persistent>
      <v-card>
        <v-card-title>保存备用恢复码</v-card-title>
        <v-card-text>
          <v-alert type="warning" variant="tonal" density="compact" class="mb-3">
            以下 8 个恢复码仅在此显示一次。手机丢失时可用恢复码登录，每个仅限使用一次。
          </v-alert>
          <div class="sec-codes-grid">
            <code v-for="code in freshRecoveryCodes" :key="code">{{ code }}</code>
          </div>
          <div class="sec-actions mt-4">
            <v-btn size="small" variant="tonal" prepend-icon="mdi-content-copy" @click="copyText(freshRecoveryCodes.join('\n'), '全部恢复码')">
              复制全部
            </v-btn>
            <v-btn size="small" variant="tonal" prepend-icon="mdi-download" @click="downloadRecoveryCodes">
              下载为文本文件
            </v-btn>
          </div>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn color="primary" @click="recoveryCodesModal = false; freshRecoveryCodes = []">我已保存</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- 关闭 2FA 弹窗 -->
    <v-dialog v-model="disableDialog" max-width="440" :persistent="disableBusy">
      <v-card>
        <v-card-title>关闭两步验证</v-card-title>
        <v-card-text>
          <v-alert v-if="disableError" type="error" variant="tonal" density="compact" class="mb-3">{{ disableError }}</v-alert>
          <div class="sec-form">
            <v-text-field v-model="disablePassword" label="当前密码" type="password" density="compact" variant="outlined" hide-details />
            <v-text-field v-model="disableCode" :label="disableUseRecovery ? '备用恢复码' : '6 位动态验证码'" density="compact" variant="outlined" hide-details />
            <v-checkbox v-model="disableUseRecovery" label="使用备用恢复码" density="compact" hide-details />
          </div>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn :disabled="disableBusy" @click="disableDialog = false">取消</v-btn>
          <v-btn color="error" :loading="disableBusy" :disabled="!disablePassword || !disableCode.trim()" @click="submitDisable2fa">确认关闭</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- 重新生成恢复码弹窗 -->
    <v-dialog v-model="regenDialog" max-width="420" :persistent="regenBusy">
      <v-card>
        <v-card-title>重新生成备用恢复码</v-card-title>
        <v-card-text>
          <v-alert v-if="regenError" type="error" variant="tonal" density="compact" class="mb-3">{{ regenError }}</v-alert>
          <p class="sec-desc mb-3">生成新恢复码后，旧的未使用恢复码将立即作废。</p>
          <v-text-field v-model="regenPassword" label="当前密码" type="password" density="compact" variant="outlined" hide-details
            autofocus @keyup.enter="submitRegenerateCodes" />
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn :disabled="regenBusy" @click="regenDialog = false">取消</v-btn>
          <v-btn color="primary" :loading="regenBusy" :disabled="!regenPassword" @click="submitRegenerateCodes">确认生成</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.sec-toolbar-head { display: flex; flex-direction: column; gap: 4px; }
.sec-toolbar-sub { margin: 0; font-size: 12.5px; color: rgb(var(--v-theme-on-surface-variant)); line-height: 1.3; }
.sec-body { flex: 1 1 auto; overflow-y: auto; }
.sec-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; max-width: 1120px; }
.sec-card {
  padding: 20px 22px;
  border-radius: 12px;
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
}
.sec-body > .sec-card { max-width: 1120px; }
.sec-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}
.sec-status-chip { flex-shrink: 0; }
.sec-card-head h2 { margin: 0 0 4px; font-size: 16px; font-weight: 600; }
.sec-desc { margin: 0; font-size: 13px; line-height: 1.5; color: rgb(var(--v-theme-on-surface-variant)); }
.sec-form { display: flex; flex-direction: column; gap: 12px; }
.sec-2fa-meta { display: flex; flex-direction: column; gap: 12px; font-size: 13px; }
.sec-actions { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; }
.sec-qr-wrap { display: flex; flex-direction: column; align-items: center; gap: 12px; }
.sec-qr-img { width: 200px; height: 200px; border-radius: 10px; background: #fff; padding: 8px; }
.sec-secret-box {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 8px;
  background: rgba(var(--v-theme-on-surface), 0.05);
}
.sec-secret-label { font-size: 12px; color: rgb(var(--v-theme-on-surface-variant)); flex-shrink: 0; }
.sec-secret-box code { font-family: var(--font-mono, monospace); font-size: 12px; overflow-wrap: anywhere; }
.sec-codes-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.sec-codes-grid code {
  padding: 8px 10px;
  border-radius: 6px;
  text-align: center;
  font-family: var(--font-mono, monospace);
  font-size: 13.5px;
  letter-spacing: 0.08em;
  background: rgba(var(--v-theme-on-surface), 0.06);
}
.sec-session-list { display: flex; flex-direction: column; gap: 10px; }
.sec-session-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 8px;
  background: rgba(var(--v-theme-on-surface), 0.03);
  border: 1px solid rgba(var(--v-theme-on-surface), 0.06);
}
.sec-session-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 13.5px; }
.sec-session-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  margin-top: 4px;
  font-size: 12px;
  color: rgb(var(--v-theme-on-surface-variant));
}
@media (max-width: 860px) { .sec-grid { grid-template-columns: 1fr; } }
</style>
