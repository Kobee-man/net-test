/**
 * Browser acceptance for per-user AI keys (BYOK): empty state → paste key → verified → deep analysis →
 * delete → keys required again. The key is read from AI_TEST_KEY and is never printed or screenshot.
 *
 * Run: cd frontend && node ..\scripts\ai-key-ui-check.cjs   (requires AI_TOKEN and AI_TEST_KEY)
 */
const path = require('path')
const fs = require('fs')
const { chromium } = require(path.join(__dirname, '..', 'frontend', 'node_modules', '@playwright', 'test'))

const BASE = process.env.AI_BASE_URL || 'http://127.0.0.1:5173'
const TOKEN = process.env.AI_TOKEN
const TEST_KEY = process.env.AI_TEST_KEY
const SHOTS = path.join(__dirname, '..', 'docs', 'screenshots')
const REPORT = path.join(__dirname, '..', 'docs', 'AI密钥设置界面验收.json')

if (!TOKEN || !TEST_KEY) {
  console.error('AI_TOKEN and AI_TEST_KEY are required')
  process.exit(2)
}
fs.mkdirSync(SHOTS, { recursive: true })

function findChromium() {
  const root = path.join(process.env.LOCALAPPDATA || '', 'ms-playwright')
  if (!root || !fs.existsSync(root)) return undefined
  const folders = fs.readdirSync(root).filter(name => name.startsWith('chromium-')).sort().reverse()
  const relatives = ['chrome-win64/chrome.exe', 'chrome-win/chrome.exe', 'chrome-linux/chrome',
    'chrome-mac/Chromium.app/Contents/MacOS/Chromium']
  for (const folder of folders) {
    for (const relative of relatives) {
      const full = path.join(root, folder, relative)
      if (fs.existsSync(full)) return full
    }
  }
  return undefined
}

function shanghaiNow() {
  return new Date(Date.now() + 8 * 3600 * 1000).toISOString().replace('Z', '+08:00')
}

async function openApp(browser, viewport) {
  const context = await browser.newContext({ viewport, deviceScaleFactor: 1 })
  await context.addInitScript(token => sessionStorage.setItem('mail-token', token), TOKEN)
  const page = await context.newPage()
  const errors = []
  page.on('pageerror', error => errors.push(String(error)))
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()) })
  page.on('dialog', dialog => dialog.accept())
  await page.goto(BASE, { waitUntil: 'networkidle' })
  await page.waitForSelector('.mail-items article', { timeout: 20000 })
  return { context, page, errors }
}

async function goto(page, label) {
  await page.locator('nav[aria-label="更多功能"] button', { hasText: label }).click()
  await page.waitForTimeout(300)
}

async function openFirstMail(page) {
  await page.locator('nav[aria-label="邮箱文件夹"] button').first().click()
  await page.waitForSelector('.mail-items article', { timeout: 20000 })
  await page.locator('.mail-item .mail-open').first().click()
  await page.waitForSelector('.ai-insight', { timeout: 20000 })
  await page.waitForFunction(() => !document.querySelector('.ai-insight .ai-muted'), null, { timeout: 20000 })
}

;(async () => {
  const executablePath = process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE || findChromium()
  const browser = await chromium.launch({ headless: true, executablePath })
  try {
    const { context, page, errors } = await openApp(browser, { width: 1440, height: 960 })
    await goto(page, '账户设置')
    await page.waitForSelector('.ai-key-settings', { timeout: 20000 })
    await page.locator('.ai-key-settings').scrollIntoViewIfNeeded()
    const initiallyConfigured = await page.locator('.ai-key-status').count() > 0

    // Empty state and the built-in registration guidance.
    await page.locator('.ai-key-settings').scrollIntoViewIfNeeded()
    await page.waitForTimeout(300)
    await page.screenshot({ path: path.join(SHOTS, 'ai-key-settings-empty-desktop.png') })
    await page.locator('.ai-key-guide summary').click()
    await page.locator('.ai-key-guide').scrollIntoViewIfNeeded()
    await page.waitForTimeout(300)
    await page.screenshot({ path: path.join(SHOTS, 'ai-key-guide-desktop.png') })
    const guideLinks = await page.locator('.ai-key-guide a').count()
    await page.locator('.ai-key-guide summary').click()
    await page.waitForTimeout(200)

    // Paste the key, save (a real minimal verification call), never screenshot the input value.
    await page.locator('.ai-key-form input[type="password"]').fill(TEST_KEY)
    await page.locator('.ai-key-form button[type="submit"]').click()
    await page.waitForFunction(() => {
      const success = document.querySelector('.ai-key-settings .ant-alert-success')
      return success && success.textContent.includes('密钥验证通过')
    }, null, { timeout: 120000 })
    const configured = await page.locator('.ai-key-status .ai-key-mask').textContent()
    const provider = await page.locator('.ai-key-status b').textContent()
    await page.locator('.settings-page h1', { hasText: '账户设置' }).scrollIntoViewIfNeeded()
    await page.waitForTimeout(300)
    await page.screenshot({ path: path.join(SHOTS, 'ai-key-settings-configured-desktop.png') })

    // Deep analysis with the user's own key.
    await openFirstMail(page)
    const engineBefore = (await page.locator('.ai-insight .ai-engine').textContent()).trim()
    await page.locator('.ai-insight .primary-action').click()
    await page.waitForFunction(() => {
      const button = document.querySelector('.ai-insight .primary-action')
      return button && !button.disabled && button.textContent.includes('AI 深度研判')
    }, null, { timeout: 120000 })
    const pill = (await page.locator('.ai-insight .risk-pill').textContent()).trim()
    const keywords = await page.locator('.ai-insight .keyword-chip').count()
    const notes = await page.locator('.ai-insight .ai-note').allTextContents()
    const trace = notes.map(value => value.trim()).find(value => value.startsWith('Agent 已调用')) || ''
    const engineAfter = (await page.locator('.ai-insight .ai-engine').textContent()).trim()
    await page.locator('.ai-insight').screenshot({ path: path.join(SHOTS, 'ai-insight-byok-desktop.png') })

    // Delete the key and prove analysis is blocked again.
    await goto(page, '账户设置')
    await page.waitForSelector('.ai-key-status', { timeout: 20000 })
    await page.locator('.ai-key-status button').click()
    await page.waitForFunction(() => {
      const success = document.querySelector('.ai-key-settings .ant-alert-success')
      return success && success.textContent.includes('密钥已删除')
    }, null, { timeout: 30000 })
    const afterDeleteConfigured = await page.locator('.ai-key-status').count() > 0

    // Reset the cached verdict to the free rule baseline so the no-key card is coherent.
    const entryId = await page.evaluate(async () => {
      const response = await fetch('/api/mail?folder=INBOX', { headers: { Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') } })
      const data = await response.json()
      return data.items[0].id
    })
    await page.evaluate(async id => {
      await fetch(`/api/mail/${id}/ai`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') },
        body: JSON.stringify({ mode: 'rules' }),
      })
    }, entryId)
    await openFirstMail(page)
    const noKeyButton = (await page.locator('.ai-insight .primary-action').textContent()).trim()
    const noKeyNote = (await page.locator('.ai-insight .ai-note').first().textContent()).trim()
    await page.locator('.ai-insight').screenshot({ path: path.join(SHOTS, 'ai-insight-nokey-desktop.png') })
    const mobile = await openApp(browser, { width: 390, height: 844 })
    // On phones the secondary sidebar is hidden; settings are reached from the account-space page.
    await mobile.page.locator('.mobile-account-button').click()
    await mobile.page.waitForSelector('.account-space-links', { timeout: 20000 })
    await mobile.page.locator('.account-space-links button', { hasText: '账户设置' }).click()
    await mobile.page.waitForSelector('.ai-key-settings', { timeout: 20000 })
    await mobile.page.locator('.ai-key-settings').scrollIntoViewIfNeeded()
    await mobile.page.waitForTimeout(300)
    await mobile.page.screenshot({ path: path.join(SHOTS, 'ai-key-settings-mobile.png') })
    await mobile.context.close()

    const report = {
      checked_at: shanghaiNow(),
      passed: !initiallyConfigured && guideLinks >= 7 && configured && engineAfter.toLowerCase().includes('deepseek')
        && trace.length > 0 && !afterDeleteConfigured && noKeyButton.includes('配置密钥')
        && errors.length === 0 && mobile.errors.length === 0,
      initially_configured: initiallyConfigured,
      guide_links: guideLinks,
      provider: (provider || '').trim(),
      masked_key: (configured || '').trim(),
      engine_before_deep: engineBefore,
      engine_after_deep: engineAfter,
      pill, keywords,
      agent_trace: trace,
      key_removed: !afterDeleteConfigured,
      no_key_button: noKeyButton,
      no_key_note: noKeyNote,
      consoleErrors: errors,
      mobileConsoleErrors: mobile.errors,
      screenshots: ['ai-key-settings-empty-desktop.png', 'ai-key-guide-desktop.png',
        'ai-key-settings-configured-desktop.png', 'ai-insight-byok-desktop.png',
        'ai-insight-nokey-desktop.png', 'ai-key-settings-mobile.png'],
      note: '密钥由脚本从环境变量读取，未写入仓库、报告或截图；验证通过后已通过界面删除。',
    }
    fs.writeFileSync(REPORT, JSON.stringify(report, null, 2) + '\n', 'utf8')
    console.log(JSON.stringify({
      passed: report.passed, provider: report.provider, maskedKey: report.masked_key,
      engineBefore: report.engine_before_deep, engineAfter: report.engine_after_deep,
      pill: report.pill, keywords: report.keywords, trace: report.agent_trace,
      noKeyButton: report.no_key_button, guideLinks: report.guide_links,
      keyRemoved: report.key_removed, errors: errors.length + mobile.errors.length,
    }, null, 2))
    await context.close()
    process.exit(report.passed ? 0 : 1)
  } finally {
    await browser.close()
  }
})().catch(error => { console.error(error); process.exit(1) })
