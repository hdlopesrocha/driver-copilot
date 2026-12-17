<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import { content, REPO_URL } from '../content.js'

const { tr } = inject('site')
const d = content.docs
const base = import.meta.env.BASE_URL.endsWith('/') ? import.meta.env.BASE_URL : import.meta.env.BASE_URL + '/'
const docsUrl = `${REPO_URL}/tree/master/docs`
</script>

<template>
  <section id="docs" class="section section-alt">
    <div class="container">
      <div class="section-head">
        <span class="kicker">{{ tr(d.kicker) }}</span>
        <h2>{{ tr(d.title) }}</h2>
        <p>{{ tr(d.intro) }}</p>
      </div>
      <div class="docs-grid">
        <a
          v-for="doc in d.items" :key="doc.file"
          class="card doc-card" :href="`${base}docs/${doc.file}`" target="_blank" rel="noopener"
        >
          <span class="doc-icon"><Icon name="file" :size="22" /></span>
          <span class="doc-body">
            <strong>{{ tr(doc.title) }}</strong>
            <span class="doc-file">{{ doc.file }}</span>
            <span class="doc-desc">{{ tr(doc.desc) }}</span>
          </span>
          <span class="doc-open">{{ tr(d.openPdf) }} <Icon name="external" :size="14" /></span>
        </a>
      </div>
      <div class="docs-foot">
        <a class="btn btn-ghost" :href="docsUrl" target="_blank" rel="noopener">
          <Icon name="file" :size="17" /> {{ tr(d.allDocs) }}
        </a>
      </div>
    </div>
  </section>
</template>
