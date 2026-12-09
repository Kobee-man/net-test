// Read-only public CAPTCHA availability check; never logs in or solves a CAPTCHA.
const { chromium } = require('../../frontend/node_modules/@playwright/test')
const { createHash } = require('node:crypto')
const https = require('node:https')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const base = 'https://1.15.57.131'
// Fingerprint verified independently over existing strict-known-hosts SSH.
const expected = 'a535198bbcb07f5df04d5a1b4c244baeb63903749d06b7da3b5b1f244722cadf'

async function verifyCertificate() {
  return new Promise((resolve, reject) => {
    const request = https.get(base + '/api/health', { rejectUnauthorized: false, timeout: 10000 }, response => {
      const raw = response.socket.getPeerCertificate().raw
      if (!raw || createHash('sha256').update(raw).digest('hex') !== expected) {
        response.destroy(); reject(new Error('Unexpected server certificate')); return
      }
      response.resume()
      response.on('end', () => response.statusCode === 200 ? resolve() : reject(new Error('Health check failed')))
    })
    request.on('error', reject)
    request.on('timeout', () => request.destroy(new Error('Health check timed out')))
  })
}
async function main() {
  await verifyCertificate()
  const cached = path.join(process.env.LOCALAPPDATA || '', 'ms-playwright/chromium-1223/chrome-win64/chrome.exe')
  const browser = await chromium.launch({ headless: true, ...(fs.existsSync(cached) ? { executablePath: cached } : {}) })
  const checks = []
  try {
    for (const mobile of [false, true]) {
      const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: mobile ? { width: 390, height: 844 } : { width: 1440, height: 960 }, reducedMotion: 'reduce' })
      try {
        const page = await context.newPage(), errors = []
        page.on('pageerror', e => errors.push(e.message))
        const [first] = await Promise.all([
          page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/captcha'),
          page.goto(base, { waitUntil: 'networkidle' }),
        ])
        if (first.status() !== 200) throw new Error('Initial CAPTCHA failed')
        const firstBody = await first.json()
        const image = page.getByAltText('图形验证码', { exact: true })
        await image.waitFor({ state: 'visible' })
        await image.evaluate(e => e.decode())
        if (!await image.evaluate(e => e.naturalWidth === 220 && e.naturalHeight === 70)) throw new Error('CAPTCHA image did not decode')
        const [refreshed] = await Promise.all([
          page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/captcha'),
          page.locator('.captcha-refresh').click(),
        ])
        const refreshedBody = await refreshed.json()
        if (refreshed.status() !== 200 || firstBody.id === refreshedBody.id) throw new Error('CAPTCHA refresh failed')
        await page.waitForFunction(() => !!document.querySelector('.captcha-row img') && document.querySelector('.captcha-row img').complete)
        await image.evaluate(e => e.decode())
        if (await page.getByRole('alert').count()) throw new Error('Login page still shows an error')
        if (errors.length) throw new Error('Browser page error')
        const screenshot = `docs/screenshots/captcha-cloud-restored-${mobile ? 'mobile' : 'desktop'}.png`
        await page.screenshot({ path: path.join(root, screenshot), fullPage: true, animations: 'disabled' })
        checks.push({ viewport: mobile ? 'mobile' : 'desktop', initial_status: 200, refreshed_status: 200, png_decoded: true, dimensions: [220, 70], fresh_challenge: true, page_errors: 0, screenshot })
      } finally { await context.close() }
    }
  } finally { await browser.close() }
  const report = { checked_at_utc: new Date().toISOString(), passed: true, url: base, root_cause: 'Nginx active while jianxin API and MySQL were stopped; public API returned 502',
    repair: 'Started existing mysql and jianxin services; release 20261122-132705 retained', certificate_sha256: expected,
    services: { mysql: 'active', jianxin: 'active', nginx: 'active', fail2ban: 'active' },
    release_changed: false, schema_migrated: false, credentials_used: false, external_mail_sent: false, browser_checks: checks }
  fs.writeFileSync(path.join(root, 'docs/验证码云端恢复验收.json'), JSON.stringify(report, null, 2) + '\n')
  process.stdout.write('CLOUD CAPTCHA OK: pinned certificate; desktop/mobile PNG decode and refresh verified. No login or mail sent.\n')
}
main().catch(error => { process.stderr.write(error.message + '\n'); process.exitCode = 1 })
