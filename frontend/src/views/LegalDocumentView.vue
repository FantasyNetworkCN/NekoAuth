<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import AppIcon from '@/components/AppIcon.vue'
import AppLogo from '@/components/AppLogo.vue'
import { legalDocuments } from '@/lib/legal'
import type { LegalKind } from '@/lib/legal'

const props = defineProps<{ kind: LegalKind }>()

const legalDocument = computed(() => legalDocuments[props.kind])
const isTerms = computed(() => props.kind === 'terms')
const alternate = computed(() => isTerms.value
  ? { to: '/privacy', label: '查看隐私政策' }
  : { to: '/terms', label: '查看服务条款' })
</script>

<template>
  <div class="legal-page">
    <header class="legal-topbar">
      <div class="legal-topbar-inner">
        <RouterLink to="/" class="legal-brand" aria-label="梦幻网络">
          <AppLogo :size="34" />
          <span class="legal-brand-label">NEKO ID · LEGAL</span>
        </RouterLink>
        <nav class="legal-nav" aria-label="法律文档导航">
          <RouterLink to="/terms" :class="{ 'is-active': isTerms }">服务条款</RouterLink>
          <RouterLink to="/privacy" :class="{ 'is-active': !isTerms }">隐私政策</RouterLink>
          <RouterLink class="legal-nav-button" to="/login">登录</RouterLink>
        </nav>
      </div>
    </header>

    <main class="legal-main">
      <section class="legal-hero">
        <div class="legal-hero-copy">
          <p class="legal-eyebrow"><span></span>{{ legalDocument.eyebrow }}</p>
          <h1>{{ legalDocument.title }}</h1>
          <p>{{ legalDocument.summary }}</p>
          <div class="legal-meta">
            <span><AppIcon name="clock" :size="13" /> 生效日期 {{ legalDocument.effectiveDate }}</span>
            <span><AppIcon name="refresh" :size="13" /> 更新日期 {{ legalDocument.updatedDate }}</span>
          </div>
        </div>
        <div class="legal-hero-mark" aria-hidden="true">
          <span class="legal-mark-icon"><AppIcon :name="isTerms ? 'shield-cat' : 'lock'" :size="34" /></span>
          <strong>{{ isTerms ? '清晰、透明、安全' : '你的信息由你掌控' }}</strong>
          <p>{{ isTerms
            ? '使用 Neko ID 前，请了解服务范围与账户规则。'
            : '本政策逐项说明我们如何处理与保护你的信息。' }}</p>
        </div>
      </section>

      <div class="legal-layout">
        <aside class="legal-toc">
          <p class="toc-title">目录 / CONTENTS</p>
          <nav aria-label="文档目录">
            <a v-for="(section, index) in legalDocument.sections" :key="section.id" :href="`#${section.id}`">
              <span>{{ String(index + 1).padStart(2, '0') }}</span>
              {{ section.title.replace(/^[一二三四五六七八九十]+、/, '') }}
            </a>
          </nav>
        </aside>

        <article class="legal-article">
          <section
            v-for="(section, index) in legalDocument.sections"
            :id="section.id"
            :key="section.id"
            class="legal-section"
          >
            <div class="legal-section-index" aria-hidden="true">
              {{ String(index + 1).padStart(2, '0') }}
            </div>
            <div class="legal-section-body">
              <h2>{{ section.title }}</h2>
              <p v-for="paragraph in section.paragraphs || []" :key="paragraph">{{ paragraph }}</p>
              <ul v-if="section.items?.length">
                <li v-for="item in section.items" :key="item">
                  <AppIcon name="check" :size="14" />
                  <span>{{ item }}</span>
                </li>
              </ul>
            </div>
          </section>
        </article>
      </div>

      <section class="legal-next">
        <div>
          <p class="legal-eyebrow"><span></span>RELATED DOCUMENT</p>
          <h2>{{ isTerms ? '同时了解我们如何保护你的信息' : '同时了解使用 Neko ID 的规则' }}</h2>
        </div>
        <div class="legal-next-actions">
          <RouterLink class="btn btn-primary" :to="alternate.to">
            <AppIcon :name="isTerms ? 'lock' : 'shield-cat'" :size="16" />
            {{ alternate.label }}
          </RouterLink>
          <RouterLink class="btn btn-secondary" to="/account">
            前往账户中心
            <AppIcon name="arrow-right" :size="16" />
          </RouterLink>
        </div>
      </section>
    </main>

    <footer class="legal-footer">
      <span>© 2026 FantasyNetwork · 梦幻网络</span>
      <span>Neko ID · 统一身份与认证服务</span>
    </footer>
  </div>
</template>

<style scoped>
.legal-page {
  min-height: 100svh;
  background:
    radial-gradient(circle at 86% 2%, rgba(239, 98, 98, 0.08), transparent 29%),
    radial-gradient(circle at 4% 64%, rgba(226, 180, 92, 0.04), transparent 30%);
}

.legal-topbar {
  position: sticky;
  z-index: 20;
  top: 0;
  border-bottom: 1px solid var(--line);
  background: rgba(9, 9, 11, 0.84);
  backdrop-filter: blur(22px) saturate(125%);
}

.legal-topbar-inner {
  display: flex;
  width: min(1160px, calc(100% - 2rem));
  min-height: 70px;
  align-items: center;
  justify-content: space-between;
  gap: 1rem;
  margin: 0 auto;
}

.legal-brand {
  display: inline-flex;
  align-items: center;
  gap: 0.7rem;
}

.legal-brand-label {
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 0.48rem;
  font-weight: 700;
  letter-spacing: 0.12em;
}

.legal-nav {
  display: flex;
  align-items: center;
  gap: 0.2rem;
}

.legal-nav a {
  padding: 0.46rem 0.72rem;
  border: 1px solid transparent;
  border-radius: var(--r-pill);
  color: var(--muted);
  font-size: 0.63rem;
  font-weight: 620;
  transition:
    color var(--dur-fast) ease,
    background var(--dur-fast) ease,
    border-color var(--dur-fast) ease;
}

.legal-nav a:hover {
  color: var(--ink);
  background: rgba(255, 255, 255, 0.04);
}

.legal-nav a.is-active {
  border-color: rgba(239, 98, 98, 0.18);
  color: var(--accent-strong);
  background: rgba(239, 98, 98, 0.08);
}

.legal-nav .legal-nav-button {
  margin-left: 0.35rem;
  border-color: var(--line);
  color: var(--ink);
  background: rgba(24, 24, 28, 0.72);
}

.legal-main {
  width: min(1160px, calc(100% - 2rem));
  margin: 0 auto;
  padding: clamp(1.5rem, 3.5vw, 3rem) 0 3rem;
}

.legal-hero {
  display: grid;
  grid-template-columns: minmax(0, 1.35fr) minmax(250px, 0.65fr);
  gap: 1rem;
  align-items: stretch;
}

.legal-hero-copy,
.legal-hero-mark {
  border: 1px solid var(--line);
  border-radius: var(--r-xl);
  background: rgba(24, 24, 28, 0.78);
  box-shadow: var(--shadow-soft);
  backdrop-filter: blur(18px);
}

.legal-hero-copy {
  padding: clamp(1.5rem, 4vw, 3rem);
}

.legal-eyebrow {
  display: flex;
  align-items: center;
  gap: 0.5rem;
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: 0.54rem;
  font-weight: 700;
  letter-spacing: 0.14em;
}

.legal-eyebrow span {
  width: 22px;
  height: 1px;
  background: linear-gradient(90deg, var(--accent), transparent);
}

.legal-hero h1 {
  margin-top: 0.8rem;
  color: var(--ink);
  font-size: clamp(2rem, 4.6vw, 3.5rem);
  font-weight: 820;
  letter-spacing: -0.06em;
  line-height: 1.06;
}

.legal-hero-copy > p:not(.legal-eyebrow) {
  max-width: 690px;
  margin-top: 0.95rem;
  color: var(--body);
  font-size: 0.76rem;
  line-height: 1.8;
}

.legal-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 0.45rem;
  margin-top: 1.35rem;
}

.legal-meta span {
  display: inline-flex;
  min-height: 30px;
  align-items: center;
  gap: 0.35rem;
  padding: 0 0.65rem;
  border: 1px solid var(--line-soft);
  border-radius: var(--r-pill);
  color: var(--muted);
  background: rgba(255, 255, 255, 0.025);
  font-family: var(--font-mono);
  font-size: 0.49rem;
}

.legal-hero-mark {
  position: relative;
  display: flex;
  overflow: hidden;
  flex-direction: column;
  justify-content: flex-end;
  padding: 1.5rem;
  background:
    radial-gradient(circle at 85% 12%, rgba(239, 98, 98, 0.17), transparent 42%),
    linear-gradient(150deg, rgba(226, 180, 92, 0.06), transparent 48%),
    rgba(24, 24, 28, 0.78);
}

.legal-hero-mark::after {
  position: absolute;
  inset: auto -45px -65px auto;
  width: 190px;
  height: 190px;
  border: 1px solid rgba(255, 255, 255, 0.06);
  border-radius: 50%;
  content: '';
}

.legal-mark-icon {
  display: grid;
  width: 58px;
  height: 58px;
  margin-bottom: auto;
  place-items: center;
  border: 1px solid rgba(239, 98, 98, 0.2);
  border-radius: 18px;
  color: var(--accent-strong);
  background: rgba(239, 98, 98, 0.09);
}

.legal-hero-mark strong {
  position: relative;
  z-index: 1;
  color: var(--ink);
  font-size: 0.94rem;
  font-weight: 720;
}

.legal-hero-mark p {
  position: relative;
  z-index: 1;
  margin-top: 0.35rem;
  color: var(--muted);
  font-size: 0.61rem;
  line-height: 1.65;
}

.legal-layout {
  display: grid;
  grid-template-columns: 250px minmax(0, 1fr);
  gap: 1rem;
  align-items: start;
  margin-top: 1rem;
}

.legal-toc {
  position: sticky;
  top: 90px;
  max-height: calc(100svh - 112px);
  overflow-y: auto;
  padding: 1rem;
  border: 1px solid var(--line);
  border-radius: var(--r-lg);
  background: rgba(20, 20, 24, 0.78);
  backdrop-filter: blur(16px);
}

.toc-title {
  margin-bottom: 0.6rem;
  color: var(--muted);
  font-family: var(--font-mono);
  font-size: 0.47rem;
  font-weight: 700;
  letter-spacing: 0.12em;
}

.legal-toc nav {
  display: grid;
  gap: 0.12rem;
}

.legal-toc a {
  display: flex;
  align-items: baseline;
  gap: 0.48rem;
  padding: 0.42rem 0.5rem;
  border-radius: 9px;
  color: var(--body);
  font-size: 0.59rem;
  line-height: 1.5;
  transition:
    color var(--dur-fast) ease,
    background var(--dur-fast) ease;
}

.legal-toc a:hover {
  color: var(--ink);
  background: rgba(239, 98, 98, 0.07);
}

.legal-toc a span {
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: 0.45rem;
}

.legal-article {
  display: grid;
  gap: 0.75rem;
}

.legal-section {
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr);
  gap: 1rem;
  scroll-margin-top: 92px;
  padding: clamp(1.15rem, 2.6vw, 1.8rem);
  border: 1px solid var(--line);
  border-radius: var(--r-lg);
  background: rgba(24, 24, 28, 0.7);
}

.legal-section-index {
  display: grid;
  width: 38px;
  height: 38px;
  place-items: center;
  border: 1px solid rgba(239, 98, 98, 0.16);
  border-radius: 12px;
  color: var(--accent);
  background: rgba(239, 98, 98, 0.07);
  font-family: var(--font-mono);
  font-size: 0.55rem;
  font-weight: 700;
}

.legal-section-body {
  min-width: 0;
}

.legal-section h2 {
  color: var(--ink);
  font-size: 0.93rem;
  font-weight: 720;
  letter-spacing: -0.015em;
}

.legal-section p {
  margin-top: 0.72rem;
  color: var(--body);
  font-size: 0.68rem;
  line-height: 1.9;
}

.legal-section ul {
  display: grid;
  gap: 0.55rem;
  margin: 0.8rem 0 0;
  padding: 0;
  list-style: none;
}

.legal-section li {
  display: flex;
  align-items: flex-start;
  gap: 0.52rem;
  color: var(--body);
  font-size: 0.67rem;
  line-height: 1.8;
}

.legal-section li :deep(svg) {
  flex: none;
  margin-top: 0.28rem;
  color: var(--success);
}

.legal-next {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 1rem;
  margin-top: 1rem;
  padding: clamp(1.25rem, 3vw, 2rem);
  border: 1px solid rgba(239, 98, 98, 0.16);
  border-radius: var(--r-xl);
  background:
    linear-gradient(110deg, rgba(239, 98, 98, 0.07), transparent 52%),
    rgba(24, 24, 28, 0.76);
}

.legal-next h2 {
  margin-top: 0.45rem;
  color: var(--ink);
  font-size: clamp(1.05rem, 2vw, 1.35rem);
  font-weight: 720;
  letter-spacing: -0.025em;
}

.legal-next-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 0.55rem;
}

.legal-next-actions .btn {
  min-height: 40px;
}

.legal-footer {
  display: flex;
  width: min(1160px, calc(100% - 2rem));
  align-items: center;
  justify-content: space-between;
  gap: 1rem;
  margin: 0 auto;
  padding: 1.2rem 0 calc(1.8rem + env(safe-area-inset-bottom));
  border-top: 1px solid var(--line-soft);
  color: var(--muted);
  font-size: 0.53rem;
}

@media (max-width: 860px) {
  .legal-hero,
  .legal-layout {
    grid-template-columns: 1fr;
  }

  .legal-hero-mark {
    min-height: 180px;
  }

  .legal-toc {
    position: static;
    max-height: none;
  }

  .legal-toc nav {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 620px) {
  .legal-topbar {
    padding-top: env(safe-area-inset-top);
  }

  .legal-topbar-inner,
  .legal-main,
  .legal-footer {
    width: min(100% - 1.2rem, 1160px);
  }

  .legal-brand-label {
    display: none;
  }

  .legal-nav a {
    padding: 0.42rem 0.55rem;
    font-size: 0.58rem;
  }

  .legal-nav-button {
    display: none;
  }

  .legal-hero-copy {
    padding: 1.35rem;
    border-radius: 20px;
  }

  .legal-section {
    grid-template-columns: 1fr;
  }

  .legal-toc nav {
    grid-template-columns: 1fr;
  }

  .legal-next,
  .legal-footer {
    align-items: flex-start;
    flex-direction: column;
  }

  .legal-next-actions {
    width: 100%;
    justify-content: stretch;
  }

  .legal-next-actions .btn {
    flex: 1;
  }
}
</style>
