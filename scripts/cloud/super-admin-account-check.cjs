// Verify the explicitly requested account through normal CAPTCHA login, then read-only admin views.
const { chromium, expect } = require('../../frontend/node_modules/@playwright/test')
const fs = require('node:fs')
const path = require('node:path')
const root = path.resolve(__dirname, '../..')
const reportPath = path.join(root, 'docs/超管云端创建验收.json')
const report = JSON.parse(fs.readFileSync(reportPath, 'utf8'))
const work = path.join(root, 'data/super-admin-cloud-' + report.release)
const challengePath = path.join(work, 'private-login-challenge.json')

async function main() {
  const executablePath = path.join(process.env.LOCALAPPDATA, 'ms-playwright/chromium-1223/chrome-win64/chrome.exe')
  const browser = await chromium.launch({ headless: true, executablePath })
  try {
    const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
    const page = await context.newPage(), errors = []
    page.on('pageerror', e => errors.push(e.message))
    const [response] = await Promise.all([
      page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/captcha'),
      page.goto('https://1.15.57.131/', { waitUntil: 'networkidle' }),
    ])
    if (response.status() !== 200) throw new Error('Public CAPTCHA unavailable')
    const challenge = await response.json()
    if (process.argv[2] === '--prepare') {
      fs.writeFileSync(challengePath, JSON.stringify(challenge))
      fs.writeFileSync(path.join(work, 'private-login-challenge.png'), Buffer.from(challenge.image.split(',')[1], 'base64'))
      process.stdout.write('Normal login challenge saved privately. No credential or token logged.\n')
      return
    }
    if (!/^[A-Z0-9]{5}$/.test(process.argv[2] || '')) throw new Error('Supply the five characters from the saved image')
    const credentials = JSON.parse(fs.readFileSync(path.join(work, 'private-credentials.json'), 'utf8'))
    const savedChallenge = JSON.parse(fs.readFileSync(challengePath, 'utf8'))
    const role = await page.evaluate(async ({ credentials, challenge, answer }) => {
      const response = await fetch('/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ...credentials, captchaId: challenge.id, captchaAnswer: answer }) })
      const result = await response.json()
      if (!response.ok) throw new Error(result.message || 'Login failed')
      sessionStorage.setItem('mail-token', result.token)
      return result.user.role
    }, { credentials, challenge: savedChallenge, answer: process.argv[2] })
    if (role !== 'SUPER_ADMIN') throw new Error('Unexpected login role')
    await page.reload({ waitUntil: 'networkidle' })
    await page.getByRole('navigation', { name: '更多功能' }).getByRole('button', { name: '超管空间', exact: true }).click()
    const space = page.getByRole('region', { name: '超管空间', exact: true })
    await expect(space.getByRole('heading', { name: /超管空间/ })).toBeVisible()
    await expect(space.locator('.metrics')).toContainText('系统用户')
    await expect(space.getByRole('img', { name: /折线图/ })).toBeVisible()
    await expect(space.getByRole('alert')).toHaveCount(0)
    const checks = await page.evaluate(async () => {
      const statuses = {}
      for (const name of ['overview', 'users', 'mails', 'audit']) {
        const response = await fetch('/api/super-admin/' + name, { headers: { Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') } })
        statuses[name] = response.status
      }
      return statuses
    })
    if (Object.values(checks).some(code => code !== 200)) throw new Error('A superadmin read endpoint failed')
    if (errors.length) throw new Error('Browser errors encountered')
    await page.screenshot({ path: path.join(work, 'private-cloud-dashboard.png'), animations: 'disabled' })
    const logout = await page.evaluate(async () => {
      const response = await fetch('/api/auth/logout', { method: 'POST', headers: { Authorization: 'Bearer ' + sessionStorage.getItem('mail-token') } })
      sessionStorage.removeItem('mail-token')
      return response.status
    })
    if (logout !== 200) throw new Error('Verification session logout failed')
    report.browser_verification = { passed: true, checked_at_utc: new Date().toISOString(), normal_captcha_login: true, role: 'SUPER_ADMIN', dashboard_visible: true, readonly_endpoints: checks, page_errors: 0, verification_session_logged_out: true, live_users_or_mails_modified: false, credentials_or_tokens_in_report: false }
    fs.writeFileSync(reportPath, JSON.stringify(report, null, 2) + '\n')
    fs.unlinkSync(challengePath)
    fs.unlinkSync(path.join(work, 'private-login-challenge.png'))
    process.stdout.write('SUPER ADMIN ACCOUNT VERIFIED: normal CAPTCHA/password login; dashboard and four read endpoints200; verification session logged out.\n')
  } finally { await browser.close() }
}
main().catch(e => { process.stderr.write(e.message + '\n'); process.exitCode = 1 })
