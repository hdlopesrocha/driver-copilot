<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import Icon from './Icon.vue'
import { content, LATEST_RELEASE_API, REPO, RELEASES_URL } from '../content.js'

const { lang, tr } = inject('site')
const d = content.download
const state = ref('loading')
const release = ref(null)
const errorText = ref('')

const fallbackAssets = [
  { name: 'RoadCopilot-latest.apk', url: `https://github.com/${REPO}/releases/latest/download/RoadCopilot-latest.apk`, primary: true },
]

async function loadRelease() {
  state.value = 'loading'
  errorText.value = ''
  try {
    const res = await fetch(LATEST_RELEASE_API, { headers: { Accept: 'application/vnd.github+json' }, cache: 'no-store' })
    if (res.status === 404) {
      release.value = null
      state.value = 'empty'
      return
    }
    if (!res.ok) throw new Error('GitHub API HTTP ' + res.status)
    const data = await res.json()
    if (!data || !data.tag_name || data.draft) {
      release.value = null
      state.value = 'empty'
      return
    }
    release.value = data
    state.value = 'ready'
  } catch (e) {
    errorText.value = e && e.message ? e.message : 'network error'
    state.value = 'error'
  }
}

onMounted(loadRelease)

function assetMeta(name) {
  const lower = name.toLowerCase()
  if (lower.includes('latest') && lower.endsWith('.apk')) return { ...d.assets.latestAlias, icon: 'download', primary: false }
  if (lower.startsWith('roadcopilot-') && lower.endsWith('.apk')) return { ...d.assets.release, icon: 'download', primary: true }
  if (lower.includes('release') && lower.endsWith('.apk')) return { ...d.assets.release, icon: 'download', primary: true }
  if (lower.includes('sha256') || lower.includes('checksum')) return { ...d.assets.checksum, icon: 'shield', primary: false }
  return { ...d.assets.other, icon: 'file', primary: false }
}

function formatBytes(bytes) {
  if (bytes == null || !Number.isFinite(bytes)) return tr(d.sizeUnknown)
  if (bytes >= 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(1) + ' MB'
  if (bytes >= 1024) return (bytes / 1024).toFixed(0) + ' KB'
  return bytes + ' B'
}

function formatDate(iso) {
  if (!iso) return ''
  try {
    return new Intl.DateTimeFormat(lang.value === 'pt' ? 'pt-PT' : 'en-GB', { day: '2-digit', month: 'short', year: 'numeric' }).format(new Date(iso))
  } catch { return iso.slice(0, 10) }
}

const assets = computed(() => {
  const raw = release.value && Array.isArray(release.value.assets)
    ? release.value.assets.filter(asset => !asset.name.toLowerCase().includes('debug'))
    : []
  return raw.map(asset => {
    const meta = assetMeta(asset.name)
    return {
      name: asset.name,
      url: asset.browser_download_url,
      size: formatBytes(asset.size),
      meta,
    }
  })
})
const apkAssets = computed(() => assets.value.filter(a => a.name.toLowerCase().endsWith('.apk')))
const otherAssets = computed(() => assets.value.filter(a => !a.name.toLowerCase().endsWith('.apk')))
const preferredApk = computed(() => {
  const versioned = apkAssets.value.find(a => /^RoadCopilot-v\d+\.\d+\.\d+\.apk$/i.test(a.name))
  if (versioned) return versioned
  const releaseAsset = apkAssets.value.find(a => a.name.toLowerCase().includes('release'))
  return releaseAsset || apkAssets.value[0] || null
})
const latestReleaseUrl = computed(() => release.value?.html_url || RELEASES_URL)
</script>

<template>
  <section id="download" class="section section-download">
    <div class="container">
      <div class="section-head">
        <span class="kicker">{{ tr(d.kicker) }}</span>
        <h2>{{ tr(d.title) }}</h2>
        <p>{{ tr(d.intro) }}</p>
      </div>

      <div class="download-grid">
        <div class="card download-main">
          <div class="download-header">
            <div>
              <span class="release-source"><Icon name="github" :size="15" /> {{ tr(d.releaseSource) }}</span>
              <h3 v-if="state === 'ready' && release">
                {{ tr(d.status.ready) }} <span class="tag release-tag">{{ release.tag_name }}</span>
              </h3>
              <h3 v-else-if="state === 'loading'">{{ tr(d.status.loading) }}</h3>
              <h3 v-else-if="state === 'empty'">{{ tr(d.status.emptyTitle) }}</h3>
              <h3 v-else>{{ tr(d.status.errorTitle) }}</h3>
            </div>
            <button class="btn btn-ghost btn-small" @click="loadRelease" :disabled="state === 'loading'">
              <Icon name="refresh" :size="16" /> {{ tr(d.status.retry) }}
            </button>
          </div>

          <div v-if="state === 'loading'" class="loading-lines" aria-hidden="true">
            <div class="skeleton"></div>
            <div class="skeleton short"></div>
          </div>

          <template v-if="state === 'ready' && release">
            <div class="release-meta">
              <span v-if="release.name">{{ release.name }}</span>
              <span v-if="release.published_at">{{ tr(d.status.published) }} {{ formatDate(release.published_at) }}</span>
              <span>{{ apkAssets.length }} APK · {{ assets.length }} {{ tr(d.status.assets).toLowerCase() }}</span>
            </div>
            <p v-if="release.body" class="release-notes">{{ release.body }}</p>

            <div v-if="apkAssets.length" class="asset-list">
              <a
                v-for="asset in apkAssets" :key="asset.name"
                class="asset-card" :class="{ featured: asset.name === preferredApk?.name }"
                :href="asset.url" target="_blank" rel="noopener" :aria-label="tr(d.downloadAria) + ' ' + asset.name"
              >
                <span class="asset-icon"><Icon :name="asset.meta.icon" :size="22" /></span>
                <span class="asset-text">
                  <strong>{{ tr(asset.meta.title) }}</strong>
                  <small class="asset-name">{{ asset.name }} · {{ asset.size }}</small>
                  <span>{{ tr(asset.meta.desc) }}</span>
                </span>
                <span class="asset-action"><Icon name="download" :size="18" /> {{ tr(d.downloadAria) }}</span>
              </a>
            </div>
            <p v-else class="inline-warning">{{ tr(d.status.noApk) }}</p>

            <div v-if="otherAssets.length" class="other-assets">
              <a v-for="asset in otherAssets" :key="asset.name" class="checksum-link" :href="asset.url" target="_blank" rel="noopener">
                <Icon :name="asset.meta.icon" :size="16" />
                {{ tr(asset.meta.title) }} <span>{{ asset.name }} · {{ asset.size }}</span>
              </a>
            </div>

            <div v-if="release.html_url" class="release-links">
              <a class="btn btn-ghost btn-small" :href="release.html_url" target="_blank" rel="noopener">
                <Icon name="external" :size="15" /> {{ tr(d.status.viewRelease) }}
              </a>
              <a class="link-quiet" :href="RELEASES_URL" target="_blank" rel="noopener">{{ tr(d.status.allReleases) }} ↗</a>
            </div>
          </template>

          <template v-else>
            <p class="status-copy">{{ state === 'error' ? tr(d.status.error) + (errorText ? ' (' + errorText + ')' : '') : tr(d.status.empty) }}</p>
            <div class="direct-links">
              <span class="direct-title">{{ tr(d.status.directLinks) }}</span>
              <a v-for="asset in fallbackAssets" :key="asset.name" class="direct-link" :href="asset.url" target="_blank" rel="noopener">
                <Icon name="download" :size="16" /> {{ asset.name }}
              </a>
            </div>
            <p class="hint">{{ tr(d.status.directNote) }}</p>
            <div class="release-links">
              <a class="btn btn-ghost btn-small" :href="RELEASES_URL" target="_blank" rel="noopener">
                <Icon name="external" :size="15" /> {{ tr(d.status.viewRelease) }}
              </a>
            </div>
          </template>
        </div>

        <aside class="download-side">
          <div class="card side-card warning-card">
            <span class="card-icon amber"><Icon name="alert" :size="20" /></span>
            <h3>{{ tr({ en: 'Unsigned release build', pt: 'Build de release não assinado' }) }}</h3>
            <p>{{ tr(d.unsignedWarning) }}</p>
          </div>
          <div class="card side-card">
            <span class="card-icon cyan"><Icon name="shield" :size="20" /></span>
            <h3>{{ tr({ en: 'Local-first & transparent', pt: 'Local-first e transparente' }) }}</h3>
            <p>{{ tr(d.privacyNote) }}</p>
          </div>
        </aside>
      </div>

      <div class="download-info-grid">
        <div class="card info-card">
          <h3><Icon name="check" :size="19" /> {{ tr(d.requirements.title) }}</h3>
          <ul class="check-list">
            <li v-for="item in d.requirements.items" :key="tr(item)"><Icon name="check" :size="15" /> <span>{{ tr(item) }}</span></li>
          </ul>
        </div>
        <div class="card info-card">
          <h3><Icon name="download" :size="19" /> {{ tr(d.steps.title) }}</h3>
          <ol class="step-list">
            <li v-for="(item, i) in d.steps.items" :key="tr(item)"><span>{{ i + 1 }}</span><p>{{ tr(item) }}</p></li>
          </ol>
        </div>
      </div>
    </div>
  </section>
</template>
