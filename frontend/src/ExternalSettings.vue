<script setup lang="ts">
import { Alert as AAlert, Button as AButton, Input as AInput, Select as ASelect } from 'ant-design-vue'
import { nextTick, onMounted, onBeforeUnmount, ref } from 'vue'
import { api, type Binding } from './api'
type Job = { id: string; subject: string; sender: string; recipients: string; status: string; attempts: number; result: string }
const bindings = ref<Binding[]>([]), jobs = ref<Job[]>([]), busy = ref(false), error = ref(''), notice = ref('')
const provider = ref('qq'), email = ref(''), secret = ref('')
const editing = ref(false), adding = ref(false), editingId = ref<number | null>(null), emailInput = ref<HTMLInputElement>()
let statusTimer: ReturnType<typeof setInterval>, refreshing = false
async function refreshStatus() {
  if (document.hidden || busy.value || refreshing || editing.value || adding.value) return
  refreshing = true
  try { const result = await api<Binding[]>('/mailbox-bindings'); if (!busy.value && !editing.value && !adding.value) bindings.value = result }
  catch { /* Keep the previous status; manual refresh still reports errors. */ }
  finally { refreshing = false }
}
const states: Record<string, string> = { QUEUED: '等待重试', SENDING: '正在提交', DELIVERED: '本地已送达', ACCEPTED: '官方服务器已接受', UNKNOWN: '结果待确认', FAILED: '发送失败' }
async function load() { [bindings.value, jobs.value] = await Promise.all([api<Binding[]>('/mailbox-bindings'), api<Job[]>('/deliveries')]) }
async function run(action: () => Promise<void>) { busy.value = true; error.value = ''; notice.value = ''; try { await action() } catch (e) { error.value = (e as Error).message } finally { busy.value = false } }
async function bind() {
  await run(async () => {
    await api(editingId.value ? `/mailbox-bindings/${editingId.value}` : '/mailbox-bindings', editingId.value ? 'PUT' : 'POST', { provider: provider.value, email: email.value, secret: secret.value })
    await load(); cancelEdit(); notice.value = 'SMTP 与 IMAP 验证通过，绑定已保存'
  })
  secret.value = ''
}
async function sync(b: Binding) {
  await run(async () => {
    const r = await api<{ imported: number; skipped: number; more: boolean; remaining: number }>(`/mailbox-bindings/${b.id}/sync`, 'POST')
    await load()
    const skipped = r.skipped > 0 ? `，跳过 ${r.skipped} 封（超过16MB或无法解析）` : ''
    notice.value = r.more
      ? `${b.email} 本次导入 ${r.imported} 封${skipped}；还有 ${r.remaining} 封将自动继续同步`
      : `${b.email} 收件箱已同步完成，本次导入 ${r.imported} 封${skipped}`
  })
}
async function activate(b: Binding) { await run(async () => { await api(`/mailbox-bindings/${b.id}/activate`, 'POST'); await load(); notice.value = `当前邮箱已切换为 ${b.email}，新建外发邮件默认使用此邮箱` }) }
async function toggleSync(b: Binding) { await run(async () => { await api(`/mailbox-bindings/${b.id}/auto-sync`, 'PATCH', { enabled: !b.autoSyncEnabled }); await load(); notice.value = b.autoSyncEnabled ? '此邮箱已暂停自动同步，仍可手动同步' : '此邮箱已开启自动同步' }) }
async function unbind(b: Binding) { await run(async () => { await api(`/mailbox-bindings/${b.id}`, 'DELETE'); await load(); if (editingId.value === b.id) cancelEdit(); notice.value = '已解除此邮箱绑定，历史邮件保留' }) }
async function edit(b?: Binding) { provider.value = b?.provider || 'qq'; email.value = b?.email || ''; secret.value = ''; error.value = ''; notice.value = ''; editingId.value = b?.id || null; editing.value = !!b; adding.value = !b; await nextTick(); emailInput.value?.focus() }
function cancelEdit() { editing.value = false; adding.value = false; editingId.value = null; secret.value = ''; error.value = ''; notice.value = '' }
onMounted(() => { void run(load); statusTimer = setInterval(() => void refreshStatus(), 15000); document.addEventListener('visibilitychange', refreshStatus) })
onBeforeUnmount(() => { clearInterval(statusTimer); document.removeEventListener('visibilitychange', refreshStatus) })
</script>
<template>
  <section class="settings-section external-settings"><h2>绑定外部邮箱</h2>
    <p class="muted">可绑定多个 QQ、163 或 Gmail 邮箱；切换当前邮箱作为新建外发邮件的默认发件人，写信时也可单独选择。</p>
    <AAlert v-if="error" type="error" show-icon :message="error" role="alert"/><AAlert v-if="notice" type="success" show-icon :message="notice" role="status"/>
    <article v-for="b in bindings" :key="b.id" class="binding-card" :aria-label="b.email">
      <div class="binding-heading"><b>{{ b.email }}</b><span v-if="b.active" class="tag">当前邮箱</span></div>
      <p class="muted">{{ b.syncResult }}</p><p v-if="b.lastSyncAt" class="muted">上次同步：{{ new Date(b.lastSyncAt).toLocaleString('zh-CN') }}</p>
      <p class="muted">{{ b.autoSyncAvailable === false ? '后台自动同步已由服务配置关闭' : b.autoSyncEnabled ? `自动同步：每 ${b.syncIntervalSeconds || 60} 秒检查一批` : '自动同步已暂停' }}{{ b.syncing ? ' · 正在同步' : '' }}</p>
      <p v-if="b.autoSyncEnabled && b.autoSyncAvailable !== false && b.nextSyncAt" class="muted">下次尝试：{{ new Date(b.nextSyncAt).toLocaleString('zh-CN') }}{{ b.syncFailures ? ` · 连续失败 ${b.syncFailures} 次，已延长重试间隔` : '' }}</p>
      <AButton type="text" html-type="submit" class="text-button" :disabled="busy" @click="toggleSync(b)">{{ b.autoSyncEnabled ? '暂停自动同步' : '开启自动同步' }}</AButton>
      <div class="binding-actions"><AButton type="primary" html-type="submit" v-if="!b.active" class="button primary" :disabled="busy" @click="activate(b)">切换到此邮箱</AButton><AButton type="default" html-type="submit" class="button secondary" :disabled="busy" @click="sync(b)">同步收件箱</AButton><AButton type="default" html-type="submit" class="button secondary" :disabled="busy" @click="edit(b)">修改绑定</AButton><AButton type="default" html-type="submit" class="button secondary" :disabled="busy" @click="unbind(b)">解除绑定</AButton></div>
    </article>
    <AButton type="primary" html-type="submit" v-if="bindings.length && !editing && !adding" class="button primary" :disabled="busy" @click="edit()">添加邮箱</AButton>
    <form v-if="editing || adding || !bindings.length" @submit.prevent="bind"><div class="provider-field"><label for="binding-provider">邮箱服务商</label><ASelect id="binding-provider" v-model:value="provider" :disabled="busy" :options="[{ value: 'qq', label: 'QQ / Foxmail' }, { value: '163', label: '163 邮箱' }, { value: 'gmail', label: 'Gmail' }]"/></div>
      <p v-if="editing" class="muted">可修改邮箱地址或更新授权码。验证成功后才替换原绑定，失败或取消时原绑定保留。</p>
      <label>外部邮箱地址<input ref="emailInput" v-model="email" type="email" required maxlength="254" autocomplete="username" :disabled="busy" placeholder="例如：你的QQ号@qq.com"/></label>
      <label>授权码 / 应用专用密码<AInput v-model:value="secret" type="password" required :maxlength="500" autocomplete="off" :disabled="busy"/></label>
      <p class="muted">请先在官方邮箱开启 SMTP 和 IMAP。Gmail 需要允许使用的应用专用密码及可连接 Google 的网络。请勿在聊天中发送授权码。</p>
      <div class="binding-actions"><AButton type="primary" html-type="submit" class="button primary" :disabled="busy">{{ busy ? '正在验证连接…' : editing ? '验证并保存修改' : '验证并绑定' }}</AButton><AButton type="default" v-if="editing || adding" html-type="button" class="button secondary" :disabled="busy" @click="cancelEdit">{{ editing ? '取消修改' : '取消添加' }}</AButton></div>
    </form>
    <p class="muted">每个账户最多绑定20个邮箱；每个邮箱独立同步，每批最多200封，远程保持未读。导入邮件汇总到本站收件箱。切换不改变已提交邮件的发件人。SMTP 接受后仍可能被退信或进入垃圾箱，请结合退信确认结果。</p>
  </section>
  <section class="settings-section"><h2>最近发送记录</h2><p class="muted">结果待确认的邮件请到官方邮箱核实，系统不会自动重发。</p><AButton type="default" html-type="submit" class="button secondary" :disabled="busy" @click="run(load)">刷新发送状态</AButton>
    <p v-if="!jobs.length" class="muted">暂无发送记录</p><article v-for="j in jobs" :key="j.id" class="delivery-row"><b>{{ j.subject }}</b><span>{{ states[j.status] || j.status }} · 尝试 {{ j.attempts }} 次</span><small>发件人：{{ j.sender }}</small><small>收件人：{{ j.recipients }}</small><p>{{ j.result }}</p></article>
  </section>
</template>
<style scoped>
select { width: 100%; padding: 10px; border: 1px solid #d8d8d2; border-radius: 6px; background: white; color: inherit; font: inherit }
.external-settings form { display: grid; gap: 16px; width: 100% }
.binding-card { width: 100%; padding: 18px 0; border-bottom: 1px solid #e4e4df; overflow-wrap: anywhere }
.binding-heading { display: flex; flex-wrap: wrap; align-items: center; gap: 12px }
.binding-card .binding-actions { margin-top: 12px }
.external-settings label { display: grid; gap: 8px }
.external-settings form button { justify-self: start }
.binding-actions { display: flex; flex-wrap: wrap; gap: 12px }
.delivery-row { padding: 18px 0; border-bottom: 1px solid #e4e4df; overflow-wrap: anywhere }
.delivery-row span,.delivery-row small { display: block; margin-top: 7px }
.delivery-row p { margin-bottom: 0 }
</style>
