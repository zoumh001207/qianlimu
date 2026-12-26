import { launch, url, ready } from './browser.mjs'
import { mkdir, writeFile } from 'node:fs/promises'
import { createRequire } from 'node:module'
const require = createRequire(import.meta.url)
await mkdir('checks/artifacts', { recursive: true })
const browser = await launch()
const reports = {}
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, reducedMotion: 'reduce' })
  await page.goto(url)
  await ready(page)
  await page.addScriptTag({ path: require.resolve('axe-core/axe.min.js') })
  const sets = process.argv.slice(2)
  for (const name of sets.length
    ? sets
    : [
        'home',
        'duo',
        'duo-notes',
        'pc',
        'pc/devices',
        'pc/transfers',
        'pc/history',
        'pc/settings',
        'pc/remote/526918370/control',
        'tablet/remote/526918370/control',
        'app',
        'app/profile',
        'app/remote/526918370/control',
        'mobile',
        'mobile/remote/526918370/control',
      ]) {
    await page.setViewportSize(
      name.startsWith('mobile')
        ? { width: 390, height: 844 }
        : name.startsWith('tablet')
          ? { width: 960, height: 740 }
          : { width: 1440, height: 900 },
    )
    const route = name === 'duo-notes' ? 'duo' : name.replace('mobile', 'app').replace('tablet', 'pc')
    await page.evaluate((hash) => (location.hash = hash), route)
    if (name === 'duo-notes') {
      await page.locator('.handheld').getByRole('button', { name: '出发清单', exact: true }).click()
      await page.locator('#orbit-notes').fill('双屏便签')
    }
    await page.waitForTimeout(285)
    const result = await page.evaluate(async () => {
      const report = await window.axe.run(document, {
        runOnly: {
          type: 'tag',
          values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'],
        },
      })
      return report.violations.map((v) => ({
        id: v.id,
        nodes: v.nodes.map((n) => ({ s: n.target.join('/'), failure: n.failureSummary })),
      }))
    })
    reports[name] = result
    console.log(name, result.map((v) => v.id + '-' + v.nodes.length).join(',') || '通过')
  }
  await writeFile('checks/artifacts/audit.json', JSON.stringify(reports, null, 2))
  const seen = new Set()
  for (const [page, list] of Object.entries(reports))
    for (const v of list)
      for (const n of v.nodes) {
        const key = v.id + n.failure
        if (seen.has(key)) continue
        seen.add(key)
        console.log(page, v.id, n.s, n.failure?.replace(/\s+/g, ' ').slice(0, 198))
      }
  if (seen.size) process.exitCode = 1
} finally {
  await browser.close()
}
