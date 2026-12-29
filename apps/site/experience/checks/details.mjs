import { launch, url, ready } from './browser.mjs'
import { strict as assert } from 'node:assert'
import { readFile, mkdir } from 'node:fs/promises'
const browser = await launch()
let count = 0
const errors = []
const check = (condition, label) => {
  assert.ok(condition, label)
  console.log('通过', ++count, label)
}
const button = (p, name) => p.getByRole('button', { name, exact: true })
const click = (p, name) => button(p, name).click()
function monitor(p) {
  p.setDefaultTimeout(7000)
  p.on('pageerror', (e) => errors.push(e.message))
  p.on('console', (m) => {
    if (m.type() === 'error') errors.push(m.text().slice(0, 400))
  })
  p.on('request', (r) => {
    if (/^https?:/.test(r.url())) errors.push('外部请求 ' + r.url().slice(0, 70))
  })
}
try {
  await mkdir('checks/artifacts', { recursive: true })
  const ctx = await browser.newContext({
    viewport: { width: 1366, height: 768 },
    reducedMotion: 'reduce',
    acceptDownloads: true,
    offline: true,
  })
  const p = await ctx.newPage()
  monitor(p)
  await p.goto(url + '#pc')
  await ready(p)
  await click(p, '最小化')
  await p.locator('.minimized').click()
  await click(p, '最大化')
  check(await p.locator('.window-max .pc-window').isVisible(), 'PC 窗口最小化、还原和最大化')
  await click(p, '还原窗口')
  await click(p, '我的设备')
  const search = p.getByLabel('搜索设备', { exact: true })
  await search.fill('工作室的 MAC')
  check((await p.locator('.library-device').count()) === 1, 'PC 搜索可识别带空格的设备名')
  await search.fill('526-918-370')
  check((await p.locator('.library-device').count()) === 1, '设备码搜索支持连字符')
  await search.fill('ｍａｃＯＳ 工作 ５２６　９１８')
  check((await p.locator('.library-device').count()) === 1, '支持跨设备名、系统和设备码查找')
  for (const text of ['526 370', 'Ｍａｃ　526 - 370', 'Mac Windows', '---']) {
    await search.fill(text)
    check((await p.locator('.library-device').count()) === 0, '搜索排除不相符的分组数字或系统 ' + text)
  }
  await search.press('Escape')
  check((await search.inputValue()) === '', '退出搜索输入后恢复设备列表')
  await p.getByRole('button', { name: /^我的电脑/ }).click()
  await p.waitForURL(/#pc\/devices\/account$/)
  const order = p.getByRole('combobox', { name: '设备排序' })
  check(!(await order.count()), '本地设备的排序不会出现在账号目录')
  await p.getByRole('button', { name: /^我的电脑/, pressed: true }).waitFor()
  check((await p.locator('.library-device').count()) === 2, '账号电脑和本机保存的设备分开显示')
  await search.fill('无匹配结果')
  await click(p, '添加设备')
  await p.getByLabel('添加设备码').fill('５２６ ９１８ ３７０')
  await click(p, '保存设备')
  check((await p.getByRole('alert').first().innerText()).includes('已经在列表'), '拒绝重复保存')
  await p.getByLabel('添加设备码').fill('１６７ ３２０ ９４８')
  await click(p, '保存设备')
  await p.waitForURL(/#pc\/devices$/)
  await p.locator('.library-device').filter({ hasText: '小林的电脑' }).waitFor()
  const lastDevice = p.locator('.library-device').last()
  check((await lastDevice.innerText()).includes('旅行笔记本'), '设备默认在线优先')
  await order.selectOption('最近连接')
  check((await lastDevice.innerText()).includes('小林的电脑'), '仅添加过的设备排在最近连接之后')
  await order.selectOption('设备名称')
  await search.fill('电脑')
  check(
    (await lastDevice.innerText()).includes('小林的电脑') && (await p.locator('.library-device').count()) === 2,
    '按名称排列可与搜索条件组合',
  )
  await click(p, '清空搜索')
  check(await search.evaluate((input) => document.activeElement === input), '清除搜索后可以继续键入设备名')
  check(
    (await search.inputValue()) === '' && (await p.getByRole('dialog').count()) === 0,
    '保存后退出搜索与筛选，不发起连接',
  )
  await p.reload()
  await ready(p)
  await p.locator('.library-device').filter({ hasText: '小林的电脑' }).locator('.library-pick').click()
  await p.getByRole('dialog', { name: '验证连接' }).waitFor()
  await p.keyboard.press('Escape')
  check(!p.url().includes('remote'), '重新打开后首连仍需验证，取消验证不会创建会话')
  await click(p, '添加设备')
  await p.getByRole('button', { name: '查看设备详情' }).waitFor()
  check(!(await p.getByLabel('添加设备码').count()), '唯一可添加的演示设备已存在时直接显示详情入口')
  await p.keyboard.press('Escape')
  await click(p, '手机 App')
  await click(p, '只看在线')
  await click(p, '搜索设备')
  await order.selectOption('最近连接')
  check(
    (await p.locator('.mobile-list .device-row').first().innerText()).includes('526 918 370'),
    '手机设备目录使用最近连接顺序',
  )
  await order.selectOption('设备名称')
  check(
    (await p.locator('.mobile-list .device-row').last().innerText()).includes('小林的电脑'),
    '手机设备名称按中文排列',
  )
  await search.fill('工作室的　ＭａＣ')
  check((await p.locator('.mobile-list .device-row').count()) === 1, '手机支持全角字母和空格搜索')
  await search.fill('旅行　Win ＷＩＮＤＯＷＳ ７０４－１８６‑３２９')
  await click(p, '收藏旅行笔记本')
  await click(p, '只看收藏')
  const rows = p.locator('.mobile-list .device-row')
  check(
    (await rows.count()) === 1 && (await rows.first().innerText()).includes('704 186 329'),
    '手机可按设备码查找离线设备并收藏，未发起连接',
  )
  await click(p, '只看在线')
  await p.getByText('没有匹配的设备', { exact: true }).waitFor()
  await search.fill('')
  check(
    (await rows.count()) === 1 && (await rows.first().innerText()).includes('工作室的 Mac'),
    '只看在线、收藏和搜索可同时生效',
  )
  await click(p, '只看在线')
  await click(p, '取消收藏工作室的 Mac')
  check(
    (await rows.count()) === 1 && (await button(p, '只看收藏').evaluate((el) => el === document.activeElement)),
    '取消收藏后列表立即更新，焦点回到收藏筛选',
  )
  await click(p, '取消')
  check(
    (await button(p, '只看在线').getAttribute('aria-pressed')) === 'true' &&
      (await p.locator('.mobile-recent').innerText()).includes('工作室的 Mac'),
    '首页保留原来的在线筛选，最近连接顺序不受收藏影响',
  )
  await click(p, 'PC 客户端')
  await click(p, '我的设备')
  await p.getByRole('button', { name: /^收藏/ }).first().click()
  await p.waitForURL(/#pc\/devices\/favorites$/)
  const starred = p.locator('.library-device')
  check(
    (await starred.count()) === 1 && (await starred.first().innerText()).includes('旅行笔记本'),
    '同一体验内 PC 设备目录同步手机收藏',
  )
  await click(p, '设置')
  await p.getByRole('switch', { name: '每次连接需要我确认' }).click()
  const app = await ctx.newPage()
  monitor(app)
  await app.goto(url + '#app')
  await ready(app)
  await app.getByLabel('输入设备码').fill('862459731')
  await click(app, '发起连接')
  await click(app, '填入演示验证码 735218')
  await click(app, '确认连接')
  await app.getByRole('dialog', { name: '收到连接请求' }).waitFor()
  await p.getByRole('switch', { name: '允许连接本机' }).click()
  await app.waitForTimeout(300)
  await click(app, '同意连接')
  await button(app, '打开 PC 设置').waitFor()
  check(!(await app.locator('.session').count()), '待审批时，PC 关闭连接后可阻止此次请求')
  await app.close()
  await p.goto(url + '#app/remote/526918370/control')
  await p.waitForSelector('.handheld')
  await click(p, '键盘输入')
  const note = '去海边散步\n☑ 充好相机电池\n☐ 带上散步地图'
  await p.getByLabel('编辑远程便签').fill(note)
  await click(p, '关闭远程窗口')
  await click(p, '文件传输')
  await p.getByRole('checkbox', { name: /出发清单/ }).click()
  await click(p, '开始传输 (1)')
  await p.locator('.session-transfer').waitFor()
  await click(p, '标注')
  check(
    !(await p.locator('.session-transfer').count()) && (await p.locator('.ink-actions').isVisible()),
    '同步传输时标注工具没有被进度框遮挡',
  )
  await click(p, '完成')
  await p.locator('.session-transfer b').filter({ hasText: '已完成' }).waitFor({ timeout: 11000 })
  await p.locator('.session-transfer button').first().click()
  await click(p, '查看出发清单.txt')
  check((await p.locator('.note-preview').textContent()) === note, '传输后的便签保留换行和中文内容')
  const saved = p.waitForEvent('download')
  await click(p, '保存示例文件到本机')
  const download = await saved
  await download.saveAs('checks/artifacts/示例便签.txt')
  check(
    download.suggestedFilename() === '出发清单.txt' &&
      (await readFile('checks/artifacts/示例便签.txt', 'utf8')) === note,
    '实际导出为 UTF-8 文本，内容与编辑结果一致',
  )
  await click(p, '关闭对话框')
  await p.goto(url + '#app/remote/318472905/view')
  await p.waitForSelector('.read-only')
  check(
    (await button(p, '键盘输入').isDisabled()) &&
      (await button(p, '文件传输').isDisabled()) &&
      !(await p.locator('.desk-window').count()),
    '切换只读设备后清除上一台的窗口与操作',
  )
  await ctx.close()

  const mobile = await browser.newPage({
    viewport: { width: 320, height: 568 },
    isMobile: true,
    hasTouch: true,
    offline: true,
    reducedMotion: 'reduce',
  })
  monitor(mobile)
  await mobile.addInitScript(() => {
    // 浏览器禁用本地存储时，原型仍可在本次打开期间体验。
    Object.defineProperty(window, 'localStorage', {
      get() {
        throw new DOMException('演示存储被关闭', 'SecurityError')
      },
    })
  })
  await mobile.goto(url)
  await ready(mobile)
  await button(mobile, '展开导航').tap()
  await button(mobile, '帮助中心').tap()
  await mobile.waitForFunction(() => window.scrollY > 100)
  check(await button(mobile, '展开导航').isVisible(), '小屏菜单打开后可正确定位帮助中心')
  await button(mobile, '在线体验').tap()
  await mobile.waitForSelector('.handheld')
  check(await mobile.locator('.trackpad').isVisible(), '小屏从官网直达手机远程界面')
  await button(mobile, '标注').tap()
  const message = await mobile.locator('.annotating .trackpad span').boundingBox()
  const tools = await mobile.locator('.ink-actions').boundingBox()
  const pad = await mobile.locator('.annotating .trackpad').boundingBox()
  check(
    message.y >= pad.y - 1 &&
      message.y + message.height < tools.y &&
      tools.x >= 0 &&
      tools.x + tools.width <= 321,
    '320 像素手机上的标注说明与工具均完整可见',
  )
  await button(mobile, '完成').tap()
  await button(mobile, '键盘输入').tap()
  await mobile.getByLabel('编辑远程便签').fill('关闭存储时的临时修改')
  await button(mobile, '关闭远程窗口').tap()
  await button(mobile, '出发清单').tap()
  check(
    (await mobile.getByLabel('编辑远程便签').inputValue()) === '关闭存储时的临时修改',
    '禁用存储时，当前页面仍可操作和编辑',
  )
  await mobile.setViewportSize({ width: 844, height: 390 })
  await mobile.waitForTimeout(220)
  await button(mobile, '关闭远程窗口').tap()
  await button(mobile, '海岛照片').tap()
  await button(mobile, '下一张').tap()
  check(
    (await mobile.locator('.gallery-photo img').getAttribute('alt')) === '雪山日落.webp',
    '浏览器模拟触控下横屏布局可直接浏览照片',
  )
  await mobile.close()
  check(!errors.length, '全流程离线，浏览器没有报错')
} catch (e) {
  console.log(errors)
  for (const [i, ctx] of browser.contexts().entries()) {
    for (const [j, p] of ctx.pages().entries())
      await p.screenshot({ path: 'screens/err-details-' + i + '-' + j + '.png' })
  }
  throw e
} finally {
  await browser.close()
}
