import { chromium } from 'playwright-core'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { existsSync, mkdirSync } from 'node:fs'

export const url = pathToFileURL(resolve('demo/千里目.html')).href
export async function launch() {
  mkdirSync('screens', { recursive: true })
  const executablePath = [
    process.env.CHROME_PATH,
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    '/usr/bin/chromium',
    '/usr/bin/google-chrome',
  ].find((p) => p && existsSync(p))
  return chromium.launch({
    headless: true,
    executablePath,
    args: ['--no-first-run', '--disable-background-networking'],
  })
}
export async function ready(p) {
  await p.waitForSelector('#root > *:visible', { timeout: 8000 })
  await p.evaluate(() => document.fonts.ready)
  await p.waitForTimeout(200)
}
