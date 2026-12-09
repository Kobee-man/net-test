import { test, expect, type Page } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { resolve } from 'node:path'

const user = { id: 1, email: 'lin@campus.test', displayName: '林知遥', role: 'USER', active: true, banned: false }
const captchaImage = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="220" height="70"><rect width="220" height="70" fill="#f1f3ed"/><text x="32" y="45" font-size="30" letter-spacing="10" fill="#34483b">A7B2C</text></svg>')
const shots = resolve('../docs/screenshots')
const shotPrefix = process.env.MAIL_SCREENSHOT_PREFIX || 'antd'
mkdirSync(shots, { recursive: true })

async function noOverflow(page: Page) {
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy()
}

for (const mobile of [false, true]) {
  const device = mobile ? 'mobile' : 'desktop'
  test(`Ant components ${device}: captcha, validation, error recovery and registration`, async ({ page }) => {
    await page.setViewportSize(mobile ? { width: 390, height: 844 } : { width: 1440, height: 960 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    let challenges = 0, loginCalls = 0, registrations = 0
    let releaseCaptcha!: () => void
    const captchaReady = new Promise<void>(resolve => { releaseCaptcha = resolve })
    await page.route('**/api/**', async route => {
      const path = new URL(route.request().url()).pathname
      let status = 200, body: unknown = {}
      if (path === '/api/auth/captcha') {
        challenges++
        if (challenges === 1) await captchaReady
        body = { id: `challenge-${challenges}`, image: captchaImage }
      } else if (path === '/api/auth/login') {
        loginCalls++
        expect(route.request().postDataJSON()).toMatchObject({ email: 'lin', password: 'Password-123', captchaAnswer: 'A7B2C' })
        status = 400; body = { message: '邮箱或密码不正确' }
      } else if (path === '/api/auth/register') {
        registrations++
        expect(route.request().postDataJSON()).toMatchObject({ displayName: '林知遥', email: 'lin', captchaAnswer: 'A7B2C' })
        body = { user, token: 'synthetic-ui-session' }
      } else if (path === '/api/mail/counts') body = { INBOX: 0, unread: 0 }
      else if (path === '/api/mail') body = { items: [], total: 0, page: 0, pages: 0 }
      else throw new Error('Unexpected API: ' + path)
      await route.fulfill({ status, json: body })
    })
    await page.goto('/')
    await expect(page.getByRole('button', { name: '登录邮箱', exact: true })).toBeDisabled()
    releaseCaptcha()
    await expect(page.getByRole('button', { name: '登录邮箱', exact: true })).toBeEnabled()
    await page.getByRole('button', { name: '登录邮箱', exact: true }).click()
    expect(loginCalls).toBe(0)
    await page.getByLabel('邮箱地址', { exact: true }).fill('lin')
    await page.getByLabel('密码', { exact: true }).fill('Password-123')
    await page.getByLabel('验证码', { exact: true }).fill('A7B2C')
    await noOverflow(page)
    await page.screenshot({ path: resolve(shots, `${shotPrefix}-login-${device}.png`), fullPage: true })
    await page.getByLabel('验证码', { exact: true }).press('Enter')
    await expect(page.getByRole('alert')).toContainText('邮箱或密码不正确')
    await expect(page.getByLabel('验证码', { exact: true })).toHaveValue('')
    expect(challenges).toBe(2)
    await page.getByRole('button', { name: '创建一个', exact: true }).click()
    await page.getByLabel('你的姓名', { exact: true }).fill('林知遥')
    await page.getByLabel('验证码', { exact: true }).fill('A7B2C')
    await page.getByRole('button', { name: '创建邮箱', exact: true }).click()
    await expect(page.getByRole('heading', { name: /收件箱/ })).toBeVisible()
    await expect(page.locator('.ant-empty')).toContainText('这里还没有邮件')
    await noOverflow(page)
    expect(registrations).toBe(1)
    expect(errors).toEqual([])
  })

  test(`Ant components ${device}: composer, contacts and binding provider`, async ({ page }) => {
    await page.setViewportSize(mobile ? { width: 390, height: 844 } : { width: 1440, height: 960 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    const contacts: { id: number; name: string; email: string }[] = []
    let draft: Record<string, unknown> | null = null, sent = false, bindingProvider = ''
    await page.addInitScript(() => sessionStorage.setItem('mail-token', 'synthetic-ui-session'))
    await page.route('**/api/**', async route => {
      const url = new URL(route.request().url()), path = url.pathname, method = route.request().method()
      let status = 200, body: unknown = {}
      if (path === '/api/me') body = user
      else if (path === '/api/mail/counts') body = { INBOX: 0, DRAFTS: draft ? 1 : 0, unread: 0 }
      else if (path === '/api/mail') body = { items: [], total: 0, page: 0, pages: 0 }
      else if (path === '/api/contacts') {
        if (method === 'POST') contacts.push({ id: 1, ...route.request().postDataJSON() })
        body = url.searchParams.has('q') ? [] : contacts
      } else if (path === '/api/drafts') {
        if (method === 'POST') {
          draft = { ...route.request().postDataJSON(), id: 'draft-1', updatedAt: '2026-12-06T05:00:00Z', attachments: [] }
          body = { id: 'draft-1' }
        } else body = draft ? [draft] : []
      } else if (path === '/api/mail/send') {
        expect(route.request().postDataJSON()).toMatchObject({ recipients: 'zhou@campus.test', subject: '周三的实践讨论', draftId: 'draft-1' })
        sent = true; draft = null; body = { status: 'DELIVERED', result: '邮件已送达' }
      } else if (path === '/api/mailbox-bindings') {
        if (method === 'POST') {
          bindingProvider = route.request().postDataJSON().provider
          status = 400; body = { message: '测试连接失败，请检查授权码' }
        } else body = []
      } else if (path === '/api/deliveries') body = []
      else throw new Error('Unexpected API: ' + path)
      await route.fulfill({ status, json: body })
    })
    await page.goto('/')
    await page.getByRole('button', { name: '写邮件', exact: true }).click()
    await expect(page.getByLabel('收件人', { exact: true })).toBeFocused()
    await page.getByLabel('收件人', { exact: true }).fill('zhou@campus.test')
    await page.getByLabel('主题', { exact: true }).fill('周三的实践讨论')
    await page.getByLabel('邮件正文', { exact: true }).fill('予安，\n\n周三下午一起整理实践记录。\n\n知遥')
    await page.getByRole('button', { name: '插入链接', exact: true }).click()
    await expect(page.getByLabel('链接地址', { exact: true })).toBeFocused()
    await page.getByLabel('链接文字', { exact: true }).fill('实践记录')
    await page.getByLabel('链接地址', { exact: true }).fill('https://example.com/notes')
    await page.getByRole('button', { name: '插入到正文', exact: true }).click()
    await page.getByRole('button', { name: '预览正文', exact: true }).click()
    await expect(page.getByRole('link', { name: '实践记录', exact: true })).toHaveAttribute('href', 'https://example.com/notes')
    await expect(page.getByRole('button', { name: '保存草稿', exact: true })).toBeInViewport()
    await noOverflow(page)
    await page.screenshot({ path: resolve(shots, `${shotPrefix}-compose-${device}.png`), fullPage: true })
    await page.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect(page.getByRole('status')).toContainText('草稿已保存')
    await page.getByRole('button', { name: '关闭并保存草稿', exact: true }).click()
    await page.getByRole('button', { name: /草稿箱/ }).click()
    await page.locator('.mail-open').click()
    await expect(page.getByLabel('主题', { exact: true })).toHaveValue('周三的实践讨论')
    await page.getByRole('button', { name: '发送邮件', exact: true }).click()
    await expect(page.getByRole('dialog')).toHaveCount(0)
    expect(sent).toBeTruthy()
    await page.locator(mobile ? '.mobile-account-button' : '.account-space-entry').click()
    await page.getByRole('navigation', { name: '个人账户功能' }).getByRole('button', { name: /通讯录/ }).click()
    await page.getByLabel('姓名', { exact: true }).fill('周予安')
    await page.getByLabel('邮箱地址', { exact: true }).fill('zhou@campus.test')
    await page.getByRole('button', { name: '添加联系人', exact: true }).click()
    await expect(page.locator('.contact-card')).toContainText('周予安')
    await page.locator(mobile ? '.mobile-account-button' : '.account-space-entry').click()
    await page.getByRole('navigation', { name: '个人账户功能' }).getByRole('button', { name: /账户设置/ }).click()
    await expect(page.getByLabel('校园账号邮箱')).toHaveAttribute('readonly', '')
    await page.getByRole('combobox', { name: '邮箱服务商' }).focus()
    await page.locator('.provider-field .ant-select-selector').click()
    await page.locator('.ant-select-item-option-content').filter({ hasText: '163 邮箱' }).click()
    await expect(page.locator('.ant-select-selection-item')).toHaveText('163 邮箱')
    await expect(page.locator('.ant-select-dropdown')).toBeHidden()
    await page.getByLabel('外部邮箱地址', { exact: true }).fill('synthetic@163.com')
    await page.getByLabel('授权码 / 应用专用密码').fill('synthetic-code')
    await page.getByRole('button', { name: '验证并绑定', exact: true }).click()
    await expect(page.locator('.external-settings').getByRole('alert')).toContainText('测试连接失败')
    await expect(page.getByLabel('授权码 / 应用专用密码')).toHaveValue('')
    expect(bindingProvider).toBe('163')
    await noOverflow(page)
    await expect(page.locator('.toast-message')).toBeHidden()
    await page.locator('.utility-page').evaluate(element => { element.scrollTop = 0 })
    await page.screenshot({ path: resolve(shots, `${shotPrefix}-settings-${device}.png`), fullPage: true })
    expect(errors).toEqual([])
  })
}
