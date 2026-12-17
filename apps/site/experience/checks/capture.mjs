import { launch, url, ready } from './browser.mjs'
const browser = await launch()
try {
  const sets = process.argv.slice(2)
  for (const s of sets.length ? sets : ['home:1440:900', 'home:390:844']) {
    const [path, w, h, mode, scale] = s.split(':')
    const page = await browser.newPage({
      viewport: { width: +w, height: +h },
      deviceScaleFactor: +scale || 1,
      reducedMotion: 'reduce',
    })
    page.on('pageerror', (e) => console.error('页面异常', e))
    page.on('console', (m) => {
      if (m.type() === 'error' || m.type() === 'warning') console.error(m.text().slice(0, 200))
    })
    await page.goto(url + '#' + path)
    await ready(page)
    const name = path.replaceAll('/', '-') + '-' + w + (mode ? '-' + mode : '')
    if (mode === 'full')
      await page.evaluate(async () => {
        await Promise.all(
          Array.from(document.images).map((i) => {
            i.loading = 'eager'
            return i.decode().catch(() => {})
          }),
        )
      })
    await page.screenshot({
      path: 'screens/' + name + '.png',
      fullPage: mode === 'full',
      animations: 'disabled',
    })
    console.log(
      name,
      await page.evaluate(() => [
        document.documentElement.scrollWidth,
        document.documentElement.scrollHeight,
        document.title,
      ]),
    )
    await page.close()
  }
} finally {
  await browser.close()
}
