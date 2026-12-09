<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import { Alert as AAlert, Button as AButton, Input as AInput } from 'ant-design-vue'
import { api, type User } from './api'
import Icon from './Icon.vue'
const emit = defineEmits<{ authenticated: [user: User] }>()
const registering = ref(false), email = ref(''), password = ref(''), displayName = ref(''), busy = ref(false), error = ref('')
const captchaId = ref(''), captchaImage = ref(''), captchaAnswer = ref(''), captchaLoading = ref(false)
let captchaRequest = 0
async function refreshCaptcha(clearError = true) {
  const ticket = ++captchaRequest
  captchaAnswer.value = ''; captchaId.value = ''; captchaImage.value = ''; captchaLoading.value = true
  if (clearError) error.value = ''
  try {
    const result = await api<{ id: string; image: string }>('/auth/captcha')
    if (ticket === captchaRequest) { captchaId.value = result.id; captchaImage.value = result.image }
  } catch (e) { if (ticket === captchaRequest) error.value = (e as Error).message }
  finally { if (ticket === captchaRequest) captchaLoading.value = false }
}
onMounted(() => refreshCaptcha())
watch(registering, () => refreshCaptcha())
async function submit() {
  busy.value = true; error.value = ''
  try {
    const result = await api<{ user: User; token: string }>('/auth/' + (registering.value ? 'register' : 'login'), 'POST', { email: email.value, password: password.value, displayName: displayName.value, captchaId: captchaId.value, captchaAnswer: captchaAnswer.value })
    sessionStorage.setItem('mail-token', result.token); emit('authenticated', result.user)
  } catch (e) { error.value = (e as Error).message; await refreshCaptcha(false) } finally { busy.value = false }
}
</script>
<template>
  <main class="auth-layout">
    <section class="auth-story">
      <div class="brand"><span class="brand-mark"><Icon name="mail" :size="24"/></span><b>简信</b><span class="brand-en">校园邮箱</span></div>
      <div class="auth-headline"><h1>让每一次交流，<br>都有所抵达。</h1><p>课上的灵感，课后的讨论，<br>还有值得分享的一点新发现。</p><div class="letter-art" aria-hidden="true"><div class="paper"><i></i><i></i><i></i><small>写给明天的你</small></div><div class="envelope"></div><span class="stamp">简<br>信</span></div></div>
    </section>
    <section class="auth-form-panel"><div class="auth-form-wrap"><h2>{{ registering ? '创建你的邮箱' : '登录校园邮箱' }}</h2><p class="muted">{{ registering ? '创建账户，开始收发校园邮件。' : '查看来信，继续上次的交流。' }}</p>
      <form @submit.prevent="submit">
        <label v-if="registering">你的姓名<AInput v-model:value="displayName" autocomplete="name" :maxlength="80" required placeholder="如何称呼你" :disabled="busy"/></label>
        <label>邮箱地址<AInput v-model:value="email" aria-label="邮箱地址" aria-describedby="email-hint" autocomplete="username" required placeholder="你的用户名，或完整邮箱地址" :maxlength="254" :disabled="busy"/><small id="email-hint">用户名将使用 @campus.test 邮箱后缀</small></label>
        <label>密码<AInput v-model:value="password" type="password" :autocomplete="registering ? 'new-password' : 'current-password'" minlength="8" required placeholder="至少 8 个字符" :disabled="busy"/></label>
        <label class="captcha-label">人机验证
          <span class="captcha-row"><img v-if="captchaImage" :src="captchaImage" alt="图形验证码"/><AButton type="text" class="captcha-refresh" :disabled="busy || captchaLoading" :loading="captchaLoading" @click="refreshCaptcha()">{{ captchaLoading ? '加载中…' : '换一张' }}</AButton></span>
          <AInput v-model:value="captchaAnswer" aria-label="验证码" required :maxlength="5" inputmode="text" autocomplete="off" placeholder="请输入图中5位字符" :disabled="busy"/>
        </label>
        <AAlert v-if="error" type="error" show-icon :message="error" role="alert"/>
        <AButton html-type="submit" type="primary" class="button primary auth-submit" :loading="busy" :disabled="busy || captchaLoading || !captchaId">{{ busy ? '请稍候…' : registering ? '创建邮箱' : '登录邮箱' }}<Icon name="forward" :size="17"/></AButton>
      </form>
      <p class="auth-switch">{{ registering ? '已经有邮箱了？' : '还没有校园邮箱？' }}<AButton type="link" class="text-button" :disabled="busy" @click="registering = !registering; error = ''">{{ registering ? '前往登录' : '创建一个' }}</AButton></p>
      <div class="auth-note">站内邮件直接收发，外部邮箱可在登录后绑定。</div>
    </div></section>
  </main>
</template>
