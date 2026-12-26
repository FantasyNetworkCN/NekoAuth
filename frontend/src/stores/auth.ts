import { computed, reactive } from 'vue'
import { api, refreshAccessToken, setAccessToken, setSessionLostHandler, setSessionRefreshedHandler } from '@/lib/api'
import type { ContactKind } from '@/lib/api'
import { collectDeviceProfile } from '@/lib/device'
import type { AuthPayload, LoginStepUp, User } from '@/types'

interface AuthState {
  user: User | null
  ready: boolean
  deletionCancelled: boolean
}

const state = reactive<AuthState>({
  user: null,
  ready: false,
  deletionCancelled: false,
})

let refreshTimer: ReturnType<typeof setTimeout> | undefined
let expiredHandler: (() => void) | null = null

function apply(payload: AuthPayload) {
  state.user = payload.user
  state.deletionCancelled = payload.deletionCancelled === true
  setAccessToken(payload.accessToken)
  scheduleRefresh(payload.expiresIn)
}

function clear() {
  state.user = null
  state.ready = true
  state.deletionCancelled = false
  setAccessToken(null)
  if (refreshTimer) clearTimeout(refreshTimer)
  refreshTimer = undefined
}

function scheduleRefresh(expiresIn: number) {
  if (refreshTimer) clearTimeout(refreshTimer)
  const delay = Math.max(10_000, Math.max(0, expiresIn - 60) * 1000)
  refreshTimer = setTimeout(() => {
    void refreshSilently()
  }, delay)
}

async function refreshSilently() {
  const payload = await refreshAccessToken()
  if (!payload) {
    clear()
    expiredHandler?.()
  }
}

setSessionRefreshedHandler((payload) => {
  state.user = payload.user
  scheduleRefresh(payload.expiresIn)
})

setSessionLostHandler(() => {
  clear()
  expiredHandler?.()
})

export const auth = {
  state,
  isAuthenticated: computed(() => state.user !== null),
  isAdmin: computed(() => state.user?.role === 'ADMIN' || state.user?.role === 'SUPER_ADMIN'),
  isSuperAdmin: computed(() => state.user?.role === 'SUPER_ADMIN'),

  setExpiredHandler(handler: () => void) {
    expiredHandler = handler
  },

  async bootstrap() {
    if (state.ready) return
    const payload = await refreshAccessToken()
    if (payload) apply(payload)
    state.ready = true
  },

  async login(identifier: string, password: string) {
    const result = await api.login(identifier, password, await collectDeviceProfile())
    if ('accessToken' in result) {
      apply(result)
      return null
    }
    return result
  },

  async verifyLoginStepUp(challengeId: string, code: string) {
    const payload = await api.verifyLoginStepUp(challengeId, code)
    apply(payload)
  },

  async resendLoginStepUp(challengeId: string, method?: 'email' | 'sms'): Promise<LoginStepUp> {
    return api.resendLoginStepUp(challengeId, method)
  },

  async register(input: { nickname?: string; email: string; password: string; verificationCode: string }) {
    const payload = await api.register({ ...input, device: await collectDeviceProfile() })
    apply(payload)
  },

  async registerByPhone(input: { nickname?: string; phone: string; password: string; verificationCode: string }) {
    const payload = await api.registerByPhone({ ...input, device: await collectDeviceProfile() })
    apply(payload)
  },

  async updateProfile(nickname: string): Promise<User> {
    const updated = await api.updateProfile(nickname)
    state.user = updated
    return updated
  },

  async updateAccountRegion(region: string): Promise<User> {
    const updated = await api.updateAccountRegion(region)
    state.user = updated
    return updated
  },

  async bindContact(kind: ContactKind, contact: string, verificationCode: string, currentPassword: string) {
    const updated = await api.bindContact(kind, contact, verificationCode, currentPassword)
    if (state.user?.id === updated.id) state.user = updated
  },

  async uploadAvatar(file: File): Promise<User> {
    const updated = await api.uploadAvatar(file)
    state.user = updated
    return updated
  },

  async logout() {
    try {
      await api.logout()
    } finally {
      clear()
    }
  },

  clear,
}
