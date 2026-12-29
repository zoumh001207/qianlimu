import { launch, ready } from './browser.mjs'
import { spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import { once } from 'node:events'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { strict as assert } from 'node:assert'
import { mkdir, readFile } from 'node:fs/promises'

const { files } = JSON.parse(await readFile(new URL('../../releases.json', import.meta.url), 'utf8'))
const server = spawn(process.env.PYTHON || 'python', ['-I', '-B', '-u', '-X', 'utf8', '../preview.py'], {
  windowsHide: true,
  stdio: ['ignore', 'pipe', 'inherit'],
})
let browser
const failures = []
try {
  const lines = createInterface({ input: server.stdout })
  const timeout = setTimeout(() => server.kill(), 15000)
  const [first] = await once(lines, 'line').finally(() => clearTimeout(timeout))
  const url = first.match(/http:\/\/127\.0\.0\.1:\d+\//)[0]
  browser = await launch()
  const net = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    reducedMotion: 'reduce',
    acceptDownloads: true,
  })
  const p = await net.newPage()
  p.on('response', (r) => {
    if (r.status() >= 400) failures.push(r.url() + ' ' + r.status())
  })
  p.on('console', (msg) => {
    if (msg.type() === 'error') failures.push(msg.text().slice(0, 450))
  })
  p.on('pageerror', (e) => failures.push(e.message.slice(0, 400)))
  p.on('request', (r) => {
    if (/^https?:/.test(r.url()) && !r.url().startsWith(url)) failures.push('外站请求 ' + r.url().slice(0, 128))
  })
  p.setDefaultTimeout(8000)
  const button = (name) => p.getByRole('button', { name, exact: true })
  const capture = async (name) => {
    await ready(p)
    await p.screenshot({ path: 'screens/website-' + name + '.png', animations: 'disabled' })
  }
  await p.goto(url)
  await capture('home')
  // 保留首屏下载和帮助区教程，常见问题之后直接进入页脚。
  assert.equal(await button('下载客户端').count(), 1)
  assert.equal(await p.locator('#web-help a.link').getAttribute('href'), '/guide/')
  assert.equal(await p.locator('main + footer.site-footer').count(), 1)
  const accountLink = p.getByRole('link', { name: /^登录账号.*新窗口打开/ })
  await p.locator('.demo-modes').getByRole('button', { name: '仅观看' }).click()
  await p.locator('.demo-screen').click()
  await p.waitForSelector('.session.read-only')
  assert.ok(p.url().endsWith('#pc/remote/526918370/view'))
  await p.locator('.end-session').click()
  await p.getByRole('dialog').getByRole('button', { name: '断开连接' }).click()
  await p.locator('.demo-modes').getByRole('button', { name: '文件传输' }).click()
  await p.locator('.demo-screen').click()
  await p.waitForSelector('.file-picks')
  await p.keyboard.press('Escape')
  await button('体验 PC 客户端').click()
  await p.waitForSelector('.pc-window')
  await capture('pc')
  assert.equal(
    await p.locator('.profile-chip .avatar img, .local-info .connection-art, .card-image .wallpaper').count(),
    0,
  )
  assert.equal(await p.locator('.card-image .device-glyph').count(), 3)
  assert.equal(await accountLink.getAttribute('href'), '/account/')
  assert.equal(await accountLink.getAttribute('target'), '_blank')
  await button('手机 App').click()
  await p.waitForSelector('.mobile-app')
  await capture('app')
  assert.equal(await accountLink.getAttribute('href'), '/account/')
  assert.ok(!(await p.locator('body').innerText()).includes('林知夏'))
  await button('双屏联动').click()
  await p.waitForSelector('.dual-display')
  await capture('duo')
  await p.locator('.handheld').getByRole('button', { name: '出发清单', exact: true }).click()
  await p.locator('#orbit-notes').fill('只留在当前浏览器')
  assert.equal(await p.locator('#orbit-monitor-notes').inputValue(), '只留在当前浏览器')
  await p.goto(url + '#home')
  for (const [os, count] of [
    ['Windows', 2],
    ['macOS', 2],
    ['Linux', 2],
    ['Android', 1],
  ]) {
    await button('选择 ' + os + ' 客户端').click()
    const dialog = p.getByRole('dialog', { name: '下载中心' })
    assert.equal(
      await dialog.getByRole('button', { name: os, exact: true }).getAttribute('aria-pressed'),
      'true',
    )
    assert.equal(await dialog.locator('a[download] small').count(), count)
    assert.match(await dialog.locator('a[download] small').first().innerText(), /[\d.]+ MB/)
    const version = await dialog.locator('.dialog-desc strong').innerText()
    for (const link of await dialog.locator('a[download]').all()) {
      const file = await link.getAttribute('href')
      const match = file.match(/-(v\d+\.\d+\.\d+)-\d{8}\./)
      assert.ok(match && version.startsWith(match[1] + ' 内测版'), file)
    }
    assert.equal(await dialog.getByText('查看安装说明').getAttribute('href'), '/download/#' + os.toLowerCase())
    await p.keyboard.press('Escape')
  }
  await button('下载中心').click()
  await button('Windows').click()
  assert.equal(
    await p.getByRole('link', { name: /下载便携版/ }).getAttribute('href'),
    '/dl/' + files.portable.name,
  )
  await button('Android').click()
  // 首页弹窗和下载详情都必须指向清单中的同一份正式安装包。
  const androidPath = '/dl/' + files.android.name
  assert.equal(await p.getByRole('link', { name: /下载安卓版/ }).getAttribute('href'), androidPath)
  // 旧测试版的卸载步骤只在下载页的对应帮助项里按需展开。
  const androidHint = await p.getByRole('dialog').locator('.dialog-desc').innerText()
  assert.match(androidHint, /官网正式签名版可直接覆盖升级/)
  assert.doesNotMatch(androidHint, /卸载|备份/)
  await p.getByText('查看安装说明').click()
  await p.waitForURL(url + 'download/#android')
  assert.equal(await p.locator('.mast-actions .login').getAttribute('href'), '/account/')
  assert.equal(await p.locator('.mast-actions .try-now').getAttribute('href'), '/#pc')
  const editions = {
    windows: ['portable', 'installer'],
    macos: ['mac_arm', 'mac_intel'],
    linux: ['linux_amd64', 'linux_arm64'],
    android: ['android'],
  }
  const displayed = async (os) => {
    const panels = p.locator('.release-options section:visible')
    assert.equal(await panels.count(), 1)
    assert.equal(await panels.getAttribute('id'), os)
    assert.equal(await p.locator('.platform-jump a[aria-current]').getAttribute('href'), '#' + os)
    const links = await panels
      .locator('a[download]')
      .evaluateAll((nodes) => nodes.map((n) => new URL(n.href).pathname))
    assert.deepEqual(links.sort(), editions[os].map((key) => '/dl/' + files[key].name).sort())
    assert.doesNotMatch(await p.locator('body').innerText(), /校验值|sha-?256|[a-f0-9]{64}/i)
    assert.ok(await p.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth))
    const mast = await p.locator('.mast').boundingBox()
    const title = await p.locator('.platform-head h1').boundingBox()
    assert.ok(title.y >= mast.y + mast.height, '标题不应被固定导航挡住')
  }
  // 直接分享的平台优先于自动识别，切换系统、键盘导航和浏览器前进后退指向同一个版本。
  await displayed('android')
  await p.locator('.scan-android svg').waitFor({ state: 'visible' })
  await p.screenshot({ path: 'screens/website-download-android.png', animations: 'disabled' })
  await p.locator('#tab-windows').click()
  await displayed('windows')
  await p.screenshot({ path: 'screens/website-download-windows.png', animations: 'disabled' })
  await p.keyboard.press('ArrowRight')
  await displayed('macos')
  await p.keyboard.press('ArrowRight')
  await displayed('linux')
  await p.goBack()
  await p.waitForURL(url + 'download/#macos')
  await displayed('macos')
  await p.goForward()
  await p.waitForURL(url + 'download/#linux')
  await displayed('linux')
  await p.setViewportSize({ width: 320, height: 660 })
  for (const os of Object.keys(editions)) {
    await p.locator('#tab-' + os).click()
    await displayed(os)
  }
  assert.equal(await p.locator('.scan-android').isVisible(), false)
  await p.setViewportSize({ width: 1440, height: 900 })
  await p.goto(url + 'download/')
  const ua = await p.evaluate(() => navigator.userAgent)
  await displayed(/Macintosh/.test(ua) ? 'macos' : /Linux/.test(ua) ? 'linux' : 'windows')
  const basic = await browser.newPage({ javaScriptEnabled: false, viewport: { width: 375, height: 812 } })
  try {
    await basic.goto(url + 'download/')
    assert.equal(await basic.locator('.release-options a[download]:visible').count(), 7)
  } finally {
    await basic.close()
  }
  for (const [system, userAgent] of [
    ['iOS', 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)'],
    ['HarmonyOS', 'Mozilla/5.0 (Phone; HarmonyOS 5.0; Android)'],
  ]) {
    const mobile = await browser.newPage({ userAgent, viewport: { width: 360, height: 740 }, isMobile: true })
    try {
      await mobile.goto(url + 'download/')
      assert.ok((await mobile.locator('.other-platform:visible').innerText()).includes(system))
      assert.equal(await mobile.locator('.release-options a[download]:visible').count(), 0)
      await mobile.locator('#tab-android').click()
      assert.equal(await mobile.locator('#android a[download]:visible').count(), 1)
      await mobile.goBack()
      await mobile.locator('.other-platform').waitFor({ state: 'visible' })
      await mobile.goto(url)
      await mobile.getByRole('button', { name: '下载客户端', exact: true }).first().click()
      const modal = mobile.getByRole('dialog', { name: '下载中心' })
      assert.ok((await modal.innerText()).includes(system))
      assert.equal(await modal.locator('a[download]').count(), 0)
    } finally {
      await mobile.close()
    }
  }
  await p.getByRole('navigation', { name: '主导航' }).getByText('使用教程').click()
  await p.setViewportSize({ width: 375, height: 812 })
  await p.locator('.contents-toggle').click()
  await p.locator('.contents a[href="#remote"]').click()
  await p.waitForURL(url + 'guide/#remote')
  assert.equal(await p.locator('.contents-toggle').getAttribute('aria-expanded'), 'false')
  assert.ok(await p.locator('#remote').evaluate((node) => node.getBoundingClientRect().top >= 0))
  // 目录在手机上会收起，焦点必须交给正文，避免再次按 Tab 跳回页头。
  await p.setViewportSize({ width: 320, height: 660 })
  await p.locator('.contents-toggle').click()
  await p.locator('.contents a[href="#transfer"]').press('Enter')
  await p.waitForURL(url + 'guide/#transfer')
  await p.locator('#transfer:focus').waitFor({ state: 'attached' })
  assert.ok(await p.locator('#transfer').evaluate((node) =>
    node.getBoundingClientRect().top >= document.querySelector('header').getBoundingClientRect().bottom))
  assert.equal(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  // 直接在客户端的帮助入口查找。每次只跳到文章中的小节，不把搜索词放进地址。
  const search = p.getByRole('searchbox', { name: '搜索教程' })
  const topics = p.locator('#guide-results a')
  const guideUrl = p.url()
  await p.keyboard.press('/')
  assert.ok(await search.evaluate((node) => node === document.activeElement))
  for (const [words, anchor] of [
    ['收不到验证码', 'email-code'],
    ['６ 位 邮箱 验证码', 'codes'],
    ['安装　安卓', 'install-android'],
    ['改昵称', 'profile'],
    ['传文件', 'transfer'],
    ['账号服务地址', 'account'],
    ['暂不同意', 'mobile-consent'],
    ['拒绝联网 安卓', 'mobile-consent'],
    ['ＣＴＲＬ＋Ｋ', 'find-sessions'],
    ['登录会话 退出', 'find-sessions'],
    ['需关注', 'transfer-review'],
    ['保存失败', 'transfer-review'],
    ['ＣＴＲＬ＋Ｓｈｉｆｔ＋Ｍ', 'settings'],
    ['快捷键', 'keyboard'],
    ['连不上', 'offline'],
  ]) {
    await search.fill(words)
    assert.equal(await topics.first().getAttribute('href'), '#' + anchor, words)
  }
  await search.fill('<em>示例敏感输入</em>')
  assert.equal(await p.locator('#guide-results *').count(), 0)
  assert.equal(p.url(), guideUrl)
  await search.fill('验证码')
  assert.ok((await topics.count()) >= 2)
  await search.dispatchEvent('keydown', { key: 'Enter', isComposing: true })
  assert.equal(await search.inputValue(), '验证码')
  await search.press('ArrowDown')
  assert.ok(await topics.first().evaluate((node) => node === document.activeElement))
  await p.keyboard.press('Escape')
  assert.equal(await search.inputValue(), '')
  assert.ok(await search.evaluate((node) => node === document.activeElement))
  await search.fill('收不到验证码')
  assert.equal(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  await search.press('Enter')
  await p.waitForURL(url + 'guide/#email-code')
  await p.locator('details[open] > #email-code:focus').waitFor({ state: 'attached' })
  assert.equal(await search.inputValue(), '')
  await p.reload()
  await p.locator('details[open] > #email-code').waitFor()
  // 低高度窗口滚动正文后，只让左侧目录露出当前章节，正文保持原来的阅读位置。
  await p.setViewportSize({ width: 1050, height: 335 })
  await p.locator('#faq').evaluate((node) => node.scrollIntoView({ block: 'start', behavior: 'instant' }))
  await p.waitForFunction(() => {
    const current = document.querySelector('.contents a[aria-current][href="#faq"]')
    if (!current) return false
    const box = current.parentElement.getBoundingClientRect()
    const item = current.getBoundingClientRect()
    return item.top >= box.top - 1 && item.bottom <= box.bottom + 1
  })
  assert.ok(await p.locator('#faq').evaluate((node) => node.getBoundingClientRect().top >= 0 &&
    node.getBoundingClientRect().bottom <= innerHeight))
  await p.locator('.contents a[href="#settings"]').click()
  await p.waitForURL(url + 'guide/#settings')
  assert.ok(await p.locator('#settings').evaluate((node) => node.getBoundingClientRect().top >= 0))
  await p.setViewportSize({ width: 1440, height: 900 })
  await p.locator('.guide-tour summary').click()
  // 指示框应覆盖新版客户端的实际控件，桌面和手机教程共用同一张原图。
  for (const width of [1440, 390]) {
    await p.setViewportSize({ width, height: width === 390 ? 844 : 900 })
    const preview = p.locator('.screen-view img')
    await preview.scrollIntoViewIfNeeded()
    await preview.evaluate((img) => img.decode())
    for (const [step, cx, cy] of [
      [1, 370, 220],
      [2, 900, 192],
      [3, 900, 304],
    ]) {
      assert.equal(await p.locator('[data-tour]').getAttribute('data-step'), String(step))
      const frame = await preview.evaluate((img) => {
        const style = getComputedStyle(img.parentElement, '::after')
        return {
          size: [img.naturalWidth, img.naturalHeight],
          left: (parseFloat(style.left) * img.naturalWidth) / img.width,
          top: (parseFloat(style.top) * img.naturalHeight) / img.height,
          width: (parseFloat(style.width) * img.naturalWidth) / img.width,
          height: (parseFloat(style.height) * img.naturalHeight) / img.height,
        }
      })
      assert.deepEqual(frame.size, [1156, 746])
      assert(
        frame.left < cx && frame.left + frame.width > cx && frame.top < cy && frame.top + frame.height > cy,
        `第 ${step} 步未覆盖对应操作区 · ${width}px`,
      )
      await p.locator('[data-advance]').click()
    }
    assert.equal(await p.locator('[data-tour]').getAttribute('data-step'), '1')
  }
  await p.setViewportSize({ width: 1440, height: 900 })
  await p.getByRole('navigation', { name: '主导航' }).getByText('首页').click()
  await p.waitForSelector('.hero-copy')
  await p.goto(url + '#activate')
  await p.waitForURL(url + 'account/#activate')
  await p.goto(url + '#home')
  for (const [width, height] of [
    [320, 568],
    [390, 844],
    [768, 1024],
    [1366, 768],
    [1920, 1080],
  ]) {
    await p.setViewportSize({ width, height })
    await capture('home-' + width)
    assert.equal(await p.locator('main > #web-help:last-child').count(), 1)
    assert(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  }
  // 官网只读会话提示，广播不能授予登录状态。在线演示仍然使用示例设备。
  let hint = true
  const requests = []
  const config = url + 'api/v1/config'
  const notify = () =>
    p.evaluate(() => {
      const channel = new BroadcastChannel('qianlimu-account-session')
      channel.postMessage('changed')
      channel.close()
    })
  await p.route('**/api/**', async (route) => {
    const req = route.request()
    requests.push([req.method(), req.url(), req.headers().referer])
    await route.fulfill({ json: { signedIn: hint, privateValue: '不应出现在演示里的内容' } })
  })
  await p.reload()
  await p.getByRole('link', { name: '账号中心', exact: true }).and(p.locator('header a')).waitFor()
  await p.goto(url + '#pc')
  await p.locator('.profile-chip').getByText('账号中心', { exact: true }).waitFor()
  assert.equal(await p.locator('.profile-chip').getAttribute('href'), '/account/')
  await p.goto(url + '#app/profile')
  await p.locator('.mobile-account').getByText('账号', { exact: true }).waitFor()
  assert(!(await p.locator('body').innerText()).includes('不应出现在演示里的内容'))
  assert(!(await p.evaluate(() => JSON.stringify(localStorage))).includes('不应出现在演示里的内容'))
  hint = false
  await notify()
  await p.locator('.mobile-account').getByText('登录', { exact: true }).waitFor()
  await p.goto(url + '#home')
  await p.locator('.header-account').getByText('账号登录', { exact: true }).waitFor()
  await p.setViewportSize({ width: 320, height: 640 })
  const headerLink = p.locator('.header-account')
  assert.equal(await headerLink.locator('span').isVisible(), false)
  assert.equal(await headerLink.getAttribute('aria-label'), '账号登录')
  hint = 'true'
  const wrongType = p.waitForResponse(config)
  await notify()
  await (await wrongType).finished()
  assert.equal(await headerLink.getAttribute('aria-label'), '账号登录')
  hint = true
  await notify()
  await p.getByRole('link', { name: '账号中心', exact: true }).and(headerLink).waitFor()
  assert.equal(await headerLink.getAttribute('aria-label'), '账号中心')
  await p.setViewportSize({ width: 1440, height: 900 })
  assert(requests.length >= 4)
  for (const r of requests) assert.deepEqual(r, ['GET', config, undefined])
  await p.unroute('**/api/**')
  // 同一个本机地址既能展示正式登录布局，也能挂接隔离信箱。只能在后者隐藏官网的托管提示。
  await p.goto(url + 'account/')
  await p.locator('#login').waitFor()
  const region = p.locator('#login .region')
  assert(await region.isVisible())
  assert.equal(await region.locator('a').getAttribute('href'), '/privacy/#providers')
  await p.route(config, async (route) => {
    const original = await route.fetch()
    await route.fulfill({ json: { ...(await original.json()), testMailbox: true, qqOnly: false } })
  })
  await p.reload()
  await p.locator('#demo').waitFor()
  await p.locator('#login').waitFor()
  assert(await region.isHidden())
  assert((await p.locator('#login-note').innerText()).includes('@qianlimu.test'))
  await p.unroute(config)
  assert.deepEqual(failures, [])
  console.log('官网账号入口同步、本机预览、双屏同步、离线导出隔离、旧链接及资料页切换通过')
} catch (e) {
  console.log(failures)
  throw e
} finally {
  server.kill()
  await browser?.close()
}
