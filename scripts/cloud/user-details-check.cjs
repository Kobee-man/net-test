// Normal login followed by read-only detail verification; never logs credentials or mailbox data.
const { chromium, expect } = require('../../frontend/node_modules/@playwright/test')
const { createHash } = require('node:crypto')
const fs = require('node:fs')
const https = require('node:https')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const reportPath = path.join(root, 'docs/超管用户详情云端验收.json')
const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'))
const original = JSON.parse(fs.readFileSync(path.join(root, 'docs/超管云端创建验收.json'), 'utf8'))
const work = path.join(root, 'data/user-details-cloud-' + report.release)
const challengeFile = path.join(work, 'private-challenge.json')
const imageFile = path.join(work, 'private-challenge.png')
const fingerprint = 'a535198bbcb07f5df04d5a1b4c244baeb63903749d06b7da3b5b1f244722cadf'

async function verifyCertificate() {
  await new Promise((resolve, reject) => {
    const request = https.get('https://1.15.57.131/api/health', { rejectUnauthorized: false, timeout: 10000 }, response => {
      const raw = response.socket.getPeerCertificate().raw
      if (!raw || createHash('sha256').update(raw).digest('hex') !== fingerprint) {
        response.destroy(); reject(new Error('Server certificate changed')); return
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
  const browser = await chromium.launch({ headless: true, executablePath: path.join(process.env.LOCALAPPDATA, 'ms-playwright/chromium-1223/chrome-win64/chrome.exe') })
  let context
  try {
    context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
    const page = await context.newPage(), errors = []
    page.on('pageerror', error => errors.push(error.message))
    const [response] = await Promise.all([
      page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/captcha'),
      page.goto('https://1.15.57.131/', { waitUntil: 'networkidle' }),
    ])
    if (response.status() !== 200) throw new Error('CAPTCHA unavailable')
    if (process.argv[2] === '--prepare') {
      const challenge = await response.json()
      fs.writeFileSync(challengeFile, JSON.stringify(challenge))
      fs.writeFileSync(imageFile, Buffer.from(challenge.image.split(',')[1], 'base64'))
      process.stdout.write('Normal challenge prepared in private deployment directory.\n')
      return
    }
    if (!/^[A-Z0-9]{5}$/.test(process.argv[2] || '')) throw new Error('Supply saved CAPTCHA characters')
    const credentials = JSON.parse(fs.readFileSync(path.join(root, 'data/super-admin-cloud-' + original.release, 'private-credentials.json'), 'utf8'))
    const challenge = JSON.parse(fs.readFileSync(challengeFile, 'utf8'))
    await page.evaluate(async ({ credentials, challenge, answer }) => {
      const response = await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ...credentials, captchaId: challenge.id, captchaAnswer: answer }) })
      const result = await response.json()
      if (!response.ok || result.user?.role !== 'SUPER_ADMIN') throw new Error('Superadmin login failed')
      sessionStorage.setItem('mail-token', result.token)
    }, { credentials, challenge, answer: process.argv[2] })
    try {
      await page.reload({ waitUntil: 'networkidle' })
      await page.getByRole('navigation', { name: '更多功能' }).getByRole('button', { name: '超管空间', exact: true }).click()
      const space = page.getByRole('region', { name: '超管空间', exact: true })
      await expect(space.getByRole('heading', { name: /超管空间/ })).toBeVisible()
      const summary = await page.evaluate(async () => {
        const headers = { Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') }
        const list = await fetch('/api/super-admin/users', { headers }).then(r => r.json())
        const target = list.items.find(user => user.binding_count > 0) || list.items[0]
        const response = await fetch('/api/super-admin/users/' + target.id, { headers })
        const body = await response.text(), detail = JSON.parse(body)
        if (response.status !== 200 || detail.account.id !== target.id) throw new Error('User detail failed')
        if (/password|encrypted|secret|token/i.test(body)) throw new Error('Sensitive field in response')
        return { id: target.id, count: detail.bindings.length, validConfiguration: detail.bindings.every(b => b.email && b.smtp_host && b.smtp_port && b.imap_host && b.imap_port) }
      })
      const row = space.locator('tbody tr').filter({ has: page.locator('small').filter({ hasText: new RegExp(' · #' + summary.id + '$') }) })
      await row.getByRole('button', { name: '查看详情', exact: true }).click()
      const detail = page.getByRole('dialog', { name: '用户详情', exact: true })
      await expect(detail.getByRole('region', { name: '本站账户信息' })).toBeVisible()
      await expect(detail.locator('.binding-detail')).toHaveCount(summary.count)
      if (!summary.validConfiguration) throw new Error('Bound configuration incomplete')
      await page.screenshot({ path: path.join(work, 'private-detail-desktop.png'), animations: 'disabled' })
      await page.setViewportSize({ width: 390, height: 844 })
      await detail.evaluate(e => { e.scrollTop = 0 })
      expect(await detail.evaluate(e => e.scrollWidth <= e.clientWidth)).toBeTruthy()
      await page.screenshot({ path: path.join(work, 'private-detail-mobile.png'), animations: 'disabled' })
      await detail.getByRole('button', { name: '关闭详情' }).click()
      await expect(detail).not.toBeVisible()
      if (errors.length) throw new Error('Browser errors encountered')
      report.browser_verification = { passed: true, normal_existing_account_login: true, pinned_certificate: true,
        detail_endpoint_status: 200, actual_bound_mailboxes_present: summary.count > 0,
        binding_count_matches_ui: true, smtp_imap_configuration_present: summary.count > 0 ? true : null,
        bound_configuration_case: summary.count > 0 ? 'verified with existing cloud binding' : 'not exercised; selected cloud account has no bindings', credentials_excluded: true,
        desktop_and_mobile_checked: true, mobile_overflow: false, page_errors: 0,
        real_user_or_mail_changes: false, external_mail_sent: false }
    } finally {
      const loggedOut = await page.evaluate(async () => {
        const response = await fetch('/api/auth/logout', { method: 'POST', headers: { Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') } })
        sessionStorage.removeItem('mail-token')
        return response.ok
      })
      if (!loggedOut) throw new Error('Verification session logout failed')
    }
    report.browser_verification.verification_session_logged_out = true
    fs.writeFileSync(reportPath, JSON.stringify(report, null, 2) + '\n')
    fs.unlinkSync(challengeFile); fs.unlinkSync(imageFile)
    process.stdout.write('CLOUD USER DETAILS VERIFIED: existing account, detail endpoint/UI, private credential exclusion, desktop/mobile and logout; bound configuration coverage recorded separately.\n')
  } finally { await browser.close() }
}
main().catch(error => { process.stderr.write(error.message + '\n'); process.exitCode = 1 })
