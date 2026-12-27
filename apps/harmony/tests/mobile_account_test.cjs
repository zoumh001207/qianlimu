// 正式代码通过隔离的 ArkTS 传输桩运行。测试不会向真实邮箱发信，也不会连接远端设备。
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require(process.argv[2]);
const root = process.argv[3];
function load(name, imports = {}) {
  const code = ts.transpileModule(fs.readFileSync(path.join(root, name + '.ets'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020, experimentalDecorators: true },
    reportDiagnostics: true
  });
  assert.equal(code.diagnostics.length, 0, name);
  const exports = {};
  vm.runInNewContext(code.outputText, {
    exports, Observed: value => value, Uint8Array, ArrayBuffer, require: key => {
      assert.ok(imports[key], key);
      return imports[key];
    }
  });
  return exports;
}
const model = load('AccountModel');
const { MobileAccount, accountMailbox, accountDirectory, accountStatus } = model;
const token = 'm'.repeat(43);
let now = 2000, responses = [], actions = [], stored = '', stopped = 0;
const address = '100002@qq.com';
const fresh = { agreement: 'rev.2', retryAfter: 45, expiresIn: 300 };
const grant = { status: 'accepted', token, expiresIn: 500, confirmWithin: 30 };
const user = { nickname: '山川', userId: 'AB23456789', deviceLabel: 'HarmonyOS' };
const peer = {
  label: '开发机', id: '12345678-1234-1234-1234-123456789abc', platform: 'windows',
  state: 'online', self: false, validUntil: 12345
};
const directory = { serverTime: 10000, computers: [peer] };
function reply(data = {}, status = 200, retryAfter = 0) {
  return { status, retryAfter, payload: JSON.stringify(data) };
}
const service = {
  async send(route, body, value) {
    assert.equal(value, ['me', 'computers', 'computers/resolve', 'logout'].includes(route) ? token : '');
    const fields = body ? JSON.parse(body) : null;
    if (route === 'computers/resolve') assert.deepEqual(fields, { id: peer.id });
    if (route.startsWith('email/')) {
      assert.equal(fields.email, address);
      assert.equal(fields.platform, 'harmony');
      assert.equal(fields.installation, '0'.repeat(36));
    }
    if (route === 'email/login') {
      assert.equal(fields.code, '012345');
      assert.equal(fields.agreement, fresh.agreement);
      assert.equal(fields.label, 'HarmonyOS');
    }
    actions.push(route);
    if (route === 'logout') return reply();
    assert.ok(responses.length, '没有为 ' + route + ' 准备响应');
    return await responses.shift();
  },
  stop() { stopped++ }
};
const account = new MobileAccount(service, () => now, () => '0'.repeat(36), value => { stored = value; });
const view = account.view;
const flush = async () => { for (let i = 0; i < 15; ++i) await Promise.resolve(); };

async function verifyTransport() {
  let httpStatus = 200, responseBody = user;
  let lastConfig, sent, closed = 0;
  const rcp = {
    Request: class { constructor(url, method, headers, payload) { sent = { url, method, headers, payload }; } },
    createSession(config) {
      lastConfig = config;
      return {
        fetch: async () => ({
          statusCode: httpStatus, headers: { 'content-type': 'application/json;charset=utf-8' },
          body: new TextEncoder().encode(JSON.stringify(responseBody)).buffer
        }),
        close() { closed++; }
      };
    }
  };
  const { AccountService } = load('AccountService', {
    '@kit.RemoteCommunicationKit': { rcp },
    '@kit.ArkTS': { util: { TextDecoder: { create: () => ({ decodeWithStream: data => new TextDecoder().decode(data) }) } } },
    './AccountModel': model
  });
  const network = new AccountService();
  const result = await network.send('me', '', token);
  assert.equal(lastConfig.requestConfiguration.transfer.autoRedirect, false);
  assert.equal(sent.url, 'https://qlm.zoumh.com/api/v1/client/me');
  assert.equal(sent.method, 'GET');
  assert.equal(sent.headers.Authorization, 'Bearer ' + token);
  assert.equal(sent.headers['X-Qlm-Request'], '1');
  assert.deepEqual(JSON.parse(result.payload), user);
  assert.equal(closed, 1);
  await network.send('computers/resolve', JSON.stringify({ id: peer.id }), token);
  assert.equal(sent.url, 'https://qlm.zoumh.com/api/v1/client/computers/resolve');
  assert.equal(sent.method, 'POST');
  assert.equal(sent.headers.Authorization, 'Bearer ' + token);
  assert.deepEqual(JSON.parse(sent.payload), { id: peer.id });
  assert.equal(lastConfig.requestConfiguration.transfer.timeout.transferMs, 10000);
  httpStatus = 503;
  responseBody = { error: 'mail_failed', message: '不可显示的远端文本' };
  const failure = await network.send('email/request', '{}', '');
  assert.equal(lastConfig.requestConfiguration.transfer.timeout.transferMs, 23000);
  assert.equal(failure.mailIssue, 'mail_failed');
  assert.equal(failure.payload, '');
  await assert.rejects(network.send('computers/resolve', '', token));
  await assert.rejects(network.send('computers/resolve', '{}', ''));
  await assert.rejects(network.send('me', '', 'invalid'));
  await assert.rejects(network.send('email/request', '{}', token));
  await assert.rejects(network.send('../config', '', ''));
}

(async () => {
  await verifyTransport();
  assert.equal(accountMailbox(' １００００２ '), address);
  assert.equal(accountMailbox(' Studio+１@Sub.Example.ORG '), 'studio+1@sub.example.org');
  assert.equal(accountMailbox('user@163.com'), 'user@163.com');
  for (const bad of ['abc@qq..com.bad', 'a@host-.org', 'a@host', 'a@host.invalid', 'a@host.org\r\n',
    'a'.repeat(65) + '@host.org']) assert.equal(accountMailbox(bad), '');
  assert.equal(accountMailbox('127.0.0.1'), '');
  assert.throws(() => accountDirectory(JSON.stringify({ serverTime: 1, computers: [peer, peer] }), 0));
  assert.throws(() => accountDirectory(JSON.stringify({ serverTime: 1, computers: [{ ...peer, label: 'a\u202eb' }] }), 0));
  const listed = accountDirectory(JSON.stringify(directory), 0);
  assert.equal(accountStatus(listed[0], 2344), '在线');
  assert.equal(accountStatus(listed[0], 2345), '离线');
  account.update(false, true, true);
  account.editEmail(address);
  await account.sendCode();
  assert.equal(actions.length, 0);
  account.update(true, true, true);
  responses.push(reply(fresh));
  await Promise.all([account.sendCode(), account.sendCode()]);
  assert.deepEqual(actions, ['email/request']);
  assert.equal(view.resend, 45);
  assert.equal(view.remaining, 300);
  account.editCode('文字 012345');
  assert.equal(view.code, '');
  account.editCode('０１２-３４５');
  assert.equal(view.code, '012345');
  await account.signIn();
  assert.equal(actions.length, 1);
  account.agree(true);
  account.editEmail('100003');
  assert.equal(view.resend, 0);
  assert.equal(view.agreed, false);
  assert.equal(view.code, '');
  account.editEmail('100002');
  assert.equal(view.resend, 45);
  account.agree(true);
  account.editCode('012345');
  responses.push(reply(grant), reply(user), reply(user), reply(directory));
  await account.signIn();
  await flush();
  assert.equal(view.nickname, user.nickname);
  assert.equal(view.devices.length, 1);
  assert.equal(view.code, '');
  assert.equal(stored, '0'.repeat(36));
  const item = view.devices[0];
  const before = actions.length;
  assert.equal(await account.resolve({ ...item, state: 'paused' }), '');
  assert.equal(await account.resolve({ ...item, id: '未知' }), '');
  assert.equal(actions.length, before);
  responses.push(reply({ peer: '123456789' }));
  assert.deepEqual(await Promise.all([account.resolve(item), account.resolve(item)]), ['123456789', '']);
  assert.equal(actions.length, before + 1);
  for (const invalid of ['000000000', '10.0.0.4', '123456789\n', '012345678', 123456789]) {
    responses.push(reply({ peer: invalid }));
    assert.equal(await account.resolve(item), '');
    assert.match(view.message, /刷新/);
  }
  responses.push(reply({}, 409));
  assert.equal(await account.resolve(item), '');
  assert.match(view.message, /在线/);
  let finishSelection;
  responses.push(new Promise(resolve => { finishSelection = resolve; }));
  const resolving = account.resolve(item);
  account.update(true, true, false);
  finishSelection(reply({ peer: '987654321' }));
  assert.equal(await resolving, '');
  assert.equal(view.loading, '');
  now += 90000;
  account.tick();
  assert.equal(view.devices.length, 0);
  assert.equal(view.nickname, user.nickname);
  responses.push(reply({ ...user, userId: 'QQ22222222' }));
  account.update(true, true, true);
  await flush();
  assert.equal(view.nickname, '');
  account.editEmail(address);
  responses.push(reply(fresh));
  await account.sendCode();
  account.editCode('012345');
  account.agree(true);
  now += 301000;
  await account.signIn();
  assert.equal(view.code, '');
  assert.equal(view.remaining, 0);
  responses.push({ ...reply({}, 503, 41), mailIssue: 'mail_failed' });
  await account.sendCode();
  assert.equal(view.message, '验证码邮件投递失败，请稍后重新获取。');
  assert.equal(view.resend, 41);
  assert.equal(view.remaining, 0);
  account.editEmail('user@example.org');
  assert.equal(view.resend, 0);
  account.editEmail(address);
  assert.equal(view.resend, 41);
  now += 42000;
  responses.push({ ...reply({}, 400), mailIssue: 'qq_only' });
  await account.sendCode();
  assert.equal(view.message, '此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。');
  responses.push(reply({}, 504));
  await account.sendCode();
  assert.equal(view.message, '无法确认验证码是否发出，请稍后重试。');
  responses.push(reply({}, 429, 25));
  await account.sendCode();
  account.editEmail('100003');
  assert.equal(view.resend, 25);
  now += 26000;
  account.editEmail(address);
  responses.push(reply(fresh));
  await account.sendCode();
  let accept;
  responses.push(new Promise(resolve => { accept = resolve; }));
  account.editCode('012345');
  account.agree(true);
  const login = account.signIn();
  account.update(true, true, false);
  accept(reply(grant));
  await login;
  await flush();
  assert.equal(view.nickname, '');
  assert.equal(actions.at(-1), 'logout');
  account.update(true, true, true);
  account.editEmail(address);
  responses.push(reply(fresh));
  await account.sendCode();
  account.editCode('012345');
  account.agree(true);
  responses.push(new Promise(resolve => { accept = resolve; }));
  const withdrawn = account.signIn();
  account.update(false, true, false);
  account.update(true, true, true);
  accept(reply(grant));
  await withdrawn;
  assert.equal(actions.at(-1), 'email/login');
  assert.equal(stopped, 1);
  assert.equal(stored, '');
  assert.equal(view.userId, '');
  assert.equal(view.email, '');
  assert.equal(responses.length, 0);
  account.destroy();
  console.log('通过鸿蒙邮箱登录、权限、限流、设备状态、点选电脑、会话失效和撤回检查');
})().catch(error => { console.error(error); process.exitCode = 1; });
