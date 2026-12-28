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
const { MobileAccount, accountMailbox, accountDirectory, accountStatus, accountSessions, sessionPlatform } = model;
const token = 'm'.repeat(43);
let now = 2000, responses = [], actions = [], stored = '', stopped = 0;
const profileRequests = [];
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
    assert.equal(value, ['me', 'computers', 'computers/resolve', 'logout', 'profile', 'password/request', 'password/change'].includes(route) ? token : '');
    const fields = body ? JSON.parse(body) : null;
    if (route === 'computers/resolve') assert.deepEqual(fields, { id: peer.id });
    if (route.startsWith('email/') || route === 'password/login') {
      assert.equal(fields.email, address);
      assert.equal(fields.platform, 'harmony');
      assert.equal(fields.installation, '0'.repeat(36));
    }
    if (route === 'email/login') {
      assert.equal(fields.code, '012345');
      assert.equal(fields.agreement, fresh.agreement);
      assert.equal(fields.label, 'HarmonyOS');
    }
    if (route === 'password/login') {
      assert.equal(fields.password, 'passTest1');
      assert.equal(fields.label, 'HarmonyOS');
      assert.equal(fields.agreement, undefined);
      assert.equal(fields.code, undefined);
    }
    if (route === 'profile') profileRequests.push(fields);
    if (route === 'password/request') assert.deepEqual(fields, {});
    if (route === 'password/change') {
      assert.equal(fields.newPassword, 'passTest1');
      if (fields.code) assert.deepEqual(fields, { code: '012345', currentPassword: '', newPassword: 'passTest1' });
      else assert.deepEqual(fields, { code: '', currentPassword: 'currentPass', newPassword: 'passTest1' });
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
  await network.send('sessions', '', token);
  assert.equal(sent.url, 'https://qlm.zoumh.com/api/v1/client/sessions');
  assert.equal(sent.method, 'GET');
  assert.equal(sent.headers.Authorization, 'Bearer ' + token);
  await network.send('sessions/revoke', '{"id":"s","expectedLabel":"手机"}', token);
  assert.equal(sent.url, 'https://qlm.zoumh.com/api/v1/client/sessions/revoke');
  assert.equal(sent.method, 'POST');
  assert.equal(sent.headers.Authorization, 'Bearer ' + token);
  assert.deepEqual(JSON.parse(sent.payload), { id: 's', expectedLabel: '手机' });
  await assert.rejects(network.send('sessions', '{}', token));
  await assert.rejects(network.send('sessions', '', ''));
  await assert.rejects(network.send('sessions/revoke', '', token));
  await assert.rejects(network.send('sessions/revoke', '{}', ''));
  await assert.rejects(network.send('password/login', '{}', token));
  for (const route of ['password/recovery/request', 'password/recovery/reset']) {
    await network.send(route, '{}', '');
    assert.equal(sent.url, 'https://qlm.zoumh.com/api/v1/client/' + route);
    assert.equal(sent.method, 'POST');
    assert.equal(sent.headers.Authorization, undefined);
    assert.equal(lastConfig.requestConfiguration.transfer.timeout.transferMs, route.endsWith('/request') ? 23000 : 10000);
    await assert.rejects(network.send(route, '{}', token));
    await assert.rejects(network.send(route, '', ''));
  }
  await assert.rejects(network.send('password/change', '{}', ''));
  await assert.rejects(network.send('profile', '', token));
  responseBody = { ...user, avatar: '/9j/' + 'a'.repeat(15000) };
  assert.equal(JSON.parse((await network.send('profile', '{}', token)).payload).avatar, responseBody.avatar);
  responseBody = { error: 'invalid_credentials', message: '不可显示的远端文本' };
  httpStatus = 400;
  const rejected = await network.send('password/login', '{}', '');
  assert.equal(rejected.mailIssue, 'invalid_credentials');
  assert.equal(rejected.payload, '');
  responseBody = { error: 'invalid_email' };
  assert.equal((await network.send('password/recovery/request', '{}', '')).mailIssue, 'invalid_email');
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

async function verifyRecovery() {
  let clock = 2000;
  const calls = [], replies = [];
  const delivery = { challenge: 'A_-'.repeat(14) + 'z', retryAfter: 45, expiresIn: 300 };
  const transport = {
    async send(route, body, auth) {
      calls.push({ route, fields: JSON.parse(body), auth });
      const next = replies.shift();
      if (next instanceof Error) throw next;
      return await next;
    }, stop() {}
  };
  const client = new MobileAccount(transport, () => clock, () => '0'.repeat(36), () => assert.fail('重置不保存安装标识'));
  const state = client.view;
  const request = 'password/recovery/request', reset = 'password/recovery/reset';
  const fill = () => {
    client.editCode('０１２ ３４５');
    state.newPassword = state.confirmation = 'newPass2';
  };
  client.update(true, true, true);
  client.editEmail('１００００２');
  client.useCode(true, true);
  replies.push(reply(delivery));
  await Promise.all([client.sendCode(), client.sendCode()]);
  assert.deepEqual(calls, [{ route: request, fields: { email: address }, auth: '' }]);
  assert.equal(state.remaining, 300);
  assert.equal(state.resend, 45);
  fill();
  await client.signIn();
  await client.signIn('newPass2');
  client.editEmail('100003');
  assert.equal(state.code + state.newPassword + state.confirmation, '');
  assert.equal(state.remaining, 0);
  fill();
  await client.resetPassword();
  client.editEmail(address);
  client.useCode(true);
  assert.equal(state.remaining, 0);
  assert.equal(state.resend, 45);
  await client.sendCode();
  client.agree(true);
  client.editCode('012345');
  await client.signIn();
  client.useCode(true, true);
  assert.equal(state.remaining, 300);
  assert.equal(state.code, '');
  fill();
  state.confirmation = 'different';
  await client.resetPassword();
  assert.match(state.message, /不一致/);
  assert.equal(calls.length, 1);
  fill();
  replies.push({ ...reply({}, 400), mailIssue: 'invalid_code' });
  await client.resetPassword();
  assert.equal(state.code, '');
  assert.equal(state.remaining, 300);
  fill();
  replies.push(reply({ reset: true }));
  await Promise.all([client.resetPassword(), client.resetPassword()]);
  const expected = { route: reset,
    fields: { email: address, challenge: delivery.challenge, code: '012345', newPassword: 'newPass2' }, auth: '' };
  assert.deepEqual(calls.slice(1), [expected, expected]);
  assert.equal(state.message, '密码已重置，请使用新密码登录。');
  assert.equal(state.email, address);
  assert.equal(state.password + state.newPassword + state.confirmation + state.code + state.userId, '');
  assert.equal(state.recovering || state.usingCode || state.agreed, false);
  assert.equal(state.remaining, 0);
  client.useCode(true, true);
  assert.equal(state.resend, 45);
  assert.equal(state.remaining, 0);
  clock += 45000;
  replies.push(reply({}, 404));
  await client.sendCode();
  assert.equal(state.message, '当前服务暂不支持此操作。');
  for (const bad of [{ challenge: 'x' }, { challenge: '/'.repeat(43) }, { expiresIn: 301 }, { retryAfter: 0 }]) {
    replies.push(reply({ ...delivery, ...bad }));
    await client.sendCode();
    assert.equal(state.remaining, 0);
  }
  replies.push({ ...reply({}, 503, 30), mailIssue: 'mail_failed' });
  await client.sendCode();
  assert.equal(state.resend, 30);
  clock += 30000;
  replies.push(reply({}, 429, 60));
  await client.sendCode();
  assert.equal(state.limited, true);
  clock += 60000;
  // 登录邮件即使仍在有效期内，也不能拿来重置密码。
  client.useCode(true);
  replies.push(reply(fresh));
  await client.sendCode();
  client.useCode(true, true);
  assert.equal(state.remaining, 0);
  fill();
  const noProof = calls.length;
  await client.resetPassword();
  assert.equal(calls.length, noProof);
  clock += 45000;
  replies.push(reply(delivery));
  await client.sendCode();
  fill();
  clock += 300000;
  await client.resetPassword();
  assert.equal(state.remaining, 0);
  assert.equal(state.code, '');
  assert.equal(calls.at(-1).route, request);
  // 发信后的首分钟可以重置。仅重置接口返回 429 时阻止后续提交，不能延长发信冷却。
  replies.push(reply(delivery), reply({}, 429, 80));
  await client.sendCode();
  fill();
  await client.resetPassword();
  assert.equal(state.resetRetry, 80);
  assert.equal(state.resend, 45);
  assert.equal(state.limited, false);
  const deniedAt = calls.length;
  await client.resetPassword();
  client.useCode(false);
  client.useCode(true, true);
  fill();
  clock += 45000;
  await client.resetPassword();
  assert.equal(calls.length, deniedAt);
  assert.equal(state.resend, 0);
  assert.equal(state.resetRetry, 35);
  clock += 35000;
  replies.push(reply({ reset: true }));
  await client.resetPassword();
  assert.equal(calls.length, deniedAt + 1);
  assert.equal(state.resetRetry, 0);
  assert.equal(state.recovering, false);
  client.useCode(true, true);
  for (const result of [reply({ reset: false }), new Error('超时'), reply({}, 503)]) {
    replies.push(reply(delivery), result);
    await client.sendCode();
    fill();
    const previous = calls.length;
    await client.resetPassword();
    await client.resetPassword();
    assert.equal(calls.length, previous + 1);
    assert.equal(state.message, '未能确认重置结果，请先尝试用新密码登录。');
    assert.equal(state.recovering || state.usingCode, false);
    assert.equal(state.code + state.newPassword + state.confirmation, '');
    clock += 45000;
    client.useCode(true, true);
  }
  let resume;
  replies.push(reply(delivery), new Promise(resolve => { resume = resolve; }));
  await client.sendCode();
  fill();
  const late = client.resetPassword();
  client.update(true, true, false);
  client.update(true, true, true);
  client.editEmail('100003');
  resume(reply({ reset: true }));
  await late;
  assert.equal(state.email, '100003');
  assert.equal(state.message, '');
  assert.equal(state.remaining, 0);
  assert.equal(replies.length, 0);
  assert.equal(calls.every(call => [request, reset, 'email/request'].includes(call.route) && !call.auth), true);
  client.destroy();
}

async function verifySessions() {
  const local = { id: '11111111-2222-4333-8444-555555555555', label: '本机',
    platform: 'harmony', seenAt: 8000, current: true };
  const target = { id: '11111111-2222-4333-9444-555555555555', label: '书房电脑',
    platform: 'windows', seenAt: 7000, current: false };
  const renamed = { ...target, label: '客厅电脑' };
  const both = { serverTime: 8000, sessions: [local, target] };
  const changed = { ...both, sessions: [local, renamed] };
  const onlyLocal = { ...both, sessions: [local] };
  assert.deepEqual(['windows', 'macos', 'linux', 'android', 'ios', 'harmony'].map(sessionPlatform),
    ['Windows', 'macOS', 'Linux', 'Android', 'iOS', 'HarmonyOS']);
  for (const sessions of [[], [target], [target, local], [local, { ...target, current: true }],
    [local, { ...target, current: 0 }], [local, { ...target, id: local.id }], [local, { ...target, id: 'x' }],
    [local, { ...target, id: '11111111-2222-3333-9444-555555555555' }], [local, { ...target, platform: 'web' }],
    [local, { ...target, seenAt: 0 }], [local, { ...target, seenAt: 8001 }], [local, { ...target, seenAt: '1' }],
    [local, { ...target, label: '名\u202e称' }]]) {
    assert.throws(() => accountSessions(JSON.stringify({ ...both, sessions })));
  }
  assert.throws(() => accountSessions(JSON.stringify(both), target.id));
  assert.throws(() => accountSessions(JSON.stringify({ ...both, serverTime: 1e16 })));
  const calls = [], queue = [];
  const transport = {
    async send(route, body, auth) {
      calls.push({ route, fields: body ? JSON.parse(body) : null, auth });
      if (route === 'logout') return reply();
      const next = queue.shift();
      if (next instanceof Error) throw next;
      return await next;
    },
    stop() {}
  };
  const client = new MobileAccount(transport, () => now, () => '0'.repeat(36), () => {});
  const state = client.view;
  const login = async profile => {
    client.update(true, true, true);
    client.editEmail(address);
    queue.push(reply(grant), reply(profile), reply(profile), reply(directory));
    await client.signIn('passTest1');
    await flush();
    assert.equal(state.userId, profile.userId);
    assert.equal(state.sessions.length, 0);
  };
  await login(user);
  queue.push(reply({}, 404));
  client.edit('sessions');
  await flush();
  assert.equal(state.message, '当前服务暂不支持此操作。');
  assert.equal(state.userId, user.userId);
  queue.push(reply(both));
  await client.refreshSessions();
  assert.deepEqual(calls.at(-1), { route: 'sessions', fields: null, auth: token });
  assert.equal(state.sessions.length, 2);
  const before = calls.length;
  for (const invalid of [local, { ...local, current: false }, { ...target, label: '同名' }, { ...target, seenAt: 4 }]) {
    client.selectSession(invalid);
    assert.equal(state.pendingSession, undefined);
    await client.confirmSessionExit();
  }
  client.selectSession(target);
  assert.equal(state.pendingSession.id, target.id);
  client.selectSession();
  await client.confirmSessionExit();
  assert.equal(calls.length, before);

  // 变更设备名、超时、回执仍包含目标时，只补读一次，不自动重复退出。
  client.selectSession(target);
  queue.push(reply({}, 409), reply(changed));
  await Promise.all([client.confirmSessionExit(), client.confirmSessionExit()]);
  assert.deepEqual(calls.slice(before), [
    { route: 'sessions/revoke', fields: { id: target.id, expectedLabel: target.label }, auth: token },
    { route: 'sessions', fields: null, auth: token }
  ]);
  assert.equal(state.message, '设备状态已变化，请核对最新列表。');
  client.selectSession(target);
  assert.equal(state.pendingSession, undefined);
  for (const uncertain of [new Error('超时'), reply(changed), reply({}), reply({}, 503)]) {
    const count = calls.length;
    client.selectSession(renamed);
    queue.push(uncertain, reply(changed));
    await client.confirmSessionExit();
    assert.deepEqual(calls.slice(count).map(entry => entry.route), ['sessions/revoke', 'sessions']);
    assert.equal(state.message, '未能确认退出结果，请核对设备列表。');
  }
  client.selectSession(renamed);
  queue.push(reply(onlyLocal));
  await client.confirmSessionExit();
  assert.deepEqual(calls.at(-1).fields, { id: renamed.id, expectedLabel: renamed.label });
  assert.equal(state.message, '已退出该设备上的账号。');
  assert.equal(state.sessions.length, 1);
  assert.equal(state.devices.length, 1);
  queue.push(reply({ ...both, sessions: [target] }));
  await client.refreshSessions();
  assert.equal(state.sessions.length, 0);
  assert.equal(state.message, '无法获取登录设备，请刷新重试。');
  queue.push(reply(both));
  await client.refreshSessions();
  client.selectSession(target);
  client.update(true, false, true);
  assert.equal(state.pendingSession, undefined);
  assert.equal(state.sessions.length, 0);
  queue.push(reply(both));
  client.update(true, true, true);
  await flush();
  assert.equal(state.sessions.length, 2);

  // 旧账号的延迟退出回执不能读取新账号的列表或结束新会话。
  let finish;
  queue.push(new Promise(resolve => { finish = resolve; }));
  client.selectSession(target);
  const pending = client.confirmSessionExit();
  client.signOut();
  const another = { ...user, userId: 'QQ22222222' };
  await login(another);
  queue.push(reply(onlyLocal));
  client.edit('sessions');
  await flush();
  const newCalls = calls.length;
  finish(reply({}, 409));
  await pending;
  assert.equal(calls.length, newCalls);
  assert.equal(state.userId, another.userId);
  assert.equal(state.sessions.length, 1);
  queue.push(reply({}, 401));
  await client.refreshSessions();
  assert.equal(state.userId, '');
  assert.equal(state.editor, '');
  assert.equal(state.sessions.length, 0);
  assert.equal(state.pendingSession, undefined);
  assert.equal(queue.length, 0);
  client.destroy();
}

(async () => {
  await verifyTransport();
  await verifyRecovery();
  await verifySessions();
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
  const legacy = { nickname: user.nickname, userId: user.userId };
  responses.push(reply(grant), reply(legacy), reply(legacy), reply(directory));
  await account.signIn();
  await flush();
  assert.equal(view.nickname, user.nickname);
  assert.equal(view.passwordSet, false);
  assert.equal(view.avatar, '');
  assert.equal(view.deviceLabel, 'HarmonyOS');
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
  account.editEmail(address);
  for (const password of ['short', '        ', 'badControl\n']) {
    await account.signIn(password);
    assert.match(view.message, /8 至 64/);
  }
  responses.push(reply({}, 404));
  await account.signIn('passTest1');
  assert.equal(view.message, '当前服务暂不支持此操作。');
  responses.push({ ...reply({}, 400), mailIssue: 'invalid_credentials' });
  await account.signIn('passTest1');
  assert.equal(view.message, '账号或密码错误');
  const original = { ...user, avatar: 'avatar-1', avatarRevision: 'a'.repeat(64), passwordSet: false };
  const remote = { ...original, avatar: 'avatar-3', avatarRevision: 'b'.repeat(64) };
  const changed = { ...user, avatar: 'avatar-5', avatarRevision: 'c'.repeat(64),
    nickname: '海风', deviceLabel: '平板', passwordSet: false };
  responses.push(reply(grant), reply(original), reply(original), reply(directory));
  await account.signIn('passTest1');
  await flush();
  assert.equal(view.nickname, '山川');
  assert.equal(view.avatar, 'avatar-1');
  assert.equal(view.deviceLabel, 'HarmonyOS');
  account.edit('profile');
  view.draftName = ' '.repeat(26);
  await account.saveProfile();
  assert.match(view.message, /1 至 24/);
  view.draftName = ' 海风 ';
  view.draftDevice = ' 平板 ';
  view.draftAvatar = 'https://other.invalid/profile';
  await account.saveProfile();
  assert.match(view.message, /图片/);
  view.draftAvatar = 'avatar-5';
  now += 30000;
  account.tick();
  assert.equal(view.loading, '');
  responses.push(reply({}, 404));
  await account.saveProfile();
  assert.equal(view.message, '当前服务暂不支持此操作。');
  assert.equal(view.userId, user.userId);
  responses.push({ ...reply({}, 409), mailIssue: 'profile_changed' });
  await account.saveProfile();
  assert.match(view.message, /刷新/);
  assert.equal(view.nickname, '山川');
  const expected = { nickname: '海风', expectedNickname: '山川', deviceLabel: '平板',
    expectedDeviceLabel: 'HarmonyOS', avatar: 'avatar-5', expectedAvatarRevision: original.avatarRevision };
  assert.deepEqual(profileRequests, [expected, expected]);
  assert.equal(view.profileConflict, true);
  const conflict = actions.length;
  await account.saveProfile();
  assert.equal(actions.length, conflict);
  // 无效版本不能解除冲突或覆盖草稿，刷新成功后也不自动重发写操作。
  for (const avatarRevision of ['', null, 1234, 'a'.repeat(63), 'A'.repeat(64), 'b'.repeat(65)]) {
    responses.push(reply({ ...remote, avatarRevision }));
    await account.reloadProfile();
    assert.equal(view.profileConflict, true);
    assert.equal(view.draftAvatar, 'avatar-5');
    assert.equal(view.avatar, 'avatar-1');
  }
  responses.push(reply(remote));
  await account.reloadProfile();
  assert.deepEqual(actions.slice(conflict), Array(7).fill('me'));
  assert.equal(view.profileConflict, false);
  assert.equal(view.editor, 'profile');
  assert.match(view.message, /核对/);
  assert.equal(view.draftName, ' 海风 ');
  assert.equal(view.draftDevice, ' 平板 ');
  assert.equal(view.draftAvatar, remote.avatar);
  view.draftAvatar = 'avatar-5';
  responses.push(reply(changed));
  await account.saveProfile();
  assert.deepEqual(profileRequests.at(-1), { ...expected, expectedAvatarRevision: remote.avatarRevision });
  assert.equal(view.nickname, '海风');
  assert.equal(view.avatar, 'avatar-5');
  assert.equal(view.deviceLabel, '平板');
  assert.equal(view.editor, '');
  assert.equal(view.saved, 'profile');
  // 仅修改设备名时不提交头像，旧服务未提供版本时也能单独更换头像。
  account.edit('profile');
  view.draftDevice = '平板二';
  const legacyProfile = { ...changed, deviceLabel: view.draftDevice, avatarRevision: undefined };
  responses.push(reply(legacyProfile));
  await account.saveProfile();
  assert.deepEqual(profileRequests.at(-1), { nickname: '海风', expectedNickname: '海风',
    deviceLabel: '平板二', expectedDeviceLabel: '平板' });
  account.edit('profile');
  view.draftAvatar = 'avatar-4';
  responses.push(reply({ ...legacyProfile, avatar: 'avatar-4' }));
  await account.saveProfile();
  assert.deepEqual(profileRequests.at(-1), { nickname: '海风', expectedNickname: '海风',
    deviceLabel: '平板二', expectedDeviceLabel: '平板二', avatar: 'avatar-4' });
  account.edit('password');
  assert.equal(view.usingCode, true);
  responses.push(reply({ retryAfter: 60, expiresIn: 300 }));
  await account.requestPasswordCode();
  await account.requestPasswordCode();
  assert.equal(view.passwordResend, 60);
  assert.equal(view.passwordRemaining, 300);
  assert.equal(actions.filter(action => action === 'password/request').length, 1);
  view.newPassword = 'passTest1';
  view.confirmation = 'passTest2';
  await account.changePassword();
  assert.match(view.message, /不一致/);
  view.confirmation = view.newPassword;
  account.editCode('０１２-３４５');
  responses.push({ ...reply({}, 400), mailIssue: 'invalid_code' });
  await account.changePassword();
  assert.match(view.message, /验证码/);
  responses.push(reply({ ...changed, passwordSet: true }));
  await account.changePassword();
  assert.equal(view.passwordSet, true);
  assert.equal(view.saved, 'password');
  assert.equal(view.passwordRemaining, 0);
  assert.equal(view.newPassword, '');
  assert.equal(view.confirmation, '');
  assert.equal(view.code, '');
  account.edit('password');
  assert.equal(view.usingCode, false);
  view.password = 'currentPass';
  view.newPassword = view.confirmation = 'passTest1';
  responses.push(reply({ ...changed, passwordSet: true }));
  await account.changePassword();
  assert.equal(view.editor, '');
  assert.equal(view.password, '');
  account.edit('password');
  view.password = 'currentPass';
  view.newPassword = view.confirmation = 'passTest1';
  responses.push(new Promise(resolve => { accept = resolve; }));
  const lateSave = account.changePassword();
  account.update(true, true, false);
  assert.equal(view.newPassword, '');
  assert.equal(view.password, '');
  accept(reply(user));
  await lateSave;
  assert.equal(view.nickname, '海风');
  assert.equal(responses.length, 0);
  account.signOut();
  assert.equal(view.avatar, '');
  // 登录邮件与改密邮件共用发送倒计时，两次验证使用独立的输入。
  account.update(true, true, true);
  account.editEmail(address);
  account.useCode(true);
  responses.push(reply(fresh));
  await account.sendCode();
  account.agree(true);
  account.editCode('012345');
  const existing = { ...user, passwordSet: true };
  responses.push(reply(grant), reply(existing), reply(existing), reply(directory));
  await account.signIn();
  await flush();
  account.edit('password');
  account.useCode(true);
  assert.equal(view.editor, 'password');
  assert.equal(view.usingCode, true);
  assert.equal(view.recovering, false);
  assert.equal(view.email, '');
  assert.equal(view.code, '');
  assert.equal(view.waitingForLoginCode, true);
  assert.equal(view.passwordResend, 45);
  const beforeRetry = actions.length;
  await account.requestPasswordCode();
  assert.equal(actions.length, beforeRetry);
  assert.equal(view.limited, false);
  view.newPassword = view.confirmation = 'passTest1';
  await account.changePassword();
  assert.equal(view.message, '请输入 6 位验证码');
  now += 45000;
  account.tick();
  assert.equal(view.waitingForLoginCode, false);
  assert.equal(view.passwordResend, 0);
  responses.push(reply({ retryAfter: 35, expiresIn: 300 }));
  await account.requestPasswordCode();
  assert.equal(view.passwordRemaining, 300);
  now += 36000;
  account.tick();
  assert.equal(view.passwordResend, 0);
  assert.equal(view.passwordRemaining, 264);
  account.editCode('０１２ ３４５');
  responses.push(reply(existing));
  await account.changePassword();
  await flush();
  assert.equal(view.editor, '');
  assert.equal(view.saved, 'password');
  assert.equal(view.devices.length, 1);
  assert.equal(view.passwordRemaining, 0);
  assert.equal(responses.length, 0);
  // 没有错误码的 409 也必须刷新。昵称冲突不应丢失未提交的头像和设备名。
  account.edit('profile');
  view.draftName = '草稿昵称';
  view.draftAvatar = 'avatar-4';
  view.draftDevice = '书房平板';
  responses.push(reply({}, 409), reply({ ...existing, nickname: '其他设备昵称' }));
  await account.saveProfile();
  assert.equal(view.profileConflict, true);
  await account.reloadProfile();
  assert.equal(view.draftName, '其他设备昵称');
  assert.equal(view.draftAvatar, 'avatar-4');
  assert.equal(view.draftDevice, '书房平板');
  responses.push(reply({}, 409), new Promise(resolve => { accept = resolve; }));
  await account.saveProfile();
  const lateProfile = account.reloadProfile();
  assert.equal(view.loading, 'reloadingProfile');
  account.update(true, true, false);
  accept(reply({ ...existing, nickname: '迟到的资料' }));
  await lateProfile;
  assert.equal(view.nickname, '其他设备昵称');
  assert.equal(view.draftName, '');
  assert.equal(view.profileConflict, false);
  assert.equal(view.editor, '');
  account.signOut();
  assert.equal(view.passwordResend, 0);
  assert.equal(view.usingCode, false);
  account.destroy();
  console.log('通过鸿蒙密码与邮箱登录、独立找回密码、登录设备管理、头像、设备名、昵称、资料冲突、改密、权限、限流、设备状态、点选电脑、会话失效和撤回检查');
})().catch(error => { console.error(error); process.exitCode = 1; });
