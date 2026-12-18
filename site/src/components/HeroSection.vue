<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import HeroMock from './HeroMock.vue'
import { content, REPO_URL } from '../content.js'

const { tr } = inject('site')
const hero = content.hero
const latestApkUrl = `https://github.com/hdlopesrocha/driver-copilot/releases/latest/download/app-release-unsigned.apk`
</script>

<template>
  <section class="hero" id="top">
    <div class="hero-bg" aria-hidden="true"></div>
    <div class="container hero-grid">
      <div class="hero-copy">
        <div class="eyebrow"><Icon name="spark" :size="15" /> {{ tr(hero.eyebrow) }}</div>
        <h1>{{ tr(hero.titleA) }} <span class="gradient-text">{{ tr(hero.titleB) }}</span></h1>
        <p class="lead">{{ tr(hero.lead) }}</p>
        <div class="hero-cta">
          <a class="btn btn-primary btn-large" :href="latestApkUrl" target="_blank" rel="noopener">
            <Icon name="download" :size="20" />
            {{ tr(hero.primary) }}
          </a>
          <a class="btn btn-ghost btn-large" href="#features">
            {{ tr(hero.secondary) }}
            <Icon name="arrow-right" :size="18" />
          </a>
        </div>
        <a class="source-link" :href="REPO_URL" target="_blank" rel="noopener">
          <Icon name="github" :size="17" /> {{ tr(hero.githubCta) }}
        </a>
        <ul class="hero-chips">
          <li v-for="chip in hero.chips" :key="tr(chip)"><Icon name="check" :size="14" /> {{ tr(chip) }}</li>
        </ul>
        <p class="safety-note"><Icon name="shield" :size="16" /> <span>{{ tr(hero.note) }}</span></p>
      </div>
      <HeroMock />
    </div>
  </section>
</template>
