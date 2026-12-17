import { launch, url, ready } from './browser.mjs'
import { mkdir, writeFile } from 'node:fs/promises'
await mkdir('checks/artifacts', { recursive: true })
const browser = await launch()
const sizes = [
  [320, 568],
  [360, 640],
  [360, 754],
  [375, 667],
  [390, 844],
  [430, 932],
  [600, 900],
  [701, 760],
  [731, 824],
  [768, 1024],
  [820, 1180],
  [844, 390],
  [915, 412],
  [960, 680],
  [1024, 768],
  [1100, 720],
  [1280, 720],
  [1280, 800],
  [1366, 768],
  [1366, 820],
  [1440, 900],
  [1536, 864],
  [1920, 1080],
  [2560, 1440],
]
try {
  const page = await browser.newPage({
    viewport: { width: 1440, height: 900 },
    reducedMotion: 'reduce',
    colorScheme: 'dark',
  })
  await page.goto(url)
  await ready(page)
  const results = []
  const argv = process.argv.slice(2)
  for (const path of argv.length
    ? argv
    : [
        'home',
        'duo',
        'pc',
        'app',
        'pc/devices',
        'app/history',
        'pc/remote/526918370/control',
        'app/remote/526918370/control',
      ]) {
    await page.evaluate((path) => (location.hash = path), path)
    await page.waitForTimeout(250)
    for (const [width, height] of sizes) {
      await page.setViewportSize({ width, height })
      await page.waitForTimeout(70)
      const info = await page.evaluate(() => {
        const one = (s) => document.querySelector(s)
        const rect = (s) => one(s)?.getBoundingClientRect()
        const bugs = []
        // 固定原稿的首次打开尺寸，避免页面整体缩小却仍能通过防溢出检查。
        const at = window.innerWidth + 'x' + window.innerHeight
        const same = (selector, expected) => {
          if (!expected) return
          const box = rect(selector)
          if (!box || Math.abs(box.width - expected[0]) > 1 || Math.abs(box.height - expected[1]) > 1)
            bugs.push(
              selector +
                ' 预期 ' +
                expected.join('×') +
                '，实测 ' +
                (box ? [box.width, box.height].map(Math.round).join('×') : '未找到'),
            )
        }
        if (one('.site-header')) {
          same(
            '.hero-layout',
            { '1440x900': [1250, 642], '1920x1080': [1350, 705], '1280x720': [1111, 571] }[at],
          )
        }
        if (one('.session-mode .pc-window') && !one('.duplex')) {
          same(
            '.pc-window',
            {
              '1920x1080': [1250, 781],
              '1536x864': [1250, 728],
              '1440x900': [1250, 764],
              '1366x768': [1229, 641],
              '1280x800': [1152, 673],
              '1280x720': [1152, 593],
              '1024x768': [922, 576],
            }[at],
          )
        } else if (one('.pc-window') && !one('.duplex')) {
          same(
            '.pc-window',
            {
              '1920x1080': [1156, 786],
              '1536x864': [1156, 710],
              '1440x900': [1156, 746],
              '1366x768': [1156, 663],
              '1280x800': [1152, 695],
              '1280x720': [1152, 615],
              '1024x768': [952, 663],
            }[at],
          )
        }
        if (one('.app-quick') && !one('.duplex')) {
          same(
            '.phone-glass',
            {
              '1440x900': [361, 754],
              '1920x1080': [384, 805],
              '1366x768': [328, 652],
              '390x844': [390, 781],
              '360x754': [360, 691],
              '320x568': [320, 505],
            }[at],
          )
          same('.app-quick', { '390x844': [354, 116], '360x754': [324, 116], '320x568': [284, 116] }[at])
          same(
            '.mobile-app .card-image',
            { '390x844': [354, 133], '360x754': [324, 122], '320x568': [284, 115] }[at],
          )
          same('.app-nav', { '390x844': [390, 65], '360x754': [360, 65], '320x568': [320, 65] }[at])
        }
        const within = (a, b) => {
          const box = rect(a),
            frame = rect(b)
          if (!box || !frame || !box.width || !frame.width) return
          if (
            box.left < frame.left - 1 ||
            box.right > frame.right + 1 ||
            box.top < frame.top - 1 ||
            box.bottom > frame.bottom + 1
          )
            bugs.push(a + '超出' + b)
        }
        const collisions = (a, b) => {
          const x = rect(a),
            y = rect(b)
          if (
            x &&
            y &&
            x.width &&
            y.width &&
            x.left < y.right &&
            y.left < x.right &&
            x.top < y.bottom &&
            x.bottom > y.top
          )
            bugs.push(a + '覆盖' + b)
        }
        if (document.documentElement.scrollWidth > innerWidth + 1) bugs.push('页面水平溢出')
        within('.hero-actions', '.hero')
        within('.preview-tabs', '.preview-bar')
        within('.site-h-actions', '.site-header')
        within('.card-bottom', '.device-card')
        within('.pc-nav-action', '.pc-sidebar')
        within('.library-device>.btn', '.list-panel')
        within('.local-info .code-block .icon-btn:last-child', '.local-info')
        within('.pc-window .mode-select button:last-child', '.pc-window .connect-form')
        within('.pc-window .device-input', '.pc-window .connect-form')
        if (innerWidth > 700 && innerHeight > 670) within('.pc-footnote', '.pc-window')
        within('.phone-tools', '.session')
        within('.desk-icons', '.desktop-world')
        within('.desktop-tools', '.session')
        within('.session-toolbar', '.session')
        within('.search', '.pc-body')
        within('.app-nav', '.mobile-app')
        within('.app-shortcuts', '.app-stage')
        collisions('.hero-actions', '.transfer-float')
        collisions('.hero-actions', '.hero-laptop')
        collisions('.hero-copy p', '.hero-laptop')
        collisions('.mobile-remote-head', '.phone-tools')
        collisions('.desk-icons', '.desktop-tools')
        collisions('.preview-bar .brand', '.preview-tabs')
        collisions('.app-intro', '.phone-body')
        for (const el of Array.from(
          document.querySelectorAll(
            '.hero-copy,.pc-content,.mobile-scroll,.pc-window .connect-form,.list-panel,.popup,.device-cards,.app-intro,.phone-glass,.desk-window',
          ),
        )) {
          if (el.scrollWidth > el.clientWidth + 4)
            bugs.push('内部水平溢出 ' + el.className + ' ' + (el.scrollWidth - el.clientWidth))
        }
        return {
          bugs,
          pcScroll: one('.pc-home') ? one('.pc-content').scrollHeight - one('.pc-content').clientHeight : null,
          footSpace: one('.pc-footnote')
            ? Math.round(rect('.pc-window').bottom - rect('.pc-footnote').bottom)
            : null,
          mobileHeight: Math.round(rect('.mobile-app')?.height || 0),
        }
      })
      if (info.bugs.length || (path === 'pc' && width > 700 && info.pcScroll > 1))
        console.log(
          path,
          width,
          height,
          info.bugs.join(' '),
          info.pcScroll === null ? '' : '滚动 ' + info.pcScroll + ' 底部 ' + info.footSpace,
        )
      results.push({ path, width, height, ...info })
    }
  }
  await writeFile('checks/artifacts/layout.json', JSON.stringify(results, null, 2))
  console.log('尺寸与页面合计', results.length, '异常记录', results.filter((r) => r.bugs.length).length)
  if (results.some((r) => r.bugs.length)) process.exitCode = 1
} finally {
  await browser.close()
}
