<script setup lang="ts">
import { computed } from 'vue'
const props = withDefaults(defineProps<{ identity: string; name?: string; size?: number }>(), { size: 36 })
const portrait = computed(() => {
  let hash = 2166136261
  for (const char of props.identity.trim().toLowerCase()) hash = Math.imul(hash ^ char.charCodeAt(0), 16777619) >>> 0
  const palettes = [
    { background: '#e8eee7', shirt: '#5e796c', skin: '#edc8ac', hair: '#343e36' },
    { background: '#e8edf2', shirt: '#687e94', skin: '#efcfb6', hair: '#3d3938' },
    { background: '#f1e9e2', shirt: '#a27d69', skin: '#e7b998', hair: '#4b3831' },
    { background: '#ece8f0', shirt: '#8a7c99', skin: '#f0cbb2', hair: '#3e3542' },
    { background: '#eeeddf', shirt: '#8d9166', skin: '#c88e6b', hair: '#342e2b' },
    { background: '#f1e6e5', shirt: '#a67879', skin: '#e0ac89', hair: '#493830' },
  ]
  return { ...palettes[hash % palettes.length]!, style: (hash >>> 8) % 4, glasses: (hash >>> 16) % 5 === 0 }
})
</script>
<template>
  <span class="user-avatar" :style="{ width: size + 'px', height: size + 'px', background: portrait.background }" role="img" :aria-label="(name || identity) + '的头像'">
    <svg viewBox="0 0 64 64" fill="none" aria-hidden="true" focusable="false">
      <path v-if="portrait.style === 1 || portrait.style === 3" d="M16 32c0-15 6-23 16-23s16 8 16 23l3 21H13l3-21Z" :fill="portrait.hair"/>
      <path d="M9 66v-5c0-12 9-20 23-20s23 8 23 20v5H9Z" :fill="portrait.shirt"/>
      <path d="M26 38h12v9c-3 4-9 4-12 0v-9Z" :fill="portrait.skin"/>
      <path d="M26 41c4 3 8 3 12 0v4c-4 3-8 3-12 0v-4Z" fill="#503625" opacity=".09"/>
      <ellipse cx="19.5" cy="30" rx="3" ry="4" :fill="portrait.skin"/><ellipse cx="44.5" cy="30" rx="3" ry="4" :fill="portrait.skin"/>
      <path d="M19 24c0-9 5-14 13-14s13 5 13 14v8c0 9-6 14-13 14s-13-5-13-14v-8Z" :fill="portrait.skin"/>
      <path v-if="portrait.style === 0" d="M18 30V22c0-10 7-14 15-14 8 0 14 5 14 13l-3 9-2-10c-5 2-10 1-15-2-1 5-4 7-7 7v5h-2Z" :fill="portrait.hair"/>
      <path v-else-if="portrait.style === 1" d="M18 32V22c0-9 6-14 14-14s14 5 14 14v10l-4-8c-7 0-12-2-15-6-1 5-4 8-7 9v5h-2Z" :fill="portrait.hair"/>
      <path v-else-if="portrait.style === 2" d="M18 29c-3-2-3-7 0-9-1-5 3-9 7-9 2-5 9-5 12-2 6-1 11 4 10 9 4 4 2 10-2 12l-3-10c-4 3-8 2-10 0-3 3-7 3-10 1l-2 9-2-1Z" :fill="portrait.hair"/>
      <path v-else d="M18 31V22c0-9 6-14 14-14s14 5 14 14v10l-4-7c-4-2-6-5-7-9-3 6-8 9-15 10v5h-2Z" :fill="portrait.hair"/>
      <path d="M26 31v1m12-1v1" stroke="#493d35" stroke-width="2.2" stroke-linecap="round"/>
      <path d="M29 38c2 1.6 4 1.6 6 0" stroke="#a56e57" stroke-width="1.4" stroke-linecap="round"/>
      <g v-if="portrait.glasses" stroke="#55504c" stroke-width="1.2"><rect x="22" y="27.5" width="8" height="7" rx="2.5"/><rect x="34" y="27.5" width="8" height="7" rx="2.5"/><path d="M30 30h4m-14-1h2m20 0h2"/></g>
      <path d="m24 49 8 6 8-6" stroke="#fff" stroke-opacity=".3" stroke-width="1.5" stroke-linejoin="round"/>
    </svg>
  </span>
</template>
<style scoped>
.user-avatar { display: inline-flex; flex: 0 0 auto; overflow: hidden; border-radius: 50%; vertical-align: middle; border: 1px solid rgb(62 65 54 / 7%); line-height: 0 }
svg { display: block; width: 100%; height: 100% }
</style>
