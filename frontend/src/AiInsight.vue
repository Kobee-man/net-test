<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, type AiAnalysis, type AiView } from './api'

const props = defineProps<{ mailId: number }>()
const emit = defineEmits<{ configure: [] }>()
const analysis = ref<AiAnalysis | null>(null)
const configured = ref(false), providerLabel = ref(''), model = ref(''), maskedKey = ref('')
const loading = ref(false), deepLoading = ref(false), error = ref(''), copied = ref(false)
const trace = ref<string[]>([])
let ticket = 0

const levelText: Record<string, string> = { SAFE: '低风险', SUSPICIOUS: '可疑', PHISHING: '疑似钓鱼' }
const levelClass = computed(() => (analysis.value?.riskLevel || 'SAFE').toLowerCase())
const keywordsText = computed(() => (analysis.value?.keywords || []).map(item => item.term).join(' '))
const engineText = computed(() => {
  const value = analysis.value
  if (!value) return ''
  if (value.engine === 'RULES') return '本地规则引擎'
  const label = value.providerLabel || providerLabel.value || (value.engine === 'DEEPSEEK' ? 'DeepSeek' : 'AI')
  const name = value.model || model.value
  return name ? `${label} · ${name}` : label
})
const traceLabels: Record<string, string> = {
  sender_profile: '发件人画像', inspect_links: '链接检查', extract_keywords: '关键词候选', rule_baseline: '本地规则',
}

function applyKeyStatus(result: AiView) {
  configured.value = result.aiConfigured
  providerLabel.value = result.providerLabel || ''
  model.value = result.model || ''
  maskedKey.value = result.maskedKey || ''
}

async function load() {
  const current = ++ticket
  analysis.value = null; error.value = ''; trace.value = []; loading.value = true
  try {
    const result = await api<AiView>(`/mail/${props.mailId}/ai`)
    if (current !== ticket) return
    applyKeyStatus(result)
    analysis.value = result.analysis
    if (!result.analysis) await runBaseline(current)
  } catch (e) {
    if (current === ticket) error.value = (e as Error).message
  } finally {
    if (current === ticket) loading.value = false
  }
}

/** Opening a message computes and caches the offline baseline once; it costs no model tokens. */
async function runBaseline(current: number) {
  try {
    const result = await api<AiView>(`/mail/${props.mailId}/ai`, 'POST', { mode: 'rules' })
    if (current !== ticket) return
    applyKeyStatus(result)
    analysis.value = result.analysis
  } catch (e) {
    if (current === ticket) error.value = (e as Error).message
  }
}

async function deepAnalyze() {
  if (deepLoading.value || !configured.value) return
  const current = ticket
  deepLoading.value = true; error.value = ''
  try {
    const result = await api<AiView>(`/mail/${props.mailId}/ai`, 'POST', { mode: 'agent' })
    if (current !== ticket) return
    applyKeyStatus(result)
    analysis.value = result.analysis
    trace.value = result.trace || []
  } catch (e) {
    if (current === ticket) error.value = (e as Error).message
  } finally {
    if (current === ticket) deepLoading.value = false
  }
}

async function copyKeywords() {
  if (!keywordsText.value) return
  try {
    await navigator.clipboard.writeText(keywordsText.value)
    copied.value = true
    setTimeout(() => { copied.value = false }, 1500)
  } catch { /* Clipboard permission is optional; the chips stay selectable. */ }
}

watch(() => props.mailId, load, { immediate: true })
</script>

<template>
  <section class="ai-insight" :class="levelClass" aria-label="AI 安全研判与关键词">
    <header class="ai-head">
      <div class="ai-title"><span class="ai-mark" aria-hidden="true">AI</span><h3>安全研判与关键词</h3></div>
      <span v-if="analysis" class="risk-pill">{{ levelText[analysis.riskLevel] }} · {{ analysis.riskScore }}</span>
    </header>

    <p v-if="loading" class="ai-muted" role="status">正在用本地规则预筛…</p>
    <p v-else-if="error" class="ai-error" role="alert">{{ error }}</p>
    <template v-else-if="analysis">
      <p class="ai-summary" aria-live="polite">{{ analysis.summary }}</p>
      <div class="score-track" role="img" :aria-label="`风险分 ${analysis.riskScore} / 100`">
        <span :style="{ width: Math.min(100, Math.max(2, analysis.riskScore)) + '%' }"></span>
      </div>
      <p class="ai-category">{{ analysis.category }}</p>
      <ul v-if="analysis.reasons.length" class="ai-reasons">
        <li v-for="reason in analysis.reasons" :key="reason">{{ reason }}</li>
      </ul>
      <div v-if="analysis.keywords.length" class="ai-keywords">
        <span v-for="item in analysis.keywords" :key="item.term" class="keyword-chip">
          {{ item.term }}<small v-if="item.count > 1">×{{ item.count }}</small>
        </span>
      </div>
      <footer class="ai-foot">
        <span class="ai-engine">{{ engineText }}<template v-if="configured && maskedKey && analysis.engine !== 'RULES'"> · {{ maskedKey }}</template></span>
        <div class="ai-actions">
          <button v-if="configured" class="ai-action primary-action" type="button" :disabled="deepLoading" @click="deepAnalyze">
            {{ deepLoading ? 'AI 研判中…' : 'AI 深度研判' }}
          </button>
          <button v-else class="ai-action primary-action" type="button" @click="emit('configure')">配置密钥以启用 AI</button>
          <button class="ai-action" type="button" :disabled="!analysis.keywords.length" @click="copyKeywords">
            {{ copied ? '已复制' : '复制关键词' }}
          </button>
        </div>
      </footer>
      <p v-if="!configured" class="ai-note">本地规则与关键词不需要密钥。AI 深度研判使用你自己的平台密钥并按平台计费，可到“账户设置 → AI 服务密钥”配置。</p>
      <p v-if="analysis.note" class="ai-note">{{ analysis.note }}</p>
      <p v-if="trace.length" class="ai-note">Agent 已调用：{{ trace.map(item => traceLabels[item] || item).join(' · ') }}</p>
    </template>
  </section>
</template>

<style scoped>
.ai-insight { margin: 26px 0 6px; padding: 18px 20px; border: 1px solid var(--line); border-radius: 8px; background: #fbfbf7; }
.ai-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap }
.ai-title { display: flex; align-items: center; gap: 10px }
.ai-mark { display: inline-flex; align-items: center; justify-content: center; width: 28px; height: 28px; border-radius: 6px; background: #e9eee7; color: #34483b; font: 600 11px/1 'Consolas', monospace; letter-spacing: .5px }
.ai-head h3 { font-size: 14px; font-weight: 600; margin: 0 }
.risk-pill { padding: 4px 10px; border-radius: 999px; font-size: 11px; font-weight: 600; background: #e9eee7; color: #3f6b4a }
.ai-insight.suspicious .risk-pill { background: #f6eedb; color: #8a6318 }
.ai-insight.phishing .risk-pill { background: #f7e5e0; color: #9c3b2c }
.ai-summary { margin: 12px 0 10px; font-size: 13px; line-height: 1.75; color: #4b5548 }
.score-track { height: 5px; border-radius: 999px; background: #e7e8e1; overflow: hidden }
.score-track span { display: block; height: 100%; background: #5d8767; border-radius: inherit; transition: width .3s ease }
.ai-insight.suspicious .score-track span { background: #c08a2e }
.ai-insight.phishing .score-track span { background: #b04a37 }
.ai-category { margin: 8px 0 0; font-size: 11px; color: var(--muted) }
.ai-reasons { margin: 12px 0 0; padding-left: 16px; font-size: 12px; line-height: 1.8; color: #565f52 }
.ai-reasons li { margin-bottom: 2px }
.ai-keywords { display: flex; flex-wrap: wrap; gap: 7px; margin-top: 14px }
.keyword-chip { display: inline-flex; align-items: baseline; gap: 4px; padding: 4px 9px; border: 1px solid #dfe3d9; border-radius: 5px; background: #fff; font-size: 12px; color: #3f4a3c }
.keyword-chip small { font-size: 10px; color: #96998e }
.ai-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-top: 16px; padding-top: 12px; border-top: 1px dashed #e4e6de }
.ai-engine { font-size: 11px; color: var(--muted) }
.ai-actions { display: flex; gap: 8px; flex-wrap: wrap }
.ai-action { padding: 6px 11px; border: 1px solid #dfe2d9; border-radius: 5px; background: #fff; font-size: 12px; color: #4d5a48 }
.ai-action:hover:not(:disabled) { background: #f2f4ee }
.ai-action.primary-action { background: #303f34; border-color: #303f34; color: #fff }
.ai-action.primary-action:hover:not(:disabled) { background: #445447 }
.ai-action:disabled { opacity: .5; cursor: not-allowed }
.ai-muted, .ai-note { margin: 12px 0 0; font-size: 11px; color: var(--muted); line-height: 1.7 }
.ai-error { margin: 12px 0 0; font-size: 12px; color: #a04638 }
@media(max-width:560px) { .ai-insight { padding: 15px 15px } .ai-foot { align-items: flex-start } }
</style>
