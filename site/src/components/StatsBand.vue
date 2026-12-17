<script setup>
import { inject } from 'vue'
import { content } from '../content.js'

const { tr } = inject('site')
const stats = content.stats
</script>

<template>
  <section class="stats-band" aria-label="Project statistics">
    <div class="container stats-grid">
      <div v-for="item in stats.items" :key="item.value" class="stat">
        <strong>{{ item.value }}</strong>
        <span>{{ tr(item.label) }}</span>
        <small>{{ tr(item.detail) }}</small>
      </div>
    </div>
  </section>
</template>
