<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { setupInitialAdmin } from '../../api/auth'
import { useAuthStore } from '../../stores/auth'
import { extractApiError } from '../../utils/apiError'

const router = useRouter()
const auth = useAuthStore()

const username = ref('admin')
const password = ref('')
const confirmPassword = ref('')
const setupToken = ref('')
const showPassword = ref(false)
const submitting = ref(false)
const error = ref('')

const passwordValid = computed(() =>
  password.value.length >= 10 && /[A-Za-z]/.test(password.value) && /\d/.test(password.value),
)
const canSubmit = computed(() =>
  !submitting.value
  && /^[A-Za-z0-9_.-]{3,32}$/.test(username.value.trim())
  && passwordValid.value
  && password.value === confirmPassword.value
  && (!auth.setupTokenRequired || Boolean(setupToken.value.trim())),
)

async function submit() {
  if (!canSubmit.value) return
  submitting.value = true
  error.value = ''
  try {
    const { data } = await setupInitialAdmin(username.value.trim(), password.value, setupToken.value.trim() || undefined)
    auth.setAuthenticated(data.user)
    await router.replace('/')
  } catch (e) {
    error.value = extractApiError(e, '初始化失败，请重试').message
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="auth-page">
    <div class="auth-card" data-testid="auth-setup-card">
      <div class="auth-brand">
        <span class="auth-logo-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 5.5A2.5 2.5 0 0 1 6.5 3H12v17H6.5A2.5 2.5 0 0 0 4 22.5V5.5Z"/>
            <path d="M20 5.5A2.5 2.5 0 0 0 17.5 3H12v17h5.5a2.5 2.5 0 0 1 2.5 2.5V5.5Z"/>
          </svg>
        </span>
        <div>
          <h1>初始化管理员账号</h1>
          <p class="auth-sub">首次上线需设定管理员密码；完成后可在「设置 → 账号与安全」开启两步验证（2FA）。</p>
        </div>
      </div>

      <v-alert v-if="error" type="error" variant="tonal" density="compact" class="mb-4" role="alert">
        {{ error }}
      </v-alert>

      <form class="auth-form" @submit.prevent="submit">
        <v-text-field
          v-model="username"
          label="管理员用户名"
          autocomplete="username"
          variant="outlined"
          density="comfortable"
          hint="3–32 位字母、数字或 . _ -"
          persistent-hint
          :disabled="submitting"
          data-testid="setup-username"
        />
        <v-text-field
          v-model="password"
          label="登录密码"
          :type="showPassword ? 'text' : 'password'"
          :append-inner-icon="showPassword ? 'mdi-eye-off-outline' : 'mdi-eye-outline'"
          autocomplete="new-password"
          variant="outlined"
          density="comfortable"
          hint="至少 10 位，需同时包含字母与数字"
          persistent-hint
          :disabled="submitting"
          data-testid="setup-password"
          @click:append-inner="showPassword = !showPassword"
        />
        <v-text-field
          v-model="confirmPassword"
          label="确认密码"
          :type="showPassword ? 'text' : 'password'"
          autocomplete="new-password"
          variant="outlined"
          density="comfortable"
          :error="Boolean(confirmPassword) && password !== confirmPassword"
          :error-messages="Boolean(confirmPassword) && password !== confirmPassword ? '两次输入的密码不一致' : ''"
          :disabled="submitting"
          data-testid="setup-confirm-password"
        />
        <v-text-field
          v-if="auth.setupTokenRequired"
          v-model="setupToken"
          label="初始化令牌（CMS_AUTH_SETUP_TOKEN）"
          autocomplete="off"
          variant="outlined"
          density="comfortable"
          hint="请填写部署环境变量中配置的一次性初始化令牌"
          persistent-hint
          :disabled="submitting"
          data-testid="setup-token"
        />
        <v-btn
          type="submit"
          color="primary"
          size="large"
          block
          :loading="submitting"
          :disabled="!canSubmit"
          data-testid="setup-submit"
        >
          完成初始化并进入系统
        </v-btn>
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
  max-width: 440px;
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
</style>
