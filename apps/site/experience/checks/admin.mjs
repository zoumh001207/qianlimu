import { strict as assert } from 'node:assert'
import { resolve } from 'node:path'
import { launch } from './browser.mjs'

// 所有请求由测试进程应答，不使用浏览器已有的登录状态，也不访问真实账号服务。
const origin = 'http://127.0.0.1:8124'
const root = resolve('../../account/src/main/resources/static')
const assets = new Map([
  ['/admin', 'admin.html'],
  ['/admin.css', 'admin.css'],
  ['/admin.js', 'admin.js'],
  ['/qianlimu.svg', resolve('../../desktop/resources/brand/qianlimu.svg')],
])
const browser = await launch()
const errors = []
try {
  const p = await browser.newPage({
    viewport: { width: 1366, height: 820 },
    reducedMotion: 'reduce',
    serviceWorkers: 'block',
  })
  p.setDefaultTimeout(6000)
  p.on('pageerror', (error) => errors.push(error.message))
  const users = Array.from({ length: 21 }, (_, i) => ({
    id: String(i),
    nickname: '测试用户' + i,
    publicId: 'QLM000000' + i,
    email: i + '@example.test',
    status: i === 20 ? 'disabled' : 'active',
    createdAt: 1700000000000,
    sessions: 0,
    devices: 1,
    computers: 0,
  }))
  let access = 401
  const posts = []
  await p.route('**/*', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    if (url.origin !== origin) {
      errors.push('意外外部请求 ' + url.origin)
      return route.abort()
    }
    if (assets.has(path)) return route.fulfill({ path: resolve(root, assets.get(path)) })
    const endpoint = path.replace('/api/v1/admin/', '')
    const reply = (json, status = 200) => route.fulfill({ json, status })
    if (access !== 200) return reply({}, access)
    if (endpoint === 'me') return reply({ email: users[0].email })
    if (endpoint === 'stats')
      return reply({
        users: 21,
        usersToday: 2,
        usersWeek: 6,
        disabled: 1,
        devices: 21,
        computers: 0,
        sessions: 0,
      })
    if (endpoint === 'users') {
      const query = url.searchParams
      const from = Number(query.get('page')) * Number(query.get('size'))
      const list = users.filter(
        (user) =>
          (!query.get('status') || user.status === query.get('status')) &&
          user.nickname.includes(query.get('q')),
      )
      return reply({ total: list.length, users: list.slice(from, from + Number(query.get('size'))) })
    }
    const [, id, action] = endpoint.split('/')
    const item = users.find((user) => user.id === id)
    if (item && req.method() === 'GET')
      return reply({
        ...item,
        identities: [{ provider: 'email', subject: item.email, linkedAt: item.createdAt }],
        devices: [{ label: '测试设备', platform: 'Windows', seenAt: item.createdAt }],
        computers: [],
        events: [],
      })
    if (item && req.method() === 'POST') {
      posts.push([action, req.headers()['x-qlm-request']])
      if (action === 'rename') {
        if (req.postDataJSON().nickname === '失败') return reply({ message: '昵称保存失败' }, 400)
        item.nickname = req.postDataJSON().nickname
      } else if (action === 'status') item.status = req.postDataJSON().status
      else if (action === 'delete') users.splice(users.indexOf(item), 1)
      else if (action !== 'revoke-sessions') errors.push(action)
      return reply({ ok: true })
    }
    errors.push(path)
    return reply({}, 404)
  })
  const click = (selector) => p.locator(selector).click()
  const ready = (selector) => p.locator(selector).first().waitFor()
  const fits = async () =>
    assert.ok(
      await p.evaluate(
        () =>
          document.documentElement.scrollWidth <= innerWidth &&
          [...document.querySelectorAll('dialog[open]')].every((d) => d.scrollWidth <= d.clientWidth + 1),
      ),
    )
  for (access of [401, 403, 500]) {
    await p.goto(origin + '/admin')
    await ready(access === 500 ? '#retry' : '#gate-login')
    assert.ok(await p.locator('#shell').isHidden())
    if (access !== 500) {
      assert.equal(
        await p.locator('#gate-login').getAttribute('href'),
        access === 401 ? '/account/#admin' : '/account/',
      )
    }
  }
  access = 200
  await click('#retry')
  await click('[data-filter="disabled"]')
  await ready('[data-detail="20"]')
  assert.equal(await p.locator('#rows tr').count(), 1)
  await click('#filters [type=reset]')
  await click('[data-detail="0"]')
  await ready('[data-act="delete"]')
  assert.ok(await p.locator('[data-act="delete"]').isDisabled())
  assert.ok(await p.locator('[data-act="status"]').isDisabled())
  await p.keyboard.press('Escape')
  await click('#next')
  await ready('[data-detail="20"]')
  await click('#refresh-users')
  await ready('#rows:not([aria-busy]) [data-detail="20"]')
  assert.match(await p.locator('#pageinfo').innerText(), /2 \/ 2/)
  for (const width of [1024, 812, 390, 320]) {
    await p.setViewportSize({ width, height: width === 812 ? 375 : 800 })
    await fits()
    for (const cell of ['email', 'date', 'usage']) assert.ok(await p.locator('#rows .' + cell).isVisible())
  }
  await click('[data-detail="20"]')
  await p.locator('#nickname').fill('失败')
  await click('#rename-form button')
  await ready('#detail-message:text("昵称保存失败")')
  assert.equal(await p.locator('#nickname').inputValue(), '失败')
  const name = '<b>昵称</b>'
  await p.locator('#nickname').fill(name)
  await click('#rename-form button')
  await ready('#detail-message:text("昵称已更新")')
  assert.equal(await p.locator('#detail-title').innerText(), name)
  await click('[data-act="status"]')
  await click('#confirm [value=cancel]')
  assert.equal(posts.length, 2)
  await click('[data-act="status"]')
  await click('#confirm-go')
  await ready('[data-act="status"]:text("停用账号")')
  await click('[data-act="delete"]')
  await fits()
  await click('#confirm-go')
  await ready('[data-detail="0"]')
  assert.match(await p.locator('#pageinfo').innerText(), /1 \/ 1/)
  assert.deepEqual(
    posts,
    ['rename', 'rename', 'status', 'delete'].map((action) => [action, '1']),
  )
  await p.locator('#q').fill('没有这个用户')
  await p.locator('#q').press('Enter')
  await ready('#rows .empty')
  await click('#rows [data-clear]')
  await ready('[data-detail="0"]')
  assert.equal(await p.locator('#q').inputValue(), '')
  await click('button[data-view=overview]')
  await ready('#refresh:enabled')
  access = 401
  await click('#refresh')
  await ready('#gate-login')
  assert.ok(await p.locator('#shell').isHidden())
  for (const selector of ['#who', '#rows', '#account-stats', '#device-stats', '#detail', '#confirm-copy']) {
    assert.equal(await p.locator(selector).textContent(), '')
  }
  access = 200
  const change = () =>
    p.evaluate(() => {
      const ch = new BroadcastChannel('qianlimu-account-session')
      ch.postMessage('changed')
      ch.close()
    })
  await change()
  await ready('#account-stats b')
  await click('button[data-view=users]')
  await click('[data-detail="0"]')
  await ready('#nickname')
  access = 403
  await change()
  await ready('#gate-login')
  assert.equal(await p.locator('#gate-login').getAttribute('href'), '/account/')
  assert.ok(await p.locator('#detail').isHidden())
  assert.equal(await p.locator('#rows').textContent(), '')
  assert.equal(await p.locator('#detail').textContent(), '')
  assert.deepEqual(errors, [])
  console.log('管理端登录、权限、筛选翻页、窄屏信息、失败恢复、本人限制、二次确认和过期会话检查通过')
} finally {
  await browser.close()
}
