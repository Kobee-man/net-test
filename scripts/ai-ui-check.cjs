/**
 * Browser acceptance for the AI assessment panel (desktop + mobile).
 *
 * Uses a pre-issued session token so the check does not need to solve a CAPTCHA; it still exercises the
 * real Vite app, real API and real MySQL data. Writes screenshots and a machine-readable report.
 *
 * Run: cd frontend && node ..\scripts\ai-ui-check.cjs   (requires AI_TOKEN)
 */
const path = require('path')
const fs = require('fs')
const { chromium } = require(path.join(__dirname, '..', 'frontend', 'node_modules', '@playwright', 'test'))

const BASE = process.env.AI_BASE_URL || 'http://127.0.0.1:5173'
const TOKEN = process.env.AI_TOKEN
const SHOTS = path.join(__dirname, '..', 'docs', 'screenshots')
const REPORT = path.join(__dirname, '..', 'docs', 'AI研判界面验收.json')

if (!TOKEN) {
  console.error('AI_TOKEN is required')
  process.exit(2)
}
fs.mkdirSync(SHOTS, { recursive: true })

/** Reuse an already installed Chromium when the bundled one is missing (offline machines). */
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
  const now = new Date()
  return new Date(now.getTime() + 8 * 3600 * 1000).toISOString().replace('Z', '+08:00')
}

async function run(browser, label, viewport) {
  const context = await browser.newContext({ viewport, deviceScaleFactor: 1 })
  await context.addInitScript(token => sessionStorage.setItem('mail-token', token), TOKEN)
  const page = await context.newPage()
  const errors = []
  page.on('pageerror', error => errors.push(String(error)))
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()) })

  await page.goto(BASE, { waitUntil: 'networkidle' })
  await page.waitForSelector('.mail-items article', { timeout: 20000 })
  const badge = ((await page.locator('.mail-item .risk-flag').first().textContent().catch(() => '')) || '').trim()
  await page.screenshot({ path: path.join(SHOTS, `ai-risk-list-${label}.png`) })

  await page.locator('.mail-item .mail-open').first().click()
  await page.waitForSelector('.ai-insight .risk-pill', { timeout: 20000 })
  await page.waitForFunction(() => !document.querySelector('.ai-insight .ai-muted'), null, { timeout: 20000 })
  const pill = ((await page.locator('.ai-insight .risk-pill').textContent()) || '').trim()
  const summary = ((await page.locator('.ai-insight .ai-summary').textContent()) || '').trim()
  const engine = ((await page.locator('.ai-insight .ai-engine').textContent()) || '').trim()
  const keywords = await page.locator('.ai-insight .keyword-chip').allTextContents()
  const reasons = await page.locator('.ai-insight .ai-reasons li').allTextContents()
  const card = page.locator('.ai-insight')
  await card.scrollIntoViewIfNeeded()
  await page.waitForTimeout(400)
  await page.screenshot({ path: path.join(SHOTS, `ai-insight-${label}.png`) })
  await card.screenshot({ path: path.join(SHOTS, `ai-insight-card-${label}.png`) })

  await page.locator('.ai-insight .primary-action').click()
  await page.waitForFunction(() => {
    const button = document.querySelector('.ai-insight .primary-action')
    return button && !button.disabled && button.textContent.includes('AI 深度研判')
  }, null, { timeout: 90000 })
  const note = ((await page.locator('.ai-insight .ai-note').first().textContent().catch(() => '')) || '').trim()
  const notes = await page.locator('.ai-insight .ai-note').allTextContents()
  const agentTrace = notes.map(value => value.trim()).find(value => value.startsWith('Agent 已调用')) || ''
  await page.waitForTimeout(300)
  await card.screenshot({ path: path.join(SHOTS, `ai-insight-deep-${label}.png`) })

  await context.close()
  return {
    label, viewport, badge, pill, summary, engine,
    keywords: keywords.map(value => value.replace(/\s+/g, ' ').trim()),
    reasons: reasons.map(value => value.trim()).filter(Boolean),
    deepNote: note,
    agentTrace,
    consoleErrors: errors,
    screenshots: [`ai-risk-list-${label}.png`, `ai-insight-${label}.png`,
      `ai-insight-card-${label}.png`, `ai-insight-deep-${label}.png`],
  }
}

;(async () => {
  const executablePath = process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE || findChromium()
  const browser = await chromium.launch({ headless: true, executablePath })
  try {
    const desktop = await run(browser, 'desktop', { width: 1440, height: 960 })
    const mobile = await run(browser, 'mobile', { width: 390, height: 844 })
    const report = {
      checked_at: shanghaiNow(),
      base_url: BASE,
      passed: [desktop, mobile].every(item => item.pill && item.keywords.length > 0 && item.consoleErrors.length === 0),
      desktop, mobile,
      scope: 'Local Vite app + real backend + project MySQL, synthetic mailbox; no real external mailbox was contacted.',
    }
    fs.writeFileSync(REPORT, JSON.stringify(report, null, 2) + '\n', 'utf8')
    console.log(JSON.stringify({
      passed: report.passed,
      desktop: { badge: desktop.badge, pill: desktop.pill, engine: desktop.engine,
        keywords: desktop.keywords.length, trace: desktop.agentTrace, errors: desktop.consoleErrors.length },
      mobile: { badge: mobile.badge, pill: mobile.pill, engine: mobile.engine,
        keywords: mobile.keywords.length, trace: mobile.agentTrace, errors: mobile.consoleErrors.length },
      deepNote: desktop.deepNote,
    }, null, 2))
    process.exit(report.passed ? 0 : 1)
  } finally {
    await browser.close()
  }
})().catch(error => { console.error(error); process.exit(1) })
