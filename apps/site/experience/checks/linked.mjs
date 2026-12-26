import { launch, url, ready } from './browser.mjs'
import { strict as assert } from 'node:assert'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
const browser = await launch()
const errors = []
let count = 0
const test = (t, msg) => {
  assert.ok(t, msg)
  console.log('通过', ++count, msg)
}
const button = (p, name) => p.getByRole('button', { name, exact: true })
const select = (p, name) => button(p, name).click()
function listen(p) {
  p.setDefaultTimeout(5500)
  p.on('pageerror', (e) => errors.push(e.message))
  p.on('console', (e) => {
    if (e.type() === 'error') errors.push(e.text().slice(0, 500))
  })
  p.on('request', (r) => {
    if (/^https?:/.test(r.url())) errors.push('检测到联网请求 ' + r.url().slice(0, 80))
  })
}
const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
const p = await context.newPage()
const shortcut = (s) => pathToFileURL(resolve('demo/' + s + '.html')).href
const shot = async (name) => {
  await p.waitForTimeout(260)
  await p.screenshot({ path: 'screens/' + name + '.png' })
}
listen(p)
try {
  await p.goto(url)
  await ready(p)
  await select(p, '在线体验')
  await p.waitForSelector('.secondary-desktop')
  const left = p.locator('.dual-display'),
    right = p.locator('.handheld')
  test((await p.locator('.desktop-world').count()) === 2, '从官网进入双屏联动')
  await select(right, '海岛照片')
  await p.waitForSelector('.dual-display .gallery')
  await select(left, '下一张')
  test(
    (await right.locator('.gallery-photo img').getAttribute('alt')) === '雪山日落.webp',
    '手机开相册，电脑切到下一张，双方同步',
  )
  test(await right.locator('.desk-icons').isHidden(), '手机窗口遮住桌面后不再保留可点的背景图标')
  test(await left.locator('.desk-icons').isVisible(), '电脑仍可以操作窗口之外的桌面图标')
  await select(left, '放大远程窗口')
  test(!(await p.locator('.desk-icons:visible').count()), '放大后隐藏所有被遮住的图标')
  await select(right, '还原远程窗口')
  test(await left.locator('.desk-icons').isVisible(), '还原窗口后恢复电脑桌面图标')
  await shot('paired-photo')
  await select(left, '最小化远程窗口')
  test((await p.locator('.desk-window').count()) === 0, '两侧窗口可以同时最小化')
  test(await right.locator('.desk-icons').isVisible(), '最小化后手机桌面可以再次操作')
  await select(right, '打开照片')
  await select(right, '关闭远程窗口')
  await select(left, '项目资料')
  await left.locator('.finder-head input').fill('海岛')
  test((await right.locator('.finder-files button').count()) === 2, '文件名检索同步到手机')
  await select(right, '海岛旅行计划.pdf')
  await p.waitForSelector('.dual-display .plan-preview')
  await shot('paired-plan')
  await select(left, '关闭远程窗口')
  await select(right, '键盘输入')
  await p.waitForSelector('.dual-display textarea')
  await right
    .locator('textarea')
    .fill(
      '海岛拍摄清单\n\n早上到码头取票，沿海岸线步行到灯塔。\n☑ 带上三脚架\n☑ 检查相机电池\n☐ 备份照片到电脑',
    )
  test((await left.locator('textarea').inputValue()).includes('三脚架'), '手机键盘可直接编辑电脑便签')
  await left.locator('textarea').press('End')
  await left.locator('textarea').fill('联动编辑已保存')
  test((await right.locator('textarea').inputValue()) === '联动编辑已保存', '在电脑上输入后手机同步')
  await select(left, '关闭远程窗口')
  const pad = await right.locator('.trackpad').boundingBox()
  const center = { x: pad.x + pad.width / 2, y: pad.y + pad.height / 2 }
  const cursors = () => p.locator('.remote-cursor').evaluateAll((list) => list.map((e) => e.style.left))
  const old = await cursors()
  await p.mouse.move(center.x, center.y)
  await p.mouse.down()
  await p.mouse.move(center.x + 40, center.y + 20, { steps: 10 })
  await p.mouse.up()
  const moved = await cursors()
  test(
    moved.every((x, i) => x !== old[i]),
    '滑动触控板可操控两端光标',
  )
  await select(right, '标注')
  const display = await right.locator('.ink-layer').boundingBox()
  await p.mouse.move(display.x + 120, display.y + 112)
  await p.mouse.down()
  for (let i = 0; i <= 42; i++) {
    let rad = (i * 2 * Math.PI) / 42
    await p.mouse.move(
      display.x + 146 + 26 * Math.cos(rad + Math.PI),
      display.y + 94 + 36 * Math.sin(rad + Math.PI),
    )
  }
  await p.mouse.up()
  test(
    (await left.locator('.ink-layer path').getAttribute('d')) ===
      (await right.locator('.ink-layer path').getAttribute('d')),
    '手机画笔的轨迹同步到大屏',
  )
  await shot('paired-ink')
  await select(right, '完成')
  test(!(await p.locator('.ink-layer').count()), '完成后同时清空标注')
  await select(right, '横屏')
  await p.waitForSelector('.app-wide')
  test(!(await p.locator('.dual-computer').count()), '横屏聚焦单台设备')
  await shot('duo-wide')
  await select(p, '竖屏')
  await p.waitForSelector('.secondary-desktop')
  await select(left, '打开出发清单')
  await shot('paired-note')
  await select(p, 'PC 客户端')
  await select(p.getByRole('dialog'), '断开连接')
  await p.waitForSelector('.pc-window')
  await select(p, '用手机连接本机')
  await p.waitForSelector('.quick-field input')
  test(
    (await p.locator('.quick-field input').inputValue()).replace(/\s/g, '') === '862459731',
    'PC 可以将本机设备码预填至手机端',
  )
  await select(p, '发起连接')
  await select(p, '填入演示验证码 735218')
  await select(p, '确认连接')
  await p.waitForSelector('.handheld')
  await select(p.locator('.handheld'), '断开连接')
  await select(p.getByRole('dialog'), '断开连接')
  await select(p, '官网')
  await p.waitForSelector('.hero')
  await select(p, '打开 PC 客户端')
  await p.waitForSelector('.pc-home')
  await select(p, '官网')
  await p.waitForSelector('.hero')
  await select(p, '打开手机 App')
  await p.waitForSelector('.mobile-app')
  test(true, '官网主视觉的两台设备都能进入相应客户端')
  await p.goto(shortcut('双屏联动'))
  await ready(p)
  await p.waitForSelector('.dual-display')
  await select(right, '打开出发清单')
  test((await left.locator('textarea').inputValue()) === '联动编辑已保存', '从快捷入口重新打开后数据仍保留')
  const pc = await context.newPage(),
    app = await context.newPage()
  listen(pc)
  listen(app)
  await Promise.all([pc.goto(shortcut('PC 客户端')), app.goto(shortcut('手机 App'))])
  await Promise.all([ready(pc), ready(app)])
  await select(pc, '工作室的 Mac的更多选项')
  await select(pc, '重命名')
  await pc.getByLabel('设备名称', { exact: true }).fill('同一浏览器中的工作站')
  await select(pc, '保存')
  await app.getByText('同一浏览器中的工作站', { exact: true }).first().waitFor()
  test(true, '同浏览器中两个独立标签页同步设备名称')
  await select(pc, '关闭对话框')
  await app.getByRole('button', { name: /^连接同一浏览器中的工作站/ }).click()
  await app.waitForSelector('.handheld')
  await select(app, '键盘输入')
  await app.getByLabel('编辑远程便签').fill('另一标签页的改动')
  await p.waitForFunction(() => document.querySelector('#orbit-notes')?.value === '另一标签页的改动')
  test(true, '不同标签页共享便签内容')
  await select(app, '文件传输')
  await app.locator('.file-picks button').first().click()
  await select(app, '开始传输 (1)')
  await pc.locator('.pc-sidebar').getByRole('button', { name: '文件传输' }).click()
  await pc.waitForSelector('.transfer-item.running')
  await select(pc, '暂停传输')
  await app.locator('.session-transfer b').filter({ hasText: '已暂停' }).waitFor()
  await pc.waitForTimeout(390)
  test((await p.locator('.dual-title span').innerText()) === '同一浏览器中的工作站', '多个模拟屏幕共享状态')
  await select(pc, '继续传输')
  await pc.waitForSelector('.transfer-item.done', { timeout: 10500 })
  await app.locator('.session-transfer b').filter({ hasText: '已完成' }).waitFor()
  test(true, '手机发起传输、PC 暂停再继续，完成后各端状态一致')
  await select(app.locator('.handheld'), '断开连接')
  await select(app.getByRole('dialog'), '断开连接')
  await app.getByLabel('输入设备码').fill('862459731')
  await select(app, '发起连接')
  await select(app, '填入演示验证码 735218')
  await select(pc, '远程控制')
  await select(pc, '刷新验证码')
  await app.waitForTimeout(240)
  await select(app, '确认连接')
  await app.getByText(/验证码不正确/).waitFor()
  test(true, '在确认途中刷新验证码也会使旧码失效')
  test(errors.length === 0, '无控制台错误或外部网络请求')
} catch (e) {
  console.log(errors)
  await shot('failure-linked')
  for (const [i, page] of context.pages().entries()) {
    await page.screenshot({ path: 'screens/err-linked-' + i + '.png' })
  }
  throw e
} finally {
  await browser.close()
}
