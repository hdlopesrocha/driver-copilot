<script setup>
import { inject, onBeforeUnmount, onMounted, ref } from 'vue'
import Icon from './Icon.vue'
import LogoMark from './LogoMark.vue'
import { content, REPO_URL } from '../content.js'

const { lang, tr } = inject('site')
const open = ref(false)
const scrolled = ref(false)
function onScroll() { scrolled.value = window.scrollY > 24 }
onMounted(() => { window.addEventListener('scroll', onScroll, { passive: true }); onScroll() })
onBeforeUnmount(() => window.removeEventListener('scroll', onScroll))

const links = [
  ['#features', content.nav.features],
  ['#intelligence', content.nav.intelligence],
  ['#showcase', content.nav.showcase],
  ['#download', content.nav.download],
  ['#docs', content.nav.docs],
  ['#architecture', content.nav.architecture],
]
function close() { open.value = false }
</script>

<template>
  <header class="site-header" :class="{ scrolled }">
    <div class="container header-inner">
      <a href="#top" class="brand" @click="close">
        <LogoMark />
        <span class="brand-text">
          <strong>Road Copilot</strong>
          <small>{{ tr({ en: 'Predictive driving intelligence', pt: 'Inteligência preditiva de condução' }) }}</small>
        </span>
      </a>
      <nav class="desktop-nav" aria-label="Primary">
        <a v-for="[href, label] in links" :key="href" :href="href">{{ tr(label) }}</a>
      </nav>
      <div class="header-actions">
        <div class="lang-toggle" role="group" aria-label="Language">
          <button :class="{ active: lang === 'en' }" @click="lang = 'en'" aria-label="English">EN</button>
          <button :class="{ active: lang === 'pt' }" @click="lang = 'pt'" aria-label="Português">PT</button>
        </div>
        <a class="btn btn-ghost btn-small github-link" :href="REPO_URL" target="_blank" rel="noopener">
          <Icon name="github" :size="18" />
          <span>GitHub</span>
        </a>
        <a class="btn btn-primary btn-small header-download" href="#download">
          <Icon name="download" :size="17" />
          <span>{{ tr(content.nav.download) }}</span>
        </a>
        <button class="menu-btn" @click="open = !open" :aria-expanded="open" :aria-label="tr(content.nav.menu)">
          <Icon :name="open ? 'close' : 'menu'" />
        </button>
      </div>
    </div>
    <transition name="drop">
      <nav v-if="open" class="mobile-nav" aria-label="Mobile">
        <a v-for="[href, label] in links" :key="href" :href="href" @click="close">{{ tr(label) }}</a>
        <a :href="REPO_URL" target="_blank" rel="noopener" @click="close">GitHub ↗</a>
      </nav>
    </transition>
  </header>
</template>
