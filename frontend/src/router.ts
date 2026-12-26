import { createRouter, createWebHistory } from 'vue-router'
import { auth } from '@/stores/auth'
import AppShell from '@/components/AppShell.vue'
import LoginView from '@/views/LoginView.vue'
import RegisterView from '@/views/RegisterView.vue'
import ForgotPasswordView from '@/views/ForgotPasswordView.vue'
import AdminView from '@/views/AdminView.vue'
import OAuthClientsView from '@/views/OAuthClientsView.vue'
import AdminSettingsView from '@/views/AdminSettingsView.vue'
import AdminAuditView from '@/views/AdminAuditView.vue'
import OAuthConsentView from '@/views/OAuthConsentView.vue'
import LogoutConfirmView from '@/views/LogoutConfirmView.vue'
import NotFoundView from '@/views/NotFoundView.vue'
import SetupView from '@/views/SetupView.vue'
import AccountView from '@/views/AccountView.vue'
import AccountCancelView from '@/views/AccountCancelView.vue'
import LegalDocumentView from '@/views/LegalDocumentView.vue'

const router = createRouter({
  history: createWebHistory(),
  scrollBehavior: () => ({ top: 0 }),
  routes: [
    {
      path: '/',
      name: 'home',
      redirect: () => auth.isAuthenticated.value ? { name: 'account' } : { name: 'login' },
    },
    {
      path: '/setup',
      name: 'setup',
      component: SetupView,
    },
    {
      path: '/login',
      name: 'login',
      component: LoginView,
      meta: { guestOnly: true },
    },
    {
      path: '/register',
      name: 'register',
      component: RegisterView,
      meta: { guestOnly: true },
    },
    {
      path: '/forgot-password',
      name: 'forgot-password',
      component: ForgotPasswordView,
    },
    {
      path: '/terms',
      name: 'terms',
      component: LegalDocumentView,
      props: { kind: 'terms' },
    },
    {
      path: '/privacy',
      name: 'privacy',
      component: LegalDocumentView,
      props: { kind: 'privacy' },
    },
    {
      path: '/authorize',
      alias: '/oauth/consent',
      name: 'oauth-consent',
      component: OAuthConsentView,
      meta: { requiresAuth: true },
    },
    {
      path: '/logout/confirm',
      name: 'logout-confirm',
      component: LogoutConfirmView,
    },
    {
      path: '/account',
      name: 'account',
      component: AccountView,
      meta: { requiresAuth: true },
    },
    {
      path: '/account/cancel',
      name: 'account-cancel',
      component: AccountCancelView,
      meta: { requiresAuth: true },
    },
    {
      path: '/admin',
      component: AppShell,
      meta: { requiresAuth: true, requiresAdmin: true },
      children: [
        { path: '', name: 'admin', component: AdminView },
        { path: 'clients', name: 'oauth-clients', component: OAuthClientsView },
        { path: 'settings', name: 'admin-settings', component: AdminSettingsView },
        { path: 'audit', name: 'admin-audit', component: AdminAuditView },
      ],
    },
    { path: '/:pathMatch(.*)*', name: 'not-found', component: NotFoundView },
  ],
})

router.beforeEach((to) => {
  if (to.meta.requiresAuth && !auth.isAuthenticated.value) {
    const promptValue = Array.isArray(to.query.prompt) ? to.query.prompt[0] : to.query.prompt
    const prompt = typeof promptValue === 'string' ? promptValue.split(/\s+/) : []
    if (to.name === 'oauth-consent' && prompt.includes('none')) {
      return true
    }
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (to.meta.guestOnly && auth.isAuthenticated.value) {
    const externalReturnTo = to.query.return_to
    if (typeof externalReturnTo === 'string' && /^https?:\/\//i.test(externalReturnTo)) {
      return true
    }
    const redirect = to.query.redirect
    if (typeof redirect === 'string' && redirect.startsWith('/') && !redirect.startsWith('//')) {
      return redirect
    }
    return { name: 'account' }
  }
  if (to.meta.requiresAdmin && !auth.isAdmin.value) {
    return { name: 'login', query: { reason: 'forbidden' } }
  }
  return true
})

export default router
