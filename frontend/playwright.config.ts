import { defineConfig } from '@playwright/test'
import { existsSync } from 'node:fs'
import { join } from 'node:path'
const cachedChromium = join(process.env.LOCALAPPDATA || '', 'ms-playwright', 'chromium-1223', 'chrome-win64', 'chrome.exe')
export default defineConfig({
  testDir: './tests', workers: 1, timeout: 90000, expect: { timeout: 20000 },
  reporter: [['list'], ['json', { outputFile: 'test-results/results.json' }]],
  use: {
    baseURL: process.env.MAIL_WEB_URL || 'http://127.0.0.1:5173',
    headless: true, viewport: { width: 1440, height: 960 },
    launchOptions: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE } : existsSync(cachedChromium) ? { executablePath: cachedChromium } : {},
    screenshot: 'only-on-failure', trace: 'retain-on-failure',
  },
})
