<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import { content } from '../content.js'

const { tr } = inject('site')
const f = content.features
</script>

<template>
  <section id="features" class="section">
    <div class="container">
      <div class="section-head">
        <span class="kicker">{{ tr(f.kicker) }}</span>
        <h2>{{ tr(f.title) }}</h2>
        <p>{{ tr(f.intro) }}</p>
      </div>
      <div class="feature-grid">
        <article v-for="item in f.items" :key="item.icon" class="card feature-card">
          <span class="card-icon"><Icon :name="item.icon" :size="22" /></span>
          <h3>{{ tr(item.title) }}</h3>
          <p>{{ tr(item.desc) }}</p>
        </article>
      </div>
    </div>
  </section>
</template>
