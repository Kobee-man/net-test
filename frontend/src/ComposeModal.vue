<script setup lang="ts">
import { Button as AButton, Input as AInput } from 'ant-design-vue'
import { computed, nextTick, ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { api, previewable, type Binding, type Compose, type Contact, type FileItem, size } from './api'
import Icon from './Icon.vue'
import AttachmentPreview from './AttachmentPreview.vue'
import MailBody from './MailBody.vue'
import { safeUrl } from './mailLinks'
const props = defineProps<{ initial: Compose; sender: string }>()
const emit = defineEmits<{ close: []; saved: []; sent: [result: string]; notice: [message: string] }>()
const form = ref<Compose>({ ...props.initial, attachments: [...props.initial.attachments] })
const busy = ref(false), uploading = ref(false), dirty = ref(false), error = ref(''), suggestions = ref<Contact[]>([])
const dialog = ref<HTMLElement>(), recipientInput = ref<HTMLInputElement>()
const bodyInput = ref<HTMLTextAreaElement>(), previewFile = ref<FileItem | null>(null)
const dragging = ref(false), showLinks = ref(false), bodyPreview = ref(false), linkLabel = ref(''), linkAddress = ref(''), linkError = ref('')
const attachmentBytes = computed(() => form.value.attachments.reduce((sum, file) => sum + file.size, 0))
let selectionStart = 0, selectionEnd = 0, dragDepth = 0
let lookup = 0
const bindings = ref<Binding[]>([]), bindingId = ref<number | null>(null), bindingError = ref('')
const remote = computed(() => form.value.recipients.split(/[,;，；\s]+/).some(a => a.includes('@') && !a.toLowerCase().endsWith('@' + props.sender.split('@')[1])))
const sendingAddress = computed(() => remote.value ? bindings.value.find(b => b.id === bindingId.value)?.email || '请先在账户设置绑定外部邮箱' : props.sender)
let requestId = crypto.randomUUID(), lastPayload = ''
watch(() => form.value.recipients, async value => {
  const ticket = ++lookup, last = value.split(/[,;，；\s]+/).pop() || ''
  if (!last) { suggestions.value = []; return }
  try { const found = await api<Contact[]>('/contacts?q=' + encodeURIComponent(last)); if (ticket === lookup) suggestions.value = found } catch { suggestions.value = [] }
})
function choose(c: Contact) { form.value.recipients = form.value.recipients.replace(/[^,;，；\s]*$/, c.email + ', '); suggestions.value = []; recipientInput.value?.focus() }
async function upload(event: Event) {
  const input = event.target as HTMLInputElement, files = Array.from(input.files || [])
  await uploadFiles(files); input.value = ''
}
async function uploadFiles(files: File[]) {
  if (busy.value || uploading.value || !files.length) return
  uploading.value = true; error.value = ''
  try {
    if (form.value.attachments.length + files.length > 10 || attachmentBytes.value + files.reduce((sum, file) => sum + file.size, 0) > 10 * 1048576)
      throw new Error('最多10个附件，合计不超过10MB；请减少文件后重试')
    for (const file of files) {
      const data = new FormData(); data.append('file', file)
      form.value.attachments.push(await api<FileItem>('/attachments', 'POST', data)); dirty.value = true
    }
  } catch (e) { error.value = (e as Error).message } finally { uploading.value = false }
}
function dragEnter(event: DragEvent) { if (event.dataTransfer?.types.includes('Files')) { event.preventDefault(); dragDepth++; dragging.value = true } }
function dragOver(event: DragEvent) { if (event.dataTransfer?.types.includes('Files')) event.preventDefault() }
function dragLeave() { if (--dragDepth <= 0) { dragDepth = 0; dragging.value = false } }
function dropFiles(event: DragEvent) { dragDepth = 0; dragging.value = false; if (event.dataTransfer?.files.length) { event.preventDefault(); void uploadFiles(Array.from(event.dataTransfer.files)) } }
async function remove(file: FileItem) {
  if (busy.value || uploading.value) return
  busy.value = true; error.value = ''
  try { await api('/attachments/' + file.id, 'DELETE'); form.value.attachments = form.value.attachments.filter(a => a.id !== file.id); dirty.value = true }
  catch (e) { error.value = (e as Error).message } finally { busy.value = false }
}
async function editLink() {
  selectionStart = bodyInput.value?.selectionStart ?? form.value.body.length; selectionEnd = bodyInput.value?.selectionEnd ?? selectionStart
  linkLabel.value = form.value.body.slice(selectionStart, selectionEnd).slice(0, 200); linkAddress.value = ''; linkError.value = ''; showLinks.value = !showLinks.value
  bodyPreview.value = false; await nextTick(); dialog.value?.querySelector<HTMLInputElement>('[aria-label="链接地址"]')?.focus()
}
async function insertLink() {
  let address = linkAddress.value.trim()
  if (/^https?:\/\//i.test(address)) { try { address = new URL(address).href } catch { /* Report through safeUrl below. */ } }
  address = address.replace(/\(/g, '%28').replace(/\)/g, '%29')
  if (!safeUrl(address)) { linkError.value = '请输入完整的 http://、https:// 或 mailto: 地址，不支持脚本或文件链接'; return }
  const label = linkLabel.value.trim()
  if (/[\[\]\r\n]/.test(label)) { linkError.value = '链接文字不能包含方括号或换行'; return }
  const inserted = label ? `[${label}](${address})` : address
  const body = form.value.body.slice(0, selectionStart) + inserted + form.value.body.slice(selectionEnd)
  if (body.length > 1000000) { linkError.value = '插入后正文超过长度限制'; return }
  form.value.body = body; dirty.value = true; showLinks.value = false
  await nextTick(); bodyInput.value?.focus(); bodyInput.value?.setSelectionRange(selectionStart + inserted.length, selectionStart + inserted.length)
}
function payload() { return { ...form.value, attachmentIds: form.value.attachments.map(a => a.id), attachments: undefined } }
async function save(close = false) {
  busy.value = true; error.value = ''
  try { const draft = await api<{ id: string }>('/drafts', 'POST', payload()); form.value.draftId = draft.id; dirty.value = false; emit('saved'); emit('notice', '草稿已保存'); if (close) emit('close') }
  catch (e) { error.value = (e as Error).message } finally { busy.value = false }
}
async function send() {
  busy.value = true; error.value = ''
  const data = { ...payload(), bindingId: remote.value ? bindingId.value : null }, fingerprint = JSON.stringify(data)
  if (lastPayload && fingerprint !== lastPayload) requestId = crypto.randomUUID()
  lastPayload = fingerprint
  try {
    const result = await api<{status: string; result: string}>('/mail/send', 'POST', { ...data, requestId })
    dirty.value = false; emit('sent', result.result || '任务已保存，请在账户设置查看发送状态'); emit('close')
  }
  catch (e) { error.value = (e as Error).message } finally { busy.value = false }
}
function close() { if (busy.value || uploading.value) return; if (dirty.value) void save(true); else emit('close') }
function trap(event: KeyboardEvent) {
  if (previewFile.value) return
  if (event.key === 'Escape' && showLinks.value) { event.preventDefault(); showLinks.value = false; bodyInput.value?.focus(); return }
  if (event.key === 'Escape') { event.preventDefault(); close() }
  if (event.key === 'Tab' && dialog.value) {
    const items = Array.from(dialog.value.querySelectorAll<HTMLElement>('button:not(:disabled),input:not(:disabled),textarea:not(:disabled),select:not(:disabled)')).filter(el => el.getClientRects().length > 0)
    const first = items[0], last = items.at(-1)
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus() }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus() }
  }
}
function beforeUnload(event: BeforeUnloadEvent) { if (dirty.value) { event.preventDefault(); event.returnValue = '' } }
const previous = document.activeElement as HTMLElement | null
onMounted(() => { recipientInput.value?.focus(); window.addEventListener('beforeunload', beforeUnload); void api<Binding[]>('/mailbox-bindings').then(items => { bindings.value = items; bindingId.value = items.find(b => b.active)?.id || items[0]?.id || null }).catch(e => bindingError.value = (e as Error).message) })
onBeforeUnmount(() => { window.removeEventListener('beforeunload', beforeUnload); previous?.focus() })
</script>
<template>
  <div class="modal-overlay" @click.self="close"><section ref="dialog" class="compose-dialog" :class="{ 'drag-active': dragging }" :inert="!!previewFile" role="dialog" aria-modal="true" aria-labelledby="compose-title" @keydown="trap" @dragenter="dragEnter" @dragover="dragOver" @dragleave="dragLeave" @drop="dropFiles">
    <header><div><h2 id="compose-title">写一封邮件</h2></div><AButton type="text" html-type="submit" class="icon-button" aria-label="关闭并保存草稿" :disabled="busy || uploading" @click="close"><Icon name="close"/></AButton></header>
    <form @submit.prevent="send" @input="dirty = true">
      <fieldset :disabled="busy || uploading">
        <div class="compose-from"><span>发件人</span><select v-if="remote && bindings.length" v-model="bindingId" aria-label="外部发件邮箱"><option v-for="b in bindings" :key="b.id" :value="b.id">{{ b.email }}{{ b.active ? '（当前邮箱）' : '' }}</option></select><b v-else>{{ sendingAddress }}</b></div>
        <p v-if="bindingError && remote" class="form-error" role="alert">{{ bindingError }}</p>
        <div class="recipient-wrap"><label class="compose-line"><span>收件人</span><input ref="recipientInput" v-model="form.recipients" required aria-label="收件人" autocomplete="off" placeholder="邮箱地址，多个地址用逗号分隔" maxlength="6000"/></label><div v-if="suggestions.length" class="suggestions"><button v-for="c in suggestions" :key="c.id" type="button" @click="choose(c)"><b>{{ c.name }}</b><span>{{ c.email }}</span></button></div></div>
        <label class="compose-line"><span>主题</span><AInput v-model:value="form.subject" :maxlength="300" aria-label="主题" placeholder="为这次交流写一个主题"/></label>
        <div class="editor-toolbar"><AButton type="text" html-type="button" class="text-button" :aria-expanded="showLinks" @click="editLink"><Icon name="link" :size="15"/> 插入链接</AButton><AButton type="text" html-type="button" class="text-button" :aria-pressed="bodyPreview" @click="bodyPreview = !bodyPreview">{{ bodyPreview ? '继续编辑正文' : '预览正文' }}</AButton></div>
        <div v-if="showLinks" class="link-editor" @keydown.enter.prevent="insertLink"><label>链接文字（可选）<AInput v-model:value="linkLabel" aria-label="链接文字" :maxlength="200" placeholder="例如：项目主页"/></label><label>链接地址<AInput v-model:value="linkAddress" aria-label="链接地址" :maxlength="2048" placeholder="https://example.com"/></label><p v-if="linkError" class="form-error" role="alert">{{ linkError }}</p><div><AButton type="default" html-type="button" class="button secondary" @click="insertLink">插入到正文</AButton><AButton type="text" html-type="button" class="text-button" @click="showLinks = false">取消插入</AButton></div></div>
        <MailBody v-if="bodyPreview" class="body-preview" :body="form.body || '（正文为空）'"/>
        <textarea v-show="!bodyPreview" ref="bodyInput" v-model="form.body" class="message-editor" aria-label="邮件正文" maxlength="1000000" placeholder="从这里开始，写下你想说的话。可粘贴网址，或使用上方插入链接。"></textarea>
        <p v-if="dragging || uploading" class="upload-status" role="status">{{ uploading ? '正在上传附件，请稍候…' : '松开即可添加附件' }}</p>
        <div v-if="form.attachments.length" class="compose-files"><div v-for="file in form.attachments" :key="file.id" class="file-chip"><Icon name="attach" :size="15"/><span>{{ file.filename }}</span><small>{{ size(file.size) }}</small><AButton type="text" v-if="previewable(file)" html-type="button" class="text-button" :aria-label="'预览附件 ' + file.filename" @click="previewFile = file">预览</AButton><AButton type="text" html-type="button" class="icon-button" :aria-label="'移除附件 ' + file.filename" @click="remove(file)"><Icon name="close" :size="12"/></AButton></div><small class="attachment-total">{{ form.attachments.length }}/10 个附件 · {{ size(attachmentBytes) }} / 10 MB</small></div>
      </fieldset>
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
      <footer><div class="compose-actions"><AButton type="primary" html-type="submit" class="button primary" :disabled="busy || uploading">{{ busy ? '处理中…' : '发送邮件' }}<Icon name="sent" :size="15"/></AButton><label class="attach-button" :class="{ disabled: busy || uploading }"><Icon name="attach"/><span>{{ uploading ? '上传中…' : '添加附件' }}</span><input type="file" multiple :disabled="busy || uploading" @change="upload"/></label></div><AButton type="text" html-type="button" class="text-button" :disabled="busy || uploading" @click="save(false)">保存草稿</AButton></footer>
      <div class="compose-hint">{{ dirty ? '关闭窗口时会保存草稿' : '编辑内容后可保存草稿' }}<span>支持拖入文件 · 附件合计不超过 10 MB</span></div>
    </form>
  </section></div>
  <AttachmentPreview v-if="previewFile" :file="previewFile" @close="previewFile = null"/>
</template>

<style scoped>
.compose-from select { min-width: 0; max-width: 100%; flex: 1; padding: 5px; border: 1px solid #dddfd7; background: white; color: inherit; font: inherit }
.drag-active { outline: 3px dashed #778e79; outline-offset: -5px }
.editor-toolbar { display: flex; justify-content: space-between; padding: 10px 0; gap: 10px }
.link-editor { display: grid; gap: 12px; padding: 16px; background: var(--raised); border-radius: 6px }
.link-editor label { font-size: 13px }
.link-editor label input { width: 100% }
.link-editor>div { display: flex; flex-wrap: wrap; gap: 12px }
.body-preview { min-height: 230px; padding: 18px 0; font-size: 13px; line-height: 2 }
.upload-status { padding: 12px; font-size: 12px; color: #43583b; background: #edf1e8 }
.attachment-total { display: block; width: 100%; color: var(--muted); font-size: 10px }
.file-chip { max-width: 100%; flex-wrap: wrap }
.file-chip>span { overflow-wrap: anywhere; min-width: 0 }
@media(max-width:600px) { .compose-hint { gap: 4px; flex-wrap: wrap } }
</style>
