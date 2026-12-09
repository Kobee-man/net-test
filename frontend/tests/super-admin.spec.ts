import { test, expect } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { resolve } from 'node:path'

for (const mobile of [false, true]) {
  test(`super admin ${mobile ? 'mobile' : 'desktop'} metrics, ban, unban, restore and audit`, async ({ page }) => {
    await page.setViewportSize(mobile ? { width: 390, height: 844 } : { width: 1440, height: 1100 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    const errors: string[] = [], actions: string[] = []
    page.on('pageerror', e => errors.push(e.message))
    let banned = false, restored = false, rejectFirst = true, overviewReads = 0, detailReads = 0
    await page.clock.install()
    await page.addInitScript(() => sessionStorage.setItem('mail-token', 'synthetic-super-admin-session'))
    await page.route('**/api/**', async route => {
      const url = new URL(route.request().url()), path = url.pathname, method = route.request().method()
      let body: unknown = {}, status = 200
      if (path === '/api/me') body = { id: 1, email: 'observer@campus.test', displayName: '系统管理员', role: 'SUPER_ADMIN', active: true }
      else if (path === '/api/mail/counts') body = {}
      else if (path === '/api/mail') body = { items: [], total: 0, pages: 0, page: 0 }
      else if (path === '/api/super-admin/overview') {
        overviewReads++
        const days = Number(url.searchParams.get('days') || 7)
        body = { totals: { users: 126, enabledUsers: banned ? 122 : 123, bannedUsers: banned ? 4 : 3, messages: 2846, mailboxCopies: 4918, trash: restored ? 71 : 72, bindings: 39, attachments: 318, attachmentBytes: 182453821, drafts: 24 }, updatedAt: '2026-11-23T13:00:00Z',
          trend: Array.from({ length: days }, (_, i) => ({ date: new Date(Date.UTC(2026, 10, 23 - days + 1 + i)).toISOString().slice(0, 10), messages: 36 + i * 7 % 54, submissions: 17 + i * 5 % 43, users: 2 + i % 6 })),
          folders: [{ label: 'INBOX', total: restored ? 3127 : 3126 }, { label: 'SENT', total: 1720 }, { label: 'TRASH', total: restored ? 71 : 72 }],
          deliveryStatuses: [{ label: 'DELIVERED', total: 1536 }, { label: 'ACCEPTED', total: 184 }, { label: 'FAILED', total: 8 }, { label: 'UNKNOWN', total: 2 }],
          topStorage: [{ label: 'chen@campus.test', total: 67108864 }, { label: 'lin@campus.test', total: 48234496 }, { label: 'zhou@campus.test', total: 28311552 }] }
      } else if (path === '/api/super-admin/users/2') {
        detailReads++
        if (detailReads === 1) { status = 503; body = { message: '模拟详情加载失败，请重试' } }
        else body = { account: { id: 2, email: 'chen@campus.test', display_name: '陈同学', role: 'USER', active: true, banned, created_at: '2026-11-20T08:00:00Z' },
          usage: { mailboxCopies: 186, drafts: 3, attachments: 12, attachmentBytes: 67108864, bindings: 2 },
          folders: [{ label: 'INBOX', total: 150 }, { label: 'SENT', total: 30 }, { label: 'TRASH', total: 6 }], deliveryStatuses: [{ label: 'ACCEPTED', total: 20 }],
          bindings: [
            { id: 20, email: 'synthetic-primary@qq.com', provider: 'qq', active: true, smtp_host: 'smtp.qq.com', smtp_port: 465, smtp_implicit_tls: true, imap_host: 'imap.qq.com', imap_port: 993, auto_sync_enabled: true, sync_failures: 0, last_sync_at: '2026-11-23T13:00:00Z', sync_result: '同步完成' },
            { id: 21, email: 'synthetic-secondary@163.com', provider: '163', active: false, smtp_host: 'smtp.163.com', smtp_port: 587, smtp_implicit_tls: false, imap_host: 'imap.163.com', imap_port: 993, auto_sync_enabled: false, sync_failures: 2, last_sync_at: null, sync_result: null },
          ] }
      } else if (path === '/api/super-admin/users/1') body = { account: { id: 1, email: 'observer@campus.test', display_name: '系统管理员', role: 'SUPER_ADMIN', active: true, banned: false }, usage: { mailboxCopies: 0, drafts: 0, attachments: 0, attachmentBytes: 0, bindings: 0 }, bindings: [], folders: [], deliveryStatuses: [] }
      else if (path === '/api/super-admin/users/2/ban' && method === 'PATCH') {
        const input = route.request().postDataJSON(); expect(input.reason).toBe('人工核查测试')
        if (rejectFirst) { status = 409; body = { message: '模拟状态冲突，请重试' }; rejectFirst = false }
        else { banned = input.banned; actions.push(banned ? 'BAN' : 'UNBAN'); body = { ok: true } }
      } else if (path === '/api/super-admin/users') body = { items: [
        { id: 1, display_name: '系统管理员', email: 'observer@campus.test', role: 'SUPER_ADMIN', active: true, banned: false, mail_count: 19, attachment_bytes: 1024, binding_count: 0 },
        { id: 2, display_name: '陈同学', email: 'chen@campus.test', role: 'USER', active: true, banned, ban_reason: banned ? '人工核查测试' : null, mail_count: 186, attachment_bytes: 67108864, binding_count: 2 },
        { id: 3, display_name: '林同学', email: 'lin@campus.test', role: 'USER', active: true, banned: false, mail_count: 92, attachment_bytes: 48234496, binding_count: 1 },
      ], total: 3, page: 0, pages: 1 }
      else if (path === '/api/super-admin/mails/12/restore') { expect(method).toBe('POST'); expect(route.request().postDataJSON().reason).toBe('用户申请找回'); restored = true; actions.push('RESTORE'); body = { ok: true } }
      else if (path === '/api/super-admin/mails') body = { items: [{ id: 12, account_id: 2, owner_email: 'chen@campus.test', subject: '网络系统实践 · 课程资料', sender: 'lin@campus.test', folder: restored ? 'INBOX' : 'TRASH', created_at: '2026-11-23T09:20:00Z' }], total: 1, page: 0, pages: 1 }
      else if (path === '/api/super-admin/audit') body = { items: actions.map((action, i) => ({ id: i + 1, actor_email: 'observer@campus.test', action, target: action === 'RESTORE' ? 'entry:12/owner:2' : 'account:2', reason: action === 'RESTORE' ? '用户申请找回' : '人工核查测试', change_summary: action === 'RESTORE' ? 'TRASH → INBOX' : action === 'BAN' ? 'banned=false → true' : 'banned=true → false', created_at: '2026-11-23T13:00:00Z' })), total: actions.length, page: 0, pages: 1 }
      else throw new Error('Unexpected API: ' + path)
      await route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) })
    })
    await page.goto('/')
    await page.locator(mobile ? '.mobile-account-button' : '.account-space-entry').click()
    await page.getByRole('navigation', { name: '个人账户功能' }).getByRole('button', { name: /超管空间/ }).click()
    const space = page.getByRole('region', { name: '超管空间', exact: true })
    await expect(space.getByRole('heading', { name: /超管空间/ })).toBeVisible()
    await expect(space.locator('.metrics')).toContainText('126')
    await expect(space.getByRole('img', { name: /折线图/ })).toBeVisible()
    await space.getByLabel('趋势时间范围').selectOption('30')
    await space.getByText('查看趋势数值表').click()
    await expect(space.locator('details tbody tr')).toHaveCount(30)
    await space.getByText('查看趋势数值表').click()
    const self = space.getByRole('row').filter({ hasText: 'observer@campus.test' })
    await expect(self.getByRole('button', { name: '封禁', exact: true })).toBeDisabled()
    const target = space.getByRole('row').filter({ hasText: 'chen@campus.test' })
    await target.getByRole('button', { name: '查看详情', exact: true }).click()
    const detail = page.getByRole('dialog', { name: '用户详情', exact: true })
    await expect(detail.getByRole('alert')).toContainText('模拟详情加载失败')
    await detail.getByRole('button', { name: '重试加载' }).click()
    await expect(detail.getByRole('heading', { name: 'synthetic-primary@qq.com', exact: true })).toBeVisible()
    await expect(detail).toContainText('smtp.qq.com:465')
    await expect(detail).toContainText('imap.qq.com:993')
    await expect(detail).toContainText('当前使用')
    await expect(detail).toContainText('未选用')
    await expect(detail).toContainText('STARTTLS')
    await expect(detail).toContainText('网易 163 邮箱')
    const beforeDetailPoll = overviewReads
    await page.clock.fastForward(60001)
    expect(overviewReads).toBe(beforeDetailPoll)
    await detail.getByRole('button', { name: '刷新详情' }).click()
    await expect(detail.locator('.binding-detail')).toHaveCount(2)
    await expect.poll(() => detailReads).toBe(3)
    expect(await detail.evaluate(e => e.scrollWidth <= e.clientWidth)).toBeTruthy()
    mkdirSync(resolve('../docs/screenshots'), { recursive: true })
    await detail.evaluate(e => e.scrollTop = 0)
    await page.screenshot({ path: resolve('../docs/screenshots', `super-admin-detail-${mobile ? 'mobile' : 'desktop'}.png`), animations: 'disabled' })
    await page.keyboard.press('Escape')
    await expect(detail).not.toBeVisible()
    await self.getByRole('button', { name: '查看详情' }).click()
    await expect(detail).toContainText('此用户尚未绑定实际邮箱')
    await expect(detail).not.toContainText('synthetic-primary@qq.com')
    await detail.getByRole('button', { name: '返回用户列表' }).click()
    await expect(detail).not.toBeVisible()
    await target.getByRole('button', { name: '封禁', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByRole('button', { name: '确认操作' })).toBeDisabled()
    await dialog.getByLabel('操作原因').fill('人工核查测试')
    await dialog.getByRole('button', { name: '确认操作' }).click()
    await expect(dialog.getByRole('alert')).toContainText('模拟状态冲突')
    await dialog.getByRole('button', { name: '确认操作' }).click()
    await expect(dialog).not.toBeVisible()
    await expect(target).toContainText('已封禁')
    await target.getByRole('button', { name: '解封' }).click()
    await dialog.getByLabel('操作原因').fill('人工核查测试')
    await dialog.getByRole('button', { name: '确认操作' }).click()
    await expect(target).toContainText('正常')
    await space.getByRole('button', { name: '邮件与恢复', exact: true }).click()
    await space.getByRole('button', { name: '恢复邮件', exact: true }).click()
    await dialog.getByLabel('操作原因').fill('用户申请找回')
    await dialog.getByRole('button', { name: '确认操作' }).click()
    await expect(space.getByRole('button', { name: '恢复邮件', exact: true })).toHaveCount(0)
    await expect(space.getByRole('table')).toContainText('收件箱')
    await space.getByRole('button', { name: '操作审计', exact: true }).click()
    await expect(space.getByRole('table')).toContainText('用户申请找回')
    await space.getByRole('button', { name: '用户与用量', exact: true }).click()
    const beforePoll = overviewReads
    await page.clock.fastForward(60001)
    await expect.poll(() => overviewReads).toBeGreaterThan(beforePoll)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy()
    mkdirSync(resolve('../docs/screenshots'), { recursive: true })
    await space.evaluate(e => e.scrollTop = 0)
    await page.screenshot({ path: resolve('../docs/screenshots', `super-admin-${mobile ? 'mobile' : 'desktop'}.png`), animations: 'disabled' })
    await space.locator('.management').scrollIntoViewIfNeeded()
    await page.screenshot({ path: resolve('../docs/screenshots', `super-admin-users-${mobile ? 'mobile' : 'desktop'}.png`), animations: 'disabled' })
    await space.getByRole('button', { name: '操作审计', exact: true }).click()
    await expect(space.getByRole('table')).toContainText('用户申请找回')
    await page.screenshot({ path: resolve('../docs/screenshots', `super-admin-audit-${mobile ? 'mobile' : 'desktop'}.png`), animations: 'disabled' })
    expect(actions).toEqual(['BAN', 'UNBAN', 'RESTORE']); expect(errors).toEqual([])
  })
}

for (const role of ['USER', 'ADMIN']) {
  test(`super admin entry hidden for ${role}`, async ({ page }) => {
    const visited: string[] = []
    await page.addInitScript(() => sessionStorage.setItem('mail-token', 'synthetic-ordinary-session'))
    await page.route('**/api/**', async route => {
      const path = new URL(route.request().url()).pathname; visited.push(path)
      const body = path === '/api/me' ? { id: 3, email: 'ordinary@campus.test', displayName: '普通身份', role, active: true } : path === '/api/mail' ? { items: [], total: 0, pages: 0, page: 0 } : {}
      await route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) })
    })
    await page.goto('/'); await page.locator('.account-space-entry').click()
    await expect(page.getByRole('button', { name: /超管空间/ })).toHaveCount(0)
    expect(visited.some(p => p.includes('/super-admin/'))).toBeFalsy()
  })
}
