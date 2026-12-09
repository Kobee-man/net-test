import { test, expect } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { resolve } from 'node:path'

for (const mobile of [false, true]) {
  test('account space: ' + (mobile ? 'mobile' : 'desktop') + ' avatar navigation and logout', async ({ page }) => {
    await page.setViewportSize(mobile ? { width: 390, height: 844 } : { width: 1440, height: 960 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    let logoutCalls = 0
    const user = { id: 1, email: 'profile-check@campus.test', displayName: '账户空间验收', role: 'USER', active: true }
    await page.addInitScript(() => sessionStorage.setItem('mail-token', 'synthetic-account-space-session'))
    await page.route('**/api/**', async route => {
      const path = new URL(route.request().url()).pathname
      let status = 200, body: unknown = {}
      if (path === '/api/me') body = user
      else if (path === '/api/mail/counts') body = { INBOX: 0, SENT: 0, unread: 0 }
      else if (path === '/api/mail') body = { items: [], total: 0, pages: 0, page: 0 }
      else if (['/api/contacts', '/api/mailbox-bindings', '/api/deliveries'].includes(path)) body = []
      else if (path === '/api/auth/logout') {
        expect(route.request().method()).toBe('POST')
        expect(route.request().headers().authorization).toBe('Bearer synthetic-account-space-session')
        logoutCalls++
        if (logoutCalls === 1) { status = 503; body = { message: '退出暂未成功，请重试' } }
        else body = { ok: true }
      } else if (path === '/api/auth/captcha') {
        body = { id: 'ui-only-challenge', image: 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLbtAAAAABJRU5ErkJggg==', expiresAt: Date.now() + 180000 }
      } else throw new Error('Unexpected API path: ' + path)
      await route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    })
    await page.goto('/')
    await expect(page.getByRole('heading', { name: /收件箱/ })).toBeVisible()
    await expect(page.getByRole('button', { name: '退出登录', exact: true })).toHaveCount(0)
    const entry = page.locator(mobile ? '.mobile-account-button' : '.account-space-entry')
    await expect(entry).toHaveAccessibleName('进入个人账户空间')
    await entry.locator('.user-avatar').click()
    const space = page.getByRole('region', { name: '个人账户空间', exact: true })
    await expect(space).toBeVisible()
    await expect(space).toContainText(user.email)
    await expect(space.getByRole('button', { name: '账户管理' })).toHaveCount(0)
    await expect(space.getByRole('button', { name: '退出登录', exact: true })).toBeVisible()
    await space.getByRole('button', { name: /账户设置/ }).click()
    await expect(page.getByRole('heading', { name: '账户设置', exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '退出登录', exact: true })).toHaveCount(0)
    await entry.click()
    await space.getByRole('button', { name: /通讯录/ }).click()
    await expect(page.getByRole('heading', { name: /通讯录/ })).toBeVisible()
    await entry.focus()
    await page.keyboard.press('Enter')
    await expect(space).toBeVisible()
    await expect(space.getByRole('button', { name: '退出登录', exact: true })).toBeInViewport()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy()
    mkdirSync(resolve('../docs/screenshots'), { recursive: true })
    await page.screenshot({ path: resolve('../docs/screenshots', 'account-space-' + (mobile ? 'mobile' : 'desktop') + '.png'), fullPage: true, animations: 'disabled' })
    await space.getByRole('button', { name: '退出登录', exact: true }).click()
    await expect(page.getByRole('alert')).toContainText('退出暂未成功')
    await expect(space).toBeVisible()
    expect(await page.evaluate(() => sessionStorage.getItem('mail-token'))).toBe('synthetic-account-space-session')
    await space.getByRole('button', { name: '退出登录', exact: true }).click()
    await expect(page.getByRole('heading', { name: '登录校园邮箱', exact: true })).toBeVisible()
    expect(await page.evaluate(() => sessionStorage.getItem('mail-token'))).toBeNull()
    expect(logoutCalls).toBe(2)
    expect(errors).toEqual([])
  })
}
