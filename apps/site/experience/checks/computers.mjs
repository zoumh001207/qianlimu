import { strict as assert } from 'node:assert'
import { resolve } from 'node:path'
import { launch } from './browser.mjs'

// 浏览器时钟与账号快照都由本测试控制，只允许修改本地模拟数据。
const origin = 'http://127.0.0.1:8124'
const root = resolve('../../account/src/main/resources/static')
const assets = new Map([
  ['/', 'index.html'],
  ['/portal.js', 'portal.js'],
  ['/portal.css', 'portal.css'],
  ['/landscape.webp', 'landscape.webp'],
  ['/qianlimu.svg', resolve('../../desktop/resources/brand/qianlimu.svg')],
])
const now = Date.UTC(2026, 4, 20, 2, 30)
const expiresAt = now + 3600000
const profile = {
  userId: 'QLM000001',
  nickname: '林晓',
  email: 'demo@example.test',
  loginMethod: 'email',
  wechat: false,
  canVerifyEmail: true,
  canVerifyWechat: false,
  serverTime: now,
  createdAt: now - 86400000,
  freshUntil: now + 300000,
  expiresAt,
  maxDevices: 10,
  approvals: [],
  events: [],
  sessions: [
    { id: 'web', current: true, method: 'email', deviceId: '', startedAt: now, seenAt: now, expiresAt },
  ],
  devices: [
    { id: 'phone', label: '工作室 手机', platform: 'android', pairedAt: now, seenAt: now },
    { id: 'tablet', label: '工作室 平板', platform: 'ios', pairedAt: now, seenAt: now },
  ],
  computers: [
    ['a', '工作室 10', 'windows', 'paused', 1],
    ['b', '工作室 2', 'windows', 'online', 4],
    ['c', '工作室 2', 'macos', 'lan', 2],
    ['d', '家中电脑', 'linux', 'online', 3],
    ['e', '会议室电脑', 'windows', 'offline', 5],
    ['f', '研发中心设计工作站', 'macos', 'connecting', 6],
  ].map(([id, label, platform, state, age]) => ({
    id,
    label,
    platform,
    state,
    reportedAt: now - age * 1000,
    validUntil: now + 60000,
  })),
}
const browser = await launch()
const errors = []
try {
  const p = await browser.newPage({
    viewport: { width: 1366, height: 850 },
    timezoneId: 'Asia/Shanghai',
    reducedMotion: 'reduce',
    serviceWorkers: 'block',
  })
  p.setDefaultTimeout(6000)
  p.on('pageerror', (error) => errors.push(error.message))
  let reads = 0
  const writes = []
  await p.route('**/*', (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    if (
      url.origin === origin &&
      req.method() === 'POST' &&
      !url.search &&
      ['/api/v1/computers/rename', '/api/v1/computers/remove'].includes(path)
    ) {
      const body = req.postDataJSON()
      writes.push(body)
      const pc = profile.computers.find((row) => row.id === body.id)
      if (!pc || pc.label !== body.expectedLabel)
        return route.fulfill({ status: 409, json: { error: 'profile_changed' } })
      if (path.endsWith('/rename')) pc.label = body.label
      else profile.computers = profile.computers.filter((row) => row !== pc)
      return route.fulfill({ json: {} })
    }
    if (url.origin === origin && req.method() === 'GET' && !url.search) {
      if (assets.has(path)) return route.fulfill({ path: resolve(root, assets.get(path)) })
      if (path === '/api/v1/config')
        return route.fulfill({ json: { signedIn: true, email: true, password: true } })
      if (path === '/api/v1/me') {
        reads++
        return route.fulfill({ json: profile })
      }
    }
    errors.push('意外请求 ' + req.method() + ' ' + url.href)
    return route.abort()
  })
  await p.clock.install({ time: now - 60000 })
  await p.clock.pauseAt(now)
  await p.goto(origin + '/#computers')
  await p.locator('#computers').waitFor()
  const order = p.locator('#computer-order')
  const search = p.locator('#computer-search')
  const hint = p.locator('#computer-hint')
  const status = (id) => p.locator('[data-pc-action="status-' + id + '"]')
  const names = () => p.locator('#computer-list bdi').allTextContents()
  assert.deepEqual((await names()).slice(0, 2), ['家中电脑', '工作室 2'])
  await order.selectOption('recent')
  assert.deepEqual((await names()).slice(0, 2), ['工作室 10', '工作室 2'])
  await order.selectOption('name')
  await p.keyboard.press('Control+k')
  assert.ok(await search.evaluate((el) => document.activeElement === el))
  assert.equal(await search.getAttribute('aria-keyshortcuts'), 'Control+K Meta+K')
  await search.fill('  ＷＩＮＤＯＷＳ　 工作室 ')
  assert.deepEqual(await names(), ['工作室 2', '工作室 10'])
  await p.locator('#computer-state').selectOption('online')
  assert.deepEqual(await names(), ['工作室 2'])
  await p.keyboard.press('Meta+k')
  assert.ok(
    await search.evaluate(
      (el) => document.activeElement === el && el.selectionEnd - el.selectionStart === el.value.length,
    ),
  )
  await search.dispatchEvent('keydown', { key: 'Escape', isComposing: true })
  assert.equal(await search.inputValue(), '  ＷＩＮＤＯＷＳ　 工作室 ')
  await search.press('Escape')
  assert.equal(await search.inputValue(), '')
  assert.equal(await p.locator('#computer-state').inputValue(), 'all')
  assert.equal(await order.inputValue(), 'name')
  await p.locator('#computer-state').selectOption('online')
  await search.fill('macos')
  assert.equal(await p.locator('#computer-empty-title').innerText(), '没有匹配的电脑')
  await p.locator('#clear-computers').click()
  assert.equal(await order.inputValue(), 'name')
  assert.ok(await search.evaluate((el) => document.activeElement === el))
  assert.equal(reads, 1)

  await status('b').press('Enter')
  assert.match(await hint.innerText(), /发起连接/)
  await status('b').press('Escape')
  assert.equal(await hint.count(), 0)
  await status('c').click()
  await status('a').click()
  assert.equal(await hint.count(), 1)
  assert.match(await hint.innerText(), /已暂停/)
  assert.equal(await status('c').getAttribute('aria-expanded'), 'false')
  for (const width of [1366, 1024, 801, 768, 681, 680, 390, 320]) {
    await p.setViewportSize({ width, height: 850 })
    if (width <= 680) {
      await status('a').click()
      await p.evaluate(() => window.scrollTo(0, 0))
      await status('a').click()
      const bottom = await hint.evaluate((el) => el.getBoundingClientRect().bottom)
      const bar = await p.locator('#dashboard nav').evaluate((el) => el.getBoundingClientRect().top)
      assert.ok(bottom <= bar, '展开的说明被底部导航遮挡 ' + width + 'px')
    }
    const overflow = await p.evaluate(() => {
      const elements = document.querySelectorAll('#computer-tools, #computer-table, .pc-state, .pc-actions')
      return [document.documentElement, ...elements]
        .filter((el) => el.scrollWidth > el.clientWidth + 1)
        .map((el) => el.id || el.className || el.tagName)
    })
    assert.deepEqual(overflow, [], '电脑列表溢出 ' + width + 'px ' + overflow)
    if ([1366, 390].includes(width)) await p.screenshot({ path: 'screens/computers-' + width + '.png' })
  }

  // 同名电脑的状态、焦点和说明须跟随设备标识。轮询重排、断网和到期均不能误指向另一台。
  const platforms = () => p.locator('#computer-list .pc-platform').allTextContents()
  const beforeRefresh = await platforms()
  await order.selectOption('online')
  await status('b').click()
  const target = profile.computers.find((pc) => pc.id === 'b')
  target.reportedAt = now + 15000
  target.validUntil = now + 20000
  profile.serverTime = now + 15000
  await p.clock.fastForward(15000)
  await p.locator('#computer-list > tr:first-child [data-pc-action="status-b"]').waitFor()
  assert.equal(reads, 2)
  assert.ok(await status('b').evaluate((el) => document.activeElement === el))
  await order.selectOption('name')
  assert.deepEqual(await platforms(), beforeRefresh)
  await p.evaluate(() => window.dispatchEvent(new Event('offline')))
  assert.match(await hint.innerText(), /无法核对/)
  assert.equal(await p.locator('#summary-online').textContent(), '0')
  await p.clock.fastForward(5100)
  assert.equal(await status('b').innerText(), '离线')
  assert.match(await hint.innerText(), /开启同步/)
  await search.fill('macos')
  assert.equal(await hint.count(), 0)
  await p.locator('#clear-computers').click()
  assert.equal(await hint.count(), 0)

  // 资料重绘后键盘用户能继续操作原电脑，移除后也有可预测的落点。
  const rename = p.locator('[data-pc-action="rename-c"]')
  await rename.press('Enter')
  assert.match(await p.locator('#dialog-inner').innerText(), /macOS/)
  const name = p.locator('#new-name')
  await name.fill('  工作室 2  ')
  await name.press('Control+k')
  assert.ok(await name.evaluate((el) => document.activeElement === el))
  assert.equal(await name.inputValue(), '  工作室 2  ')
  await name.press('Enter')
  await p.locator('[data-pc-action="rename-c"]:focus').waitFor()
  assert.deepEqual(writes, [])
  await rename.press('Enter')
  // 浏览器会异步派发 close。刻意在同一轮操作里关闭并重开，验证旧事件不会消耗新弹窗的焦点恢复。
  const reopened = await name.evaluate((input) => {
    const dialog = input.closest('dialog')
    const openAgain = new Promise((resolve) => {
      dialog.addEventListener('close', () => resolve(dialog.open), { once: true })
    })
    input.form.requestSubmit()
    if (dialog.open) throw Error('未修改名称时应同步关闭弹窗')
    const trigger = document.querySelector('[data-pc-action="rename-c"]')
    trigger.focus()
    trigger.click()
    return openAgain
  })
  assert.equal(reopened, true, '前一次关闭事件到达时，第二次编辑已打开')
  await name.fill('工作室 3')
  await name.press('Escape')
  await p.getByRole('button', { name: '继续编辑' }).waitFor()
  assert.match(await p.locator('#discard-note').innerText(), /电脑名称/)
  assert.doesNotMatch(await p.locator('#dialog-inner').innerText(), /macOS|工作室/)
  await p.keyboard.press('Meta+s')
  assert.deepEqual(writes, [])
  await p.keyboard.press('Escape')
  await p.locator('#new-name:focus').waitFor()
  assert.equal(await name.inputValue(), '工作室 3')
  await name.press('Enter')
  await p.locator('[data-pc-action="rename-c"]:focus').waitFor()
  await p.locator('[data-pc-action="remove-c"]').press('Enter')
  assert.match(await p.locator('#dialog-inner').innerText(), /工作室 3.*macOS/)
  await p.getByRole('button', { name: '确认移除' }).click()
  await p.locator('#computer-search:focus').waitFor()
  assert.equal(await status('c').count(), 0)
  assert.equal(await status('b').count(), 1)
  assert.deepEqual(writes, [
    { id: 'c', label: '工作室 3', expectedLabel: '工作室 2' },
    { id: 'c', expectedLabel: '工作室 3' },
  ])
  profile.computers = []
  await p.locator('#profile-refresh').click()
  await p.locator('#empty-enroll').waitFor()
  assert.equal(await p.locator('#computer-empty-title').innerText(), '还没有添加电脑')
  await p.locator('[data-section="devices"]').click()
  await p.keyboard.press('Control+k')
  const deviceSearch = p.locator('#device-search')
  assert.ok(await deviceSearch.evaluate((el) => document.activeElement === el))
  await deviceSearch.fill('ＡＮＤＲＯＩＤ 工作室')
  assert.equal(await p.locator('#device-list > :visible').count(), 1)
  await deviceSearch.press('Escape')
  assert.equal(await deviceSearch.inputValue(), '')
  assert.ok((await p.locator('#device-list > :visible').count()) > 1)
  assert.ok(await deviceSearch.evaluate((el) => document.activeElement === el))
  assert.equal(await p.evaluate(() => localStorage.length), 0)
  assert.deepEqual(errors, [])
  console.log('我的电脑与登录设备的搜索、排序、状态核验和窄屏布局通过')
} finally {
  await browser.close()
}
