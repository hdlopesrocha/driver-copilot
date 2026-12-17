<script setup>
import { inject } from 'vue'
import Icon from './Icon.vue'
import { content } from '../content.js'

const { tr } = inject('site')
const s = content.showcase
const p = s.panels
</script>

<template>
  <section id="showcase" class="section">
    <div class="container">
      <div class="section-head">
        <span class="kicker">{{ tr(s.kicker) }}</span>
        <h2>{{ tr(s.title) }}</h2>
        <p>{{ tr(s.intro) }}</p>
      </div>
      <div class="showcase-grid">
        <article class="showcase-card card">
          <div class="showcase-head">
            <span class="card-icon"><Icon name="curve" :size="20" /></span>
            <div>
              <h3>{{ tr(p.road.title) }}</h3>
              <p>{{ tr(p.road.subtitle) }}</p>
            </div>
          </div>
          <div class="mini-app">
            <div class="mini-row">
              <span>{{ tr(p.road.labels.confidence) }}</span>
              <strong class="green">84%</strong>
            </div>
            <div class="meter"><span style="width: 84%"></span></div>
            <div class="mini-row">
              <span>{{ tr(p.road.labels.context) }}</span>
              <strong class="cyan">{{ tr({ en: 'Winding road', pt: 'Troço sinuoso' }) }}</strong>
            </div>
            <div class="mini-row">
              <span>{{ tr(p.road.labels.risk) }}</span>
              <span class="tag amber-tag">{{ tr({ en: 'moderate', pt: 'moderado' }) }}</span>
            </div>
            <div class="mini-row">
              <span>{{ tr(p.road.labels.horizon) }}</span>
              <strong>1 000 m</strong>
            </div>
            <div class="mini-callout">
              <span class="tag cyan-tag">{{ tr(p.road.labels.sequence) }}</span>
              <p>{{ tr(p.road.labels.sequenceText) }}</p>
            </div>
            <div class="mini-foot">{{ tr(p.road.labels.data) }}</div>
          </div>
        </article>

        <article class="showcase-card card">
          <div class="showcase-head">
            <span class="card-icon"><Icon name="cube" :size="20" /></span>
            <div>
              <h3>{{ tr(p.replay.title) }}</h3>
              <p>{{ tr(p.replay.subtitle) }}</p>
            </div>
          </div>
          <div class="mini-replay">
            <svg viewBox="0 0 420 190" preserveAspectRatio="none" aria-hidden="true">
              <defs>
                <linearGradient id="replayBg" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0" stop-color="#0f1d2b" />
                  <stop offset="1" stop-color="#070d14" />
                </linearGradient>
                <linearGradient id="replayRoad" x1="0" y1="1" x2="1" y2="0">
                  <stop offset="0" stop-color="#39d98a" />
                  <stop offset=".55" stop-color="#6fe7ff" />
                  <stop offset="1" stop-color="#ffb300" />
                </linearGradient>
              </defs>
              <rect width="420" height="190" rx="14" fill="url(#replayBg)" />
              <path d="M0 120 H420" stroke="#ffffff" stroke-opacity=".06" />
              <path d="M210 190 L210 100" stroke="#ffffff" stroke-opacity=".05" />
              <path d="M20 176 C110 168 120 128 190 128 C250 128 265 82 330 72 C365 66 388 54 408 38" fill="none" stroke="#1e3144" stroke-width="22" stroke-linecap="round" />
              <path d="M20 176 C110 168 120 128 190 128 C250 128 265 82 330 72 C365 66 388 54 408 38" fill="none" stroke="url(#replayRoad)" stroke-width="6" stroke-linecap="round" stroke-dasharray="12 10" class="road-flow" />
              <circle cx="192" cy="128" r="8" fill="#fff" />
              <circle cx="192" cy="128" r="14" fill="none" stroke="#39d98a" stroke-width="3" />
              <path d="M192 128 L236 112" stroke="#39d98a" stroke-width="5" stroke-linecap="round" />
              <circle cx="332" cy="71" r="6" fill="#ffb300" />
              <circle cx="332" cy="57" r="4" fill="none" stroke="#ffb300" />
              <circle cx="90" cy="164" r="5" fill="#6fe7ff" />
            </svg>
            <div class="replay-overlay top">
              <span class="mono">{{ tr(p.replay.labels.speed) }}</span>
              <span class="mono">{{ tr(p.replay.labels.gear) }}</span>
            </div>
            <div class="replay-overlay bottom">
              <span>{{ tr(p.replay.labels.marker) }}</span>
              <small>{{ tr(p.replay.labels.elevation) }}</small>
            </div>
          </div>
          <div class="replay-controls">
            <span class="control-dot"></span>
            <div class="progress-track"><span style="width: 46%"></span></div>
            <span class="mono small">0.46×</span>
            <span class="speed-pill">2×</span>
          </div>
        </article>

        <article class="showcase-card card">
          <div class="showcase-head">
            <span class="card-icon"><Icon name="cloud" :size="20" /></span>
            <div>
              <h3>{{ tr(p.environment.title) }}</h3>
              <p>{{ tr(p.environment.subtitle) }}</p>
            </div>
          </div>
          <div class="mini-app">
            <div class="risk-box">
              <div class="risk-head">
                <strong>{{ tr(p.environment.labels.fog) }}</strong>
                <span class="tag status forecast">{{ tr(p.environment.labels.fogStatus) }}</span>
              </div>
              <p>{{ tr(p.environment.labels.fogEvidence) }}</p>
            </div>
            <div class="risk-box">
              <div class="risk-head">
                <strong>{{ tr(p.environment.labels.ice) }}</strong>
                <span class="tag status inferred">{{ tr(p.environment.labels.iceStatus) }}</span>
              </div>
              <p>{{ tr(p.environment.labels.iceEvidence) }}</p>
            </div>
            <div class="memory-line">
              <Icon name="bookmark" :size="16" />
              <span>{{ tr(p.environment.labels.memory) }}</span>
            </div>
          </div>
        </article>
      </div>
    </div>
  </section>
</template>
