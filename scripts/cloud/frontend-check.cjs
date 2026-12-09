// Public page smoke check. No login, user data access or outgoing mail.
const { chromium, expect } = require('../../frontend/node_modules/@playwright/test')
const { createHash, X509Certificate } = require('node:crypto')
const fs = require('node:fs')
const https = require('node:https')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const reportPath = process.argv[2]
const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'))
const expected = new X509Certificate(fs.readFileSync(path.join(root, 'docs/cloud-server.crt'))).fingerprint256.replaceAll(':', '').toLowerCase()
const base = report.url

async function verifyCertificate() {
  await new Promise((resolve, reject) => {
    const request = https.get(base + '/api/health', { rejectUnauthorized: false, timeout: 10000 }, response => {
      const raw = response.socket.getPeerCertificate().raw
      if (!raw || createHash('sha256').update(raw).digest('hex') !== expected) {
        response.destroy(); reject(new Error('Cloud certificate mismatch')); return
      }
      response.resume()
      response.on('end', () => response.statusCode === 200 ? resolve() : reject(new Error('Cloud health failed')))
    })
    request.on('error', reject)
    request.on('timeout', () => request.destroy(new Error('Cloud check timed out')))
  })
}

async function main() {
  await verifyCertificate()
  const cached = path.join(process.env.LOCALAPPDATA || '', 'ms-playwright/chromium-1223/chrome-win64/chrome.exe')
  const browser = await chromium.launch({ headless: true, ...(fs.existsSync(cached) ? { executablePath: cached } : {}) })
  const checks = []
  try {
    for (const mobile of [false, true]) {
      // Certificate trust exception applies only to this verified host and browser context.
      const context = await browser.newContext({ ignoreHTTPSErrors: true,
        viewport: mobile ? { width: 390, height: 844 } : { width: 1440, height: 960 }, reducedMotion: 'reduce' })
      try {
        const page = await context.newPage(), errors = [], assetChecks = []
        page.on('pageerror', error => errors.push(error.message))
        page.on('response', response => {
          const url = new URL(response.url())
          if (url.origin === base && url.pathname.startsWith('/assets/')) {
            assetChecks.push((async () => {
              if (response.status() !== 200) throw new Error('Cloud static response failed')
              const expectedHash = report.artifacts_sha256['web' + url.pathname]
              if (!expectedHash || createHash('sha256').update(await response.body()).digest('hex') !== expectedHash)
                throw new Error('Browser loaded stale static code')
            })())
          }
        })
        const [first] = await Promise.all([
          page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/captcha'),
          page.goto(base, { waitUntil: 'networkidle' }),
        ])
        expect(first.status()).toBe(200)
        const challenge = await first.json()
        await expect(page.getByRole('heading', { name: '登录校园邮箱', exact: true })).toBeVisible()
        await expect(page.locator('.eyebrow')).toHaveCount(0)
        const image = page.getByAltText('图形验证码', { exact: true })
        await image.evaluate(el => el.decode())
        expect(await image.evaluate(el => [el.naturalWidth, el.naturalHeight])).toEqual([220, 70])
        const [next] = await Promise.all([
          page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/captcha'),
          page.locator('.captcha-refresh').click(),
        ])
        expect(next.status()).toBe(200)
        expect((await next.json()).id).not.toBe(challenge.id)
        await image.evaluate(el => el.decode())
        await expect(page.getByRole('alert')).toHaveCount(0)
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy()
        const typography = await page.locator('#email-hint').evaluate(el => ({
          helper_font_size: parseFloat(getComputedStyle(el).fontSize),
          input_font_size: parseFloat(getComputedStyle(document.querySelector('input')).fontSize),
        }))
        expect(typography.helper_font_size).toBeGreaterThanOrEqual(12)
        expect(typography.input_font_size).toBeGreaterThanOrEqual(14)
        await Promise.all(assetChecks)
        expect(errors).toEqual([])
        const screenshot = 'docs/screenshots/cloud-unslop-login-' + (mobile ? 'mobile' : 'desktop') + '.png'
        await page.screenshot({ path: path.join(root, screenshot), fullPage: true, animations: 'disabled' })
        checks.push({ viewport: mobile ? 'mobile' : 'desktop', login_page: true,
          initial_captcha_status: 200, refresh_captcha_status: 200, captcha_png_decoded: true,
          new_challenge: true, loaded_asset_hashes_verified: true, page_errors: 0, horizontal_overflow: false,
          ...typography, screenshot })
      } finally { await context.close() }
    }
  } finally { await browser.close() }
  report.browser_verification = { passed: true, certificate_sha256: expected, checks,
    authenticated_login_exercised: false, credentials_used: false, external_mail_sent: false }
  fs.writeFileSync(reportPath, JSON.stringify(report, null, 2) + '\n')
  console.log('Cloud desktop/mobile frontend checks passed; no login or mail sent.')
}
main().catch(error => { console.error(error.message); process.exitCode = 1 })
