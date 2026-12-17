<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import { content } from '../content.js'

const { tr } = inject('site')
const intel = content.intelligence
</script>

<template>
  <section id="intelligence" class="section section-alt">
    <div class="container">
      <div class="section-head">
        <span class="kicker">{{ tr(intel.kicker) }}</span>
        <h2>{{ tr(intel.title) }}</h2>
        <p>{{ tr(intel.intro) }}</p>
      </div>
      <div class="intel-grid">
        <article v-for="item in intel.items" :key="item.n" class="card intel-card">
          <div class="intel-top">
            <span class="intel-number">{{ item.n }}</span>
            <span class="card-icon"><Icon :name="item.icon" :size="22" /></span>
          </div>
          <h3>{{ tr(item.title) }}</h3>
          <p>{{ tr(item.desc) }}</p>
          <div class="chip-row">
            <span v-for="chip in item.chips" :key="tr(chip)" class="mini-chip">{{ tr(chip) }}</span>
          </div>
        </article>
      </div>
      <p class="section-footnote"><Icon name="shield" :size="16" /> {{ tr(intel.footnote) }}</p>
    </div>
  </section>
</template>
