<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { attachmentBlob, download, size, type FileItem } from './api'
import Icon from './Icon.vue'
const props = defineProps<{ file: FileItem }>()
const emit = defineEmits<{ close: [] }>()
const loading = ref(true), error = ref(''), text = ref(''), url = ref(''), closing = ref<HTMLButtonElement>()
const previous = document.activeElement as HTMLElement | null
let generation = 0
function clearUrl() { if (url.value) URL.revokeObjectURL(url.value); url.value = '' }
watch(() => props.file.id, async () => {
  const ticket = ++generation
  clearUrl(); text.value = ''; error.value = ''; loading.value = true
  try {
    const file = props.file, blob = await attachmentBlob(file)
    if (ticket !== generation) return
    const bytes = new Uint8Array(await blob.slice(0, 16).arrayBuffer())
    let type = ''
    if (bytes[0] === 137 && bytes[1] === 80 && bytes[2] === 78 && bytes[3] === 71 && bytes[4] === 13 && bytes[5] === 10 && bytes[6] === 26 && bytes[7] === 10) type = 'image/png'
    else if (bytes[0] === 255 && bytes[1] === 216 && bytes[2] === 255) type = 'image/jpeg'
    else if (String.fromCharCode(...bytes.slice(0, 6)).match(/^GIF8[79]a$/)) type = 'image/gif'
    else if (String.fromCharCode(...bytes.slice(0, 4)) === 'RIFF' && String.fromCharCode(...bytes.slice(8, 12)) === 'WEBP') type = 'image/webp'
    if (ticket !== generation) return
    if (type) url.value = URL.createObjectURL(new Blob([blob], { type }))
    else if (blob.size <= 1048576 && /\.(txt|md|csv|json|log|xml|ya?ml)$/i.test(file.filename)) {
      const buffer = await blob.arrayBuffer()
      const decoded = new TextDecoder('utf-8', { fatal: true }).decode(buffer)
      if (decoded.includes('\0')) throw new Error('此文件无法作为文本预览，请下载查看')
      if (ticket === generation) text.value = decoded
    } else throw new Error('此格式暂不支持预览，请下载查看')
  } catch (e) { if (ticket === generation) error.value = (e as Error).message }
  finally { if (ticket === generation) loading.value = false }
}, { immediate: true })
async function save() { try { await download(props.file) } catch (e) { error.value = (e as Error).message } }
function trap(event: KeyboardEvent) {
  if (event.key === 'Escape') { event.stopPropagation(); emit('close') }
  if (event.key === 'Tab') {
    const buttons = Array.from((event.currentTarget as HTMLElement).querySelectorAll<HTMLButtonElement>('button:not(:disabled)'))
    if (event.shiftKey && document.activeElement === buttons[0]) { event.preventDefault(); buttons.at(-1)?.focus() }
    else if (!event.shiftKey && document.activeElement === buttons.at(-1)) { event.preventDefault(); buttons[0]?.focus() }
  }
}
onMounted(async () => { await nextTick(); closing.value?.focus() })
onBeforeUnmount(() => { ++generation; clearUrl(); previous?.focus() })
</script>
<template>
  <div class="modal-overlay attachment-overlay" @click.self="emit('close')"><section class="attachment-preview" role="dialog" aria-modal="true" aria-label="附件预览" @keydown="trap">
    <header><div><h2>{{ file.filename }}</h2><p>{{ size(file.size) }}</p></div><button ref="closing" class="icon-button" aria-label="关闭附件预览" @click="emit('close')"><Icon name="close"/></button></header>
    <div class="preview-content"><p v-if="loading" role="status">正在读取附件…</p><p v-else-if="error" class="form-error" role="alert">{{ error }}</p><img v-else-if="url" :src="url" :alt="file.filename" @error="error = '图片解码失败，请下载查看'"/><pre v-else>{{ text || '（空文本文件）' }}</pre></div>
    <footer><button class="button secondary" @click="save"><Icon name="attach" :size="15"/>下载附件</button></footer>
  </section></div>
</template>
<style scoped>
.attachment-overlay { z-index: 70 }
.attachment-preview { background: #fdfdfa; width: min(850px,100%); max-height: calc(100dvh - 50px); border-radius: 8px; display: flex; flex-direction: column; min-width: 0 }
header { display: flex; justify-content: space-between; gap: 15px; padding: 20px; border-bottom: 1px solid var(--line) }
header h2 { font-size: 16px; overflow-wrap: anywhere }
header p { margin-top: 8px; font-size: 11px; color: var(--muted) }
.preview-content { padding: 20px; overflow: auto; min-height: 130px }
img { display: block; max-width: 100%; max-height: 65dvh; object-fit: contain; margin: auto }
pre { white-space: pre-wrap; overflow-wrap: anywhere; font: 13px/1.9 Consolas, 'Microsoft YaHei', monospace; margin: 0 }
footer { padding: 14px 20px; border-top: 1px solid var(--line) }
</style>
