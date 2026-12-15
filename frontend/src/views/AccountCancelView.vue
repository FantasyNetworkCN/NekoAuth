<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import AppIcon from '@/components/AppIcon.vue'
import AppLogo from '@/components/AppLogo.vue'
import { ApiError, api } from '@/lib/api'
import { showToast } from '@/lib/toast'
import { auth } from '@/stores/auth'
import type { RegistrationCaptcha } from '@/types'

type VerificationMethod = 'email' | 'sms'

const router = useRouter()
const user = computed(() => auth.state.user)
const displayName = computed(() => user.value?.displayName || user.value?.username || 'Neko')
const smsEnabled = ref(false)
const optionsLoaded = ref(false)
const selectedMethod = ref<VerificationMethod | ''>('')
const captcha = ref<RegistrationCaptcha>()
const captchaLoading = ref(false)
const captchaError = ref('')
const sending = ref(false)
const submitting = ref(false)
const sentMethod = ref<VerificationMethod | ''>('')
const sentTarget = ref('')
const feedback = ref('')
const error = ref('')
const cooldown = ref(0)
const codeInput = ref<HTMLInputElement>()
const form = reactive({
  captchaAnswer: '',
  verificationCode: '',
  understood: false,
})
let countdownTimer: ReturnType<typeof setInterval> | undefined
let captchaRequest = 0

const availableMethods = computed<VerificationMethod[]>(() => {
  const current = user.value
  if (!current) return []
  const methods: VerificationMethod[] = []
  if (current.email) methods.push('email')
  if (current.phone && smsEnabled.value) methods.push('sms')
  return methods
})
const smsBoundButDisabled = computed(() => Boolean(user.value?.phone) && optionsLoaded.value && !smsEnabled.value)
const activeMethod = computed(() => selectedMethod.value || availableMethods.value[0] || '')
const activeTarget = computed(() => targetFor(activeMethod.value))
const canSubmit = computed(() =>
  Boolean(activeMethod.value)
  && sentMethod.value === activeMethod.value
  && sentTarget.value === activeTarget.value
  && /^[0-9]{6}$/.test(form.verificationCode.trim())
  && form.understood,
)

function targetFor(method: VerificationMethod | ''): string {
  if (method === 'email') return user.value?.email || ''
  if (method === 'sms') return user.value?.phone || ''
  return ''
}

function maskTarget(method: VerificationMethod | '', target: string): string {
  if (!target) return ''
  if (method === 'sms') {
    const digits = target.replace(/^\+86/, '')
    return digits.length >= 7 ? `${digits.slice(0, 3)}****${digits.slice(-4)}` : '***'
  }
  const at = target.indexOf('@')
  return at > 0 ? `${target.slice(0, 1)}***${target.slice(at)}` : '***'
}

const maskedTarget = computed(() => maskTarget(activeMethod.value, activeTarget.value))
const methodLabel = computed(() => activeMethod.value === 'sms' ? '短信' : '邮件')

function stopCountdown() {
  if (countdownTimer) clearInterval(countdownTimer)
  countdownTimer = undefined
  cooldown.value = 0
}

function startCountdown(seconds: number) {
  stopCountdown()
  const resendAt = Date.now() + seconds * 1000
  cooldown.value = seconds
  countdownTimer = setInterval(() => {
    cooldown.value = Math.max(0, Math.ceil((resendAt - Date.now()) / 1000))
    if (cooldown.value === 0) stopCountdown()
  }, 1000)
}

async function loadCaptcha() {
  const request = ++captchaRequest
  captchaLoading.value = true
  captcha.value = undefined
  captchaError.value = ''
  form.captchaAnswer = ''
  try {
    const result = await api.registrationCaptcha()
    if (request === captchaRequest) captcha.value = result
  } catch {
    if (request === captchaRequest) {
      captchaError.value = '图形验证码加载失败，请点击刷新重试。'
    }
  } finally {
    if (request === captchaRequest) captchaLoading.value = false
  }
}

async function selectMethod(method: VerificationMethod) {
  if (sending.value || submitting.value || method === selectedMethod.value) return
  selectedMethod.value = method
  sentMethod.value = ''
  sentTarget.value = ''
  feedback.value = ''
  error.value = ''
  form.verificationCode = ''
  stopCountdown()
  await loadCaptcha()
}

function messageFor(caught: unknown, fallback: string) {
  if (!(caught instanceof ApiError)) return fallback
  return Object.values(caught.fields)[0] || caught.message
}

async function sendCode() {
  if (sending.value || submitting.value || captchaLoading.value || cooldown.value > 0) return
  if (!activeMethod.value) {
    error.value = '当前账户没有可用的验证方式'
    return
  }
  error.value = ''
  feedback.value = ''
  if (!captcha.value || !/^[A-Za-z0-9]{5}$/.test(form.captchaAnswer.trim())) {
    error.value = '请输入图中的 5 位验证码'
    return
  }

  sending.value = true
  try {
    const method = activeMethod.value as VerificationMethod
    const target = targetFor(method)
    const result = await api.sendAccountCancellationCode(
      method,
      captcha.value.id,
      form.captchaAnswer.trim(),
    )
    sentMethod.value = method
    sentTarget.value = target
    form.verificationCode = ''
    feedback.value = result.message
    startCountdown(result.resendAfterSeconds)
    await nextTick()
    codeInput.value?.focus()
  } catch (caught) {
    error.value = messageFor(caught, '验证码发送失败，请稍后重试')
  } finally {
    sending.value = false
    void loadCaptcha()
  }
}

async function submitCancellation() {
  if (submitting.value || sending.value) return
  error.value = ''
  if (!activeMethod.value) {
    error.value = '当前账户没有可用的验证方式'
    return
  }
  if (sentMethod.value !== activeMethod.value || sentTarget.value !== activeTarget.value) {
    error.value = `请先获取${methodLabel.value}验证码`
    return
  }
  if (!/^[0-9]{6}$/.test(form.verificationCode.trim())) {
    error.value = '请输入收到的 6 位验证码'
    return
  }
  if (!form.understood) {
    error.value = '请先确认你已了解注销规则'
    return
  }

  submitting.value = true
  try {
    await api.cancelAccount(activeMethod.value, form.verificationCode.trim())
    auth.clear()
    showToast('注销申请已提交，所有设备已退出；80 天内登录可取消注销', 'success')
    await router.replace({ name: 'login', query: { reason: 'cancellation-requested' } })
  } catch (caught) {
    error.value = messageFor(caught, '账号注销失败，请稍后重试')
    form.verificationCode = ''
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  try {
    smsEnabled.value = (await api.passwordResetOptions()).smsEnabled
  } catch {
    smsEnabled.value = false
  } finally {
    optionsLoaded.value = true
    selectedMethod.value = availableMethods.value[0] || ''
    if (selectedMethod.value) void loadCaptcha()
  }
})

onBeforeUnmount(() => {
  captchaRequest++
  stopCountdown()
})
</script>

<template>
  <div class="cancel-page">
    <header class="cancel-topbar">
      <div class="topbar-inner">
        <RouterLink to="/account" class="brand-link" aria-label="梦幻网络账户中心">
          <AppLogo :size="34" />
        </RouterLink>
        <span class="account-mode"><b>/</b> NEKO ID · ACCOUNT CLOSURE</span>
        <RouterLink class="btn btn-secondary btn-small" :to="{ name: 'account' }">
          <AppIcon name="chevron-left" :size="14" />
          返回账户中心
        </RouterLink>
      </div>
    </header>

    <main v-if="user" class="cancel-main">
      <header class="cancel-heading">
        <p class="cancel-eyebrow"><span></span> DANGER ZONE · 80 DAY GRACE PERIOD</p>
        <h1>确定要<span>注销账号</span>吗？</h1>
        <p>
          这是针对 <strong>{{ displayName }}</strong>（@{{ user.username }}）的账号注销流程。
          验证通过后会立即退出所有已登录设备；账号仍会保留 80 天，80 天内重新登录即可自动取消注销。
        </p>
      </header>

      <div class="cancel-layout">
        <section class="cancel-notice-card" aria-labelledby="cancel-process-title">
          <p class="card-kicker">HOW IT WORKS</p>
          <h2 id="cancel-process-title">注销会发生什么</h2>
          <ol class="cancel-timeline">
            <li>
              <span class="timeline-index">01</span>
              <div>
                <strong>验证绑定方式</strong>
                <p>需要通过当前账户绑定的邮箱或手机号完成 6 位验证码校验。</p>
              </div>
            </li>
            <li>
              <span class="timeline-index">02</span>
              <div>
                <strong>进入 80 天冷静期</strong>
                <p>所有登录会话与 OAuth 授权立即失效。冷静期内使用正确的账号密码完成一次登录，会自动取消注销。</p>
              </div>
            </li>
            <li class="timeline-final">
              <span class="timeline-index">03</span>
              <div>
                <strong>永久删除账号</strong>
                <p>80 天期满后，账号、头像、会话、验证码与授权资料会被永久清理，无法恢复。</p>
              </div>
            </li>
          </ol>
          <div class="cancel-tip">
            <AppIcon name="info" :size="16" />
            <span>如果只是暂时离开，直接退出登录即可，不需要注销账号。</span>
          </div>
        </section>

        <section class="cancel-form-card" aria-labelledby="cancel-verify-title">
          <header class="form-card-heading">
            <span class="form-icon"><AppIcon name="shield-cat" :size="20" /></span>
            <div>
              <p class="card-kicker">IDENTITY CHECK</p>
              <h2 id="cancel-verify-title">验证并提交注销</h2>
              <p>请选择一种已绑定的方式接收验证码。</p>
            </div>
          </header>

          <div v-if="!optionsLoaded" class="options-loading">
            <span class="spinner"></span>
            正在检查可用的验证方式…
          </div>

          <template v-else>
            <div v-if="availableMethods.length" class="method-grid">
              <button
                class="method-option"
                :class="{ selected: activeMethod === 'email', unavailable: !user.email }"
                type="button"
                :disabled="!user.email || sending || submitting"
                @click="selectMethod('email')"
              >
                <span class="method-icon"><AppIcon name="mail" :size="18" /></span>
                <span>
                  <strong>邮箱验证</strong>
                  <small>{{ user.email ? maskTarget('email', user.email) : '未绑定邮箱' }}</small>
                </span>
                <i></i>
              </button>
              <button
                class="method-option"
                :class="{ selected: activeMethod === 'sms', unavailable: !user.phone || !smsEnabled }"
                type="button"
                :disabled="!user.phone || !smsEnabled || sending || submitting"
                @click="selectMethod('sms')"
              >
                <span class="method-icon"><AppIcon name="smartphone" :size="18" /></span>
                <span>
                  <strong>短信验证</strong>
                  <small>
                    {{ user.phone
                      ? (smsEnabled ? maskTarget('sms', user.phone) : '短信验证暂不可用')
                      : '未绑定手机号' }}
                  </small>
                </span>
                <i></i>
              </button>
            </div>

            <div v-else class="alert alert-error" role="alert">
              <AppIcon name="alert" :size="17" />
              <span>当前账户没有可用的邮箱或短信验证方式，请联系管理员处理。</span>
            </div>

            <div v-if="smsBoundButDisabled && !user.email" class="cancel-tip cancel-tip--warn">
              <AppIcon name="alert" :size="16" />
              <span>你的账户绑定了手机号，但短信验证服务当前未启用，暂时无法自助注销。</span>
            </div>

            <form v-if="availableMethods.length" class="cancel-form" novalidate @submit.prevent="submitCancellation">
              <div class="field">
                <label class="field-label" for="cancel-captcha">图形验证码</label>
                <div class="captcha-row">
                  <span class="input-shell">
                    <input
                      id="cancel-captcha"
                      v-model="form.captchaAnswer"
                      type="text"
                      autocomplete="off"
                      maxlength="5"
                      placeholder="输入 5 位字符"
                      :disabled="sending || submitting"
                    />
                  </span>
                  <button
                    class="btn btn-secondary captcha-preview"
                    type="button"
                    aria-label="刷新图形验证码"
                    :disabled="captchaLoading || sending || submitting"
                    @click="loadCaptcha"
                  >
                    <img v-if="captcha" :src="captcha.image" alt="图形验证码" />
                    <span v-else>{{ captchaLoading ? '加载中…' : '刷新图片' }}</span>
                  </button>
                </div>
                <span v-if="captchaError" class="field-error" role="status">{{ captchaError }}</span>
              </div>

              <button
                class="btn btn-secondary"
                type="button"
                :disabled="sending || submitting || captchaLoading || cooldown > 0 || !captcha || !activeMethod"
                @click="sendCode"
              >
                <span v-if="sending" class="spinner"></span>
                <AppIcon v-else :name="activeMethod === 'sms' ? 'smartphone' : 'mail'" :size="16" />
                {{ sending
                  ? '发送中…'
                  : cooldown > 0
                    ? `${cooldown} 秒后可重新发送`
                    : `发送${methodLabel}验证码至 ${maskedTarget}` }}
              </button>
              <p v-if="feedback" class="cancel-feedback" role="status">{{ feedback }}</p>

              <label class="field">
                <span class="field-label">{{ methodLabel }}验证码</span>
                <span class="input-shell">
                  <AppIcon name="key" :size="17" />
                  <input
                    ref="codeInput"
                    v-model="form.verificationCode"
                    type="text"
                    inputmode="numeric"
                    autocomplete="one-time-code"
                    maxlength="6"
                    placeholder="输入 6 位验证码"
                    :disabled="sending || submitting"
                    required
                  />
                </span>
              </label>

              <label class="cancel-confirm">
                <input v-model="form.understood" type="checkbox" :disabled="sending || submitting" />
                <span>
                  我已了解注销后所有设备会立即退出；80 天内重新登录会取消注销；期满后账号将被永久删除且无法恢复。
                </span>
              </label>

              <p v-if="error" class="alert alert-error" role="alert">
                <AppIcon name="alert" :size="17" />
                <span>{{ error }}</span>
              </p>

              <button
                class="btn btn-danger btn-block cancel-submit"
                type="submit"
                :disabled="submitting || sending || !canSubmit"
              >
                <span v-if="submitting" class="spinner"></span>
                <template v-else>
                  <AppIcon name="trash" :size="17" />
                  验证并提交注销
                </template>
              </button>

              <RouterLink class="cancel-back-link" :to="{ name: 'account' }">
                <AppIcon name="chevron-left" :size="14" />
                我再想想，返回账户中心
              </RouterLink>
            </form>
          </template>
        </section>
      </div>
    </main>
  </div>
</template>

<style scoped>
.cancel-page {
  min-height: 100svh;
  padding-bottom: calc(2.5rem + env(safe-area-inset-bottom));
  background:
    radial-gradient(circle at 88% 4%, rgba(255, 127, 133, 0.075), transparent 30%),
    radial-gradient(circle at 6% 84%, rgba(226, 180, 92, 0.035), transparent 32%);
}

.cancel-topbar {
  position: sticky;
  z-index: 20;
  top: 0;
  border-bottom: 1px solid var(--line);
  background: rgba(9, 9, 11, 0.86);
  backdrop-filter: blur(22px) saturate(120%);
}

.topbar-inner {
  display: flex;
  width: min(1100px, calc(100% - 2rem));
  min-height: 70px;
  align-items: center;
  gap: 1rem;
  margin: 0 auto;
}

.brand-link {
  display: inline-flex;
  flex: none;
}

.account-mode {
  flex: 1;
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 0.51rem;
  font-weight: 700;
  letter-spacing: 0.12em;
}

.account-mode b {
  margin-right: 0.35rem;
  color: var(--accent);
}

.cancel-main {
  width: min(1100px, calc(100% - 2rem));
  margin: 0 auto;
  padding-top: clamp(1.8rem, 4vw, 3.2rem);
}

.cancel-heading {
  max-width: 760px;
  margin-bottom: clamp(1.3rem, 3vw, 2rem);
}

.cancel-eyebrow {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  color: #ff9a9e;
  font-family: var(--font-mono);
  font-size: 0.56rem;
  font-weight: 700;
  letter-spacing: 0.14em;
}

.cancel-eyebrow span {
  width: 22px;
  height: 1px;
  background: linear-gradient(90deg, #ff9a9e, transparent);
}

.cancel-heading h1 {
  margin-top: 0.7rem;
  color: var(--ink);
  font-family: var(--font-display);
  font-size: clamp(2rem, 4.5vw, 3.3rem);
  font-weight: 820;
  letter-spacing: -0.055em;
  line-height: 1.06;
  text-wrap: balance;
}

.cancel-heading h1 span {
  color: transparent;
  background: linear-gradient(100deg, #ffb0b3 0%, #f06a70 55%, #e2b45c 100%);
  background-clip: text;
  -webkit-background-clip: text;
}

.cancel-heading > p:last-child {
  max-width: 680px;
  margin-top: 0.85rem;
  color: var(--body);
  font-size: 0.78rem;
  line-height: 1.8;
}

.cancel-heading strong {
  color: var(--ink);
  font-weight: 680;
}

.cancel-layout {
  display: grid;
  grid-template-columns: minmax(0, 0.92fr) minmax(380px, 1.08fr);
  gap: 1rem;
  align-items: start;
}

.cancel-notice-card,
.cancel-form-card {
  min-width: 0;
  padding: clamp(1.15rem, 2.5vw, 1.65rem);
  border: 1px solid var(--line);
  border-radius: var(--r-xl);
  box-shadow: var(--shadow-soft);
  backdrop-filter: blur(18px);
}

.cancel-notice-card {
  background:
    linear-gradient(145deg, rgba(255, 127, 133, 0.055), transparent 46%),
    rgba(22, 22, 26, 0.82);
}

.cancel-form-card {
  background:
    linear-gradient(145deg, rgba(255, 255, 255, 0.035), transparent 44%),
    rgba(24, 24, 28, 0.86);
}

.card-kicker {
  color: #ff9a9e;
  font-family: var(--font-mono);
  font-size: 0.48rem;
  font-weight: 700;
  letter-spacing: 0.13em;
}

.cancel-notice-card h2,
.form-card-heading h2 {
  margin-top: 0.25rem;
  color: var(--ink);
  font-size: 1.02rem;
  font-weight: 740;
  letter-spacing: -0.025em;
}

.cancel-timeline {
  display: grid;
  gap: 1rem;
  margin-top: 1.35rem;
  padding: 0;
  list-style: none;
}

.cancel-timeline li {
  display: flex;
  gap: 0.8rem;
  align-items: flex-start;
  padding-bottom: 1rem;
  border-bottom: 1px solid var(--line-soft);
}

.cancel-timeline li:last-child {
  padding-bottom: 0;
  border-bottom: 0;
}

.timeline-index {
  display: grid;
  width: 34px;
  height: 34px;
  flex: none;
  place-items: center;
  border: 1px solid rgba(255, 127, 133, 0.2);
  border-radius: 11px;
  color: #ff9a9e;
  background: rgba(255, 127, 133, 0.075);
  font-family: var(--font-mono);
  font-size: 0.5rem;
  font-weight: 700;
}

.timeline-final .timeline-index {
  border-color: rgba(226, 180, 92, 0.24);
  color: var(--accent-2);
  background: rgba(226, 180, 92, 0.075);
}

.cancel-timeline strong {
  display: block;
  color: var(--ink);
  font-size: 0.72rem;
  font-weight: 670;
}

.cancel-timeline p {
  margin-top: 0.22rem;
  color: var(--muted);
  font-size: 0.63rem;
  line-height: 1.75;
}

.cancel-tip {
  display: flex;
  align-items: flex-start;
  gap: 0.5rem;
  margin-top: 1.1rem;
  padding: 0.8rem;
  border: 1px solid rgba(226, 180, 92, 0.15);
  border-radius: var(--r-md);
  color: #cbb88a;
  background: rgba(226, 180, 92, 0.055);
  font-size: 0.6rem;
  line-height: 1.65;
}

.cancel-tip--warn {
  margin-top: 0.9rem;
  border-color: rgba(255, 127, 133, 0.18);
  color: #eab0b3;
  background: rgba(255, 127, 133, 0.06);
}

.form-card-heading {
  display: flex;
  align-items: flex-start;
  gap: 0.75rem;
}

.form-icon {
  display: grid;
  width: 40px;
  height: 40px;
  flex: none;
  place-items: center;
  border: 1px solid rgba(255, 127, 133, 0.18);
  border-radius: 12px;
  color: #ff9a9e;
  background: rgba(255, 127, 133, 0.08);
}

.form-card-heading p:last-child {
  margin-top: 0.18rem;
  color: var(--muted);
  font-size: 0.61rem;
}

.options-loading {
  display: flex;
  min-height: 180px;
  align-items: center;
  justify-content: center;
  gap: 0.55rem;
  color: var(--muted);
  font-size: 0.65rem;
}

.method-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0.65rem;
  margin-top: 1.15rem;
}

.method-option {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 0.65rem;
  padding: 0.8rem;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  color: var(--body);
  background: rgba(15, 15, 18, 0.58);
  text-align: left;
  cursor: pointer;
  transition:
    border-color var(--dur-fast) ease,
    background var(--dur-fast) ease,
    transform var(--dur-fast) var(--ease-out);
}

.method-option:hover:not(:disabled) {
  border-color: rgba(255, 127, 133, 0.32);
  transform: translateY(-1px);
}

.method-option:disabled {
  opacity: 0.42;
  cursor: not-allowed;
}

.method-option.selected {
  border-color: rgba(255, 127, 133, 0.5);
  background: rgba(255, 127, 133, 0.085);
  box-shadow: inset 0 0 0 1px rgba(255, 127, 133, 0.08);
}

.method-icon {
  display: grid;
  width: 34px;
  height: 34px;
  flex: none;
  place-items: center;
  border-radius: 10px;
  color: #ff9a9e;
  background: rgba(255, 127, 133, 0.09);
}

.method-option > span:nth-child(2) {
  display: grid;
  min-width: 0;
  flex: 1;
  gap: 0.1rem;
}

.method-option strong {
  color: var(--ink);
  font-size: 0.66rem;
  font-weight: 660;
}

.method-option small {
  overflow: hidden;
  color: var(--muted);
  font-size: 0.52rem;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.method-option i {
  width: 14px;
  height: 14px;
  flex: none;
  border: 1px solid var(--line);
  border-radius: 50%;
}

.method-option.selected i {
  border: 4px solid #ff9a9e;
  background: var(--ink);
}

.cancel-form {
  display: grid;
  gap: 0.85rem;
  margin-top: 1rem;
}

.captcha-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(96px, 36%);
  gap: 0.5rem;
}

.captcha-preview {
  padding: 0;
  overflow: hidden;
}

.captcha-preview img {
  display: block;
  width: 100%;
  height: 44px;
  object-fit: contain;
}

.cancel-feedback {
  margin-top: -0.25rem;
  color: var(--success);
  font-size: 0.57rem;
  line-height: 1.6;
}

.cancel-confirm {
  display: flex;
  align-items: flex-start;
  gap: 0.55rem;
  padding: 0.75rem;
  border: 1px solid var(--line-soft);
  border-radius: var(--r-md);
  color: var(--body);
  background: rgba(255, 255, 255, 0.02);
  font-size: 0.58rem;
  line-height: 1.7;
  cursor: pointer;
}

.cancel-confirm input {
  width: 16px;
  height: 16px;
  flex: none;
  margin-top: 1px;
  accent-color: var(--accent);
}

.cancel-submit {
  min-height: 48px;
  border-color: rgba(255, 127, 133, 0.28);
  background: rgba(255, 127, 133, 0.13);
}

.cancel-back-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 0.3rem;
  margin-top: 0.15rem;
  color: var(--muted);
  font-size: 0.58rem;
  transition: color var(--dur-fast) ease;
}

.cancel-back-link:hover {
  color: var(--ink);
}

.cancel-form .alert {
  display: flex;
  align-items: flex-start;
  gap: 0.45rem;
}

@media (max-width: 860px) {
  .cancel-layout {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 640px) {
  .cancel-topbar {
    padding-top: env(safe-area-inset-top);
  }

  .topbar-inner {
    width: min(100% - 1.2rem, 1100px);
    min-height: 64px;
  }

  .account-mode {
    display: none;
  }

  .topbar-inner > .btn {
    margin-left: auto;
  }

  .cancel-main {
    width: min(100% - 1.2rem, 1100px);
    padding-top: 1.2rem;
  }

  .cancel-heading h1 {
    font-size: 1.9rem;
  }

  .cancel-notice-card,
  .cancel-form-card {
    border-radius: 20px;
  }

  .method-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 460px) {
  .captcha-row {
    grid-template-columns: 1fr;
  }

  .captcha-preview {
    min-height: 46px;
  }
}
</style>
