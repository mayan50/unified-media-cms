import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getAuthStatus, logoutAuth, type AuthUserView } from '../api/auth'

export const useAuthStore = defineStore('auth', () => {
  const loaded = ref(false)
  const authEnabled = ref(false)
  const initialized = ref(true)
  const authenticated = ref(true)
  const requiresTwoFactorPending = ref(false)
  const setupTokenRequired = ref(false)
  const user = ref<AuthUserView | null>(null)
  let inflight: Promise<void> | null = null

  async function refresh() {
    if (inflight) return inflight
    inflight = (async () => {
      try {
        const { data } = await getAuthStatus()
        authEnabled.value = data.authEnabled
        initialized.value = data.initialized
        authenticated.value = data.authenticated
        requiresTwoFactorPending.value = data.requiresTwoFactorPending
        setupTokenRequired.value = Boolean(data.setupTokenRequired)
        user.value = data.user
      } catch {
        // 后端不可达或旧版本无 /api/auth/status 时不阻塞页面正常报错展示
      } finally {
        loaded.value = true
        inflight = null
      }
    })()
    return inflight
  }

  async function ensureLoaded() {
    if (!loaded.value) {
      await refresh()
    }
  }

  function setAuthenticated(nextUser: AuthUserView) {
    authEnabled.value = true
    initialized.value = true
    authenticated.value = true
    requiresTwoFactorPending.value = false
    user.value = nextUser
    loaded.value = true
  }

  function markUnauthenticated() {
    if (!authEnabled.value) return
    authenticated.value = false
    user.value = null
  }

  async function logout() {
    try {
      await logoutAuth()
    } finally {
      authenticated.value = false
      requiresTwoFactorPending.value = false
      user.value = null
    }
  }

  return {
    loaded,
    authEnabled,
    initialized,
    authenticated,
    requiresTwoFactorPending,
    setupTokenRequired,
    user,
    refresh,
    ensureLoaded,
    setAuthenticated,
    markUnauthenticated,
    logout,
  }
})
