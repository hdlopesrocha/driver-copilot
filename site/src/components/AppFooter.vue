<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import LogoMark from './LogoMark.vue'
import { content, REPO_URL, RELEASES_URL } from '../content.js'

const { tr } = inject('site')
const f = content.footer
const docsUrl = `${REPO_URL}/tree/master/docs`
</script>

<template>
  <footer class="site-footer">
    <div class="container footer-main">
      <div class="footer-brand">
        <a href="#top" class="brand">
          <LogoMark />
          <span class="brand-text">
            <strong>Road Copilot</strong>
            <small>{{ tr({ en: 'Predictive driving intelligence for Android', pt: 'Inteligência preditiva de condução para Android' }) }}</small>
          </span>
        </a>
        <p class="footer-disclaimer">{{ tr(f.disclaimer) }}</p>
      </div>
      <div class="footer-links">
        <div>
          <h4>{{ tr(f.links) }}</h4>
          <a :href="RELEASES_URL" target="_blank" rel="noopener">{{ tr(f.releases) }}</a>
          <a :href="docsUrl" target="_blank" rel="noopener">{{ tr(f.docs) }}</a>
          <a :href="REPO_URL" target="_blank" rel="noopener">{{ tr(f.source) }}</a>
        </div>
        <div>
          <h4>{{ tr(content.nav.download) }}</h4>
          <a href="#download">{{ tr({ en: 'APK downloads', pt: 'Downloads de APK' }) }}</a>
          <a :href="`${REPO_URL}/releases/latest`" target="_blank" rel="noopener">GitHub Releases</a>
        </div>
      </div>
    </div>
    <div class="container footer-bottom">
      <p>{{ tr(f.attribution) }}</p>
      <p class="footer-built"><Icon name="github" :size="14" /> {{ tr(f.built) }}</p>
    </div>
  </footer>
</template>
