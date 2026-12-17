<script setup>
import { provide, ref, watch } from 'vue'
import AppHeader from './components/AppHeader.vue'
import HeroSection from './components/HeroSection.vue'
import StatsBand from './components/StatsBand.vue'
import FeaturesSection from './components/FeaturesSection.vue'
import IntelligenceSection from './components/IntelligenceSection.vue'
import ShowcaseSection from './components/ShowcaseSection.vue'
import DownloadSection from './components/DownloadSection.vue'
import DocsSection from './components/DocsSection.vue'
import ArchitectureSection from './components/ArchitectureSection.vue'
import AppFooter from './components/AppFooter.vue'

let saved = null
try { saved = window.localStorage.getItem('rc-lang') } catch { /* storage unavailable */ }
const queryLang = new URLSearchParams(window.location.search).get('lang')
const initial = queryLang === 'pt' || queryLang === 'en'
  ? queryLang
  : saved === 'pt' || saved === 'en'
    ? saved
    : ((navigator.language || '').toLowerCase().startsWith('pt') ? 'pt' : 'en')
const lang = ref(initial)

watch(lang, value => {
  document.documentElement.lang = value === 'pt' ? 'pt-PT' : 'en'
  try { window.localStorage.setItem('rc-lang', value) } catch { /* ignore */ }
}, { immediate: true })

provide('site', {
  lang,
  tr: value => {
    if (value == null) return ''
    if (typeof value === 'string') return value
    return value[lang.value] ?? value.en ?? value.pt ?? ''
  },
})
</script>

<template>
  <AppHeader />
  <main>
    <HeroSection />
    <StatsBand />
    <FeaturesSection />
    <IntelligenceSection />
    <ShowcaseSection />
    <DownloadSection />
    <DocsSection />
    <ArchitectureSection />
  </main>
  <AppFooter />
</template>
