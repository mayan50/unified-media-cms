<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { loginWithPassword, verifyTwoFactorCode } from '../../api/auth'
import { useAuthStore } from '../../stores/auth'
import { extractApiError } from '../../utils/apiError'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const step = ref<'password' | '2fa'>(auth.requiresTwoFactorPending ? '2fa' : 'password')
const username = ref('')
const password = ref('')
const rememberMe = ref(true)
const showPassword = ref(false)
const otpCode = ref('')
const useRecoveryCode = ref(false)
const submitting = ref(false)
const error = ref('')

const redirectTarget = computed(() => {
  const raw = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
  // 只允许站内相对路径跳转，防止开放重定向
  return raw.startsWith('/') && !raw.startsWith('//') && !raw.startsWith('/login') && !raw.startsWith('/setup')
    ? raw
    : '/'
})

async function submitPassword() {
  if (submitting.value || !username.value.trim() || !password.value) return
  submitting.value = true
  error.value = ''
  try {
    const { data } = await loginWithPassword(username.value.trim(), password.value, rememberMe.value)
    if (data.requiresTwoFactor) {
      step.value = '2fa'
      otpCode.value = ''
      useRecoveryCode.value = false
      return
    }
    if (data.user) {
      auth.setAuthenticated(data.user)
      await router.replace(redirectTarget.value)
    }
  } catch (e) {
    error.value = extractApiError(e, '登录失败，请检查账号或密码').message
  } finally {
    submitting.value = false
  }
}

async function submitTwoFactor() {
  if (submitting.value || !otpCode.value.trim()) return
  submitting.value = true
  error.value = ''
  try {
    const { data } = await verifyTwoFactorCode(otpCode.value.trim(), useRecoveryCode.value)
    auth.setAuthenticated(data.user)
    await router.replace(redirectTarget.value)
  } catch (e) {
    error.value = extractApiError(e, '验证失败，请重试').message
  } finally {
    submitting.value = false
  }
}

function backToPassword() {
  step.value = 'password'
  otpCode.value = ''
  error.value = ''
}
</script>

<template>
  <div class="auth-page">
    <div class="auth-card" data-testid="auth-login-card">
      <div class="auth-brand">
        <span class="auth-logo-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 5.5A2.5 2.5 0 0 1 6.5 3H12v17H6.5A2.5 2.5 0 0 0 4 22.5V5.5Z"/>
            <path d="M20 5.5A2.5 2.5 0 0 0 17.5 3H12v17h5.5a2.5 2.5 0 0 1 2.5 2.5V5.5Z"/>
          </svg>
        </span>
        <div>
          <h1>{{ step === '2fa' ? '两步验证' : '登录墨卷' }}</h1>
          <p class="auth-sub">
            {{ step === '2fa'
              ? (useRecoveryCode ? '输入启用两步验证时保存的 8 位备用恢复码（每个仅可用一次）。' : '打开验证器 App，输入当前 6 位动态验证码。')
              : 'Unified Media CMS · 个人媒体库与整理后台' }}
          </p>
        </div>
      </div>

      <v-alert v-if="error" type="error" variant="tonal" density="compact" class="mb-4" role="alert">
        {{ error }}
      </v-alert>

      <form v-if="step === 'password'" class="auth-form" @submit.prevent="submitPassword">
        <v-text-field
          v-model="username"
          label="用户名"
          autocomplete="username"
          variant="outlined"
          density="comfortable"
          hide-details
          :disabled="submitting"
          data-testid="login-username"
        />
        <v-text-field
          v-model="password"
          label="密码"
          :type="showPassword ? 'text' : 'password'"
          :append-inner-icon="showPassword ? 'mdi-eye-off-outline' : 'mdi-eye-outline'"
          autocomplete="current-password"
          variant="outlined"
          density="comfortable"
          hide-details
          :disabled="submitting"
          data-testid="login-password"
          @click:append-inner="showPassword = !showPassword"
        />
        <v-checkbox
          v-model="rememberMe"
          label="信任本设备（30 天免重复登录）"
          density="compact"
          hide-details
          color="primary"
          :disabled="submitting"
        />
        <v-btn
          type="submit"
          color="primary"
          size="large"
          block
          :loading="submitting"
          :disabled="!username.trim() || !password"
          data-testid="login-submit"
        >
          登录
        </v-btn>
      </form>

      <form v-else class="auth-form" @submit.prevent="submitTwoFactor">
        <v-text-field
          v-model="otpCode"
          :label="useRecoveryCode ? '备用恢复码（如 ABCD-EFGH）' : '6 位动态验证码'"
          :autocomplete="useRecoveryCode ? 'off' : 'one-time-code'"
          :inputmode="useRecoveryCode ? 'text' : 'numeric'"
          variant="outlined"
          density="comfortable"
          hide-details
          autofocus
          :disabled="submitting"
          data-testid="login-2fa-code"
        />
        <v-btn
          type="submit"
          color="primary"
          size="large"
          block
          :loading="submitting"
          :disabled="!otpCode.trim()"
          data-testid="login-2fa-submit"
        >
          验证并登录
        </v-btn>
        <div class="auth-2fa-actions">
          <v-btn variant="text" size="small" :disabled="submitting" @click="useRecoveryCode = !useRecoveryCode; otpCode = ''; error = ''">
            {{ useRecoveryCode ? '改用验证器 6 位动态码' : '使用备用恢复码' }}
          </v-btn>
          <v-btn variant="text" size="small" :disabled="submitting" @click="backToPassword">
            返回重输密码
          </v-btn>
        </div>
      </form>
    </div>
  </div>
</template>

<style scoped>
.auth-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: rgb(var(--v-theme-background));
}
.auth-card {
  width: 100%;
  max-width: 420px;
  padding: 32px;
  border-radius: 14px;
  background: rgb(var(--v-theme-surface));
  border: 1px solid rgb(var(--v-theme-border-color));
  box-shadow: 0 20px 50px rgba(0, 0, 0, 0.25);
}
.auth-brand {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  margin-bottom: 24px;
}
.auth-logo-mark {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  background: rgba(var(--v-theme-primary), 0.14);
  color: rgb(var(--v-theme-primary));
}
.auth-brand h1 {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
  color: rgb(var(--v-theme-on-surface));
}
.auth-sub {
  margin: 0;
  font-size: 13px;
  line-height: 1.5;
  color: rgb(var(--v-theme-on-surface-variant));
}
.auth-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.auth-2fa-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
</style>
