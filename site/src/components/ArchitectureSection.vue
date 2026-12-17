<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import { content, REPO_URL } from '../content.js'

const { tr } = inject('site')
const a = content.architecture
</script>

<template>
  <section id="architecture" class="section">
    <div class="container">
      <div class="section-head">
        <span class="kicker">{{ tr(a.kicker) }}</span>
        <h2>{{ tr(a.title) }}</h2>
        <p>{{ tr(a.intro) }}</p>
      </div>
      <div class="arch-grid">
        <div class="arch-layers">
          <article v-for="(layer, i) in a.layers" :key="i" class="card layer-card">
            <span class="layer-index">0{{ i + 1 }}</span>
            <div>
              <h3>{{ tr(layer.title) }}</h3>
              <p>{{ tr(layer.desc) }}</p>
              <div class="chip-row">
                <span v-for="chip in layer.chips" :key="chip" class="mono-chip">{{ chip }}</span>
              </div>
            </div>
          </article>
        </div>
        <aside class="arch-side">
          <div class="card privacy-card">
            <span class="card-icon green"><Icon name="lock" :size="20" /></span>
            <h3>{{ tr(a.privacy.title) }}</h3>
            <ul class="check-list">
              <li v-for="point in a.privacy.points" :key="tr(point)"><Icon name="check" :size="15" /> <span>{{ tr(point) }}</span></li>
            </ul>
          </div>
          <div class="card stack-card">
            <h3>{{ tr(a.stackTitle) }}</h3>
            <div class="chip-row">
              <span v-for="tech in a.stack" :key="tech" class="mini-chip">{{ tech }}</span>
            </div>
            <a class="link-quiet" :href="`${REPO_URL}/blob/master/docs/ARCHITECTURE.pdf`" target="_blank" rel="noopener">
              Architecture PDF ↗
            </a>
          </div>
        </aside>
      </div>
    </div>
  </section>
</template>
