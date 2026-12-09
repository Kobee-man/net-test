<script setup lang="ts">
defineProps<{ name: string; size?: number }>()
const paths: Record<string, string> = {
  link: 'M9 7H7a5 5 0 0 0 0 10h2v-2H7a3 3 0 0 1 0-6h2V7Zm6 0v2h2a3 3 0 0 1 0 6h-2v2h2a5 5 0 0 0 0-10h-2Zm-8 4h10v2H7v-2Z',
  mail: 'M2 5h20v14H2V5Zm2 2 8 6 8-6H4Zm16 10V9l-8 6-8-6v8h16Z',
  inbox: 'M5 3h14l4 11v7H1v-7L5 3Zm1.4 2L3 14h5l2 3h4l2-3h5l-3.4-9H6.4Z',
  sent: 'm2 2 21 10L2 22l3-9 10-1-10-1-3-9Z',
  draft: 'M5 2h10l5 5v15H4V2h1Zm9 2v5h4V8l-4-4ZM7 13h10v-2H7v2Zm0 4h10v-2H7v2Z',
  star: 'm12 1 3.4 7 7.6 1.1-5.5 5.4 1.3 7.6-6.8-3.6-6.8 3.6 1.3-7.6L1 9.1 7.6 8 12 1Z',
  trash: 'M8 2h8l1 3h5v2H2V5h5l1-3ZM4 9h16l-1 13H5L4 9Zm4 2v8h2v-8H8Zm6 0v8h2v-8h-2Z',
  contacts: 'M9 2a4 4 0 1 1 0 8 4 4 0 0 1 0-8Zm0 10c5 0 8 3 8 7v2H1v-2c0-4 3-7 8-7Zm9-9h5v2h-5V3Zm1 5h4v2h-4V8Zm1 5h3v2h-3v-2Z',
  search: 'M10 2a8 8 0 1 0 4.9 14.3l5.7 5.7 1.4-1.4-5.7-5.7A8 8 0 0 0 10 2Zm0 2a6 6 0 1 1 0 12 6 6 0 0 1 0-12Z',
  plus: 'M11 3h2v8h8v2h-8v8h-2v-8H3v-2h8V3Z',
  close: 'm5 4 7 7 7-7 1 1-7 7 7 7-1 1-7-7-7 7-1-1 7-7-7-7 1-1Z',
  reply: 'M10 3 1 11l9 8v-5c6 0 10 2 13 7-1-10-5-13-13-13V3Z',
  forward: 'm14 3 9 8-9 8v-5C8 14 4 16 1 21 2 11 6 8 14 8V3Z',
  attach: 'M17 2a5 5 0 0 1 4 8l-9 10a7 7 0 0 1-10-10l9-9 1 2-9 9a5 5 0 0 0 7 7l9-10a3 3 0 1 0-4-4l-9 9a1 1 0 0 0 2 2l7-8 2 2-8 8a3 3 0 1 1-4-4l9-10c1-1 2-2 3-2Z',
  check: 'm2 12 6 6L22 4l-2-2L8 14l-4-4-2 2Z',
  refresh: 'M20 3v6h-6l2-2a7 7 0 1 0 3 8h3a10 10 0 1 1-4-10l2-2Z',
  back: 'm13 3-9 9 9 9 2-2-6-6h13v-2H9l6-6-2-2Z',
  settings: 'M10 1h4l1 4 4-1 3 4-3 3 3 4-3 4-4-1-1 5h-4l-1-5-4 1-3-4 3-4-3-3 3-4 4 1 1-4Zm2 7a4 4 0 1 0 0 8 4 4 0 0 0 0-8Z',
  logout: 'M2 2h11v5h-2V4H4v16h7v-3h2v5H2V2Zm15 4 6 6-6 6-2-2 3-3H8v-2h10l-3-3 2-2Z',
}
</script>
<template><svg :width="size || 19" :height="size || 19" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path :d="paths[name] || paths.mail"/></svg></template>
