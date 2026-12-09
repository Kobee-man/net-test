<script setup lang="ts">
import { Button as AButton, Empty as AEmpty, Input as AInput, Skeleton as ASkeleton } from 'ant-design-vue'
import { computed, defineAsyncComponent, onMounted, onBeforeUnmount, ref } from 'vue'
import AuthView from './AuthView.vue'
import ComposeModal from './ComposeModal.vue'
import ExternalSettings from './ExternalSettings.vue'
import Icon from './Icon.vue'
import UserAvatar from './UserAvatar.vue'
import MailBody from './MailBody.vue'
import AiInsight from './AiInsight.vue'
import AiSettings from './AiSettings.vue'
import AttachmentPreview from './AttachmentPreview.vue'
import { api, download, previewable, size, type User, type Mail, type Draft, type Compose, type Contact, type Page, type FileItem } from './api'

const SuperAdminSpace = defineAsyncComponent(() => import('./SuperAdminSpace.vue'))
const user = ref<User | null>(null), initializing = ref(true), folder = ref('INBOX'), mode = ref('mail')
const page = ref<Page>({ items: [], total: 0, pages: 0, page: 0 }), counts = ref<Record<string, number>>({})
const selected = ref<Mail | null>(null), draftItems = ref<Draft[]>([]), contacts = ref<Contact[]>([]), adminUsers = ref<User[]>([])
const search = ref(''), senderFilter = ref(''), after = ref(''), before = ref(''), filtersOpen = ref(false), loading = ref(false)
const previewFile = ref<FileItem | null>(null)
const error = ref(''), toast = ref(''), composing = ref<Compose | null>(null), loggingOut = ref(false)
const contactForm = ref({ id: 0, name: '', email: '' }), profileName = ref(''), currentPassword = ref(''), newPassword = ref('')
const adminForm = ref({ email: '', displayName: '', password: '' })
const nav = [
  { key: 'INBOX', label: '收件箱', icon: 'inbox' }, { key: 'STARRED', label: '星标邮件', icon: 'star' },
  { key: 'SENT', label: '已发送', icon: 'sent' }, { key: 'DRAFTS', label: '草稿箱', icon: 'draft' }, { key: 'TRASH', label: '回收箱', icon: 'trash' },
]
const title = computed(() => mode.value === 'super-admin' ? '超管空间' : mode.value === 'account' ? '个人账户空间' : mode.value === 'contacts' ? '通讯录' : mode.value === 'settings' ? '账户设置' : mode.value === 'admin' ? '账户管理' : nav.find(n => n.key === folder.value)?.label || '邮件')
const dateLabel = new Intl.DateTimeFormat('zh-CN', { month: 'long', day: 'numeric', weekday: 'long' }).format(new Date())
let toastTimer: ReturnType<typeof setTimeout>, refreshTicket = 0
let inboxTimer: ReturnType<typeof setInterval>, polling = false
const autoRefreshError = ref('')
function mailboxContext() {
  return JSON.stringify([user.value?.id, sessionStorage.getItem('mail-token'), mode.value, folder.value, page.value.page, search.value, senderFilter.value, after.value, before.value])
}
async function pollInbox() {
  if (!user.value || document.hidden || loading.value || polling || composing.value || previewFile.value || mode.value !== 'mail' || folder.value === 'DRAFTS') return
  const context = mailboxContext(), ticket = refreshTicket
  polling = true
  try {
    const params = new URLSearchParams({ folder: folder.value, q: search.value, sender: senderFilter.value, after: after.value, before: before.value, page: String(page.value.page) })
    const [nextCounts, nextPage] = await Promise.all([api<Record<string, number>>('/mail/counts'), api<Page>('/mail?' + params)])
    if (ticket !== refreshTicket || context !== mailboxContext() || composing.value) return
    counts.value = nextCounts; page.value = nextPage; autoRefreshError.value = ''
  } catch {
    if (ticket === refreshTicket && context === mailboxContext()) autoRefreshError.value = '自动刷新暂未成功，将继续重试'
  } finally { polling = false }
}
function notice(message: string) { toast.value = message; clearTimeout(toastTimer); toastTimer = setTimeout(() => toast.value = '', 4000) }
async function run(action: () => Promise<unknown>) { error.value = ''; try { await action() } catch (e) { error.value = (e as Error).message } }
function date(value: string, full = false) { return new Intl.DateTimeFormat('zh-CN', full ? { dateStyle: 'long', timeStyle: 'short' } : { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' }).format(new Date(value)) }
async function refresh(pageNumber = page.value.page) {
  if (!user.value) return
  const ticket = ++refreshTicket; loading.value = true
  try {
    counts.value = await api('/mail/counts')
    if (mode.value === 'contacts') contacts.value = await api('/contacts')
    else if (mode.value === 'admin') adminUsers.value = await api('/admin/accounts')
    else if (mode.value === 'mail' && folder.value === 'DRAFTS') draftItems.value = await api('/drafts')
    else if (mode.value === 'mail') {
      const params = new URLSearchParams({ folder: folder.value, q: search.value, sender: senderFilter.value, after: after.value, before: before.value, page: String(pageNumber) })
      const result = await api<Page>('/mail?' + params)
      if (ticket === refreshTicket) page.value = result
    }
  } finally { if (ticket === refreshTicket) loading.value = false }
}
async function authenticated(value: User) { user.value = value; profileName.value = value.displayName; await run(() => refresh(0)) }
function sessionExpired() { ++refreshTicket; mode.value = 'mail'; folder.value = 'INBOX'; sessionStorage.removeItem('mail-token'); user.value = null; selected.value = null; composing.value = null; previewFile.value = null; autoRefreshError.value = '' }
async function logout() {
  if (loggingOut.value) return
  loggingOut.value = true
  try { await run(async () => { await api('/auth/logout', 'POST'); sessionExpired() }) }
  finally { loggingOut.value = false }
}
async function navigate(key: string, nextMode = 'mail') {
  mode.value = nextMode; folder.value = key; selected.value = null; search.value = ''; senderFilter.value = ''; after.value = ''; before.value = ''
  await run(() => refresh(0))
}
async function openMail(item: Mail) {
  await run(async () => { selected.value = await api<Mail>('/mail/' + item.id); item.read = true; counts.value = await api('/mail/counts') })
}
async function patch(item: Mail, fields: object) {
  await run(async () => { await api('/mail/' + item.id, 'PATCH', fields); Object.assign(item, fields); await refresh() })
}
async function trash(item: Mail) {
  await run(async () => { await api('/mail/' + item.id, 'PATCH', { action: item.folder === 'TRASH' ? 'restore' : 'trash' }); selected.value = null; await refresh(); notice(item.folder === 'TRASH' ? '邮件已恢复' : '邮件已移入回收箱') })
}
function compose(address = '') { composing.value = { recipients: address, subject: '', body: '', attachments: [] } }
function editDraft(d: Draft) { composing.value = { draftId: d.id, recipients: d.recipients, subject: d.subject, body: d.body, attachments: d.attachments } }
async function reply(forward = false) {
  if (!selected.value) return
  const m = selected.value
  const next: Compose = { recipients: forward ? '' : m.sender, subject: ((forward ? '转发：' : '回复：') + m.subject).slice(0, 300),
    body: `\n\n──────── 原邮件 ────────\n发件人：${m.sender}\n时间：${date(m.receivedAt, true)}\n主题：${m.subject}\n\n${m.body || ''}`,
    attachments: [], inReplyTo: forward ? undefined : m.rfcMessageId }
  // Each forward stages new private copies; never silently send an incomplete set.
  if (forward && m.attachments?.length) {
    try {
      for (const file of m.attachments) {
        const response = await fetch('/api/attachments/' + file.id, { headers: { Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') } })
        if (!response.ok) throw new Error('转发附件读取失败，请稍后重试')
        const data = new FormData(); data.append('file', await response.blob(), file.filename)
        next.attachments.push(await api<FileItem>('/attachments', 'POST', data))
      }
    } catch (e) {
      await Promise.allSettled(next.attachments.map(file => api('/attachments/' + file.id, 'DELETE')))
      error.value = (e as Error).message; return
    }
  }
  composing.value = next
}
async function sent(result: string) { notice(result); await run(() => refresh(0)) }
async function deleteDraft(d: Draft) { await run(async () => { await api('/drafts/' + d.id, 'DELETE'); await refresh(); notice('草稿已删除') }) }
async function saveContact() {
  await run(async () => {
    const c = contactForm.value; await api('/contacts' + (c.id ? '/' + c.id : ''), c.id ? 'PATCH' : 'POST', { name: c.name, email: c.email })
    contactForm.value = { id: 0, name: '', email: '' }; await refresh(); notice('联系人已保存')
  })
}
async function deleteContact(c: Contact) { await run(async () => { await api('/contacts/' + c.id, 'DELETE'); await refresh(); notice('联系人已删除') }) }
async function saveProfile() { await run(async () => { user.value = await api('/me', 'PATCH', { displayName: profileName.value }); notice('姓名已更新') }) }
async function changePassword() {
  await run(async () => { await api('/me/password', 'POST', { currentPassword: currentPassword.value, newPassword: newPassword.value }); currentPassword.value = ''; newPassword.value = ''; sessionExpired(); notice('密码已更新，请重新登录') })
}
async function closeAccount() {
  if (!currentPassword.value) { error.value = '请先填写当前密码以确认身份'; return }
  if (!window.confirm('停用后将退出登录，历史邮件会保留。确认停用这个邮箱？')) return
  await run(async () => { await api('/me/close', 'POST', { password: currentPassword.value }); sessionExpired(); notice('邮箱已停用') })
}
async function createAccount() { await run(async () => { await api('/admin/accounts', 'POST', adminForm.value); adminForm.value = { email: '', displayName: '', password: '' }; await refresh(); notice('账户已创建') }) }
async function disableAccount(a: User) {
  if (!window.confirm('确认停用 ' + a.email + '？')) return
  await run(async () => { await api('/admin/accounts/' + a.id, 'DELETE'); await refresh(); notice('账户已停用') })
}
async function renameAccount(a: User) {
  const name = window.prompt('修改显示姓名', a.displayName); if (!name) return
  await run(async () => { await api('/admin/accounts/' + a.id, 'PATCH', { displayName: name }); await refresh() })
}
onMounted(async () => {
  window.addEventListener('mail-session-expired', sessionExpired)
  document.addEventListener('visibilitychange', pollInbox)
  inboxTimer = setInterval(() => void pollInbox(), 15000)
  try { if (sessionStorage.getItem('mail-token')) await authenticated(await api<User>('/me')) } catch { sessionExpired() } finally { initializing.value = false }
})
onBeforeUnmount(() => { window.removeEventListener('mail-session-expired', sessionExpired); document.removeEventListener('visibilitychange', pollInbox); clearInterval(inboxTimer); clearTimeout(toastTimer) })
</script>

<template>
  <div v-if="initializing" class="initial-loading">正在打开邮箱…</div>
  <AuthView v-else-if="!user" @authenticated="authenticated"/>
  <main v-else :inert="!!previewFile" class="workspace" :class="{ 'has-selection': !!selected }">
    <aside class="sidebar">
      <a class="brand" href="#" @click.prevent="navigate('INBOX')"><span class="brand-mark"><Icon name="mail" :size="23"/></span><b>简信</b><small>校园邮箱</small></a>
      <AButton type="primary" html-type="submit" class="button primary compose-primary" @click="compose()"><Icon name="plus" :size="18"/>写邮件</AButton>
      <div class="nav-caption">我的邮箱</div>
      <nav aria-label="邮箱文件夹"><button v-for="item in nav" :key="item.key" :class="{ active: mode === 'mail' && folder === item.key }" @click="navigate(item.key)"><Icon :name="item.icon"/><span>{{ item.label }}</span><small v-if="counts[item.key]">{{ counts[item.key] }}</small></button></nav>
      <div class="nav-separator"></div>
      <nav aria-label="更多功能"><button v-if="user.role === 'SUPER_ADMIN'" :class="{ active: mode === 'super-admin' }" @click="navigate('', 'super-admin')"><Icon name="settings"/><span>超管空间</span></button><button :class="{ active: mode === 'contacts' }" @click="navigate('', 'contacts')"><Icon name="contacts"/><span>通讯录</span></button><button :class="{ active: mode === 'settings' }" @click="navigate('', 'settings')"><Icon name="settings"/><span>账户设置</span></button><button v-if="user.role === 'ADMIN'" :class="{ active: mode === 'admin' }" @click="navigate('', 'admin')"><Icon name="contacts"/><span>账户管理</span></button></nav>
      <div class="sidebar-bottom"><div class="quiet-note"><span class="status-dot"></span>写给校园里的彼此<p>小小邮箱，装下认真的交流。</p></div><div class="account-row"><button class="account-space-entry" aria-label="进入个人账户空间" :aria-current="mode === 'account' ? 'page' : undefined" @click="navigate('', 'account')"><UserAvatar :identity="user.email" :name="user.displayName" :size="36"/><span class="account-entry-text"><b>{{ user.displayName }}</b><small>{{ user.email }}</small></span></button></div></div>
    </aside>
    <section class="main-area">
      <header class="topbar"><div class="breadcrumb">我的工作台 <span>/</span> <b>{{ title }}</b></div><span class="topbar-date">{{ dateLabel }}</span><button class="mobile-account-button" aria-label="进入个人账户空间" :aria-current="mode === 'account' ? 'page' : undefined" @click="navigate('', 'account')"><UserAvatar :identity="user.email" :name="user.displayName" :size="26"/><span>账户</span></button></header>
      <div v-if="error" class="error-banner" role="alert">{{ error }}<AButton type="text" html-type="submit" class="icon-button" aria-label="关闭错误提示" @click="error = ''"><Icon name="close" :size="14"/></AButton></div>
      <p v-if="autoRefreshError && mode === 'mail'" class="error-banner" role="status">{{ autoRefreshError }}</p>
      <section v-if="mode === 'mail'" class="mail-area">
        <div class="mail-list-pane">
          <div class="list-heading"><div><h1>{{ title }}<small>{{ folder === 'DRAFTS' ? draftItems.length : page.total }}</small></h1></div><AButton type="text" html-type="submit" class="icon-button" aria-label="刷新邮件" :disabled="loading" @click="run(() => refresh())"><Icon name="refresh"/></AButton></div>
          <p class="list-subtitle">{{ folder === 'INBOX' ? `今天，有 ${counts.unread || 0} 封未读来信。` : folder === 'DRAFTS' ? '还没写完的话，留在这里继续。' : folder === 'TRASH' ? '暂时收起的邮件，也可以再找回来。' : folder === 'SENT' ? '每一次认真写下，都已送往彼端。' : '值得留住的交流，放在一起。' }}</p>
          <p v-if="folder !== 'DRAFTS'" class="list-subtitle sync-note">列表每15秒自动刷新 · 外部来信按邮箱同步计划导入</p>
          <form v-if="folder !== 'DRAFTS'" class="search-form" @submit.prevent="run(() => refresh(0))"><Icon name="search" :size="17"/><AInput v-model:value="search" aria-label="搜索邮件" placeholder="搜索主题、正文或发件人" :maxlength="100"/><button class="search-go" aria-label="执行搜索">搜索</button></form>
          <div class="list-filterbar"><span>{{ loading ? '正在读取…' : '全部邮件' }}</span><AButton type="text" html-type="submit" v-if="folder !== 'DRAFTS'" class="text-button" :aria-expanded="filtersOpen" @click="filtersOpen = !filtersOpen">{{ filtersOpen ? '收起筛选' : '筛选' }}</AButton></div>
          <form v-if="filtersOpen && folder !== 'DRAFTS'" class="advanced-filters" @submit.prevent="run(() => refresh(0))"><label>发件地址<AInput v-model:value="senderFilter" placeholder="完整邮箱地址"/></label><div><label>起始日期<input v-model="after" type="date"/></label><label>截止日期（不含）<input v-model="before" type="date"/></label></div><AButton type="default" html-type="submit" class="button secondary">应用筛选</AButton></form>
          <div v-if="folder === 'DRAFTS'" class="mail-items"><article v-for="d in draftItems" :key="d.id" class="mail-item draft-item"><button class="mail-open" @click="editDraft(d)"><div class="item-top"><b class="draft-label">草稿</b><time>{{ date(d.updatedAt) }}</time></div><h3>{{ d.subject || '（无主题）' }}</h3><p>{{ d.body || '点击继续编辑' }}</p><small>{{ d.recipients || '尚未填写收件人' }}</small></button><button class="item-star" aria-label="删除草稿" @click="deleteDraft(d)"><Icon name="trash" :size="15"/></button></article><AEmpty v-if="!draftItems.length" class="list-empty" :image="AEmpty.PRESENTED_IMAGE_SIMPLE"><template #description>还没有草稿<br><small>未完成的邮件可以保存在这里</small></template></AEmpty></div>
          <div v-else class="mail-items" :aria-busy="loading"><div v-if="loading && !page.items.length" class="mail-loading" aria-hidden="true"><ASkeleton v-for="row in 3" :key="row" active :paragraph="{ rows: 2 }"/></div><article v-for="m in page.items" :key="m.id" class="mail-item" :class="{ selected: selected?.id === m.id, unread: !m.read }"><button class="mail-open" @click="openMail(m)"><div class="item-top"><span><i v-if="!m.read" class="unread-dot"></i><b>{{ (folder === 'SENT' ? m.recipients : m.sender).replace('@campus.test', '') }}</b><em v-if="m.riskLevel && m.riskLevel !== 'SAFE'" class="risk-flag" :class="m.riskLevel.toLowerCase()">{{ m.riskLevel === 'PHISHING' ? '钓鱼' : '可疑' }}</em></span><time>{{ date(m.receivedAt) }}</time></div><h3>{{ m.subject }}</h3><p>{{ m.preview }}</p></button><button class="item-star" :class="{ starred: m.starred }" :aria-label="m.starred ? '取消星标 ' + m.subject : '标记星标 ' + m.subject" @click="patch(m, { starred: !m.starred })"><Icon name="star" :size="15"/></button></article><AEmpty v-if="!page.items.length && !loading" class="list-empty" :image="AEmpty.PRESENTED_IMAGE_SIMPLE"><template #description>{{ search || senderFilter || after || before ? '没有找到匹配的邮件' : '这里还没有邮件' }}<br><small>{{ search ? '试试其他关键字' : '一封新的交流，从写邮件开始' }}</small></template></AEmpty></div>
          <footer v-if="folder !== 'DRAFTS'" class="pagination"><span>共 {{ page.total }} 封</span><div><AButton type="text" html-type="submit" class="icon-button" aria-label="上一页" :disabled="page.page === 0 || loading" @click="run(() => refresh(page.page - 1))">‹</AButton><small>{{ page.total ? page.page + 1 : 0 }} / {{ page.pages }}</small><AButton type="text" html-type="submit" class="icon-button" aria-label="下一页" :disabled="page.page + 1 >= page.pages || loading" @click="run(() => refresh(page.page + 1))">›</AButton></div></footer>
        </div>
        <section class="reader-pane">
          <template v-if="selected"><div class="reader-toolbar"><div><AButton type="text" html-type="submit" class="icon-button reader-back" aria-label="返回邮件列表" @click="selected = null"><Icon name="back"/></AButton><AButton type="text" html-type="submit" class="icon-button" aria-label="回复邮件" title="回复邮件" @click="reply()"><Icon name="reply"/></AButton><AButton type="text" html-type="submit" class="icon-button" aria-label="转发邮件" title="转发邮件" @click="reply(true)"><Icon name="forward"/></AButton><span class="toolbar-divider"></span><AButton type="text" html-type="submit" class="icon-button" :class="{ starred: selected.starred }" :aria-label="selected.starred ? '取消当前邮件星标' : '标记当前邮件星标'" @click="patch(selected, { starred: !selected.starred })"><Icon name="star"/></AButton><AButton type="text" html-type="submit" class="icon-button" :aria-label="selected.folder === 'TRASH' ? '恢复邮件' : '删除邮件'" @click="trash(selected)"><Icon :name="selected.folder === 'TRASH' ? 'refresh' : 'trash'"/></AButton></div><AButton type="text" html-type="submit" class="text-button" @click="patch(selected, { read: false }); selected = null">标为未读</AButton></div>
            <article class="message-detail"><div class="message-category"><span class="tag">{{ selected.folder === 'SENT' ? '已发送' : '校园来信' }}</span><span v-if="selected.starred" class="starred-label">已收藏</span></div><h2>{{ selected.subject }}</h2><div class="message-sender"><UserAvatar :identity="selected.sender" :size="42"/><div><b>{{ selected.sender.split('@')[0] }}</b><small>{{ selected.sender }}</small><small class="recipient-meta">发送至 {{ selected.recipients }}</small></div><time>{{ date(selected.receivedAt, true) }}</time></div><MailBody class="message-body" :body="selected.body || ''"/><AiInsight :key="selected.id" :mail-id="selected.id" @configure="navigate('', 'settings')"/><div v-if="selected.attachments?.length" class="message-attachments"><h4><Icon name="attach" :size="16"/>附件 · {{ selected.attachments.length }}</h4><div v-for="file in selected.attachments" :key="file.id" class="attachment-row"><button class="attachment-download" @click="run(() => download(file))"><span class="file-extension">{{ file.filename.split('.').pop()?.slice(0, 4).toUpperCase() }}</span><span><b>{{ file.filename }}</b><small>{{ size(file.size) }} · 点击下载</small></span><Icon name="attach" :size="16"/></button><AButton type="text" html-type="submit" v-if="previewable(file)" class="text-button attachment-preview-button" :aria-label="'预览附件 ' + file.filename" @click="previewFile = file">预览</AButton></div></div><div class="message-bottom-actions"><AButton type="default" html-type="submit" class="button secondary" @click="reply()"><Icon name="reply" :size="16"/>回复</AButton><AButton type="text" html-type="submit" class="button ghost" @click="reply(true)"><Icon name="forward" :size="16"/>转发</AButton></div></article>
          </template>
          <div v-else class="reader-empty"><div class="empty-illustration"><Icon name="mail" :size="52"/><span></span></div><h2>{{ folder === 'DRAFTS' ? '那些还没说完的话' : '每一封来信，都值得认真读' }}</h2><p>{{ folder === 'DRAFTS' ? '选择一封草稿，把想法继续写下去。' : '从左侧选择邮件，开始这次交流。' }}</p><AButton type="default" html-type="submit" class="button secondary" @click="compose()"><Icon name="plus" :size="16"/>写一封新邮件</AButton><div class="empty-bottom">简信 / 校园里，慢一点的交流</div></div>
        </section>
      </section>
      <SuperAdminSpace v-else-if="mode === 'super-admin' && user.role === 'SUPER_ADMIN'"/>
      <section v-else-if="mode === 'account'" class="utility-page account-space" aria-label="个人账户空间">
        <h1>个人账户空间</h1><p class="muted">管理你的资料、邮箱与登录状态。</p>
        <div class="account-space-identity"><UserAvatar :identity="user.email" :name="user.displayName" :size="80"/><div><h2>{{ user.displayName }}</h2><p>{{ user.email }}</p><span class="tag">{{ user.role === 'SUPER_ADMIN' ? '超级管理员' : user.role === 'ADMIN' ? '管理员' : '普通用户' }}</span></div></div>
        <nav class="account-space-links" aria-label="个人账户功能">
          <button v-if="user.role === 'SUPER_ADMIN'" @click="navigate('', 'super-admin')"><Icon name="settings"/><span><b>超管空间</b><small>监控用户、邮件与用量，执行管理操作</small></span><Icon name="forward" :size="16"/></button>
          <button aria-label="账户设置" @click="navigate('', 'settings')"><Icon name="settings"/><span><b>账户设置</b><small>修改资料、密码，管理绑定邮箱</small></span><Icon name="forward" :size="16"/></button>
          <button aria-label="通讯录" @click="navigate('', 'contacts')"><Icon name="contacts"/><span><b>通讯录</b><small>查看与管理常用联系人</small></span><Icon name="forward" :size="16"/></button>
          <button v-if="user.role === 'ADMIN'" @click="navigate('', 'admin')"><Icon name="contacts"/><span><b>账户管理</b><small>管理系统用户与账户状态</small></span><Icon name="forward" :size="16"/></button>
        </nav>
        <section class="account-session"><h2>登录状态</h2><p class="muted">退出后需要重新验证并登录，邮件和草稿会保留。</p><AButton type="default" html-type="submit" class="button secondary" :disabled="loggingOut" @click="logout"><Icon name="logout" :size="16"/>{{ loggingOut ? '正在退出…' : '退出登录' }}</AButton></section>
      </section>
      <section v-else-if="mode === 'contacts'" class="utility-page"><h1>通讯录<span>{{ contacts.length }} 位联系人</span></h1><p class="muted">常联系的人，写信时更快找到。</p><form class="contact-form" @submit.prevent="saveContact"><label>姓名<AInput v-model:value="contactForm.name" required :maxlength="80" placeholder="联系人姓名"/></label><label>邮箱地址<AInput v-model:value="contactForm.email" type="email" required :maxlength="254" placeholder="name@campus.test"/></label><AButton type="primary" html-type="submit" class="button primary">{{ contactForm.id ? '保存修改' : '添加联系人' }}</AButton><AButton type="text" v-if="contactForm.id" html-type="button" class="text-button" @click="contactForm = { id: 0, name: '', email: '' }">取消</AButton></form><div class="contact-grid"><article v-for="c in contacts" :key="c.id" class="contact-card"><UserAvatar :identity="c.email" :name="c.name" :size="40"/><div><b>{{ c.name }}</b><small>{{ c.email }}</small></div><div class="contact-actions"><AButton type="text" html-type="submit" class="text-button" @click="compose(c.email)">写邮件</AButton><AButton type="text" html-type="submit" class="text-button" @click="contactForm = { ...c }">编辑</AButton><AButton type="text" html-type="submit" class="icon-button" :aria-label="'删除联系人 ' + c.name" @click="deleteContact(c)"><Icon name="trash" :size="15"/></AButton></div></article></div><p v-if="!contacts.length" class="section-empty">通讯录还是空的，添加第一位联系人吧。</p></section>
      <section v-else-if="mode === 'settings'" class="utility-page settings-page"><h1>账户设置</h1><p class="muted">管理个人资料、AI 密钥与邮箱访问权限。</p><AiSettings/><ExternalSettings/><form class="settings-section" @submit.prevent="saveProfile"><h2>个人资料</h2><div class="profile-identity"><UserAvatar :identity="user.email" :name="user.displayName" :size="64"/><div><b>{{ user.displayName }}</b><p>你的校园邮箱身份</p></div></div><label>校园账号邮箱<AInput :value="user.email" readonly aria-describedby="campus-address-help"/></label><p id="campus-address-help" class="muted">这是注册时创建的本地账号地址，不能改成 QQ 邮箱。绑定或更换 QQ 邮箱请使用上方“绑定外部邮箱”。</p><label>显示姓名<AInput v-model:value="profileName" required :maxlength="80"/></label><AButton type="primary" html-type="submit" class="button primary">保存资料</AButton></form><form class="settings-section" @submit.prevent="changePassword"><h2>修改密码</h2><p class="muted">修改后，所有已登录的会话都会退出。</p><label>当前密码<AInput v-model:value="currentPassword" type="password" autocomplete="current-password" required/></label><label>新密码<AInput v-model:value="newPassword" type="password" minlength="8" autocomplete="new-password" required/></label><AButton type="default" html-type="submit" class="button secondary">更新密码</AButton></form><section class="settings-section danger-section"><h2>停用邮箱</h2><p>停用后将退出登录，历史邮件会保留。请先在上方填写当前密码。</p><AButton type="default" html-type="submit" danger class="button danger" @click="closeAccount">停用我的邮箱</AButton></section></section>
      <section v-else-if="mode === 'admin'" class="utility-page"><h1>账户管理</h1><p class="muted">创建、修改与停用校园邮箱账户。</p><form class="contact-form admin-create" @submit.prevent="createAccount"><label>邮箱<AInput v-model:value="adminForm.email" required/></label><label>姓名<AInput v-model:value="adminForm.displayName" required :maxlength="80"/></label><label>初始密码<AInput v-model:value="adminForm.password" type="password" required minlength="8"/></label><AButton type="primary" html-type="submit" class="button primary">创建账户</AButton></form><div class="admin-table-wrap"><table><thead><tr><th>姓名</th><th>邮箱</th><th>权限</th><th>状态</th><th>操作</th></tr></thead><tbody><tr v-for="a in adminUsers" :key="a.id"><td>{{ a.displayName }}</td><td>{{ a.email }}</td><td>{{ a.role }}</td><td><span class="tag" :class="{ inactive: !a.active || a.banned }">{{ a.banned ? '已封禁' : a.active ? '正常' : '已停用' }}</span></td><td><AButton type="text" html-type="submit" class="text-button" @click="renameAccount(a)">修改</AButton><AButton type="text" html-type="submit" class="text-button danger-text" :disabled="!a.active || a.id === user.id" @click="disableAccount(a)">停用</AButton></td></tr></tbody></table></div></section>
    </section>
  </main>
  <ComposeModal v-if="composing && user" :initial="composing" :sender="user.email" @close="composing = null" @saved="run(() => refresh())" @sent="sent" @notice="notice"/>
  <AttachmentPreview v-if="previewFile" :file="previewFile" @close="previewFile = null"/>
  <Transition name="toast"><div v-if="toast" class="toast-message" role="status"><Icon name="check" :size="16"/>{{ toast }}</div></Transition>
</template>

<style scoped>
.account-space-entry { display: flex; align-items: center; gap: 9px; width: 100%; min-width: 0; text-align: left; padding: 5px 0; border-radius: 6px }
.account-space-entry:hover { background: #ecefe5 }
.account-entry-text { min-width: 0; flex: 1 }
.account-space-identity { display: flex; align-items: center; gap: 22px; margin: 32px 0; padding-bottom: 30px; border-bottom: 1px solid var(--line) }
.account-space-identity > div { min-width: 0 }
.account-space-identity h2 { font-size: 22px; overflow-wrap: anywhere }
.account-space-identity p { margin: 9px 0 14px; color: var(--muted); font-size: 13px; overflow-wrap: anywhere }
.account-space-links { max-width: 640px; gap: 0 }
.account-space-links button { border-radius: 0; padding: 20px 0; border-bottom: 1px solid var(--line); color: #43583b }
.account-space-links button:hover { background: #f7f8f3 }
.account-space-links b { display: block; font-size: 14px; font-weight: 500 }
.account-space-links small { display: block; font: inherit; font-size: 12px; font-weight: 400; color: var(--muted); margin-top: 8px; line-height: 1.6 }
.account-session { margin-top: 38px; max-width: 640px }
.account-session h2 { font-size: 16px; margin-bottom: 12px }
.account-session .button { margin-top: 18px }
@media(max-width:560px) { .account-space-identity { gap: 16px; margin: 25px 0 } .account-space-identity h2 { font-size: 20px } }

.mobile-account-button { align-items: center; gap: 7px }
.profile-identity { display: flex; align-items: center; gap: 16px; padding: 4px 0 10px }
.profile-identity b { font-size: 15px; font-weight: 500 }
.profile-identity p { color: var(--muted); font-size: 11px; margin-top: 8px }
.attachment-row { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; margin-bottom: 10px }
.attachment-row .attachment-download { margin-bottom: 0; min-width: 0; width: min(100%, 420px); flex: 1 }
.attachment-preview-button { flex-shrink: 0 }
.risk-flag { margin-left: 6px; padding: 1px 6px; border-radius: 999px; font-size: 9px; font-style: normal; font-weight: 600; letter-spacing: .3px; color: #9c3b2c; background: #f7e5e0; vertical-align: 1px }
.risk-flag.suspicious { color: #8a6318; background: #f6eedb }
</style>
