<script setup>
const props = defineProps({ name: { type: String, required: true }, size: { type: [Number, String], default: 24 } })

const icons = {
  map: ['M1 6l7-3 8 3 7-3v15l-7 3-8-3-7 3z', 'M8 3v15', 'M16 6v15'],
  curve: ['M3 20c4 0 5-12 9-12s5 6 9 6', 'M19 14h.01', 'M3 8h4'],
  alert: ['M12 3l10 18H2z', 'M12 9v5', 'M12 17h.01'],
  voice: ['M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3z', 'M5 11a7 7 0 0 0 14 0', 'M12 18v3', 'M8 21h8'],
  gauge: ['M4 18a8 8 0 1 1 16 0', 'M12 18l4-6'],
  gear: ['M12 8a4 4 0 1 0 0 8a4 4 0 0 0 0-8z', 'M12 2v3', 'M12 19v3', 'M2 12h3', 'M19 12h3', 'M4.9 4.9L7 7', 'M17 17l2.1 2.1', 'M19.1 4.9L17 7', 'M7 17l-2.1 2.1'],
  sliders: ['M4 6h10', 'M18 6h2', 'M4 12h2', 'M10 12h10', 'M4 18h6', 'M14 18h6', 'M14 4v4', 'M8 10v4', 'M12 16v4'],
  offline: ['M12 3v11', 'M8 10l4 4 4-4', 'M4 19h16', 'M2 2l20 20'],
  car: ['M3 13l2-6h14l2 6v5h-3v-2H6v2H3z', 'M7 16h.01', 'M17 16h.01'],
  chart: ['M4 20V10', 'M10 20V4', 'M16 20v-7', 'M22 20H2'],
  shield: ['M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z', 'M9 12l2 2 4-4'],
  learning: ['M4 4h11a3 3 0 0 1 3 3v13H7a3 3 0 0 1-3-3z', 'M8 8h6', 'M8 12h5'],
  cloud: ['M6 18a4 4 0 0 1 0-8 6 6 0 0 1 11.5-1.5A4.5 4.5 0 0 1 18 18z', 'M9 13l2 2 4-4'],
  wrench: ['M14 6a4 4 0 0 1 5 5l-9 9-4-4 9-9z', 'M6 18l-2 2'],
  route: ['M6 19a3 3 0 1 0 0-6a3 3 0 0 0 0 6z', 'M18 11a3 3 0 1 0 0-6a3 3 0 0 0 0 6z', 'M8 16h6a4 4 0 0 0 0-8h-1'],
  bookmark: ['M6 3h12v18l-6-4-6 4z'],
  cube: ['M12 2l9 5v10l-9 5-9-5V7z', 'M3 7l9 5 9-5', 'M12 12v10'],
  calibration: ['M5 19a10 10 0 1 1 14 0', 'M12 12l3-3', 'M8 19h8'],
  confidence: ['M12 2l2.5 6.5L21 11l-6.5 2.5L12 20l-2.5-6.5L3 11l6.5-2.5z'],
  layers: ['M12 2l10 5-10 5L2 7z', 'M2 12l10 5 10-5', 'M2 17l10 5 10-5'],
  play: ['M8 5l11 7-11 7z'],
  download: ['M12 3v12', 'M7 10l5 5 5-5', 'M4 21h16'],
  github: ['M9 19c-4 1.5-4-2-6-2.5', 'M15 21v-3.5c0-1 .1-1.4-.5-2 2.5-.3 5-1.2 5-5.5 0-1.2-.4-2.2-1-3 .3-.8.3-2-.1-3 0 0-1 0-2.5 1.3a8.7 8.7 0 0 0-4.6 0C9 4 8 4 8 4c-.4 1-.4 2.2-.1 3-.6.8-1 1.8-1 3 0 4.3 2.5 5.2 5 5.5-.4.4-.5.9-.5 1.6V21'],
  'arrow-right': ['M5 12h14', 'M13 6l6 6-6 6'],
  check: ['M4 12l5 5L20 6'],
  file: ['M6 2h8l5 5v15H6z', 'M14 2v5h5', 'M9 13h6', 'M9 17h6'],
  external: ['M14 3h7v7', 'M10 14L21 3', 'M21 14v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h6'],
  globe: ['M12 2a10 10 0 1 0 0 20a10 10 0 0 0 0-20z', 'M2 12h20', 'M12 2c3 3 4 7 4 10s-1 7-4 10c-3-3-4-7-4-10s1-7 4-10z'],
  refresh: ['M20 11a8 8 0 0 0-14.9-3', 'M4 4v5h5', 'M4 13a8 8 0 0 0 14.9 3', 'M20 20v-5h-5'],
  menu: ['M4 6h16', 'M4 12h16', 'M4 18h16'],
  close: ['M6 6l12 12', 'M18 6L6 18'],
  spark: ['M12 2l2 7 7 3-7 3-2 7-2-7-7-3 7-3z'],
  lock: ['M6 11h12v10H6z', 'M8 11V7a4 4 0 0 1 8 0v4'],
  cpu: ['M6 6h12v12H6z', 'M9 9h6v6H9z', 'M9 2v4', 'M15 2v4', 'M9 18v4', 'M15 18v4', 'M2 9h4', 'M2 15h4', 'M18 9h4', 'M18 15h4'],
}
</script>

<template>
  <svg
    :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"
  >
    <path v-for="(d, i) in (icons[props.name] || icons.spark)" :key="i" :d="d" />
  </svg>
</template>
