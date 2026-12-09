<script setup lang="ts">
import { Alert as AAlert, Button as AButton, Input as AInput, Select as ASelect } from 'ant-design-vue'
import { computed, onMounted, ref } from 'vue'
import { api, type AiProvider, type AiSettingsView } from './api'

const settings = ref<AiSettingsView>({ configured: false, verifyOnSave: true, providers: [] })
const provider = ref('deepseek'), model = ref(''), key = ref('')
const busy = ref(false), error = ref(''), notice = ref('')

const providers = computed<AiProvider[]>(() => settings.value.providers || [])
const current = computed(() => providers.value.find(item => item.id === provider.value))
const options = computed(() => providers.value.map(item => ({ value: item.id, label: item.label })))

function pickDefaults() {
  const saved = settings.value
  provider.value = saved.provider || providers.value[0]?.id || 'deepseek'
  model.value = saved.model || providers.value.find(item => item.id === provider.value)?.defaultModel || ''
}

async function load() {
  busy.value = true; error.value = ''
  try {
    settings.value = await api<AiSettingsView>('/ai/settings')
    pickDefaults()
  } catch (e) {
    error.value = (e as Error).message
  } finally { busy.value = false }
}

function onProvider(value: unknown) {
  const chosen = providers.value.find(item => item.id === value)
  model.value = chosen?.defaultModel || ''
  error.value = ''
}

async function run(action: () => Promise<void>) {
  busy.value = true; error.value = ''; notice.value = ''
  try { await action() } catch (e) { error.value = (e as Error).message } finally { busy.value = false }
}

async function save() {
  await run(async () => {
    if (!key.value && !settings.value.configured) throw new Error('请先填写平台 API Key')
    if (!key.value && settings.value.configured && settings.value.provider !== provider.value)
      throw new Error('更换平台后需要重新填写该平台的 API Key')
    const result = await api<AiSettingsView>('/ai/settings', 'PUT',
      { provider: provider.value, model: model.value, apiKey: key.value })
    settings.value = result
    key.value = ''
    pickDefaults()
    notice.value = result.verifyOnSave ? '密钥验证通过，已加密保存；后续研判由你的平台账户计费' : '密钥已加密保存'
  })
}

async function remove() {
  if (!window.confirm('删除后 AI 深度研判立即停用，本地规则与关键词仍可使用。确认删除已保存的密钥？')) return
  await run(async () => {
    settings.value = await api<AiSettingsView>('/ai/settings', 'DELETE')
    key.value = ''
    pickDefaults()
    notice.value = '密钥已删除，AI 功能已停用'
  })
}

function date(value?: string | null) {
  return value ? new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value)) : ''
}

onMounted(load)
</script>

<template>
  <section class="settings-section ai-key-settings" aria-label="AI 服务密钥">
    <h2>AI 服务密钥</h2>
    <p class="muted">垃圾／钓鱼邮件甄别和 AI 关键词使用<strong>你自己的平台密钥</strong>，费用由你的平台账户结算。本系统不提供共享密钥，也不代付。密钥经加密保存，接口只回显后四位。</p>

    <AAlert v-if="error" type="error" show-icon :message="error" role="alert"/>
    <AAlert v-if="notice" type="success" show-icon :message="notice" role="status"/>

    <div v-if="settings.configured" class="ai-key-status">
      <div class="ai-key-identity">
        <b>{{ settings.providerLabel }}</b>
        <span class="tag">{{ settings.model }}</span>
        <span class="ai-key-mask">{{ settings.maskedKey }}</span>
      </div>
      <p class="muted">保存于 {{ date(settings.updatedAt) }}<template v-if="settings.verifiedAt"> · 最近验证 {{ date(settings.verifiedAt) }}</template>。留空 API Key 保存可只修改模型。</p>
      <AButton type="default" danger class="button danger" :disabled="busy" @click="remove">删除密钥</AButton>
    </div>

    <form class="ai-key-form" @submit.prevent="save">
      <label>AI 平台
        <ASelect :value="provider" :options="options" :disabled="busy" aria-label="选择 AI 平台" @change="onProvider"/>
      </label>
      <p v-if="current" class="muted ai-key-steps">{{ current.keySteps }}</p>
      <label>模型名
        <AInput v-model:value="model" :maxlength="100" :disabled="busy" :placeholder="current?.defaultModel"/>
      </label>
      <p class="muted ai-key-hint">留空使用平台默认模型 {{ current?.defaultModel }}；部分平台模型名不同，可按其文档填写。</p>
      <label>API Key
        <AInput v-model:value="key" type="password" autocomplete="off" spellcheck="false" :maxlength="512" :disabled="busy"
          :placeholder="settings.configured ? '留空表示不修改已保存的密钥' : '粘贴你的 API Key'"/>
      </label>
      <p class="muted ai-key-hint">保存时会用一次最小请求验证密钥；验证失败不会写入。密钥不会显示在页面或日志中。</p>
      <div class="ai-key-actions">
        <AButton type="primary" html-type="submit" class="button primary" :disabled="busy">
          {{ busy ? '正在验证…' : settings.configured ? '保存修改' : '验证并保存' }}
        </AButton>
        <span class="muted">{{ settings.verifyOnSave ? '保存前会调用平台验证' : '当前服务关闭了保存前验证' }}</span>
      </div>
    </form>

    <details class="ai-key-guide">
      <summary>各平台密钥注册指引</summary>
      <p class="muted">先在各平台注册账号并创建 API Key（部分平台需实名或充值），再回到这里粘贴。密钥只保存在本机项目数据库的加密字段中。</p>
      <article v-for="item in providers" :key="item.id" class="guide-row">
        <div class="guide-heading"><b>{{ item.label }}</b><small>{{ item.baseUrl }}</small></div>
        <p>{{ item.keySteps }}</p>
        <a :href="item.keyUrl" target="_blank" rel="noopener noreferrer">打开密钥页面 ↗</a>
      </article>
    </details>

    <p class="muted ai-key-boundary">未配置密钥时，打开邮件仍会显示本地规则评分和关键词；只有“AI 深度研判”需要密钥。删除密钥不会删除历史研判结果。</p>
  </section>
</template>

<style scoped>
.ai-key-settings { max-width: 760px }
.ai-key-settings strong { font-weight: 600 }
.ai-key-status { margin: 18px 0 6px; padding: 16px 18px; border: 1px solid var(--line); border-radius: 8px; background: #fbfbf7 }
.ai-key-identity { display: flex; align-items: center; gap: 10px; flex-wrap: wrap }
.ai-key-identity b { font-size: 15px }
.ai-key-mask { font: 12px/1 'Consolas', monospace; color: #6d7668; letter-spacing: .5px }
.ai-key-status .button { margin-top: 12px }
.ai-key-form { display: grid; gap: 14px; margin-top: 20px; max-width: 520px }
.ai-key-form label { display: grid; gap: 8px }
.ai-key-steps { margin: -6px 0 0; padding: 10px 12px; background: #f5f6f1; border-radius: 6px }
.ai-key-hint { margin: -6px 0 0; font-size: 12px }
.ai-key-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap }
.ai-key-actions .muted { font-size: 12px }
.ai-key-guide { margin-top: 26px; padding-top: 18px; border-top: 1px solid var(--line) }
.ai-key-guide summary { cursor: pointer; font-size: 14px; font-weight: 500; color: #3f4b3b }
.guide-row { padding: 14px 0; border-bottom: 1px dashed var(--line) }
.guide-heading { display: flex; align-items: baseline; gap: 10px; flex-wrap: wrap }
.guide-heading small { font: 11px/1.6 'Consolas', monospace; color: var(--muted); overflow-wrap: anywhere }
.guide-row p { margin: 8px 0; font-size: 12px; line-height: 1.7; color: #596158 }
.guide-row a { font-size: 12px; color: #3f6b4a; text-decoration: underline; text-underline-offset: 3px }
.ai-key-boundary { margin-top: 18px; font-size: 12px }
@media(max-width:560px) { .ai-key-form { max-width: none } }
</style>
