import { launch, url, ready } from './browser.mjs'
import { strict as assert } from 'node:assert'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { mkdir } from 'node:fs/promises'
const browser = await launch()
const errors = [],
  network = []
let passed = 0
const test = (v, msg) => {
  assert.ok(v, msg)
  console.log('通过', ++passed, msg)
}
const only = process.argv.slice(2)
const suites = {
  async desktop(p) {
    const { btn, click, shot, wait, fill, expectText, end, open, hidden } = api(p)
    test(
      (await p.locator('main > #web-help:last-child').count()) === 1 &&
        (await p.getByRole('button', { name: '下载客户端', exact: true }).count()) === 1,
      '离线首页保留首屏下载，常见问题后直接显示页脚',
    )
    await click('产品功能')
    await wait(380)
    await shot('web-features')
    await p.locator('.feature').nth(2).click()
    test(await p.getByRole('dialog', { name: '产品功能' }).isVisible(), '产品功能介绍可打开')
    await p.keyboard.press('Escape')
    test(
      await p
        .locator('.feature')
        .nth(2)
        .evaluate((el) => document.activeElement === el),
      '弹窗关闭后焦点回到按钮',
    )
    await click('应用场景')
    await click('协助家人')
    await click('体验远程协助')
    await fill('临时验证码', '000000')
    await click('确认连接')
    await expectText('验证码不正确')
    await shot('auth-error')
    await click('填入演示验证码 291560')
    await click('确认连接')
    await p.waitForSelector('.win-dock')
    test(await p.locator('.desktop-world').isVisible(), '官网场景可连接虚拟 Windows 桌面')
    await end()
    await p.waitForSelector('.hero')
    await click('体验 PC 客户端')
    await p.waitForSelector('.pc-window')
    await click('收藏家里的电脑')
    await click('收藏')
    await p.waitForSelector('.library-device')
    test(
      (await p.locator('.library-device').count()) === 2 &&
        (await p.locator('.hub-tabs button').nth(2).getAttribute('aria-pressed')) === 'true',
      '首页星标不发起连接，收藏入口只展示已收藏的设备',
    )
    await click('取消收藏家里的电脑')
    await p
      .getByRole('navigation', { name: '电脑客户端菜单' })
      .getByRole('button', { name: '远程控制' })
      .click()
    await p.getByLabel('远程设备码').press('ArrowDown')
    await p.locator('.recent-list button:first-of-type:focus').waitFor()
    await p.keyboard.press('ArrowDown')
    await p.locator('.recent-list button:nth-of-type(2):focus').waitFor()
    await p.keyboard.press('Escape')
    test(
      (await hidden('.recent-list')) && (await p.locator('.device-input input:focus').isVisible()),
      '键盘收起设备列表并返回输入框',
    )
    await click('发起连接')
    await expectText('请输入 9 位数字设备码')
    await fill('远程设备码', '862 459 731')
    await click('发起连接')
    await expectText('这是本机设备码')
    await fill('远程设备码', '999 222 444')
    await click('发起连接')
    await expectText('找不到这台设备')
    await click('选择演示设备码')
    await shot('device-select')
    await p.locator('.recent-list button').first().click()
    test(
      (await p.getByLabel('远程设备码').inputValue()).replaceAll(' ', '') === '526918370',
      '可从列表选择设备码',
    )
    await click('仅观看')
    await p.locator('.transfer-link').click()
    await p.locator('.pc-sidebar').getByRole('button', { name: '远程控制' }).click()
    test(
      (await p.getByLabel('远程设备码').inputValue()).replaceAll(' ', '') === '526918370',
      '切换到传输后保留未提交的设备码',
    )
    test((await p.locator('.mode-select [aria-pressed=true]').innerText()) === '仅观看', '保留权限选择')
    await click('发起连接 · 仅观看')
    await click('填入演示验证码 681429')
    await click('确认连接')
    await p.waitForSelector('.read-only')
    await click('海岛照片')
    test(
      (await hidden('.desk-window')) && (await p.locator('.bar-action[aria-label*="文件传输"]').isDisabled()),
      '仅观看不能操控或传输文件',
    )
    await end()
    await click('连接工作室的 Mac')
    await p.waitForSelector('.read-only')
    test(true, '最近连接沿用已选的仅观看模式')
    await end()
    await p.locator('.mode-select button').first().click()
    await click('连接工作室的 Mac')
    await p.waitForSelector('.workstation')
    await click('选择画质')
    await p.locator('.quality-menu button').last().click()
    test(await p.locator('.quality-ultra').isVisible(), '更换画质')
    await click('关闭远程声音')
    test(await btn('静音，开启远程声音').isVisible(), '远程声音开关')
    await click('全屏')
    test(await p.locator('.window-max').isVisible(), '铺满工作区')
    await click('退出全屏')
    await click('标注')
    const ink = await p.locator('.ink-layer').boundingBox()
    await p.mouse.move(ink.x + 155, ink.y + 200)
    await p.mouse.down()
    await p.mouse.move(ink.x + 402, ink.y + 288, { steps: 12 })
    await p.mouse.up()
    test((await p.locator('.ink-layer path').count()) === 1, '绘制桌面标注')
    await click('撤销一笔')
    test((await p.locator('.ink-layer path').count()) === 0, '可撤销标注')
    await click('完成')
    await click('收起工具栏')
    await click('展开工具栏')
    await click('项目资料')
    await shot('pc-folder')
    const dTop = p.locator('.desk-top')
    const box = await dTop.boundingBox()
    await p.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
    await p.mouse.down()
    await p.mouse.move(box.x + box.width / 2 + 60, box.y + box.height / 2 + 28, { steps: 7 })
    await p.mouse.up()
    test(Math.abs((await dTop.boundingBox()).x - box.x - 60) < 3, '虚拟窗口拖动')
    await fill('搜索远程文件', '海岛')
    test((await p.locator('.finder-files button').count()) === 2, '资料目录按关键字过滤')
    await click('海岛旅行计划.pdf')
    await expectText('第一天')
    await shot('pc-pdf')
    await click('取回这份文件')
    await shot('pdf-pick')
    await click('开始传输 (1)')
    await p.waitForSelector('.session-transfer')
    await p.locator('.session-transfer>button').first().click()
    await click('暂停传输')
    await expectText('已暂停')
    await wait(270)
    const perc = await p.locator('[role=progressbar]').getAttribute('aria-valuenow')
    await wait(400)
    test(perc === (await p.locator('[role=progressbar]').getAttribute('aria-valuenow')), '传输可暂停')
    await click('继续传输')
    // 这里验证完成后再离开，未完成时断开与跨窗口继续由 transfers.mjs 单独控制时钟验证。
    await p.locator('.queue-list .transfer-item.done').waitFor({ timeout: 9000 })
    test(true, '会话队列可恢复已暂停的任务并传输至完成')
    await click('关闭对话框')
    await click('返回项目资料')
    await click('出发清单.txt')
    await fill('编辑远程便签', '演示留存 07:30 去灯塔！')
    await p.keyboard.press('Control+s')
    await shot('pc-note')
    await click('最小化远程窗口')
    await click('打开出发清单')
    test((await p.getByLabel('编辑远程便签').inputValue()).includes('演示留存'), '远程便签自动保存')
    await click('放大远程窗口')
    await shot('note-zoom')
    await click('还原远程窗口')
    await click('关闭远程窗口')
    await click('海岛照片')
    await click('下一张')
    test((await p.locator('.gallery-photo img').getAttribute('alt')) === '雪山日落.webp', '浏览相册')
    await shot('pc-gallery')
    await click('上一张')
    await click('关闭远程窗口')
    await click('打开桌面背景')
    await click('雪山日落')
    test(await p.locator('.remote-wall').evaluate((n) => n.src === window.orbitArt.peak), '虚拟桌面背景可更换')
    await click('海岛灯塔')
    await click('关闭远程窗口')
    await click('打开音乐')
    await click('播放')
    await wait(400)
    test(await btn('暂停').isVisible(), '生成式音频可在点击时启动')
    await click('暂停')
    await click('关闭远程窗口')
    await end()
    await p
      .locator('.pc-sidebar')
      .getByRole('button', { name: /文件传输/ })
      .click()
    await p.waitForSelector('.transfer-item.done', { timeout: 9000 })
    await click('查看海岛旅行计划.pdf')
    await expectText('第一天')
    await click('关闭对话框')
    await click('连接记录')
    await p.waitForSelector('.event-row')
    test((await p.locator('.event-row').count()) >= 5, '会话记录包含刚才的会话')
    await click('手机 App')
    await click('连接工作室的 Mac')
    await p.waitForSelector('.handheld')
    await click('键盘输入')
    test(
      (await p.getByLabel('编辑远程便签').inputValue()).includes('演示留存'),
      'App 与 PC 可以接续编辑同一份便签',
    )
    await end()
    await click('PC 客户端')
    await click('我的设备')
    await fill('搜索设备', '家里')
    test((await p.locator('.library-device').count()) === 1, '搜索设备')
    await click('收藏家里的电脑')
    await click('清空搜索')
    await p.locator('.hub-tabs button').nth(2).click()
    await p.locator('.hub-tabs button:nth-child(3)[aria-pressed="true"]').waitFor()
    test((await p.locator('.library-device').count()) === 2, '收藏设备和筛选')
    await click('家里的电脑的更多选项')
    await click('重命名')
    await fill('设备名称', '周末工作站')
    await click('保存')
    await click('关闭对话框')
    await click('手机 App')
    await expectText('周末工作站')
    await p.reload()
    await ready(p)
    await expectText('周末工作站')
    await click('我的')
    await click('恢复初始演示数据')
    await click('恢复初始数据')
    await click('设备')
    await expectText('家里的电脑')
    test(
      !(await p
        .locator('body')
        .innerText()
        .then((t) => t.includes('周末工作站'))),
      '可重置演示数据',
    )
  },
  async mobile(p) {
    const { btn, click, shot, wait, fill, expectText, end, hidden } = api(p)
    await click('体验手机 App')
    await p.waitForSelector('.mobile-app')
    await click('搜索设备')
    await fill('搜索设备', '旅行')
    test((await p.locator('.mobile-list .device-row').count()) === 1, '手机搜索')
    await p.keyboard.press('Escape')
    test((await p.getByLabel('搜索设备').inputValue()) === '', '按 Esc 先清空搜索词')
    await p.keyboard.press('Escape')
    await p.locator('.mobile-top button[aria-label="搜索设备"]:focus').waitFor()
    await click('搜索设备')
    await fill('搜索设备', '旅行')
    await click('只看在线')
    await expectText('没有匹配的设备')
    await click('重置筛选')
    await click('取消')
    await p.locator('.app-quick').getByRole('button', { name: '仅观看' }).click()
    await click('发起连接 · 仅观看')
    const modal = p.getByRole('dialog')
    test(
      (await modal.locator('.mode-select [aria-pressed=true]').innerText()) === '仅观看',
      '手机输入框与设备选择弹窗共享连接权限',
    )
    await fill('远程设备码', '５２６-９１８ ３７０')
    await p.keyboard.press('Escape')
    await click('发起连接 · 仅观看')
    test((await modal.locator('.auth-type').innerText()).includes('仅观看'), '快速连接不能将仅观看改为控制')
    await fill('临时验证码', '6814299')
    await click('确认连接')
    await expectText('验证码不正确')
    await fill('临时验证码', '６８１ ４２９')
    await click('确认连接')
    await p.waitForSelector('.handheld.read-only')
    test(true, '手机接受全角分组输入，超长验证码不会被截断提交')
    await end()
    await p.locator('.app-quick').getByRole('button', { name: '远程控制' }).click()
    await click('清空设备码')
    await click('发起连接')
    await shot('mobile-quick')
    await p.getByLabel('远程设备码').press('ArrowDown')
    await p.locator('.recent-list button:first-of-type:focus').waitFor()
    await p.keyboard.press('Escape')
    test(
      (await hidden('.recent-list')) && (await p.getByRole('dialog').isVisible()),
      '收起设备列表时保留快速连接弹窗',
    )
    await p.locator('.sample-pick button').first().click()
    await p.getByRole('dialog').getByRole('button', { name: '发起连接' }).click()
    await click('填入演示验证码 681429')
    await click('确认连接')
    await p.waitForSelector('.handheld')
    const pad = await p.locator('.trackpad').boundingBox()
    const world = await p.locator('.desktop-world').boundingBox()
    const icon = await btn('项目资料').boundingBox()
    await p.mouse.move(pad.x + pad.width * 0.74, pad.y + pad.height * 0.67)
    await p.mouse.down()
    await p.mouse.move(
      pad.x + pad.width * 0.74 + (icon.x + icon.width / 2 - world.x - world.width * 0.535) / 1.36,
      pad.y + pad.height * 0.67 + (icon.y + icon.height / 2 - world.y - world.height * 0.47) / 1.36,
      { steps: 14 },
    )
    await p.mouse.up()
    await p.locator('.trackpad').click()
    await p.waitForSelector('.finder')
    test(true, '触控板滑动并点按图标打开文件夹')
    await shot('phone-finder')
    await click('关闭远程窗口')
    await click('键盘输入')
    await fill('编辑远程便签', '在手机上记录灵感')
    await shot('phone-note')
    await click('横屏')
    await wait(300)
    await shot('phone-wide')
    test((await p.locator('.desktop-world').boundingBox()).height > 650, '竖屏手机可切换横向远程预览')
    await click('竖屏')
    await click('关闭远程窗口')
    await click('选择画质')
    await shot('phone-quality')
    await p.locator('.quality-menu button').nth(1).click()
    await click('文件传输')
    await click('发送文件')
    await p.locator('.file-picks button').nth(1).click()
    await shot('phone-share')
    await click('开始传输 (1)')
    await p.locator('.session-transfer b').filter({ hasText: '已完成' }).waitFor({ timeout: 9000 })
    await click('项目资料')
    await click('旅行预算.xlsx')
    await expectText('1,660')
    await shot('phone-budget')
    await click('关闭远程窗口')
    await end()
    await click('传输')
    await shot('phone-tasks')
    await click('新建传输')
    await click('选择家里的电脑')
    await click('全选')
    await click('开始传输 (4)')
    await p.waitForSelector('.transfer-item.running')
    await p.locator('.task-tools').first().getByRole('button', { name: '取消传输' }).click()
    await p.getByRole('dialog').getByRole('button', { name: '取消传输' }).click()
    await expectText('已取消')
    await shot('mobile-transfer-rows')
    await click('重新传输')
    await click('记录')
    await p.waitForSelector('.event-row')
    await click('清空记录')
    await p.getByRole('dialog').getByRole('button', { name: '清空记录' }).click()
    await expectText('暂无连接记录')
    await click('设备')
    test(
      (await p.locator('.mobile-recent').count()) === 0 &&
        (await p.locator('.mobile-list .device-row').count()) === 4,
      '清空连接记录后不再显示最近设备，保留设备和收藏',
    )
    test((await p.locator('.mobile-list .pinned-mark').count()) === 1, '清空记录未移除收藏标记')
    await click('唤醒旅行笔记本')
    await click('模拟唤醒')
    await p.waitForSelector('.handheld')
    await end()
    test(await btn('连接旅行笔记本').isVisible(), '模拟唤醒离线设备并连接')
    test((await p.locator('.mobile-recent').innerText()).includes('旅行笔记本'), '新会话结束后恢复最近连接')
    await click('添加设备')
    await p.locator('.helper-box.clickable').click()
    await fill('备注名（选填）', '会议室电脑')
    await click('保存设备')
    await p.getByRole('button', { name: /连接会议室电脑/ }).waitFor({ state: 'visible' })
    test((await p.getByRole('dialog').count()) === 0, '保存新设备不发起连接')
    await click('连接会议室电脑')
    await click('填入演示验证码 528301')
    await click('确认连接')
    await p.waitForSelector('.handheld')
    await end()
    test(await btn('连接会议室电脑').isVisible(), '新增演示设备并验证')
  },
  async access(p) {
    const { btn, click, shot, wait, fill, expectText, end, hidden } = api(p)
    await click('体验 PC 客户端')
    await click('显示验证码')
    const original = await p.locator('.code-block strong').innerText()
    await click('刷新验证码')
    const code = await p.locator('.code-block strong').innerText()
    test(code !== original && /^\d{6}$/.test(code), '本机验证码刷新')
    await click('设置')
    await p.getByRole('switch', { name: '允许连接本机' }).click()
    await click('手机 App')
    await click('搜索设备')
    await expectText('已关闭连接')
    await click('只看在线')
    test(
      (await p.getByText('我的办公本', { exact: true }).count()) === 0,
      '关闭本机连接时不计入手机可连接的在线设备',
    )
    await click('取消')
    await fill('输入设备码', '862459731')
    await click('发起连接')
    await expectText('已关闭')
    await click('PC 客户端')
    await click('设置')
    await p.getByRole('switch', { name: '允许连接本机' }).click()
    await p.getByRole('switch', { name: '每次连接需要我确认' }).click()
    await click('手机 App')
    await fill('输入设备码', '862459731')
    await click('发起连接')
    await fill('临时验证码', original)
    await click('确认连接')
    await expectText('验证码不正确')
    await fill('临时验证码', code)
    await click('确认连接')
    await shot('permission-modal')
    await click('拒绝')
    test(await hidden('.session'), '收到拒绝后不会创建会话')
    await click('发起连接')
    await fill('临时验证码', code)
    await click('确认连接')
    await click('同意连接')
    await p.waitForSelector('.session')
    test(true, '允许访问后可建立会话')
    await end()
  },
  async export(p) {
    const { btn, click, shot, wait, fill, expectText, end, hidden } = api(p)
    await click('下载中心')
    await click('iOS')
    await shot('save-demo')
    await p.getByRole('dialog', { name: '下载中心' }).getByRole('button', { name: '在线体验' }).click()
    // 连接成功会用远程桌面替换设备列表，直接核对手机内的会话和当前设备。
    await p.waitForSelector('.phone-body .session.handheld')
    test(p.url().endsWith('#app/remote/526918370/control'), '从 iOS 入口进入手机端远程体验')
    await end()
    await expectText('远程控制')
  },
}
function api(p) {
  const btn = (name) =>
    [
      '选择画质',
      '连接工作室的 Mac',
      '唤醒旅行笔记本',
      '连接旅行笔记本',
      '连接会议室电脑',
      '选择家里的电脑',
    ].includes(name)
      ? p.getByRole('button', { name: new RegExp('^' + name) })
      : p.getByRole('button', { name, exact: true })
  const click = async (name) => {
    await btn(name).click()
  }
  const shot = async (name) => {
    await p.waitForTimeout(110)
    await p.screenshot({ path: 'screens/' + name + '.png', animations: 'disabled' })
  }
  const wait = (ms) => p.waitForTimeout(ms)
  const fill = (name, text) => p.getByLabel(name, { exact: true }).fill(text)
  const expectText = async (s) => {
    await p.getByText(s, { exact: false }).first().waitFor({ state: 'visible' })
    test(true, '可见 ' + s)
  }
  const end = async () => {
    await p.locator('.session .end-session').click()
    await p.getByRole('dialog').getByRole('button', { name: '断开连接' }).click()
    await p.waitForSelector('.session', { state: 'hidden' })
  }
  const hidden = (sel) =>
    p
      .locator(sel)
      .first()
      .isVisible()
      .then((v) => !v)
  return { btn, click, shot, wait, fill, expectText, end, hidden }
}
try {
  await mkdir('checks/artifacts', { recursive: true })
  for (const [name, run] of Object.entries(suites)) {
    if (only.length && !only.includes(name)) continue
    const mobile = name === 'mobile'
    const p = await browser.newPage({
      viewport: mobile ? { width: 390, height: 844 } : { width: 1366, height: 820 },
      isMobile: mobile,
      hasTouch: mobile,
      reducedMotion: 'reduce',
      acceptDownloads: true,
    })
    p.on('pageerror', (e) => errors.push(e.message))
    p.on('console', (m) => {
      if (m.type() === 'error') errors.push(m.text().slice(0, 500))
    })
    p.on('request', (r) => {
      if (/^https?:/.test(r.url())) network.push(r.url().slice(0, 128))
    })
    p.setDefaultTimeout(4400)
    try {
      console.log('开始测试', name)
      await p.goto(url)
      await ready(p)
      await run(p)
    } catch (e) {
      console.error('失败', name, e.message.slice(0, 1400))
      process.exitCode = 1
      await p.screenshot({ path: 'screens/failure-' + name + '.png' })
    } finally {
      await p.close()
    }
  }
  test(!network.length, '全程无外部联网请求')
  if (errors.length) console.error(errors)
  test(!errors.length, '控制台和浏览器无错误')
} finally {
  await browser.close()
}
