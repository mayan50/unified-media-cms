import api from './index'

export interface AuthUserView {
  id: string
  username: string
  role: string
  totpEnabled: boolean
  remainingRecoveryCodes: number
  createdAt: string
}

export interface AuthStatusResponse {
  authEnabled: boolean
  initialized: boolean
  authenticated: boolean
  requiresTwoFactorPending: boolean
  setupTokenRequired?: boolean
  user: AuthUserView | null
}

export interface AuthSessionView {
  id: string
  userAgent: string | null
  ipAddress: string | null
  rememberMe: boolean
  createdAt: string
  lastSeenAt: string
  expiresAt: string
  current: boolean
}

export interface TotpSetupPayload {
  secret: string
  otpAuthUri: string
  issuer: string
  accountName: string
}

export function getAuthStatus() {
  return api.get<AuthStatusResponse>('/auth/status')
}

export function setupInitialAdmin(username: string, password: string, setupToken?: string) {
  return api.post<{ authenticated: boolean; user: AuthUserView }>('/auth/setup', {
    username,
    password,
    ...(setupToken ? { setupToken } : {}),
  })
}

export function loginWithPassword(username: string, password: string, rememberMe: boolean) {
  return api.post<{ authenticated: boolean; requiresTwoFactor: boolean; user?: AuthUserView }>('/auth/login', {
    username,
    password,
    rememberMe,
  })
}

export function verifyTwoFactorCode(code: string, useRecoveryCode: boolean) {
  return api.post<{ authenticated: boolean; user: AuthUserView }>('/auth/verify-2fa', { code, useRecoveryCode })
}

export function logoutAuth() {
  return api.post<{ ok: boolean }>('/auth/logout')
}

export function changeAuthPassword(currentPassword: string, newPassword: string) {
  return api.post<{ ok: boolean }>('/auth/password', { currentPassword, newPassword })
}

export function beginTwoFactorSetup(currentPassword: string) {
  return api.post<TotpSetupPayload>('/auth/2fa/setup', { currentPassword })
}

export function enableTwoFactor(code: string) {
  return api.post<{ enabled: boolean; recoveryCodes: string[] }>('/auth/2fa/enable', { code })
}

export function disableTwoFactor(currentPassword: string, code: string, useRecoveryCode: boolean) {
  return api.post<{ enabled: boolean }>('/auth/2fa/disable', { currentPassword, code, useRecoveryCode })
}

export function regenerateRecoveryCodes(currentPassword: string) {
  return api.post<{ recoveryCodes: string[] }>('/auth/2fa/recovery-codes', { currentPassword })
}

export function listAuthSessions() {
  return api.get<AuthSessionView[]>('/auth/sessions')
}

export function revokeAuthSession(id: string) {
  return api.delete<{ ok: boolean }>(`/auth/sessions/${encodeURIComponent(id)}`)
}

export function revokeOtherAuthSessions() {
  return api.post<{ revoked: number }>('/auth/sessions/revoke-others')
}
