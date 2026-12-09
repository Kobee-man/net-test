<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, nextTick, ref } from 'vue'
import { api, size } from './api'

interface Metric { label: string; total: number }
interface Trend { date: string; users: number; messages: number; submissions: number }
interface Overview { totals: Record<string, number>; trend: Trend[]; folders: Metric[]; deliveryStatuses: Metric[]; topStorage: Metric[]; updatedAt: string }
interface UserRow { id: number; email: string; display_name: string; role: string; active: boolean; banned: boolean; ban_reason?: string; mail_count: number; attachment_bytes: number; binding_count: number }
interface BindingDetail { id: number; email: string; provider: string; active: boolean; smtp_host: string; smtp_port: number; smtp_implicit_tls: boolean; imap_host: string; imap_port: number; auto_sync_enabled: boolean; last_sync_at: string | null; last_sync_attempt_at: string | null; next_sync_at: string | null; sync_failures: number; sync_result: string | null }
interface UserDetail { account: UserRow & { created_at: string | null }; bindings: BindingDetail[]; usage: { mailboxCopies: number; drafts: number; attachments: number; attachmentBytes: number; bindings: number }; folders: Metric[]; deliveryStatuses: Metric[] }
interface MailRow { id: number; account_id: number; owner_email: string; sender: string; subject: string; folder: string; created_at: string }
interface AuditRow { id: number; actor_email: string; action: string; target: string; reason: string; change_summary: string; created_at: string }
interface Result<T> { items: T[]; total: number; page: number; pages: number }
type Tab = 'users' | 'mails' | 'audit'
const overview = ref<Overview | null>(null), days = ref(7), loading = ref(false), error = ref(''), message = ref('')
const tab = ref<Tab>('users'), query = ref(''), folder = ref(''), owner = ref('')
const users = ref<UserRow[]>([]), mails = ref<MailRow[]>([]), audits = ref<AuditRow[]>([])
const page = ref(0), pages = ref(0), total = ref(0), busy = ref(false), listLoading = ref(false)
const action = ref<{ kind: 'ban' | 'restore'; id: number; title: string; banned?: boolean } | null>(null)
const tableScroll = ref<HTMLDivElement | null>(null)
const dialog = ref<HTMLDialogElement | null>(null), reason = ref(''), actionError = ref('')
const detailsDialog = ref<HTMLDialogElement | null>(null), details = ref<UserDetail | null>(null)
const detailsId = ref<number | null>(null), detailsLoading = ref(false), detailsError = ref('')
let detailsTicket = 0
let ticket = 0, timer: ReturnType<typeof setInterval>
const stats = computed(() => {
  const t = overview.value?.totals || {}
  return [
    { label: '系统用户', value: t.users || 0, note: `${t.enabledUsers || 0} 个可用 · ${t.bannedUsers || 0} 个封禁` },
    { label: '独立邮件', value: t.messages || 0, note: `${t.mailboxCopies || 0} 份用户邮件副本` },
    { label: '附件用量', value: size(t.attachmentBytes || 0), note: `${t.attachments || 0} 个附件 · 登记文件大小` },
    { label: '可恢复邮件', value: t.trash || 0, note: `${t.bindings || 0} 个外部邮箱绑定 · ${t.drafts || 0} 封草稿` },
  ]
})
const series = [{ key: 'messages' as const, label: '新增邮件', color: '#4f7045' }, { key: 'submissions' as const, label: '提交任务', color: '#b07b39' }, { key: 'users' as const, label: '新增用户', color: '#657eaa' }]
const maxTrend = computed(() => Math.max(1, ...(overview.value?.trend.flatMap(t => [t.messages, t.users, t.submissions]) || [])))
function points(key: 'messages' | 'submissions' | 'users') {
  const rows = overview.value?.trend || []
  return rows.map((t, i) => `${40 + i * 720 / Math.max(1, rows.length - 1)},${170 - t[key] * 140 / maxTrend.value}`).join(' ')
}
function width(item: Metric, items: Metric[]) { return `${Math.max(item.total ? 1 : 0, item.total / Math.max(1, ...items.map(i => i.total)) * 100)}%` }
function label(key: string) { return ({ INBOX: '收件箱', SENT: '已发送', TRASH: '回收箱', QUEUED: '等待提交', SENDING: '提交中', ACCEPTED: 'SMTP已接受', DELIVERED: '本站已送达', FAILED: '失败', UNKNOWN: '结果待确认', BAN: '封禁用户', UNBAN: '解封用户', RESTORE: '恢复邮件' } as Record<string, string>)[key] || key }
function date(value?: string | null) { return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—' }
function provider(value: string) { return ({ QQ: 'QQ 邮箱', '163': '网易 163 邮箱', NETEASE: '网易邮箱', GMAIL: 'Gmail', CUSTOM: '自定义邮箱' } as Record<string, string>)[value?.toUpperCase()] || value || '外部邮箱' }
async function openDetails(id: number) {
  const current = ++detailsTicket
  detailsId.value = id; details.value = null; detailsError.value = ''; detailsLoading.value = true
  if (!detailsDialog.value?.open) detailsDialog.value?.showModal()
  try {
    const result = await api<UserDetail>(`/super-admin/users/${id}`)
    if (current === detailsTicket) details.value = result
  } catch (e) { if (current === detailsTicket) detailsError.value = (e as Error).message }
  finally { if (current === detailsTicket) detailsLoading.value = false }
}
function closeDetails() { ++detailsTicket; detailsDialog.value?.close(); details.value = null; detailsId.value = null; detailsLoading.value = false; detailsError.value = '' }
async function loadOverview() { overview.value = await api<Overview>(`/super-admin/overview?days=${days.value}`) }
async function loadList(next = page.value) {
  const current = ++ticket, currentTab = tab.value
  listLoading.value = true
  const params = new URLSearchParams({ page: String(next), q: query.value })
  if (currentTab === 'mails') { params.set('folder', folder.value); if (owner.value) params.set('owner', owner.value) }
  try {
    const result = await api<Result<UserRow | MailRow | AuditRow>>(`/super-admin/${currentTab}?${params}`)
    if (current !== ticket) return
    page.value = result.page; pages.value = result.pages; total.value = result.total
    if (currentTab === 'users') users.value = result.items as UserRow[]
    if (currentTab === 'mails') mails.value = result.items as MailRow[]
    if (currentTab === 'audit') audits.value = result.items as AuditRow[]
  } finally { if (current === ticket) listLoading.value = false }
}
async function attempt(work: () => Promise<unknown>) { error.value = ''; try { await work() } catch (e) { error.value = (e as Error).message } }
async function refresh() {
  if (loading.value || busy.value) return
  loading.value = true
  try { await attempt(() => Promise.all([loadOverview(), loadList()])) } finally { loading.value = false }
}
async function switchTab(value: Tab) {
  tab.value = value; query.value = ''; folder.value = ''; owner.value = ''; users.value = []; mails.value = []; audits.value = []
  await attempt(() => loadList(0))
  await nextTick()
  if (tableScroll.value) tableScroll.value.scrollLeft = 0
}
function requestBan(user: UserRow) {
  action.value = { kind: 'ban', id: user.id, banned: !user.banned, title: `${user.banned ? '解封' : '封禁'} ${user.email}` }
  reason.value = ''; actionError.value = ''; dialog.value?.showModal()
}
function requestRestore(mail: MailRow) {
  action.value = { kind: 'restore', id: mail.id, title: `恢复 ${mail.owner_email} 的邮件「${mail.subject || '无主题'}」` }
  reason.value = ''; actionError.value = ''; dialog.value?.showModal()
}
function cancel() { if (!busy.value) { dialog.value?.close(); action.value = null } }
async function confirm() {
  if (busy.value || !action.value || !reason.value.trim()) return
  busy.value = true; actionError.value = ''; message.value = ''
  try {
    const a = action.value
    await api(`/super-admin/${a.kind === 'ban' ? `users/${a.id}/ban` : `mails/${a.id}/restore`}`, a.kind === 'ban' ? 'PATCH' : 'POST', { reason: reason.value.trim(), ...(a.kind === 'ban' ? { banned: a.banned } : {}) })
    dialog.value?.close(); action.value = null
    message.value = '操作已完成并记录审计日志'
    await attempt(() => Promise.all([loadOverview(), loadList()]))
  } catch (e) { actionError.value = (e as Error).message } finally { busy.value = false }
}
onMounted(() => {
  void refresh()
  timer = setInterval(() => { if (!document.hidden && !action.value && !detailsDialog.value?.open) void refresh() }, 60000)
})
onBeforeUnmount(() => { clearInterval(timer); ++ticket; ++detailsTicket })
</script>

<template>
  <section class="super-space" aria-label="超管空间" :aria-busy="loading">
    <header class="space-heading"><div><h1>超管空间</h1><p>查看用户、邮件与用量，管理账户和恢复邮件。</p></div><button class="button secondary" :disabled="loading || busy" @click="refresh">{{ loading ? '更新中…' : '刷新数据' }}</button></header>
    <p v-if="error" class="feedback error" role="alert">{{ error }}</p><p v-if="message" class="feedback success" role="status">{{ message }}</p>
    <div class="metrics"><article v-for="stat in stats" :key="stat.label"><span>{{ stat.label }}</span><strong>{{ stat.value }}</strong><small>{{ stat.note }}</small></article></div>
    <section class="trend chart-panel" aria-label="系统使用趋势"><header><div><h2>系统使用趋势</h2><small>每天新增数量 · UTC 日期</small></div><select v-model.number="days" aria-label="趋势时间范围" :disabled="loading" @change="refresh"><option :value="7">最近 7 天</option><option :value="30">最近 30 天</option></select></header>
      <div class="chart-legend"><span v-for="s in series" :key="s.key"><i :style="{ background: s.color }"></i>{{ s.label }}</span></div>
      <svg viewBox="0 0 800 200" role="img" aria-label="每日新增邮件、提交任务、新增用户折线图"><g v-for="n in [0, 1, 2]" :key="n"><line x1="40" x2="760" :y1="30 + n * 70" :y2="30 + n * 70" stroke="#e7e9df"/><text x="30" :y="35 + n * 70" text-anchor="end">{{ Math.round(maxTrend * (1 - n / 2)) }}</text></g><polyline v-for="s in series" :key="s.key" :points="points(s.key)" fill="none" :stroke="s.color" stroke-width="2.5" stroke-linejoin="round"/><template v-for="(row, i) in overview?.trend || []" :key="row.date"><circle v-for="s in series" :key="s.key" :cx="40 + i * 720 / Math.max(1, (overview?.trend.length || 1) - 1)" :cy="170 - row[s.key] * 140 / maxTrend" r="3" :fill="s.color"><title>{{ row.date }} {{ s.label }}：{{ row[s.key] }}</title></circle></template><text x="40" y="195">{{ overview?.trend[0]?.date }}</text><text x="760" y="195" text-anchor="end">{{ overview?.trend.at(-1)?.date }}</text></svg>
      <details><summary>查看趋势数值表</summary><div class="table-scroll"><table><thead><tr><th>UTC日期</th><th>新增邮件</th><th>提交任务</th><th>新增用户</th></tr></thead><tbody><tr v-for="row in overview?.trend" :key="row.date"><td>{{ row.date }}</td><td>{{ row.messages }}</td><td>{{ row.submissions }}</td><td>{{ row.users }}</td></tr></tbody></table></div></details>
    </section>
    <div class="distributions"><section v-for="block in [{ title: '邮件文件夹分布', items: overview?.folders || [], bytes: false }, { title: '投递任务状态', items: overview?.deliveryStatuses || [], bytes: false }, { title: '附件用量 TOP 8', items: overview?.topStorage || [], bytes: true }]" :key="block.title" class="chart-panel"><h2>{{ block.title }}</h2><div v-for="item in block.items" :key="item.label" class="bar-row"><div><span :title="item.label">{{ label(item.label) }}</span><b>{{ block.bytes ? size(item.total) : item.total }}</b></div><div class="bar-track"><i :style="{ width: width(item, block.items) }"></i></div></div><p v-if="!block.items.length" class="empty">暂无数据</p></section></div>
    <p class="measurement-note">独立邮件按内容记录计数，文件夹与恢复按用户副本计数。附件用量为数据库登记的文件字节数，包含草稿附件。SMTP 接受不等于进入对方收件箱。</p>
    <section class="management"><nav class="tabs" aria-label="超管管理功能"><button v-for="t in [{ key: 'users', title: '用户与用量' }, { key: 'mails', title: '邮件与恢复' }, { key: 'audit', title: '操作审计' }]" :key="t.key" :aria-pressed="tab === t.key" :disabled="busy" @click="switchTab(t.key as Tab)">{{ t.title }}</button></nav>
      <form v-if="tab !== 'audit'" class="filters" @submit.prevent="attempt(() => loadList(0))"><input v-model="query" :aria-label="tab === 'users' ? '搜索用户' : '搜索邮件'" :placeholder="tab === 'users' ? '邮箱或显示姓名' : '主题、发件人或所属用户'" maxlength="100"/><template v-if="tab === 'mails'"><select v-model="folder" aria-label="邮件文件夹"><option value="">全部文件夹</option><option value="TRASH">回收箱</option><option value="INBOX">收件箱</option><option value="SENT">已发送</option></select><input v-model="owner" aria-label="所属用户ID" placeholder="用户ID（可选）" type="number" min="1"/></template><button class="button secondary" :disabled="listLoading || busy">查询</button></form>
      <div ref="tableScroll" class="table-scroll" :aria-busy="listLoading">
        <table v-if="tab === 'users'"><thead><tr><th>用户</th><th>角色 / 状态</th><th>邮件副本</th><th>附件用量</th><th>绑定数</th><th>管理</th></tr></thead><tbody><tr v-for="u in users" :key="u.id"><td><b>{{ u.display_name }}</b><small>{{ u.email }} · #{{ u.id }}</small></td><td><span class="state" :class="{ blocked: u.banned || !u.active }">{{ u.banned ? '已封禁' : u.active ? '正常' : '已停用' }}</span><small>{{ u.role }}<template v-if="u.ban_reason"> · {{ u.ban_reason }}</template></small></td><td>{{ u.mail_count }}</td><td>{{ size(u.attachment_bytes) }}</td><td>{{ u.binding_count }}</td><td><div class="user-actions"><button class="text-button" :disabled="busy || listLoading" @click="openDetails(u.id)">查看详情</button><button class="text-button" :class="{ 'danger-text': !u.banned }" :disabled="u.role === 'SUPER_ADMIN' || busy || listLoading" @click="requestBan(u)">{{ u.banned ? '解封' : '封禁' }}</button></div></td></tr></tbody></table>
        <table v-else-if="tab === 'mails'"><thead><tr><th>邮件 / 发件人</th><th>所属用户</th><th>位置</th><th>记录时间</th><th>管理</th></tr></thead><tbody><tr v-for="m in mails" :key="m.id"><td><b>{{ m.subject || '无主题' }}</b><small>{{ m.sender }}</small></td><td>{{ m.owner_email }}<small>用户 #{{ m.account_id }} · 副本 #{{ m.id }}</small></td><td>{{ label(m.folder) }}</td><td>{{ date(m.created_at) }}</td><td><button v-if="m.folder === 'TRASH'" class="text-button" :disabled="busy || listLoading" @click="requestRestore(m)">恢复邮件</button><span v-else>—</span></td></tr></tbody></table>
        <table v-else><thead><tr><th>时间 / 操作者</th><th>操作</th><th>目标</th><th>原因</th><th>变更</th></tr></thead><tbody><tr v-for="a in audits" :key="a.id"><td>{{ date(a.created_at) }}<small>{{ a.actor_email }}</small></td><td>{{ label(a.action) }}</td><td>{{ a.target }}</td><td>{{ a.reason }}</td><td>{{ a.change_summary }}</td></tr></tbody></table>
      </div>
      <p v-if="!total && !listLoading" class="empty">没有符合条件的记录</p><footer class="pagination"><span>共 {{ total }} 条 · 第 {{ pages ? page + 1 : 0 }} / {{ pages }} 页</span><div><button class="button secondary" :disabled="page <= 0 || listLoading || busy" @click="attempt(() => loadList(page - 1))">上一页</button><button class="button secondary" :disabled="page + 1 >= pages || listLoading || busy" @click="attempt(() => loadList(page + 1))">下一页</button></div></footer>
    </section>
    <footer class="space-footer"><span>仅超级管理员可访问 · 管理操作留痕</span><span>每60秒刷新 · 更新于 {{ overview ? date(overview.updatedAt) : '—' }}</span></footer>
    <dialog ref="detailsDialog" class="user-detail-dialog" aria-labelledby="user-detail-title" @cancel.prevent="closeDetails" @close="closeDetails">
      <header class="detail-heading"><div><h2 id="user-detail-title">用户详情</h2></div><button type="button" class="button secondary" autofocus @click="closeDetails">关闭详情</button></header>
      <p v-if="detailsLoading" role="status">正在加载用户信息…</p>
      <div v-else-if="detailsError"><p class="feedback error" role="alert">{{ detailsError }}</p><button v-if="detailsId" class="button secondary" @click="openDetails(detailsId)">重试加载</button></div>
      <template v-else-if="details">
        <section aria-label="本站账户信息" class="detail-section"><h3>本站账户</h3><dl class="detail-grid"><div><dt>显示姓名</dt><dd>{{ details.account.display_name }}</dd></div><div><dt>本站邮箱 / 用户 ID</dt><dd>{{ details.account.email }} · #{{ details.account.id }}</dd></div><div><dt>角色</dt><dd>{{ details.account.role }}</dd></div><div><dt>账户状态</dt><dd>{{ details.account.banned ? '已封禁' : details.account.active ? '正常' : '已停用' }}</dd></div><div><dt>注册时间</dt><dd>{{ date(details.account.created_at) }}</dd></div><div v-if="details.account.ban_reason"><dt>封禁原因</dt><dd>{{ details.account.ban_reason }}</dd></div></dl></section>
        <section aria-label="用户使用量" class="detail-section"><h3>使用量</h3><dl class="detail-grid"><div><dt>邮件副本 / 草稿</dt><dd>{{ details.usage.mailboxCopies }} / {{ details.usage.drafts }}</dd></div><div><dt>附件数量 / 用量</dt><dd>{{ details.usage.attachments }} / {{ size(details.usage.attachmentBytes) }}</dd></div><div><dt>文件夹分布</dt><dd>{{ details.folders.map(f => `${label(f.label)} ${f.total}`).join(' · ') || '暂无邮件' }}</dd></div><div><dt>投递任务</dt><dd>{{ details.deliveryStatuses.map(f => `${label(f.label)} ${f.total}`).join(' · ') || '暂无任务' }}</dd></div></dl></section>
        <section aria-label="绑定的实际邮箱" class="detail-section"><h3>实际收发邮箱 <span class="binding-count">{{ details.bindings.length }} 个绑定</span></h3><p class="detail-note">SMTP 认证账号为各绑定的实际邮箱地址。授权码和密码不在此展示。</p><p v-if="!details.bindings.length" class="empty">此用户尚未绑定实际邮箱</p>
          <article v-for="binding in details.bindings" :key="binding.id" class="binding-detail"><header><div><h4>{{ binding.email }}</h4><small>{{ provider(binding.provider) }} · 绑定 #{{ binding.id }}</small></div><span class="state" :class="{ blocked: !binding.active }">{{ binding.active ? '当前使用' : '未选用' }}</span></header>
            <dl class="detail-grid"><div><dt>SMTP 发信服务器</dt><dd>{{ binding.smtp_host }}:{{ binding.smtp_port }}</dd></div><div><dt>SMTP 传输加密</dt><dd>{{ binding.smtp_implicit_tls ? 'TLS（隐式）' : 'STARTTLS' }}</dd></div><div><dt>SMTP / IMAP 账号</dt><dd>{{ binding.email }}</dd></div><div><dt>IMAP 收信服务器</dt><dd>{{ binding.imap_host }}:{{ binding.imap_port }} · TLS</dd></div><div><dt>定时同步</dt><dd>{{ binding.auto_sync_enabled ? '已开启' : '已关闭' }}</dd></div><div><dt>连续失败次数</dt><dd>{{ binding.sync_failures }}</dd></div><div><dt>最近成功同步</dt><dd>{{ date(binding.last_sync_at) }}</dd></div><div><dt>最近尝试 / 下次计划</dt><dd>{{ date(binding.last_sync_attempt_at) }} / {{ date(binding.next_sync_at) }}</dd></div><div class="detail-wide"><dt>同步结果</dt><dd>{{ binding.sync_result || '尚无同步记录' }}</dd></div></dl>
          </article>
        </section>
        <div class="dialog-actions"><button class="button secondary" :disabled="detailsLoading" @click="openDetails(details.account.id)">刷新详情</button><button class="button primary" @click="closeDetails">返回用户列表</button></div>
      </template>
    </dialog>
    <dialog ref="dialog" aria-labelledby="admin-action-title" @cancel.prevent="cancel"><form @submit.prevent="confirm"><h2 id="admin-action-title">{{ action?.title }}</h2><p>{{ action?.kind === 'restore' ? '恢复这个用户的邮件副本至原文件夹。其他用户的副本不受影响。' : action?.banned ? '封禁后现有会话将失效，后续登录、发信、收信及同步将被阻止。' : '解除封禁后需要重新登录；已停用的账户仍保留停用状态。' }}</p><label>操作原因<textarea v-model="reason" required maxlength="300" rows="3" :disabled="busy" autofocus placeholder="简要说明本次操作原因，将记入审计日志"></textarea></label><p v-if="actionError" role="alert" class="error feedback">{{ actionError }}</p><div class="dialog-actions"><button type="button" class="button secondary" :disabled="busy" @click="cancel">取消</button><button class="button primary" :disabled="busy || !reason.trim()">{{ busy ? '正在执行…' : '确认操作' }}</button></div></form></dialog>
  </section>
</template>

<style scoped>
.super-space{overflow:auto;min-height:0;flex:1;padding:34px 38px;color:#303c30;background:#f9faf6}.space-heading{display:flex;justify-content:space-between;gap:20px;align-items:center;margin-bottom:26px}.space-heading h1{font-size:29px;margin:7px 0 10px}.space-heading p{color:var(--muted);font-size:13px}.super-tag{font-size:10px;letter-spacing:1px;vertical-align:middle;padding:6px 8px;background:#e9eedf;color:#506641;margin-left:16px;border-radius:4px}.metrics{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:1px;background:#dfe4d7;border:1px solid #dfe4d7;margin-bottom:22px}.metrics article{background:#f3f6ec;padding:22px 20px;display:flex;flex-direction:column;gap:12px}.metrics article>span{font-size:12px;color:#63705d}.metrics strong{font-size:32px;font-weight:600;letter-spacing:-1px}.metrics small{font-size:11px;color:#737c6c;line-height:1.6}.chart-panel{background:white;border:1px solid #e3e7dc;padding:22px;min-width:0}.chart-panel h2{font-size:15px;margin:0 0 7px}.trend{margin-bottom:18px}.trend header{display:flex;align-items:center;justify-content:space-between;gap:15px}.trend small{color:#85907e;font-size:11px}.chart-legend{display:flex;gap:18px;font-size:11px;color:#697565;margin:20px 0 4px}.chart-legend span{display:flex;gap:6px;align-items:center}.chart-legend i{width:8px;height:8px;border-radius:50%}svg{display:block;width:100%;max-height:245px}svg text{font-size:10px;fill:#7d8677}details{font-size:12px;color:#65725d;margin-top:14px}summary{cursor:pointer}.distributions{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:18px}.bar-row{margin-top:18px}.bar-row>div:first-child{display:flex;justify-content:space-between;gap:14px;font-size:11px;margin-bottom:7px}.bar-row span{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.bar-row b{font-weight:500;white-space:nowrap}.bar-track{background:#f0f2eb;height:6px}.bar-track i{display:block;height:100%;background:#91a87b}.measurement-note{font-size:11px;color:#7c8576;line-height:1.9;margin:17px 0 27px}.management{background:white;border:1px solid #e3e7dc;min-width:0}.tabs{display:flex;flex-direction:row;border-bottom:1px solid #e3e7dc;padding:0 18px;gap:24px}.tabs button{display:inline-flex;flex:none;border-radius:0;font-size:13px;padding:18px 2px;border-bottom:2px solid transparent;color:#828b7b}.tabs button[aria-pressed=true]{color:#4f6d3f;border-color:#587849}.filters{padding:18px;display:flex;flex-wrap:wrap;gap:10px}.filters input{flex:1;min-width:145px}.filters input[type=number]{max-width:180px}input,select,textarea{border:1px solid #dce1d3;border-radius:5px;background:white;padding:9px 11px;font:inherit;font-size:12px;color:inherit}input:focus,select:focus,textarea:focus{outline:2px solid #9db78d;outline-offset:1px}.table-scroll{overflow-x:auto;max-width:100%}table{border-collapse:collapse;width:100%;min-width:650px;font-size:12px;text-align:left}th{background:#f7f8f3;color:#7a8472;font-size:11px;font-weight:500;padding:12px 18px;white-space:nowrap}td{padding:15px 18px;border-bottom:1px solid #eff1e9;max-width:290px;overflow-wrap:anywhere;line-height:1.7}td b{font-weight:500}td small{display:block;color:#89907f;font-size:10px;margin-top:3px}.state{display:inline-block;background:#edf3e7;color:#5b744a;padding:2px 7px;border-radius:3px;font-size:11px}.state.blocked{background:#f8ebe5;color:#a4694d}.pagination{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:16px 18px;color:#828a79;font-size:11px}.pagination>div{display:flex;gap:8px}.pagination .button{font-size:11px;padding:6px 10px}.empty{padding:26px 0;color:#9aA08f;font-size:12px;text-align:center}.space-footer{display:flex;justify-content:space-between;gap:12px;flex-wrap:wrap;font-size:10px;color:#8c9583;padding-top:20px}.feedback{padding:12px 15px;font-size:12px;line-height:1.6;margin-bottom:18px}.error{background:#f9eae5;color:#a54d3b}.success{background:#edf4e5;color:#526f3f}dialog{border:1px solid #d9dfcf;border-radius:10px;padding:26px;width:calc(100% - 40px);max-width:480px;color:#394632}dialog::backdrop{background:#19231577}dialog h2{font-size:18px;overflow-wrap:anywhere;line-height:1.7;margin:0 0 14px}dialog p{font-size:12px;color:#7b8572;line-height:1.9;margin-bottom:18px}dialog label{font-size:12px;display:flex;flex-direction:column;gap:10px}textarea{width:100%;resize:vertical}.dialog-actions{display:flex;justify-content:flex-end;gap:12px;margin-top:20px}button:disabled{opacity:.45;cursor:not-allowed}
@media(max-width:1150px){.super-space{padding:26px 22px}.metrics{grid-template-columns:repeat(2,minmax(0,1fr))}.distributions{grid-template-columns:1fr 1fr}.distributions>section:last-child{grid-column:1/-1}}@media(max-width:600px){.super-space{padding:24px 16px}.space-heading{align-items:flex-start}.space-heading h1{font-size:24px}.super-tag{display:block;margin:8px 0 0;width:fit-content}.space-heading .button{font-size:11px;white-space:nowrap;padding:8px 10px}.metrics article{padding:17px 13px}.metrics strong{font-size:26px}.metrics small{font-size:10px}.distributions{grid-template-columns:1fr}.distributions>section:last-child{grid-column:auto}.chart-panel{padding:17px}.tabs{gap:16px;padding:0 14px}.tabs button{font-size:12px}.pagination{padding:14px 12px}.filters{padding:14px}.space-footer{line-height:1.8}svg{min-height:130px}}
.user-actions{display:flex;gap:12px;align-items:center;white-space:nowrap}.user-detail-dialog{max-width:780px;max-height:calc(100dvh - 40px);overflow-y:auto;padding:26px;box-sizing:border-box}.detail-heading{display:flex;align-items:flex-start;justify-content:space-between;gap:16px}.detail-heading h2{margin:5px 0 0}.detail-heading button{white-space:nowrap}.detail-section{border-top:1px solid #e3e7dc;padding-top:20px;margin-top:20px}.detail-section h3{font-size:15px;margin:0 0 16px}.detail-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px 24px;margin:0}.detail-grid>div{min-width:0}.detail-grid dt{font-size:11px;color:#7c8774;margin-bottom:6px}.detail-grid dd{margin:0;font-size:12px;line-height:1.8;overflow-wrap:anywhere}.detail-wide{grid-column:1/-1}.binding-count{font-size:11px;font-weight:400;color:#7c8774;margin-left:10px}.user-detail-dialog .detail-note{font-size:11px;margin:0 0 18px}.binding-detail{padding:18px 0;border-bottom:1px solid #e3e7dc}.binding-detail:last-child{border-bottom:0}.binding-detail>header{display:flex;justify-content:space-between;gap:15px;align-items:flex-start;margin-bottom:20px}.binding-detail h4{font-size:15px;margin:0 0 6px;overflow-wrap:anywhere}.binding-detail small{font-size:11px;color:#7c8774}.binding-detail .state{flex-shrink:0}@media(max-width:600px){.user-detail-dialog{padding:20px;width:calc(100% - 24px);max-height:calc(100dvh - 24px)}.detail-grid{grid-template-columns:1fr;gap:14px}.detail-heading .button{font-size:11px;padding:8px}.binding-detail>header{gap:10px}.user-detail-dialog .dialog-actions{flex-wrap:wrap}}
/* Same quiet surfaces and readable text roles as the mailbox. */
.super-space { padding: 32px; color: var(--text); background: var(--surface); }
.space-heading { gap: 24px; margin-bottom: 24px; }
.space-heading h1 { font-size: 28px; margin: 0 0 12px; }
.space-heading p { color: var(--secondary); line-height: 1.7; }
.metrics { margin-bottom: 24px; background: var(--line); border-color: var(--line); }
.metrics article { padding: 24px; background: #fff; }
.metrics article > span, .metrics small { color: var(--secondary); font-size: 13px; }
.metrics strong { letter-spacing: 0; font-weight: 500; }
.chart-panel { padding: 24px; border-color: var(--line); }
.chart-panel h2 { font-size: 16px; margin-bottom: 8px; }
svg { overflow: visible; }
svg text { font-size: 12px; fill: var(--muted); }
.trend { margin-bottom: 24px; }
.trend small, .chart-legend, .bar-row > div:first-child { font-size: 12px; color: var(--secondary); }
.chart-legend { gap: 16px; margin: 20px 0 8px; }
.distributions { gap: 16px; }
.bar-track { background: var(--raised); }
.bar-track i { background: #71866d; }
.measurement-note, .space-footer { font-size: 12px; line-height: 1.7; color: var(--muted); }
.measurement-note { margin: 16px 0 24px; }
.management, .tabs { border-color: var(--line); }
.tabs button { color: var(--secondary); }
.filters { padding: 16px; gap: 12px; }
input, select, textarea { font-size: 14px; padding: 8px 12px; border-radius: 6px; }
table { font-size: 13px; }
th { background: var(--raised); padding: 12px 16px; color: var(--secondary); font-size: 12px; }
td { padding: 16px; }
td small, .state, .pagination, .pagination .button { font-size: 12px; }
td small { color: var(--muted); }
tbody tr:hover { background: var(--surface); }
tbody tr:focus-within { background: var(--raised); }
dialog { padding: 24px; border-radius: 12px; color: var(--text); }
dialog p, dialog label { font-size: 13px; color: var(--secondary); }
.detail-heading h2 { margin: 0; }
.detail-grid { gap: 16px 24px; }
.detail-grid dt, .detail-note, .binding-detail small { font-size: 12px; color: var(--muted); }
.detail-grid dd { font-size: 14px; line-height: 1.7; }
.binding-detail { padding: 20px 0; }
@media (max-width: 600px) {
  .super-space { padding: 24px 20px; }
  .space-heading { gap: 12px; }
  .space-heading h1 { font-size: 26px; }
  .space-heading .button { font-size: 12px; padding: 8px 12px; }
  .metrics article { padding: 16px; }
  .metrics small { font-size: 12px; }
  .chart-panel { padding: 16px; }
  svg text { font-size: 30px; }
  .user-detail-dialog { padding: 20px; }
}
</style>
