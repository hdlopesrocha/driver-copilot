<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref } from 'vue'
import Icon from './Icon.vue'
import { content } from '../content.js'

const { tr } = inject('site')
const demo = ref(0)
const mock = content.mock
const state = computed(() => mock.states[demo.value])
let timer
onMounted(() => {
  if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) return
  timer = setInterval(() => { demo.value = (demo.value + 1) % mock.states.length }, 4600)
})
onBeforeUnmount(() => { if (timer) clearInterval(timer) })
</script>

<template>
  <div class="hero-mock-wrap">
    <div class="glow glow-a"></div>
    <div class="glow glow-b"></div>
    <div class="device-frame">
      <div class="device-top">
        <span class="live-pill"><span class="pulse-dot"></span>{{ tr(mock.active) }}</span>
        <span class="sim-pill">{{ tr(mock.simulation) }}</span>
      </div>

      <div class="mock-road">
        <svg viewBox="0 0 520 170" preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient id="roadGrad" x1="0" y1="1" x2="1" y2="0">
              <stop offset="0" stop-color="#39d98a" />
              <stop offset="1" stop-color="#6fe7ff" />
            </linearGradient>
            <linearGradient id="roadFade" x1="0" y1="0" x2="1" y2="0">
              <stop offset="0" stop-color="#6fe7ff" stop-opacity="0" />
              <stop offset="1" stop-color="#6fe7ff" stop-opacity=".45" />
            </linearGradient>
          </defs>
          <path d="M10 140 C120 140 150 40 260 70 C350 95 360 30 510 35" fill="none" stroke="#1b2c3d" stroke-width="22" stroke-linecap="round" />
          <path d="M10 140 C120 140 150 40 260 70 C350 95 360 30 510 35" fill="none" stroke="url(#roadGrad)" stroke-width="5" stroke-linecap="round" stroke-dasharray="10 14" class="road-flow" />
          <path d="M10 140 C120 140 150 40 260 70 C350 95 360 30 510 35" fill="none" stroke="url(#roadFade)" stroke-width="2" transform="translate(0 -13)" opacity=".7" />
          <circle cx="182" cy="108" r="16" fill="#6fe7ff" opacity=".14" />
          <circle cx="182" cy="108" r="6" fill="#6fe7ff" />
          <circle cx="262" cy="70" r="7" fill="#ffb300" />
          <circle cx="262" cy="70" r="15" fill="none" stroke="#ffb300" opacity=".45" />
          <circle cx="384" cy="57" r="6" fill="#ff5a5f" />
          <text x="278" y="56" fill="#ffd27a" font-size="12" font-family="system-ui, sans-serif">{{ tr({ en: 'curve', pt: 'curva' }) }}</text>
        </svg>
      </div>

      <div class="mock-dashboard">
        <div class="speed-block">
          <div class="speed-value">{{ state.speed }}<small>km/h</small></div>
          <div class="speed-meta">
            <span>{{ tr(mock.limit) }} <strong>{{ state.limit }}</strong></span>
            <span>{{ tr(mock.gear) }} <strong>{{ state.gear }}</strong></span>
            <span>{{ tr(mock.rpm) }} <strong>{{ state.rpm }}</strong></span>
          </div>
        </div>
        <div class="confidence-ring" :style="{ '--conf': state.confidence + '%' }">
          <div class="ring-inner">
            <strong>{{ state.confidence }}%</strong>
            <span>{{ tr(mock.confidence) }}</span>
          </div>
        </div>
      </div>

      <div class="mock-grid">
        <div class="mock-card span-2">
          <div class="mock-card-head">
            <span class="mini-icon amber"><Icon name="curve" :size="15" /></span>
            <span>{{ tr(mock.nextCurve) }}</span>
          </div>
          <div class="curve-title">{{ tr(state.title) }}</div>
          <div class="curve-sub">{{ tr(state.sub) }}</div>
          <div class="advisory-line">
            <span class="tag advisory">{{ tr(mock.advisory) }}</span>
            <span>{{ tr(state.scenario) }}</span>
          </div>
        </div>

        <div class="mock-card">
          <div class="mock-card-head"><span class="mini-icon cyan"><Icon name="layers" :size="15" /></span><span>{{ tr(mock.context) }}</span></div>
          <div class="context-text">{{ tr(state.context) }}</div>
        </div>

        <div class="mock-card">
          <div class="mock-card-head"><span class="mini-icon red"><Icon name="alert" :size="15" /></span><span>{{ tr(mock.hazard) }}</span></div>
          <div class="context-text">{{ tr(state.hazard) }}</div>
        </div>

        <div class="mock-card">
          <div class="mock-card-head"><span class="mini-icon green"><Icon name="gear" :size="15" /></span><span>{{ tr(mock.gearAdvice) }}</span></div>
          <div class="context-text">{{ tr(state.advice) }}</div>
        </div>
      </div>

      <div class="mock-foot">
        <span>{{ tr(mock.legalNote) }}</span>
        <div class="mock-dots" role="tablist" aria-label="Demo scenarios">
          <button v-for="(_, i) in mock.states" :key="i" :class="{ active: demo === i }" @click="demo = i" :aria-label="'Scenario ' + (i + 1)"></button>
        </div>
      </div>
    </div>
  </div>
</template>
