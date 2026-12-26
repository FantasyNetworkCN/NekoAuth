import type {
  AccountRegionOption,
  ApiErrorBody,
  AdminSettings,
  AuditLog,
  AuthPayload,
  DeviceProfile,
  LoginStepUp,
  CreatedOAuthClient,
  OAuthAuthorizeView,
  OAuthClient,
  OAuthScopeDetail,
  PageResponse,
  RegistrationCaptcha,
  RegistrationPolicy,
  Session,
  SettingsUpdate,
  SetupInstallRequest,
  SetupResult,
  SetupStatus,
  User,
  UserRoleFilter,
  VerificationCodeSent,
} from '@/types'

const API_BASE = (import.meta.env.VITE_API_BASE_URL || '/api').replace(/\/$/, '')

export type ContactKind = 'email' | 'phone'

let accessToken: string | null = null
let refreshInFlight: Promise<AuthPayload | null> | null = null
let sessionLostHandler: (() => void) | null = null
let sessionRefreshedHandler: ((payload: AuthPayload) => void) | null = null

async function withRefreshLock<T>(callback: () => Promise<T>): Promise<T> {
  const locks = (navigator as unknown as {
    locks?: { request<R>(name: string, callback: () => Promise<R>): Promise<R> }
  }).locks
  if (!locks) return callback()
  return locks.request('nekoauth-refresh-token', callback)
}

export class ApiError extends Error {
  readonly status: number
  readonly code: string
  readonly fields: Record<string, string>

  constructor(status: number, code: string, message: string, fields: Record<string, string> = {}) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.fields = fields
  }
}

export function setAccessToken(token: string | null) {
  accessToken = token
}

export function setSessionLostHandler(handler: () => void) {
  sessionLostHandler = handler
}

export function setSessionRefreshedHandler(handler: (payload: AuthPayload) => void) {
  sessionRefreshedHandler = handler
}

interface RequestOptions {
  retry?: boolean
  auth?: boolean
}

async function requestOnce<T>(path: string, init: RequestInit = {}, auth = true): Promise<T> {
  const headers = new Headers(init.headers)
  if (init.body !== undefined && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  if (auth && accessToken) {
    headers.set('Authorization', `Bearer ${accessToken}`)
  }

  const response = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers,
    credentials: 'include',
    cache: 'no-store',
  })

  if (response.status === 204) return undefined as T

  const text = await response.text()
  let body: unknown = null
  if (text) {
    try {
      body = JSON.parse(text)
    } catch {
      body = null
    }
  }

  if (!response.ok) {
    const errorBody = (body ?? {}) as ApiErrorBody
    throw new ApiError(
      response.status,
      errorBody.code || 'REQUEST_FAILED',
      errorBody.message || '请求失败，请稍后重试',
      errorBody.fields || {},
    )
  }

  return body as T
}

export async function request<T>(
  path: string,
  init: RequestInit = {},
  options: RequestOptions = {},
): Promise<T> {
  const retry = options.retry ?? true
  const auth = options.auth ?? true
  try {
    return await requestOnce<T>(path, init, auth)
  } catch (error) {
    if (retry && auth && error instanceof ApiError && error.status === 401) {
      const refreshed = await refreshAccessToken()
      if (refreshed) return requestOnce<T>(path, init, true)
      sessionLostHandler?.()
    }
    throw error
  }
}

export async function refreshAccessToken(): Promise<AuthPayload | null> {
  if (refreshInFlight) return refreshInFlight

  refreshInFlight = withRefreshLock(() =>
    requestOnce<AuthPayload>('/auth/refresh', { method: 'POST' }, false))
    .then((payload) => {
      accessToken = payload.accessToken
      sessionRefreshedHandler?.(payload)
      return payload
    })
    .catch(() => {
      accessToken = null
      return null
    })
    .finally(() => {
      refreshInFlight = null
    })

  return refreshInFlight
}

export const api = {
  setupStatus() {
    return request<SetupStatus>('/setup/status', {}, { auth: false, retry: false })
  },

  installSetup(input: SetupInstallRequest, setupToken: string) {
    return request<SetupResult>(
      '/setup/install',
      {
        method: 'POST',
        headers: { 'X-Setup-Token': setupToken },
        body: JSON.stringify(input),
      },
      { auth: false, retry: false },
    )
  },

  login(identifier: string, password: string, device?: DeviceProfile | null) {
    return request<AuthPayload | LoginStepUp>(
      '/auth/login',
      { method: 'POST', body: JSON.stringify({ identifier, password, device: device || undefined }) },
      { auth: false, retry: false },
    )
  },

  verifyLoginStepUp(challengeId: string, code: string) {
    return request<AuthPayload>(
      '/auth/login/challenge/verify',
      { method: 'POST', body: JSON.stringify({ challengeId, code }) },
      { auth: false, retry: false },
    )
  },

  resendLoginStepUp(challengeId: string, method?: 'email' | 'sms') {
    return request<LoginStepUp>(
      '/auth/login/challenge/resend',
      { method: 'POST', body: JSON.stringify({ challengeId, method }) },
      { auth: false, retry: false },
    )
  },

  resolveWebEntry(returnTo: string) {
    return request<{ returnTo: string }>('/auth/web-entry/resolve', {
      method: 'POST',
      body: JSON.stringify({ returnTo }),
    })
  },

  register(input: {
    nickname?: string
    email: string
    password: string
    verificationCode: string
    device?: DeviceProfile
  }) {
    return request<AuthPayload>(
      '/auth/register',
      { method: 'POST', body: JSON.stringify(input) },
      { auth: false, retry: false },
    )
  },

  registrationCaptcha() {
    return request<RegistrationCaptcha>(
      '/auth/register/captcha',
      {},
      { auth: false, retry: false },
    )
  },

  registerByPhone(input: {
    nickname?: string
    phone: string
    password: string
    verificationCode: string
    device?: DeviceProfile
  }) {
    return request<AuthPayload>(
      '/auth/register/phone',
      { method: 'POST', body: JSON.stringify(input) },
      { auth: false, retry: false },
    )
  },

  requestPhoneRegistrationCode(phone: string, captchaId: string, captchaAnswer: string) {
    return request<VerificationCodeSent>(
      '/auth/register/phone/code',
      { method: 'POST', body: JSON.stringify({ phone, captchaId, captchaAnswer }) },
      { auth: false, retry: false },
    )
  },

  requestRegistrationCode(email: string, captchaId: string, captchaAnswer: string) {
    return request<VerificationCodeSent>(
      '/auth/register/code',
      { method: 'POST', body: JSON.stringify({ email, captchaId, captchaAnswer }) },
      { auth: false, retry: false },
    )
  },

  passwordResetOptions() {
    return request<{ smsEnabled: boolean }>('/auth/password/reset-options', {}, { auth: false, retry: false })
  },

  requestPasswordResetCode(kind: ContactKind, contact: string, captchaId: string, captchaAnswer: string) {
    return request<VerificationCodeSent>(
      kind === 'phone' ? '/auth/password/phone/reset-code' : '/auth/password/reset-code',
      { method: 'POST', body: JSON.stringify({ [kind]: contact, captchaId, captchaAnswer }) },
      { auth: false, retry: false },
    )
  },

  resetPassword(kind: ContactKind, contact: string, code: string, newPassword: string) {
    return request<void>(
      kind === 'phone' ? '/auth/password/phone/reset' : '/auth/password/reset',
      { method: 'POST', body: JSON.stringify({ [kind]: contact, code, newPassword }) },
      { auth: false, retry: false },
    )
  },

  logout() {
    return request<void>('/auth/logout', { method: 'POST' }, { auth: false, retry: false })
  },

  me() {
    return request<User>('/auth/me')
  },

  sendContactCode(kind: ContactKind, contact: string, captchaId: string, captchaAnswer: string) {
    return request<VerificationCodeSent>(`/auth/me/${kind}/code`, {
      method: 'POST',
      body: JSON.stringify({ [kind]: contact, captchaId, captchaAnswer }),
    })
  },

  bindContact(kind: ContactKind, contact: string, verificationCode: string, currentPassword: string) {
    return request<User>(`/auth/me/${kind}`, {
      method: 'POST',
      body: JSON.stringify({ [kind]: contact, verificationCode, currentPassword }),
    })
  },

  updateProfile(nickname: string) {
    return request<User>('/auth/me', {
      method: 'PATCH',
      body: JSON.stringify({ nickname }),
    })
  },

  updateAccountRegion(region: string) {
    return request<User>('/auth/me/region', {
      method: 'PATCH',
      body: JSON.stringify({ region }),
    })
  },

  uploadAvatar(file: File) {
    const form = new FormData()
    form.append('avatar', file)
    return request<User>('/auth/avatar', {
      method: 'POST',
      body: form,
    })
  },

  changePassword(currentPassword: string, newPassword: string) {
    return request<void>('/auth/password', {
      method: 'POST',
      body: JSON.stringify({ currentPassword, newPassword }),
    })
  },

  sessions() {
    return request<Session[]>('/auth/sessions')
  },

  revokeSession(id: number) {
    return request<void>(`/auth/sessions/${id}`, { method: 'DELETE' })
  },

  revokeAllSessions() {
    return request<void>('/auth/sessions', { method: 'DELETE' })
  },

  sendAccountCancellationCode(method: 'email' | 'sms', captchaId: string, captchaAnswer: string) {
    return request<VerificationCodeSent>('/auth/me/cancellation/code', {
      method: 'POST',
      body: JSON.stringify({ method, captchaId, captchaAnswer }),
    })
  },

  cancelAccount(method: 'email' | 'sms', verificationCode: string) {
    return request<void>('/auth/me', {
      method: 'DELETE',
      body: JSON.stringify({ method, verificationCode }),
    })
  },

  registrationPolicy() {
    return request<RegistrationPolicy>('/auth/registration-policy', {}, { auth: false, retry: false })
  },

  accountRegions() {
    return request<AccountRegionOption[]>('/auth/regions', {}, { auth: false, retry: false })
  },

  users(query = '', role: UserRoleFilter | null = null, page = 0, size = 20) {
    const params = new URLSearchParams({ query, page: String(page), size: String(size) })
    if (role) params.set('role', role)
    return request<PageResponse<User>>(`/admin/users?${params}`)
  },

  updateUser(id: number, patch: { enabled?: boolean; role?: 'USER' | 'TEST' | 'ADMIN' | 'SUPER_ADMIN' }) {
    return request<User>(`/admin/users/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    })
  },

  auditLogs(query = '', page = 0, size = 30) {
    const params = new URLSearchParams({ query, page: String(page), size: String(size) })
    return request<PageResponse<AuditLog>>(`/admin/audit-logs?${params}`)
  },

  settings() {
    return request<AdminSettings>('/admin/settings')
  },

  updateSettings(input: SettingsUpdate) {
    return request<AdminSettings>('/admin/settings', {
      method: 'PUT',
      body: JSON.stringify(input),
    })
  },

  sendTestEmail(recipient: string) {
    return request<{ message: string }>('/admin/settings/mail/test', {
      method: 'POST',
      body: JSON.stringify({ recipient }),
    })
  },

  oauthAuthorize(params: Record<string, string>) {
    const search = new URLSearchParams()
    Object.entries(params).forEach(([name, value]) => {
      if (value) search.set(name, value)
    })
    return request<OAuthAuthorizeView>(`/oauth/authorize?${search}`)
  },

  decideOAuthAuthorize(input: {
    clientId: string
    redirectUri: string
    responseType: string
    scope: string
    state?: string
    nonce?: string
    codeChallenge?: string
    codeChallengeMethod?: string
    prompt?: string
    loginHint?: string
    maxAge?: string
    approved: boolean
  }) {
    return request<{ redirectUrl: string }>('/oauth/authorize/decision', {
      method: 'POST',
      body: JSON.stringify(input),
    })
  },

  oauthClients() {
    return request<OAuthClient[]>('/admin/oauth-clients')
  },

  oauthAdminScopes() {
    return request<OAuthScopeDetail[]>('/admin/oauth-clients/scopes')
  },

  createOAuthClient(input: {
    name: string
    description: string
    redirectUris: string[]
    postLogoutRedirectUris: string[]
    scopes: string[]
    publicClient: boolean
    accessTokenTtlSeconds?: number | null
  }) {
    return request<CreatedOAuthClient>('/admin/oauth-clients', {
      method: 'POST',
      body: JSON.stringify(input),
    })
  },

  updateOAuthClient(id: number, patch: {
    name?: string
    description?: string
    redirectUris?: string[]
    postLogoutRedirectUris?: string[]
    scopes?: string[]
    enabled?: boolean
    publicClient?: boolean
    accessTokenTtlSeconds?: number | null
  }) {
    return request<OAuthClient>(`/admin/oauth-clients/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(patch),
    })
  },

  rotateOAuthClientSecret(id: number) {
    return request<CreatedOAuthClient>(`/admin/oauth-clients/${id}/secret`, { method: 'POST' })
  },
}
