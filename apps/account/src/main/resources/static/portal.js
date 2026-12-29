const $ = id => document.getElementById(id);
const root = $('dialog-inner');
const dialog = $('dialog');
const svgNS = 'http://www.w3.org/2000/svg';
const devices = { windows: 'Windows', macos: 'macOS', linux: 'Linux', android: 'Android', ios: 'iOS', harmony: 'HarmonyOS' };
const events = {
  change_email:'更换登录邮箱', verify_email:'重新验证邮箱', verify_wechat:'重新验证微信', account_export:'下载账号资料',
  registered: '注册千里目账号', login_email: '邮箱验证码登录', login_wechat: '微信授权登录',
  login_device: '客户端登录', logout: '退出登录', revoke: '撤销登录会话', nickname: '修改昵称',
  avatar: '更换头像', change_password: '更新账号密码', login_password: '账号密码登录',
  cancel_approval:'撤销待领取的授权', approved: '确认设备登录', rename_device: '修改设备名称', remove_device: '移除设备',
  join_computer:'加入我的电脑', rename_computer:'修改电脑名称', leave_computer:'从我的电脑移除',
  bind_wechat: '绑定微信', bind_email: '绑定邮箱', unlink_wechat: '解除微信绑定', unlink_email: '解除邮箱绑定'
};
const routes = ['overview', 'computers', 'devices', 'activity', 'security'];
const format = new Intl.DateTimeFormat('zh-CN', { year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false });
const state = { config:null, me:null, route:'overview', loginForDevice:location.hash === '#activate' };
let toastTimer, approvalTimer, reviewTimer, sessionTimer;
let modalNumber = 0;
let profileDraft;
let computerDialogOrigin;
let profileRequest = 0;
let pairing = false;
let signingIn = false;
// 管理入口只接受约定的站内片段，目标地址不从参数或外部链接中读取。
let returnToAdmin = location.pathname === '/account/' && location.hash === '#admin';
const cooldown = new Map();

// 标签页之间只通知“会话有变化”。账号信息和凭据只从本站重新获取。
const superseded = Symbol('页面已变更');
let authRevision = 0;
let sessionChannel;
try {
  sessionChannel = new BroadcastChannel('qianlimu-account-session');
  sessionChannel.onmessage = event => {
    if (event.data === 'changed' && state.config) syncSession().catch(errorText);
  };
} catch {
  // 不支持跨标签页通知时，仍由页面恢复刷新与服务端会话检查保护写操作。
}
function announceSession() {
  authRevision++;
  profileRequest++;
  sessionChannel?.postMessage('changed');
}
function currentSession(profile) {
  return profile?.sessions.find(s => s.current)?.id;
}
function clockSample() {
  return {monotonic:performance.now(), wall:Date.now()};
}
// 由服务端时钟决定初始时长。休眠和手动校时都不能把已过去的时间加回去。
function elapsedSince(start) {
  let elapsed = 0;
  return () => {
    elapsed = Math.max(elapsed,performance.now() - start.monotonic,Date.now() - start.wall);
    return elapsed;
  };
}
function countdown(expiresAt, serverTime, start, max) {
  const span = expiresAt - serverTime;
  const duration = Number.isFinite(span) ? Math.min(max,Math.max(0,span)) : 0;
  const elapsed = elapsedSince(start);
  return () => duration - elapsed();
}
function hideExpiredSession() {
  if (!state.me || state.sessionLeft() > 0) return false;
  // 本地只清除页面上的个人资料。不要在过期后向可能已切换账号的浏览器发送退出请求。
  showLogin();
  readyError('本页的登录时间已到。请重新加载，确认当前账号后继续。');
  return true;
}
function watchSession(redraw = true) {
  clearTimeout(sessionTimer);
  if (!state.me || hideExpiredSession()) return;
  const me = state.me;
  const fresh = state.freshLeft();
  let next = state.sessionLeft();
  if (fresh > 0) next = Math.min(next,fresh);
  const validity = fresh > 0 ? '本次验证有效至 ' + activityTime.format(me.freshUntil) +
    '。到期后，敏感操作需重新验证。' : '敏感操作需要重新验证身份，验证后 10 分钟内有效。';
  if ($('verify-window').textContent !== validity) $('verify-window').textContent = validity;
  // 保留设备登记，及时隐藏已经到期的会话和待领取授权。恢复前台时即使断网也能更新。
  const now = me.serverTime + state.profileAge();
  const active = entry => {
    const left = entry.expiresAt - now;
    if (!Number.isFinite(left) || left <= 0) return false;
    next = Math.min(next,left);
    return true;
  };
  const sessions = me.sessions.filter(s => {
    if (s.current || active(s)) return true;
    // 断网时无法判断客户端是否已在其他地方完成确认，不能把过期的旧状态显示为已退出。
    const device = s.pendingReceipt && me.devices.find(d => d.id === s.deviceId);
    if (device) device.needsRefresh = true;
    return false;
  });
  const approvals = me.approvals.filter(active);
  const reserved = Array.isArray(me.reservedUntil) ? me.reservedUntil.filter(expiresAt => active({expiresAt})) : null;
  const changed = me.sessions.length !== sessions.length || me.approvals.length !== approvals.length ||
    (reserved && reserved.length !== me.reservedUntil.length);
  me.reservedUntil = reserved;
  me.sessions = sessions;
  me.approvals = approvals;
  // 租约按服务端时间和本页实际经过的时间计算，断网时也不会一直显示在线。
  let expired = false;
  for (const pc of me.computers || []) {
    if (pc.state === 'offline') continue;
    if (pc.validUntil <= now) {
      pc.state = 'offline';
      expired = true;
    } else next = Math.min(next,pc.validUntil-now);
  }
  if (redraw && expired) renderComputers(me);
  if (redraw && changed) {
    renderDevices(me);
    renderSecurity(me);
  }
  sessionTimer = setTimeout(watchSession, Math.max(1,Math.ceil(next)));
}
function readyError(text) {
  $('login').hidden = $('dashboard').hidden = $('signout').hidden = true;
  $('loading').hidden = false;
  $('loading').querySelector('p').textContent = text;
  $('retry').hidden = false;
}
async function syncSession() {
  state.loginForDevice = false;
  state.route = 'overview';
  history.replaceState(null, '', location.pathname);
  showLogin();
  $('login').hidden = true;
  $('loading').hidden = false;
  $('loading').querySelector('p').textContent = '正在核对登录状态…';
  $('retry').hidden = true;
  try {
    const config = await request('config');
    state.config = config;
    if (config.signedIn) await refresh();
    else showLogin();
    message(state.me ? '登录状态已变化，请核对当前账号后重新操作' : '登录已结束，请重新登录');
  } catch (e) {
    if (e === superseded) return;
    if (e.status === 401) { showLogin(); return; }
    readyError('登录状态已变化。请恢复网络连接后重新加载账号中心。');
  }
}

function tag(name, text, style) {
  const el = document.createElement(name);
  if (style) el.className = style;
  if (text !== undefined) el.textContent = text;
  return el;
}
function icon(name) {
  const svg = document.createElementNS(svgNS, 'svg');
  svg.setAttribute('class', 'icon');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(svgNS, 'use');
  use.setAttribute('href', '#i-' + name);
  svg.append(use);
  return svg;
}
function button(text, style, handler) {
  const el = tag('button', text, style);
  el.type = 'button';
  if (handler) el.addEventListener('click', handler);
  return el;
}
function message(text) {
  clearTimeout(toastTimer);
  $('toast').textContent = text;
  $('toast').hidden = false;
  toastTimer = setTimeout(() => { $('toast').hidden = true; }, 4300);
}
function dialogNote(text, success=false) {
  $('dialog-note').classList.toggle('sent',success);
  $('dialog-note').textContent = text;
}
function clearModal() {
  profileDraft = undefined;
  root.replaceChildren();
  $('dialog-note').hidden = false;
  dialog.removeAttribute('aria-describedby');
}
function openModal(title) {
  maskPasswords();
  // 保存会重绘电脑列表。记录发起操作的电脑和会话，替换弹窗内的内容时保留原入口。
  if (!dialog.open) {
    const action = document.activeElement?.dataset.pcAction;
    computerDialogOrigin = action ? {action, session:currentSession(state.me)} : undefined;
  }
  clearTimeout(reviewTimer);
  clearTimeout(computerTimer);
  modalNumber++;
  clearModal();
  $('dialog-title').textContent = title;
  dialogNote('');
  $('toast').hidden = true;
  if (!dialog.open) dialog.showModal();
  dialog.scrollTop = 0;
}
const loginFields = ['email','code','login-password','agreed'];
function setPasswordVisibility(toggle,visible) {
  const input = $(toggle.getAttribute('aria-controls'));
  input.type = visible ? 'text' : 'password';
  toggle.toggleAttribute('data-visible',visible);
  toggle.textContent = visible ? '隐藏' : '显示';
  toggle.setAttribute('aria-label',toggle.textContent + input.labels[0].textContent);
}
function maskPasswords() {
  for (const toggle of document.querySelectorAll('.password-toggle[data-visible]')) {
    setPasswordVisibility(toggle,false);
  }
}
function wirePasswordVisibility(input) {
  // 同一时刻只展示一个密码。切换时沿用原输入框，避免把密码复制到其他节点。
  input.autocapitalize = 'none';
  input.spellcheck = false;
  input.setAttribute('autocorrect','off');
  const toggle = button('', 'inline password-toggle', () => {
    if (input.disabled || input.readOnly || input.form.querySelector('[type=submit][aria-busy]')) return;
    const reveal = input.type === 'password';
    maskPasswords();
    if (reveal) setPasswordVisibility(toggle,true);
  });
  toggle.setAttribute('aria-controls',input.id);
  toggle.onmousedown = event => {
    if (document.activeElement === input) event.preventDefault();
  };
  setPasswordVisibility(toggle,false);
  input.after(toggle);
}
function loginMode(password, reset = false) {
  if (!reset && (signingIn || $('send-code').hasAttribute('aria-busy'))) return;
  maskPasswords();
  $('mode-password').setAttribute('aria-pressed', String(password));
  $('mode-code').setAttribute('aria-pressed', String(!password));
  $('verification-fields').hidden = password;
  $('password-fields').hidden = !password;
  $('password-input').classList.toggle('field', password);
  $('code').disabled = password || !state.config.email;
  $('login-password').disabled = !password;
  $('email').autocomplete = password ? 'username' : 'email';
  for (const id of ['code','login-password']) {
    $(id).value = '';
    $(id).setCustomValidity('');
    fieldFeedback($(id));
  }
  setDeliveryHelp(false);
  const c = state.config;
  $('intro').textContent = password ? '使用已绑定的邮箱和千里目账号密码登录。' :
    c.email && c.wechat ? '首次登录会自动注册。已有账号请用原方式登录，再到「账号安全」绑定另一种方式。' :
    c.email ? '首次使用的邮箱验证通过后将自动注册。' :
    (c.wechat ? '首次使用微信授权后，将自动创建千里目账号。' : '账号服务暂未开放注册和登录。');
  syncMailButtons();
}
function fieldFeedback(input, text='') {
  const feedback = $(input.id + '-error');
  if (!feedback) return;
  if (text) input.setAttribute('aria-invalid','true');
  else input.removeAttribute('aria-invalid');
  feedback.textContent = text;
  feedback.hidden = !text;
}
function setDeliveryHelp(open) {
  $('delivery-help').setAttribute('aria-expanded',String(open));
  $('delivery-tips').hidden = !open;
}
function showLoginIntent() {
  const device = state.loginForDevice;
  $('login-title').textContent = device ? '登录并确认设备' : '登录千里目';
  $('login-intent').hidden = !(device || returnToAdmin);
  $('intent-copy').textContent = device ?
    '先登录账号，下一步再输入客户端显示的 8 位登录码。请只确认自己的设备。' :
    (returnToAdmin ? '登录后将返回管理端，由服务端核对管理权限。' : '');
}
function continueToAdmin() {
  if (!state.me || state.loginForDevice || !returnToAdmin || location.pathname !== '/account/') return false;
  returnToAdmin = false;
  location.replace('/admin');
  return true;
}
function wireLoginForm() {
  const form = $('login-form');
  wirePasswordVisibility($('login-password'));
  let focusScheduled = false;
  // 同步展示各字段的问题，键盘焦点只移动到第一个错误，避免浏览器逐条弹出气泡。
  form.addEventListener('invalid', event => {
    const input = event.target;
    if (!loginFields.includes(input.id)) return;
    event.preventDefault();
    const hint = input.validity.customError ? input.validationMessage :
      input.id === 'email' ? (state.config?.testMailbox ? '请输入完整的测试邮箱地址。' :
        state.config?.qqOnly ? '请填写 QQ 号或以 @qq.com 结尾的邮箱。' : '请输入完整的邮箱地址或 QQ 号。') :
      input.id === 'login-password' ? '请输入千里目账号密码。' :
      input.id === 'code' ? '请输入邮件中的 6 位数字验证码。' : '请先阅读并同意用户协议和隐私政策。';
    fieldFeedback(input, hint);
    if (!focusScheduled) {
      focusScheduled = true;
      requestAnimationFrame(() => {
        focusScheduled = false;
        if (!state.me && !dialog.open && !input.validity.valid) input.focus();
      });
    }
  },true);
  for (const id of loginFields) {
    $(id).addEventListener('input',() => {
      fieldFeedback($(id));
      if (id === 'email') {
        maskPasswords();
        fieldFeedback($('code'));
        fieldFeedback($('login-password'));
        $('login-password').value = '';
      }
    });
  }
  form.addEventListener('reset',() => {
    maskPasswords();
    for (const id of loginFields) {
      fieldFeedback($(id));
      $(id).setCustomValidity('');
    }
    setDeliveryHelp(false);
  });
  $('delivery-help').onclick = () => setDeliveryHelp($('delivery-tips').hidden);
  $('mode-code').onclick = () => { if ($('code').disabled) loginMode(false); };
  $('mode-password').onclick = () => { if ($('login-password').disabled) loginMode(true); };
  $('forgot-password').onclick = recoverPassword;
  $('login-only').onclick = () => {
    returnToAdmin = state.loginForDevice = false;
    $('login-methods').hidden = !state.config.password;
    history.replaceState(null,'',location.pathname);
    showLoginIntent();
    (state.config?.email ? $('email') : $('wx-go')).focus();
  };
  // 回车在填写邮箱时只移至下一步，不能在用户未点发送时自动发信。
  $('email').addEventListener('keydown',event => {
    if (event.key !== 'Enter' || event.isComposing) return;
    event.preventDefault();
    if (!$('email').reportValidity()) return;
    if (!$('login-password').disabled) $('login-password').focus();
    else ($('send-code').disabled || $('code').value ? $('code') : $('send-code')).focus();
  });
}
function errorText(err) {
  if (err === superseded) return;
  if (state.me && err.status === 403 && err.message === 'reauth') {
    verifyIdentity();
    return;
  }
  if (err.status === 409 && err.message === 'session_changed') {
    syncSession().catch(() => readyError('登录状态已变化，请重新加载账号中心。'));
    return;
  }
  const text = err.publicMessage || '服务连接失败，请稍后重试';
  if (dialog.open) dialogNote(text);
  else {
    if (!state.me && !$('login').hidden && state.config?.email) {
      const field = ['invalid_email','test_only','qq_only'].includes(err.message) ? $('email') :
        !$('login-password').disabled ? $('login-password') :
        ['invalid_code','mail_failed','slow_down'].includes(err.message) ? $('code') : null;
      if (field && err.message !== 'slow_down' && err.message !== 'mail_failed') {
        fieldFeedback(field, text);
        field.focus();
        if (field === $('code')) field.select();
      } else if (field) {
        $(field.id + '-error').textContent = text;
        $(field.id + '-error').hidden = false;
      }
    }
    message(text);
  }
}
// 回环主机的 Cookie 会跨端口发送。浏览器还须出示仅本账号中心所在端口能读取的随机值。
// 仅保存随机值，不在网页存储中写入邮箱、验证码或会话令牌。
let browserBinding;
function localBrowser() {
  if (location.origin !== 'http://127.0.0.1:18581') return;
  if (browserBinding) return browserBinding;
  const key = 'qlm-qq-browser-v1';
  try {
    const saved = localStorage.getItem(key);
    if (saved && /^[a-f0-9]{64}$/.test(saved)) return browserBinding = saved;
  } catch (_) { /* 禁用站点存储时仅在当前页面内保持登录。 */ }
  if (!state.config?.localQq) return;
  browserBinding = Array.from(crypto.getRandomValues(new Uint8Array(32)), byte => byte.toString(16).padStart(2,'0')).join('');
  try { localStorage.setItem(key,browserBinding); } catch (_) { /* 页面刷新后需重新登录。 */ }
  return browserBinding;
}

async function request(path, body, valid = () => true) {
  if (body !== undefined && hideExpiredSession()) throw superseded;
  const revision = authRevision;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 18000);
  try {
    const options = { method:body === undefined ? 'GET' : 'POST', redirect:'error',
      cache:'no-store', credentials:'same-origin', signal:controller.signal, headers:{'X-Qlm-Request':'1'} };
    const binding = localBrowser();
    if (binding) options.headers['X-Qlm-Local-Browser'] = binding;
    if (body !== undefined) {
      options.headers['X-Qlm-Session'] = currentSession(state.me) || 'anonymous';
      options.headers['Content-Type'] = 'application/json';
      options.body = JSON.stringify(body);
    }
    let r,content;
    try {
      r = await fetch('/api/v1/' + path, options);
      content = await r.text();
    } catch (e) {
      // 断网和读取响应体时的异常也可能来自旧会话，不能让旧失败清除刚登录的资料。
      if (revision !== authRevision || !valid()) throw superseded;
      throw e;
    }
    // 更旧的响应不能触发退出、恢复旧表单或覆盖新账号。先校验页面，再读响应内容。
    if (revision !== authRevision || !valid()) throw superseded;
    if (path.startsWith('password/recovery/') && [404,405].includes(r.status)) {
      const error = new Error('recovery_unavailable');
      error.status = r.status;
      error.publicMessage = recoveryUnavailable;
      throw error;
    }
    if (path.startsWith('password/recovery/') && r.status === 429) {
      // 代理可能只返回重试响应头，或改写限流页。只接受有界的正整数秒数。
      let body;
      try { body = JSON.parse(content); } catch { /* 缺少正文时沿用响应头。 */ }
      const duration = n => Number.isSafeInteger(n) && n > 0 && n <= 3600 ? n : 0;
      const error = new Error('slow_down');
      error.status = 429;
      error.publicMessage = '操作过于频繁，请稍后再试。';
      error.retry = Math.max(duration(body?.retryAfter),duration(Number(r.headers.get('Retry-After')))) || 60;
      throw error;
    }
    const data = content ? JSON.parse(content) : {};
    if (!r.ok) {
      const error = new Error(data.error || 'failed');
      error.publicMessage = data.message;
      error.retry = data.retryAfter;
      error.status = r.status;
      if (r.status === 401 && state.me) {
        if (pairing) state.loginForDevice = true;
        showLogin();
      }
      throw error;
    }
    return data;
  } finally {
    clearTimeout(timer);
  }
}
async function busy(el, task) {
  if (el.disabled || el.getAttribute('aria-busy') === 'true') return;
  const dialogAtStart = modalNumber;
  const inDialog = dialog.open && dialog.contains(el);
  el.disabled = true;
  el.setAttribute('aria-busy','true');
  dialogNote('');
  try { await task(); }
  catch (err) {
    if (err === superseded) return;
    if (err.status === 401 || err.message === 'session_changed'
        || (dialogAtStart === modalNumber && (!inDialog || dialog.open))) errorText(err);
  } finally {
    el.removeAttribute('aria-busy');
    if (!el.dataset.cooldown) el.disabled = false;
    if (el.dataset.mailAction) mailButtons.get(el)?.();
  }
}
function field(form, title, id, placeholder, type='text', max=64) {
  const label = tag('label', title);
  label.htmlFor = id;
  const box = tag('div', undefined, 'field');
  const input = tag('input');
  Object.assign(input, { id, placeholder, type, required:true, maxLength:max, autocomplete:'off' });
  box.append(input);
  form.append(label,box);
  return input;
}
function actionForm(label, action, danger=false) {
  const form = tag('form');
  const actions = tag('div', undefined, 'actions');
  const submit = button(label, danger ? 'warn-button' : 'primary');
  submit.type = 'submit';
  actions.append(button('取消', 'secondary', dismissDialog),submit);
  form.addEventListener('submit', e => {
    e.preventDefault();
    if (!dialog.open || !form.isConnected || form.hidden) return;
    if (form.querySelector('[data-mail-action][aria-busy]') || $('verify-wx')?.hasAttribute('aria-busy')) {
      dialogNote('请等当前验证请求完成再提交');
      return;
    }
    busy(submit, action);
  });
  root.append(form);
  return {form, actions};
}
// 页面主标题下的记录使用二级标题，弹窗或分组中的记录使用三级标题。
function record(glyph, title, description, heading = 'h3') {
  const row = tag('div', undefined, 'record');
  const left = tag('div', undefined, 'record-main');
  const badge = tag('span', undefined, 'badge');
  badge.append(icon(glyph));
  const content = tag('div');
  content.append(tag(heading, title, 'record-title'));
  if (description) content.append(tag('p',description));
  left.append(badge, content);
  row.append(left);
  return row;
}
function confirmAction(title, prompt, label, callback, danger=false) {
  openModal(title);
  root.append(tag('p',prompt));
  const { form, actions } = actionForm(label, callback, danger);
  form.append(actions);
  actions.firstElementChild.focus();
}
const identityChecks = new Map([
  ['email/login','没有收到完整的登录结果。请恢复网络后重新加载，核对是否已经登录。'],
  ['password/login','没有收到完整的登录结果。请恢复网络后重新加载，核对是否已经登录。'],
  ['password/change','没有收到完整的改密结果。请先核对登录状态，也可用邮箱验证码重置密码。'],
  ['email/verify-session','没有收到完整的验证结果。请恢复网络后重新加载，核对当前身份和验证时间。'],
  ['email/change','没有收到完整的换绑结果。请恢复网络后重新加载，在“账号安全”核对邮箱。'],
  ['email/bind','没有收到完整的绑定结果。请恢复网络后重新加载，核对绑定邮箱。'],
  ['identities/unlink','没有收到完整的解绑结果。请恢复网络后重新加载，核对可用的登录方式。'],
  ['account/close','没有收到完整的注销结果。请恢复网络后重新加载，核对当前状态。登录已注销的身份可能会重新注册。'],
  ['logout','暂时无法确认是否已经退出。请恢复网络后重新加载。如果仍在登录，请再次退出。']
]);
function lockForReview(text) {
  // 请求可能已被服务端处理。清掉表单和资料，重新加载只读当前状态，不重放验证码或注销操作。
  announceSession();
  state.loginForDevice = false;
  if (location.hash === '#activate') history.replaceState(null, '', location.pathname);
  showLogin();
  readyError(text);
}
async function submitOnce(path,data) {
  try {
    await request(path,data);
    return true;
  } catch (error) {
    if (error === superseded || (error.status && error.status < 500) || !identityChecks.has(path)) throw error;
    lockForReview(identityChecks.get(path));
    return false;
  }
}
async function change(path, data, text) {
  const current = modalNumber;
  if (!await submitOnce(path,data)) return;
  const stillOpen = dialog.open && current === modalNumber;
  if (stillOpen) dialog.close();
  try {
    await refresh();
  } catch (e) {
    if (e === superseded || e.status === 401 || !identityChecks.has(path)) throw e;
    lockForReview(text + '。请恢复网络后重新加载，核对当前登录方式。');
    return;
  }
  if (stillOpen && !dialog.open) message(text);
}
function asciiDigits(value) {
  return value.replace(/[０-９]/g, c => String(c.charCodeAt(0) - 0xff10));
}
function wireMailbox(input) {
  // 地址过长时提示用户修改，不静默截断为另一个可收信的地址。
  input.removeAttribute('maxlength');
  const acceptsNumber = () => state.config?.email && !state.config.testMailbox;
  const finishNumber = () => {
    let value = asciiDigits(input.value.trim());
    if (acceptsNumber() && /^[0-9]{5,12}$/.test(value)) value += '@qq.com';
    if (input.value !== value) {
      input.value = value;
      input.dispatchEvent(new Event('input',{bubbles:true}));
    }
  };
  input.addEventListener('change', finishNumber);
  input.addEventListener('keydown', event => {
    if (event.key === 'Enter' && !event.isComposing) finishNumber();
  });
  const suffix = button('@qq.com','inline mail-suffix',() => {
    if (suffix.hidden) return;
    input.value = asciiDigits(input.value.trim()) + '@qq.com';
    input.dispatchEvent(new Event('input',{bubbles:true}));
    input.focus();
  });
  suffix.hidden = true;
  suffix.setAttribute('aria-label','补全 QQ 邮箱后缀 @qq.com');
  input.parentElement.append(suffix);
  input.autocapitalize = 'none';
  input.spellcheck = false;
  const update = () => {
    const value = asciiDigits(input.value.trim());
    const number = /^[0-9]{5,12}$/.test(value);
    const alias = value.length <= 64 && /^[a-z0-9_+%-]+(?:\.[a-z0-9_+%-]+)*$/i.test(value);
    suffix.hidden = !(acceptsNumber() && (number || (state.config.qqOnly && alias)));
    const malformed = value.length > 254 || value.indexOf('@') > 64 ||
      (value.includes('@') && !/^[a-z0-9_+%-]+(?:\.[a-z0-9_+%-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/i.test(value));
    input.setCustomValidity(malformed ? '请检查邮箱地址的格式和长度。' : '');
  };
  input.addEventListener('input', update);
  input.form?.addEventListener('reset', () => queueMicrotask(update));
  update();
}
function numericCode(input) {
  // 部分浏览器会把分组验证码作为一次自动填充，而不会触发粘贴事件。
  // 先读取完整值再校验，避免截断第七位后误把错误的前六位提交。
  input.removeAttribute('maxlength');
  input.pattern = '[0-9]{6}';
  const complete = /^[0-9]{3}[\s-]?[0-9]{3}$/;
  const normalized = text => text.replace(/[\s-]/g,'');
  input.addEventListener('input', event => {
    if (event.isComposing || input.disabled || input.readOnly) return;
    const value = asciiDigits(input.value).trim();
    if (value.length > 16) {
      input.value = '';
      input.setCustomValidity('请只填写邮件中的 6 位验证码');
      input.reportValidity();
      return;
    }
    input.value = complete.test(value) ? normalized(value) : value;
    input.setCustomValidity('');
  });
  input.addEventListener('paste', event => {
    if (!event.clipboardData || input.disabled || input.readOnly) return;
    const text = asciiDigits(event.clipboardData.getData('text/plain').trim());
    event.preventDefault();
    if (!complete.test(text)) {
      input.value = '';
      input.setCustomValidity('请只粘贴邮件中的 6 位验证码');
      input.reportValidity();
      return;
    }
    input.value = normalized(text);
    input.dispatchEvent(new Event('input',{bubbles:true}));
  });
}
// 时间只保存在本页内存。用户切换身份时丢弃曾经输入的地址，不用脱敏地址推断收件人。
const mailButtons = new WeakMap();
function syncMailButtons() {
  for (const el of document.querySelectorAll('button[data-mail-action]')) mailButtons.get(el)?.();
}
function rememberWait(key, seconds) {
  if (!key || !Number.isSafeInteger(seconds) || seconds <= 0 || seconds > 3600) return;
  const previous = cooldown.get(key);
  if (previous && previous() > seconds * 1000) return;
  cooldown.set(key, countdown(seconds * 1000, 0, clockSample(), 3600000));
}
function mailTime(seconds) {
  return [Math.floor(seconds / 60), seconds % 60].map(n => String(n).padStart(2,'0')).join(':');
}
function wireCode(el, email, code, purpose) {
  const original = purpose === 'change_old';
  const recovery = purpose === 'recovery';
  const linked = !email || original;
  if (email && !original) wireMailbox(email);
  numericCode(code);
  const target = () => email?.value.trim().toLowerCase();
  const keyOf = () => linked ? 'linked/' + state.me?.userId : target();
  const label = el.getAttribute('aria-label');
  const info = tag('p',undefined,'mail-info');
  info.id = code.id + '-hint';
  info.hidden = true;
  info.setAttribute('role','timer');
  code.setAttribute('aria-describedby',[code.getAttribute('aria-describedby'),info.id].filter(Boolean).join(' '));
  code.parentElement.after(info);
  el.dataset.mailAction = purpose;
  let timer, receipt, challenge, requestedEmail;
  let codeVersion = 0, addressVersion = 0, uncertainDelivery = false;
  code.addEventListener('input',() => codeVersion++);
  const sync = () => {
    clearTimeout(timer);
    if (!el.isConnected) return;
    for (const [key, left] of cooldown) if (left() <= 0) cooldown.delete(key);
    const remaining = Math.max(0,Math.ceil((cooldown.get(keyOf())?.() || 0)/1000));
    if (remaining > 0) {
      el.dataset.cooldown = '1';
      el.textContent = remaining <= 60 ? remaining + ' 秒后重发' : mailTime(remaining) + ' 后重发';
    } else {
      delete el.dataset.cooldown;
      el.textContent = el.hasAttribute('aria-busy') ? '发送中…' : '获取验证码';
    }
    if (label) el.setAttribute('aria-label',remaining ? label + '，' + el.textContent : label);
    el.disabled = remaining > 0 || el.hasAttribute('aria-busy') || code.disabled || !state.config?.email ||
      (purpose === 'login' && signingIn);
    // 只提示本表单刚申请的验证码。允许输入用户在别处取得的新码，最终由服务端判断。
    const lifetime = receipt ? Math.ceil(receipt()/1000) : 0;
    const expired = !!receipt && lifetime <= 0;
    const hint = uncertainDelivery && recovery ?
      '没有收到完整的找回凭证，请稍后重新获取验证码。' : uncertainDelivery ?
      '发送结果待确认。若已收到本次验证码，可以直接填写。未收到时请稍后重新获取。' :
      receipt ? (expired ? '上次获取的验证码已到期，请重新获取。' :
      '本次验证码约 ' + mailTime(lifetime) + ' 后到期') :
      (remaining && (linked || recovery) ? '同一邮箱共用发送间隔，请稍后获取本次操作的验证码。' : '');
    info.classList.toggle('expired',expired);
    if (hint !== info.textContent) info.textContent = hint;
    info.hidden = !hint;
    if (remaining || lifetime > 0) timer = setTimeout(sync, 500);
  };
  mailButtons.set(el,sync);
  const changed = () => {
    addressVersion++;
    uncertainDelivery = false;
    receipt = null;
    challenge = requestedEmail = null;
    code.value = '';
    code.setCustomValidity('');
    if (purpose === 'login') $('agreed').checked = false;
    sync();
  };
  if (email) email.addEventListener('input', changed);
  if (purpose === 'login') $('login-form').addEventListener('reset', () => queueMicrotask(changed));
  sync();
  el.addEventListener('click', () => busy(el,async () => {
    if (el.form?.querySelector('button[type=submit][aria-busy]') || $('verify-wx')?.hasAttribute('aria-busy')) return;
    if (email && !email.reportValidity()) return;
    if (purpose === 'login') {
      fieldFeedback($('email'));
      fieldFeedback(code);
    }
    sync();
    const key = keyOf();
    const recipient = target();
    const start = clockSample();
    const addressAtStart = addressVersion;
    const codeAtStart = codeVersion;
    const visible = () => el.isConnected && addressAtStart === addressVersion && keyOf() === key && target() === recipient &&
      (purpose === 'login' ? !state.me && !dialog.open : dialog.open);
    // 邮件可能比接口回包更早到达。只清理申请前的旧输入，保留用户在等待时新填的验证码。
    const clearPreviousCode = () => {
      if (codeVersion !== codeAtStart) return;
      code.value = '';
      code.setCustomValidity('');
    };
    let result;
    try {
      result = recovery ? await request('password/recovery/request', {email:recipient}) :
        purpose === 'password' ? await request('password/request', {}) :
        await request('email/request', {email:email?.value.trim(),purpose});
      if (!Number.isSafeInteger(result?.expiresIn) || result.expiresIn < 1 || result.expiresIn > 300 ||
          !Number.isSafeInteger(result.retryAfter) || result.retryAfter < 0 || result.retryAfter > 3600 ||
          (recovery && (result.expiresIn !== 300 || result.retryAfter < 1 ||
            typeof result.challenge !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(result.challenge))))
        throw new Error('incomplete_mail_receipt');
    } catch (e) {
      if (e === superseded) throw e;
      if (e.retry) rememberWait(key,e.retry);
      const uncertain = e.message !== 'mail_failed' && (!e.status || e.status >= 500);
      if ((e.message === 'mail_failed' || uncertain) && visible()) {
        receipt = null;
        challenge = requestedEmail = null;
        uncertainDelivery = uncertain;
        clearPreviousCode();
      }
      syncMailButtons();
      if (!visible() && e.status !== 401 && e.message !== 'session_changed') return;
      if (uncertain) {
        if (recovery) return;
        const text = state.config.testMailbox ?
          '未收到完整的发送结果，请先查看测试信箱。' : '未收到完整的发送结果，请先查收邮件。';
        if (dialog.open) dialogNote(text);
        else message(text);
        return;
      }
      throw e;
    }
    rememberWait(key,result.retryAfter);
    syncMailButtons();
    if (!visible()) return;
    clearPreviousCode();
    uncertainDelivery = false;
    receipt = countdown(result.expiresIn * 1000,0,start,300000);
    if (recovery) {
      challenge = result.challenge;
      requestedEmail = recipient;
    }
    sync();
    if (purpose === 'login') {
      fieldFeedback(code);
      setDeliveryHelp(false);
    }
    const note = state.config.testMailbox ? '验证码已写入测试信箱，请查看预览窗口。' :
      (result.expiresIn === 300 ? '验证码已发送，5 分钟内有效。' : '验证码已发送，请查收最新邮件。');
    if (dialog.open) {
      const recipientLabel = original ? '原邮箱' : purpose === 'change_new' ? '新邮箱' : '';
      dialogNote(recipientLabel + note,true);
    }
    else message(note);
    code.focus();
  }));
  // 找回凭证仅由当前表单持有，不进入网址、页面属性和浏览器存储。
  if (recovery) return () => requestedEmail === target() && receipt?.() > 0 ? challenge : null;
}

function showLogin() {
  authRevision++;
  profileRequest++;
  modalNumber++;
  cooldown.clear();
  clearTimeout(toastTimer);
  $('toast').hidden = true;
  $('toast').textContent = '';
  pairing = false;
  signingIn = false;
  state.me = null;
  clearTimeout(sessionTimer);
  state.sessionLeft = state.freshLeft = state.profileAge = null;
  $('identity-help').textContent = $('verify-window').textContent = '';
  $('profile-warning').hidden = true;
  $('profile-at').textContent = '';
  $('profile-at').removeAttribute('datetime');
  $('profile-at').removeAttribute('title');
  $('verification-status').hidden = true;
  dialog.close();
  clearModal();
  dialogNote('');
  $('login-form').reset();
  $('dashboard').hidden = true;
  $('signout').hidden = true;
  $('profile-link').hidden = true;
  $('top-name').textContent = '';
  $('overview-attention').hidden = true;
  $('pending-copy').textContent = '';
  clearTimeout(computerTimer);
  clearComputerSearch();
  $('computer-order').value = 'online';
  for (const id of ['overview-events','overview-computers','computer-list','summary-online',
                    'summary-computers','summary-devices','computer-matches','computer-count']) $(id).replaceChildren();
  $('login').hidden = false;
  $('loading').hidden = true;
  clearTimeout(approvalTimer);
  $('device-list').replaceChildren();
  clearDeviceFilter();
  $('pending-list').replaceChildren();
  $('pending').hidden = true;
  $('device-count').textContent = '';
  $('device-help').textContent = '';
  $('device-quota').hidden = true;
  $('quota-info').textContent = '';
  $('quota-meter').value = 0;
  $('sessions').replaceChildren();
  resetSessionFilter(true);
  clearEvents();
  $('identities').replaceChildren();
  $('credential-settings').replaceChildren();
  $('nickname').textContent = $('avatar').textContent = $('user-no').textContent = '';
  document.title = '登录千里目 · 账号中心';
  const c = state.config;
  showLoginIntent();
  // 官网注入的托管说明仅在回环地址上的独立模拟信箱中隐藏。正式邮箱模式保留原说明和链接。
  const region = document.querySelector('#login .region');
  if (region) {
    region.hidden = c.testMailbox === true && ['localhost','127.0.0.1','[::1]'].includes(location.hostname);
  }
  $('delivery-copy').textContent = c.testMailbox ?
    '本地演示请查看测试信箱，邮件不会发到真实邮箱。请使用最新一封邮件中的验证码。' :
    '核对邮箱地址，查看收件箱和垃圾邮件。倒计时结束后可以重发，请使用最新一封邮件中的验证码。';
  $('wechat-note').textContent = '';
  $('mail-label').textContent = c.testMailbox ? '测试邮箱' : (c.qqOnly ? 'QQ 邮箱' : '邮箱地址');
  $('email').placeholder = c.testMailbox ? '例如 demo@qianlimu.test' : (c.qqOnly ? '输入 QQ 号或 QQ 邮箱' : '邮箱地址或 QQ 号');
  const unavailable = !c.email && !c.wechat;
  $('mail-inputs').hidden = $('login-go').hidden = !c.email;
  $('login-form').hidden = unavailable;
  $('wx-go').hidden = !c.wechat;
  $('other-methods').hidden = !c.email || !c.wechat;
  $('check-availability').hidden = !unavailable;
  $('login-note').textContent = c.testMailbox ? '仅限 @qianlimu.test 测试邮箱。验证码写入测试信箱，不会发送真实邮件。' :
    c.localQq ? '账号只保存在这台电脑，发送验证码需要联网。' :
    (unavailable ? '你仍可在千里目客户端使用设备码连接已获授权的电脑。' : '');
  $('wx-go').classList.toggle('solo', !c.email && c.wechat);
  $('wx-go').disabled = !c.wechat;
  for (const id of ['email','code','login-go']) $(id).disabled = !c.email;
  if (!$('send-code').dataset.cooldown) $('send-code').disabled = !c.email;
  $('login-methods').hidden = returnToAdmin || !c.password;
  loginMode(false, true);
  if (c.email && window.innerWidth > 740) $('email').focus({preventScroll:true});
}

function showSection(route) {
  if (state.route === 'activity' && route !== 'activity') {
    clearEvents();
    if (state.me) displayEvents('all',state.me.events,state.me.eventCursor);
  }
  state.route = routes.includes(route) ? route : 'overview';
  scheduleApprovals();
  scheduleComputerRefresh();
  for (const id of routes) $(id).hidden = id !== state.route;
  for (const link of document.querySelectorAll('[data-section]')) {
    if (link.dataset.section === state.route) link.setAttribute('aria-current','page');
    else link.removeAttribute('aria-current');
  }
  history.replaceState(null, '', '#' + (pairing ? 'activate' : state.route));
  const selected = document.querySelector('nav [aria-current=page]');
  document.title = selected.textContent + ' · 千里目账号中心';
}
// 修改操作最多发一次。回包丢失时只读取当前资料，不能用同名设备推断旧设备仍在。
async function updateProfile(path,data,describe) {
  const current = modalNumber;
  const browser = currentSession(state.me);
  let outcome = 'ok';
  try {
    await request(path,data);
  } catch (e) {
    if (e === superseded || browser !== currentSession(state.me)) throw e;
    if (e.status === 409 && e.message === 'profile_changed') outcome = 'changed';
    else if (e.status === 404 && path !== 'me/rename') outcome = 'missing';
    else if (!e.status || e.status >= 500) outcome = 'unknown';
    else throw e;
  }
  const finish = text => {
    if (!dialog.open || current !== modalNumber || browser !== currentSession(state.me)) return;
    dialog.close();
    message(text);
  };
  try {
    await refresh();
  } catch (e) {
    if (e === superseded || e.status === 401 || browser !== currentSession(state.me)) throw e;
    if (outcome === 'changed') return finish('资料已变化，本次未修改。请恢复网络后刷新核对');
    finish(outcome === 'ok' ?
      '操作已完成，当前仍显示旧资料。请恢复网络后刷新' : '暂时无法确认操作结果，请恢复网络后刷新核对');
    return;
  }
  if (outcome === 'changed') finish(path === 'me/avatar' ?
    '头像已在其他地方更新，本次未修改。请核对最新头像' : '名称或登录状态已变化，本次未修改。请核对最新资料');
  else if (browser === currentSession(state.me)) finish(describe(state.me,outcome));
}
function saveName(device,name,previous) {
  if (!device) return updateProfile('me/rename',{nickname:name,expectedNickname:previous},(me,outcome) => {
    if (me.nickname !== name) return '当前昵称与提交的内容不同，请核对后再修改';
    return outcome === 'ok' ? '昵称已更新' : '已核对，当前昵称与提交的内容一致';
  });
  return updateProfile('devices/rename',{id:device.id,label:name,expectedLabel:previous},(me,outcome) => {
    const found = me.devices.find(d => d.id === device.id);
    if (!found) return '原设备已不在列表中，请核对当前设备';
    if (found.label !== name) return '当前设备名与提交的内容不同，请核对后再修改';
    return outcome === 'ok' ? '设备名称已更新' : '已核对，当前设备名与提交的内容一致';
  });
}
function removeDevice(device,expectedSessionId) {
  return updateProfile('devices/remove',{id:device.id,expectedLabel:device.label,expectedSessionId},(me,outcome) => {
    if (me.devices.some(d => d.id === device.id)) return '原设备仍在列表中，请核对后再试';
    if (me.devices.some(d => d.label === device.label)) return '原设备已不在列表中，另有同名设备，请核对';
    return outcome === 'ok' ? '设备已移除' : '已核对，原设备已不在列表中';
  });
}
// 与桌面和移动端共用头像编号。只在画布中绘制本地预设或本人资料里的缩略图。
const avatarPresets = [
  ['山峰','#e1ebff','#3066d5','M6 34L18 14L26 26L31 19L42 34ZM31 10A4 4 0 1 0 31 18A4 4 0 1 0 31 10'],
  ['松树','#d7f4e4','#168854','M24 7L14 20H18L10 30H21V39H27V30H38L30 20H34Z'],
  ['太阳','#ffedcc','#ee8b13','M24 14A10 10 0 1 0 24 34A10 10 0 1 0 24 14M22 6H26V12H22ZM22 36H26V42H22ZM6 22H12V26H6ZM36 22H42V26H36ZM10 13L13 10L17 14L14 17ZM31 34L34 31L38 35L35 38ZM10 35L14 31L17 34L13 38ZM31 14L35 10L38 13L34 17Z'],
  ['月亮','#ede5ff','#794bca','M25 8A16 16 0 1 0 40 29A14 14 0 0 1 25 8M33 10L35 15L40 17L35 19L33 24L31 19L26 17L31 15Z'],
  ['海浪','#d7f4f7','#018299','M7 22Q15 13 24 19T41 16V22Q33 30 24 24T7 28ZM7 31Q15 22 24 28T41 25V31Q33 39 24 33T7 37Z'],
  ['花朵','#ffe2ec','#ce4778','M24 15C13 0 2 15 15 24C0 35 15 46 24 33C35 46 46 33 33 24C46 13 33 2 24 15M24 20A4 4 0 1 0 24 28A4 4 0 1 0 24 20']
];

function squareCanvas() {
  const canvas = tag('canvas');
  canvas.width = canvas.height = 96;
  return canvas;
}
async function showAvatar(container, value, fallback) {
  container.textContent = fallback;
  if (!value || typeof value !== 'string' || value.length > 16000) return;
  const canvas = squareCanvas();
  const context = canvas.getContext('2d');
  if (/^avatar-[1-6]$/.test(value)) {
    const [,base,ink,path] = avatarPresets[Number(value.at(-1))-1];
    context.scale(2,2);
    context.fillStyle = base;
    context.fillRect(0,0,48,48);
    context.fillStyle = ink;
    context.fill(new Path2D(path),'evenodd');
    container.replaceChildren(canvas);
    return;
  }
  // 先替换为当前画布，迟到的解码结果只能写入旧画布，不覆盖其他账号的头像。
  container.replaceChildren(canvas);
  try {
    const bytes = Uint8Array.from(atob(value),char => char.charCodeAt(0));
    const image = await createImageBitmap(new Blob([bytes],{type:'image/jpeg'}));
    context.drawImage(image,0,0,96,96);
    image.close();
  } catch {
    if (canvas.parentNode === container) container.textContent = fallback;
  }
}

// 只保护正在编辑的公开资料。密码、验证码和退出登录始终走原有的清理流程。
function watchProfile(form, label, modified) {
  const submit = form.querySelector('button[type=submit]');
  submit.setAttribute('aria-keyshortcuts','Control+S Meta+S');
  profileDraft = {form, submit, label, modified};
}
function dismissDialog() {
  const draft = profileDraft;
  // 已发出的请求不能撤回，关闭时保留原有的刷新和跨弹窗隔离逻辑。
  if (!draft || draft.submit.hasAttribute('aria-busy')) return dialog.close();
  if (draft.resume) return draft.resume();
  if (!draft.modified()) return dialog.close();
  const title = $('dialog-title').textContent;
  const focus = draft.form.querySelector('input[type=text], [aria-pressed=true]') ||
    draft.form.querySelector('button:not(:disabled)');
  const fields = [...root.children];
  const review = tag('div');
  const note = tag('p',draft.label + '的修改尚未保存。放弃后需要重新编辑。');
  note.id = 'discard-note';
  const actions = tag('div',undefined,'actions');
  const resume = () => {
    if (!review.isConnected || !dialog.open) return;
    review.remove();
    fields.forEach(field => field.hidden = false);
    $('dialog-title').textContent = title;
    $('dialog-note').hidden = false;
    dialog.removeAttribute('aria-describedby');
    draft.resume = undefined;
    focus?.focus();
  };
  const keep = button('继续编辑','primary',resume);
  actions.append(button('放弃修改','secondary danger',() => {
    if (review.isConnected) dialog.close();
  }),keep);
  review.append(note,actions);
  draft.resume = resume;
  fields.forEach(field => field.hidden = true);
  $('dialog-note').hidden = true;
  $('dialog-title').textContent = '放弃修改？';
  root.append(review);
  dialog.setAttribute('aria-describedby',note.id);
  dialog.scrollTop = 0;
  keep.focus();
}
function editAvatar() {
  const me = state.me;
  if (!me || hideExpiredSession()) return;
  openModal('更换头像');
  let selected = me.avatar;
  let processing = false;
  let revision = 0;
  const {form,actions} = actionForm('保存头像',async () => {
    if (selected === me.avatar) return dialog.close();
    // 只在服务端提供版本时回传打开弹窗时的值。中途刷新不能把旧草稿变成新版本的改动。
    const data = {avatar:selected};
    if (me.avatarRevision) data.expectedAvatarRevision = me.avatarRevision;
    await updateProfile('me/avatar',data,(latest,outcome) => {
      if (outcome === 'missing') return '当前账号服务暂不支持更新头像';
      if (outcome !== 'ok') return '未收到完整的保存结果，请核对当前头像';
      // 上传的照片会重新压缩，不能按原始字节比对。
      if (selected.startsWith('/9j/') ? !latest.avatar?.startsWith('/9j/') : latest.avatar !== selected)
        return '当前头像与提交的内容不同，请核对后再修改';
      return '头像已更新';
    });
  });
  const submit = actions.querySelector('button[type=submit]');
  const preview = tag('div',undefined,'avatar');
  preview.id = 'avatar-preview';
  const choices = tag('div',undefined,'avatar-choices');
  const select = value => {
    if (submit.hasAttribute('aria-busy')) return;
    revision++;
    processing = false;
    selected = value;
    submit.disabled = selected === me.avatar;
    dialogNote('');
    showAvatar(preview, value, [...me.nickname][0]);
    [...choices.children].forEach((el,i) => el.setAttribute('aria-pressed',String(value === 'avatar-'+(i+1))));
  };
  avatarPresets.forEach(([name],i) => {
    const value = 'avatar-'+(i+1);
    const choice = button('', '', () => select(value));
    choice.setAttribute('aria-label',name);
    showAvatar(choice,value,name);
    choices.append(choice);
  });
  const file = tag('input');
  Object.assign(file,{type:'file',accept:'image/jpeg,image/png',hidden:true});
  file.onchange = async () => {
    const source = file.files[0];
    file.value = '';
    if (!source || submit.hasAttribute('aria-busy')) return;
    const current = ++revision;
    processing = false;
    // 处理期间不能保存先前的选择。改选预设时立即解除等待，迟到的解码结果只能丢弃。
    submit.disabled = true;
    if (source.size > 12 * 1024 * 1024 || !['image/jpeg','image/png'].includes(source.type)) {
      submit.disabled = selected === me.avatar;
      dialogNote('请选择不超过 12 MB 的 JPG 或 PNG 文件。');
      return;
    }
    processing = true;
    dialogNote('正在处理图片…');
    try {
      const image = await createImageBitmap(source);
      if (!form.isConnected || current !== revision) {
        image.close();
        return;
      }
      const size = Math.min(image.width,image.height);
      const canvas = squareCanvas();
      const context = canvas.getContext('2d');
      context.fillStyle = 'white';
      context.fillRect(0,0,96,96);
      context.drawImage(image,(image.width-size)/2,(image.height-size)/2,size,size,0,0,96,96);
      image.close();
      for (const quality of [0.85,0.7,0.5]) {
        const thumbnail = canvas.toDataURL('image/jpeg',quality).split(',')[1];
        if (thumbnail?.startsWith('/9j/') && thumbnail.length <= 16000) {
          select(thumbnail);
          return;
        }
      }
      dialogNote('无法将图片缩小到允许的大小，请重新选择。');
    } catch {
      if (form.isConnected && current === revision) dialogNote('无法读取这张图片，请重新选择。');
    } finally {
      if (form.isConnected && current === revision) {
        processing = false;
        submit.disabled = selected === me.avatar;
      }
    }
  };
  const tools = tag('div',undefined,'avatar-files');
  tools.append(file,button('选择图片','link',() => {
    if (!submit.hasAttribute('aria-busy')) file.click();
  }),button('恢复默认','link',() => select('')));
  form.append(preview,choices,tools,tag('p','图片会居中裁成正方形，仅上传缩小后的头像。','dialog-tip'),actions);
  select(selected);
  watchProfile(form,'头像',() => processing || selected !== me.avatar);
  choices.firstElementChild.focus();
}

function rename(device,computer = false) {
  openModal(computer ? '修改电脑名称' : device ? '修改设备名称' : '修改昵称');
  if (computer) root.append(tag('p',computerDetails(device),'dialog-tip'));
  const before = device ? device.label : state.me.nickname;
  const label = computer ? '电脑名称' : device ? '设备名称' : '昵称';
  const {form,actions} = actionForm('保存',async () => {
    const name = input.value.trim();
    if (name === before) return dialog.close();
    // 保存中的输入不会再次发送，避免误以为后续键入的内容也已保存。
    input.readOnly = true;
    try {
      if (computer) await saveComputerName(device,name);
      else await saveName(device,name,before);
    } finally {
      input.readOnly = false;
    }
  });
  // 浏览器的 maxlength 按 UTF-16 码元截断。昵称和设备名统一按服务端的 Unicode 码点规则计数。
  const input = field(form,label,'new-name','请输入 1 至 24 个字符','text',96);
  input.value = before;
  input.dir = 'auto';
  input.spellcheck = false;
  const hint = tag('p',undefined,'name-hint');
  hint.id = 'name-hint';
  input.setAttribute('aria-describedby',hint.id);
  const inspect = () => {
    const value = input.value.trim();
    const used = [...value].length;
    const problem = !used ? '请输入名称' : used > 24 ? '名称最多 24 个字符'
      : /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u.test(value) ? '名称不能包含控制或隐藏格式字符' : '';
    input.setCustomValidity(problem);
    input.setAttribute('aria-invalid',String(!!problem));
    hint.textContent = (problem ? problem + '　' : '') + used + ' / 24';
    hint.classList.toggle('danger',!!problem);
  };
  input.addEventListener('input',inspect);
  inspect();
  form.append(hint,actions);
  watchProfile(form,label,() => input.value.trim() !== before);
  input.select();
}
const computerStates = {online:'在线',lan:'仅局域网',connecting:'正在连接',paused:'已暂停协助',unverified:'待核验',offline:'离线'};
const computerHints = {
  online:'在千里目客户端选择这台电脑即可发起连接。',
  lan:'这台电脑当前仅支持局域网连接。跨网络使用时，请在这台电脑上启用设备码连接。',
  connecting:'这台电脑正在连接服务。请稍后刷新，若一直没有上线，请检查这台电脑的网络。',
  paused:'设备码连接已暂停，请在这台电脑上恢复后再试。',
  unverified:'暂时无法核对在线状态，请稍后刷新。',
  offline:'请确认目标电脑已打开千里目并开启同步。'
};
let computerTimer;
const computerNames = new Intl.Collator('zh-CN',{numeric:true,sensitivity:'base'});
// 名称相同的电脑按系统和固定标识排序，不能因为后台心跳更新而互换位置。
const nameFirst = (a,b) => computerNames.compare(a.label,b.label) ||
  a.platform.localeCompare(b.platform) || a.id.localeCompare(b.id);
const recentFirst = (a,b) => b.reportedAt - a.reportedAt || nameFirst(a,b);
const computerOrders = {
  online: (a,b) => Number(b.state === 'online') - Number(a.state === 'online') || recentFirst(a,b),
  recent: recentFirst,
  name: nameFirst
};
function computerRows(me) {
  // 同次渲染共用一个时刻，避免在租约到期的瞬间，首页计数、筛选和状态各不相同。
  const now = me.serverTime + state.profileAge();
  const stale = !$('profile-warning').hidden;
  return (me.computers || []).map(pc => {
    if (pc.validUntil <= now) return {...pc,state:'offline'};
    if (stale && pc.state === 'online') return {...pc,state:'unverified'};
    return pc;
  });
}
function statusBadge(pc) {
  const value = pc.state;
  const badge = tag('span',computerStates[value],'computer-status ' + value);
  badge.prepend(tag('i',undefined,'status-dot ' + value));
  return badge;
}
function deviceWords(query) {
  return query.normalize('NFKC').toLowerCase().split(/\s+/).filter(Boolean);
}
function matchesDevice(device,words) {
  const text = (device.label + ' ' + devices[device.platform]).normalize('NFKC').toLowerCase();
  return words.every(word => text.includes(word));
}
function clearComputerSearch(filter = 'all') {
  $('computer-search').value = '';
  $('computer-state').value = filter;
}
function showEnrollment() {
  if (!state.me) return;
  openModal('添加电脑');
  const steps = tag('ol',undefined,'join-steps');
  for (const [title,text] of [
    ['在目标电脑打开千里目','请选择你有权使用的电脑。打开客户端，点击左侧「登录账号」。'],
    ['登录同一账号','使用与当前网页相同的邮箱完成验证，核对账号 ID ' + state.me.userId + '。'],
    ['选择「加入我的电脑」','确认电脑名称后点击加入。电脑会同步到这里和同账号的客户端。仅用来发起连接时，选择「仅作控制端」。']
  ]) {
    const item = tag('li');
    item.append(tag('strong',title),tag('p',text));
    steps.append(item);
  }
  root.append(steps,tag('p','远控密码仅在连接时验证。请勿在网页输入远控密码或系统密码。','enroll-note'));
  const actions = tag('div',undefined,'actions');
  const check = button('刷新电脑列表','primary',() => {
    dialog.close();
    clearComputerSearch();
    navigate('computers',true);
  });
  actions.append(button('关闭','secondary',() => dialog.close()),check);
  root.append(actions);
  check.focus();
}
function saveComputerName(pc,name) {
  return updateProfile('computers/rename',{id:pc.id,label:name,expectedLabel:pc.label},(me,outcome) => {
    const current = me.computers?.find(item => item.id === pc.id);
    if (!current) return '原电脑已不在列表中，请核对当前电脑';
    if (current.label !== name) return '当前名称与提交内容不同，请核对后再修改';
    return outcome === 'ok' ? '电脑名称已更新' : '已核对，当前电脑名与提交内容一致';
  });
}
function computerDetails(pc) {
  return devices[pc.platform] + ' · ' + (pc.reportedAt ? '上次更新 ' + format.format(pc.reportedAt) : '暂无更新记录');
}
function removeComputer(pc) {
  confirmAction('从我的电脑移除？','移除「' + pc.label + '」（' + computerDetails(pc) + '）后，这台电脑将停止同步。账号仍保持登录，已有远控会话不受影响。',
    '确认移除',() => updateProfile('computers/remove',{id:pc.id,expectedLabel:pc.label},(me,outcome) => {
      if (me.computers?.some(item => item.id === pc.id)) return '原电脑仍在列表中，请核对后再试';
      if (me.computers?.some(item => item.label === pc.label)) return '另有同名电脑，请核对当前列表';
      return outcome === 'ok' ? '已从我的电脑移除' : '已核对，原电脑不在列表中';
    }),true);
}
function displayClock(stamp) {
  if (!stamp) return tag('span','暂无记录','muted');
  const time = tag('time',format.format(stamp));
  time.dateTime = new Date(stamp).toISOString();
  return time;
}
function computerName(pc) {
  const el = tag('span',undefined,'computer-name');
  const name = tag('bdi',pc.label);
  name.title = pc.label;
  el.append(icon('device'),name);
  return el;
}
function toggleComputerHint(toggle,pc) {
  const previous = $('computer-list').querySelector('[aria-expanded="true"]');
  if (previous) {
    previous.setAttribute('aria-expanded','false');
    previous.removeAttribute('aria-controls');
    previous.removeAttribute('aria-describedby');
    $('computer-hint').remove();
  }
  if (previous === toggle) return;
  showComputerHint(toggle,pc);
  // 仅在用户展开时避开手机底部导航，轮询重绘不能改变阅读位置。
  $('computer-hint').scrollIntoView({block:'nearest'});
}
function showComputerHint(toggle,pc) {
  const row = tag('tr');
  row.id = 'computer-hint';
  const cell = tag('td',computerHints[pc.state]);
  cell.colSpan = 5;
  row.append(cell);
  toggle.closest('tr').after(row);
  toggle.setAttribute('aria-expanded','true');
  toggle.setAttribute('aria-controls',row.id);
  toggle.setAttribute('aria-describedby',row.id);
}
function filterComputers() {
  if (state.me) showComputers(computerRows(state.me));
}
function focusComputerAction(key,preventScroll = false) {
  const target = Array.from($('computer-list').querySelectorAll('[data-pc-action]'))
    .find(el => el.dataset.pcAction === key);
  (target || $('computer-search')).focus({preventScroll});
}
function showComputers(rows) {
  const words = deviceWords($('computer-search').value);
  const filter = $('computer-state').value;
  const matches = rows.filter(pc => (filter === 'all' || filter === pc.state) && matchesDevice(pc,words))
    .sort(computerOrders[$('computer-order').value]);
  const filtering = !!words.length || filter !== 'all';
  const body = $('computer-list');
  const focus = body.contains(document.activeElement) ? document.activeElement.dataset.pcAction : null;
  const expanded = body.querySelector('[aria-expanded="true"]')?.dataset.pcAction;
  $('computer-result').hidden = !filtering;
  $('computer-matches').textContent = '找到 ' + matches.length + ' 台电脑';
  $('computer-table').hidden = !matches.length;
  $('computer-empty').hidden = !!matches.length;
  $('computer-empty-title').textContent = filtering ? '没有匹配的电脑' : '还没有添加电脑';
  $('computer-empty-note').textContent = filtering ? '试试其他关键词或状态。' : '在电脑端登录同一账号，选择「加入我的电脑」。';
  $('empty-enroll').hidden = filtering;
  const fragment = document.createDocumentFragment();
  for (const pc of matches) {
    const row = tag('tr');
    const name = tag('th');
    name.scope = 'row';
    name.append(computerName(pc));
    const platform = tag('td',devices[pc.platform],'pc-platform');
    const status = tag('td',undefined,'pc-state');
    const toggle = button('','pc-toggle',() => toggleComputerHint(toggle,pc));
    toggle.dataset.pcAction = 'status-' + pc.id;
    toggle.setAttribute('aria-label',computerStates[pc.state] + '，' + devices[pc.platform] + ' 电脑「' + pc.label + '」的状态说明');
    toggle.setAttribute('aria-expanded','false');
    toggle.onkeydown = event => {
      if (event.key === 'Escape' && toggle.getAttribute('aria-expanded') === 'true') toggleComputerHint(toggle,pc);
    };
    toggle.append(statusBadge(pc),icon('right'));
    status.append(toggle);
    const seen = tag('td',undefined,'pc-seen');
    seen.append(displayClock(pc.reportedAt));
    const actions = tag('td',undefined,'pc-actions');
    for (const [kind,label,fn] of [['rename','改名',() => rename(pc,true)],['remove','移除',() => removeComputer(pc)]]) {
      const action = button(label,kind === 'rename' ? 'link' : 'link danger',fn);
      action.dataset.pcAction = kind + '-' + pc.id;
      action.setAttribute('aria-label',label + '电脑「' + pc.label + '」，' + devices[pc.platform]);
      actions.append(action);
    }
    row.append(name,platform,status,seen,actions);
    fragment.append(row);
    if (expanded === toggle.dataset.pcAction) showComputerHint(toggle,pc);
  }
  body.replaceChildren(fragment);
  if (focus && !dialog.open) focusComputerAction(focus,true);
}
function renderComputers(me) {
  const rows = computerRows(me);
  $('computer-count').textContent = rows.length;
  $('summary-computers').textContent = rows.length;
  $('summary-online').textContent = rows.filter(pc => pc.state === 'online').length;
  $('summary-devices').textContent = me.devices.length;
  $('first-computer').hidden = !!rows.length;
  const summary = $('overview-computers');
  const focused = summary.contains(document.activeElement) ? document.activeElement.dataset.pc : null;
  let returnFocus;
  summary.replaceChildren();
  for (const pc of rows.sort(computerOrders.online).slice(0,4)) {
    const item = button('', 'pc-preview', () => {
      // 使用名字筛选并展示所有同名电脑，进入列表后由用户核对平台和状态。
      clearComputerSearch();
      $('computer-search').value = pc.label;
      filterComputers();
      navigate('computers');
    });
    item.append(computerName(pc),statusBadge(pc),icon('right'));
    item.title = computerHints[pc.state];
    item.dataset.pc = pc.id;
    if (focused && focused === String(pc.id)) returnFocus = item;
    summary.append(item);
  }
  if (focused && !dialog.open) (returnFocus || $('overview').querySelector('[data-go="computers"]')).focus({preventScroll:true});
  showComputers(rows);
}
function renderRecentEvents(me) {
  const list = $('overview-events');
  list.replaceChildren();
  for (const event of me.events.slice(0,4)) {
    const item = tag('li');
    item.append(tag('span',Object.hasOwn(events,event.type) ? events[event.type] : '账号活动'),displayClock(event.at));
    list.append(item);
  }
  if (!list.childElementCount) list.append(tag('li','近 30 天没有活动','muted'));
}
// 后台、弹窗和其他栏目不轮询。表单和授权操作不会被定时器再次提交。
function scheduleComputerRefresh(delay = 15000) {
  clearTimeout(computerTimer);
  if (!state.me || !['overview','computers'].includes(state.route) || document.hidden || dialog.open) return;
  computerTimer = setTimeout(async () => {
    if (document.hidden || dialog.open || !state.me || hideExpiredSession()) return;
    const revision = profileRequest;
    try { await refresh(); }
    catch (error) {
      if (error === superseded || revision + 1 !== profileRequest) return;
      if (state.me) {
        renderComputers(state.me);
        scheduleComputerRefresh(30000);
      }
    }
  },delay);
}
function navigate(route, force = false) {
  if (!state.me || hideExpiredSession() || !routes.includes(route)) return;
  const previous = state.route;
  showSection(route);
  if (previous !== route) {
    clearTimeout(toastTimer);
    $('toast').hidden = true;
    window.scrollTo(0,0);
  }
  // 切换栏目立即使用已核对的数据，刷新在后台完成，不锁住菜单。
  if (force || !$('profile-warning').hidden || state.profileAge() > 4000) refresh().catch(errorText);
}
function awaitingClient() {
  const me = state.me;
  if (!me || document.hidden || !['devices','security'].includes(state.route)) return false;
  return (state.route === 'devices' && me.approvals.length > 0) ||
    me.sessions.some(s => s.pendingReceipt) || me.devices.some(d => d.needsRefresh);
}
function scheduleApprovals(delay = 3600) {
  clearTimeout(approvalTimer);
  if (!awaitingClient()) return;
  approvalTimer = setTimeout(async () => {
    if (!awaitingClient()) return;
    if (dialog.open) {
      scheduleApprovals();
      return;
    }
    try { await refresh(); }
    catch (e) { errorText(e); scheduleApprovals(12000); }
  },delay);
}
function cancelApproval(approval) {
  confirmAction('撤销待领取的授权？','「'+approval.label+'」将无法使用本次设备码登录，之后需要重新申请。','撤销授权',
    () => updateProfile('devices/cancel-approval',{id:approval.id},(me,outcome) => {
      if (me.approvals.some(item => item.id === approval.id)) return '授权仍在待领取列表中，请核对后再试';
      // 离开列表也可能表示已领取或自然到期，没有收到成功回包时不能承诺授权已经撤销。
      return outcome === 'ok' ? '待领取的授权已撤销' : '此授权已不在待领取列表中，请核对是否有新的设备登录';
    }),true);
}
function renderApprovals(me) {
  $('pending-list').replaceChildren();
  $('pending').hidden = !me.approvals.length;
  // 授权已确认和客户端已领取是同一次登录的两个阶段，分开展示，避免重复计数。
  const notice = me.approvals.length
    ? '有 ' + me.approvals.length + ' 项登录授权等待客户端领取。若非本人操作，请及时撤销。'
    : me.sessions.some(session => session.pendingReceipt)
      ? '有设备尚未完成登录，请返回对应客户端确认。' : '';
  $('overview-attention').hidden = !notice;
  if ($('pending-copy').textContent !== notice) $('pending-copy').textContent = notice;
  for (const entry of me.approvals) {
    const until = new Date(entry.expiresAt).toLocaleTimeString('zh-CN',{hour12:false});
    const line = record('key',entry.label,devices[entry.platform]+' · '+until+' 到期');
    line.append(button('撤销授权','link danger',()=>cancelApproval(entry)));
    $('pending-list').append(line);
  }
  // 不能直接按授权条数计算占用。同一设备重新登录或同时发起两次申请都只占一个名额。
  const pending = me.reservedUntil?.length || 0;
  const total = me.devices.length + pending;
  const full = total >= me.maxDevices;
  $('device-quota').hidden = !me.reservedUntil || total === 0;
  $('device-quota').classList.toggle('full-slots', full);
  $('quota-meter').max = me.maxDevices;
  $('quota-meter').value = total;
  $('quota-info').textContent = '已用 ' + total + ' / ' + me.maxDevices + ' 个设备名额' +
    (pending ? '，其中 ' + pending + ' 个待领取' : '');
  $('device-help').textContent = full
    ? '名额已满，已登记设备仍可重新登录。添加新设备前，请' + (pending ? '撤销待领取的授权或' : '') + '移除不用的设备。'
    : '在这里管理登录过此账号的客户端。只有主动加入的电脑，才会在「我的电脑」中显示在线状态。';
}
function deviceGlyph(platform) {
  return ['android','ios','harmony'].includes(platform) ? 'phone' : 'device';
}
function deviceStatus(device,session) {
  if (session?.pendingReceipt) return 'confirming';
  if (session) return 'active';
  return device.needsRefresh ? 'unknown' : 'ended';
}
const deviceStates = {confirming:'待客户端确认',active:'已登录',unknown:'状态待刷新',ended:'已退出'};
function filterDevices() {
  // 仅筛选已经读到的登记设备。待领取授权始终可见，不把搜索内容写入地址栏或持久存储。
  const rows = $('device-list').children;
  const words = deviceWords($('device-search').value);
  const filter = $('device-state').value;
  const filtering = !!words.length || filter !== 'all';
  const devicesNow = state.me?.devices || [];
  const total = devicesNow.length;
  $('device-tools').hidden = total < 2 && !filtering;
  $('clear-devices').hidden = !filtering;
  let matches = 0;
  for (let i = 0; i < rows.length; i++) {
    const match = (filter === 'all' || rows[i].dataset.state === filter) && matchesDevice(devicesNow[i],words);
    rows[i].hidden = !match;
    if (match) matches++;
  }
  $('device-matches').hidden = !filtering;
  $('device-matches').textContent = !filtering ? '' : matches ?
    '显示 ' + matches + ' / ' + total + ' 台登记设备' : '没有匹配的登记设备，请更改或清除筛选';
}
function clearDeviceFilter() {
  $('device-search').value = '';
  $('device-state').value = 'all';
  filterDevices();
}
function confirmRemoval(device,session) {
  const when = session ? (session.pendingReceipt ? '领取于 ' : '登录于 ') + format.format(session.startedAt)
    : '添加于 ' + format.format(device.pairedAt);
  confirmAction('移除这台设备？','将结束该设备的账号登录，删除登记和名称，取消待领取的授权。如果这台设备还在「我的电脑」中，也会一并移除。',
    '确认移除',() => removeDevice(device,session?.id || ''),true);
  const details = record(deviceGlyph(device.platform),devices[device.platform] + ' · ' + device.label,
    deviceStates[deviceStatus(device,session)] + ' · ' + when);
  details.querySelector('.record-title').dir = 'auto';
  root.prepend(details);
}
function renderDevices(me) {
  renderApprovals(me);
  $('device-count').textContent = me.devices.length;
  $('empty').hidden = me.devices.length > 0 || me.approvals.length > 0;
  $('device-list').replaceChildren();
  for (const d of me.devices) {
    const item = tag('article',undefined,'device');
    const title = record(deviceGlyph(d.platform), d.label, devices[d.platform], 'h2');
    item.dataset.glyph = deviceGlyph(d.platform);
    title.querySelector('.record-title').dir = 'auto';
    const active = me.sessions.find(s => s.deviceId === d.id && !s.current);
    item.dataset.state = deviceStatus(d,active);
    const status = deviceStates[item.dataset.state];
    const style = active?.pendingReceipt || d.needsRefresh ? ' waiting' : active ? '' : ' inactive';
    title.querySelector('p').append(tag('span',status,'session-state' + style));
    item.append(title);
    const info = tag('div',undefined,'device-meta');
    if (active?.pendingReceipt) {
      info.append(tag('p','请在 ' + activityTime.format(active.expiresAt) + ' 前返回客户端完成登录。','receipt-note'));
    } else if (d.needsRefresh) {
      info.append(tag('p','恢复网络后将重新核对登录状态。','receipt-note'));
    }
    // 分开标注两个时间，窄屏也能在不截断名称的前提下对齐。
    for (const [label, stamp] of [['上次访问', d.seenAt], ['添加时间', d.pairedAt]]) {
      const line = tag('p', undefined, 'device-time');
      const time = tag('time', format.format(stamp));
      time.dateTime = new Date(stamp).toISOString();
      line.append(tag('span', label), time);
      info.append(line);
    }
    const actions = tag('div',undefined,'row');
    const renameButton = button('重命名','link',() => rename(d));
    renameButton.setAttribute('aria-label','重命名设备「' + d.label + '」');
    renameButton.prepend(icon('edit'));
    actions.append(renameButton);
    if (active) {
      const exit = button('退出登录','link',() => revoke(active.id,devices[d.platform] + ' · ' + d.label,active.startedAt,d.id));
      exit.setAttribute('aria-label','退出「' + d.label + '」的账号登录');
      exit.prepend(icon('exit'));
      actions.append(exit);
    }
    const removeButton = button('移除设备','link danger',() => confirmRemoval(d,active));
    removeButton.setAttribute('aria-label','移除设备「' + d.label + '」');
    removeButton.prepend(icon('remove'));
    actions.append(removeButton);
    item.append(info,actions);
    $('device-list').append(item);
  }
  filterDevices();
}
function identityAdvice(me) {
  const email = state.config.qqOnly && !state.config.testMailbox ? ' QQ 邮箱' : '邮箱';
  if (me.canVerifyWechat && me.canVerifyEmail) return '两种登录方式都能进入这个账号。解除绑定前，请确认另一种仍可使用。';
  if (me.canVerifyEmail) {
    if (!me.wechat && state.config.wechat) return '目前使用' + email + '登录。建议在这里绑定微信，以便收不到邮件时登录同一账号。';
    return me.wechat ? '已绑定的微信暂时无法使用，请保留当前邮箱。' : '目前仅支持邮箱登录，请确保能收到验证码。';
  }
  if (me.canVerifyWechat) {
    if (!me.email && state.config.email) return '目前使用微信登录。建议在这里绑定' + email + '，以便无法扫码时登录同一账号。';
    return me.email ? '已绑定的邮箱暂时无法使用，请保留微信登录。' : '目前仅支持微信登录，请保留微信绑定。';
  }
  return '当前没有可用的身份验证方式。请联系账号服务运营方。';
}
function renderSecurity(me) {
  $('identity-help').textContent = identityAdvice(me);
  $('identities').replaceChildren();
  for (const provider of ['email','wechat']) {
    const wx = provider === 'wechat';
    const label = wx ? '微信' : '邮箱';
    const enabled = state.config[provider];
    const linked = me[provider];
    if (!enabled && !linked) continue;
    const usable = wx ? me.canVerifyWechat : me.canVerifyEmail;
    const detail = linked ? (wx ? '已绑定' : me.email) + (usable ? '' : ' · 暂不可用') : (enabled ? '未绑定' : '暂未开通');
    const row = record(wx ? 'wechat' : 'mail', label, detail, 'h2');
    if (linked) {
      if (me.loginMethod === provider) row.querySelector('.record-title').append(tag('span','本次登录','session-state'));
      const actions = tag('div',undefined,'identity-actions');
      if (!wx && me.canVerifyEmail) {
        const change = button('更换邮箱','link',changeMailbox);
        change.id = 'change-mail';
        actions.append(change);
      }
      if (wx ? me.canVerifyEmail : me.canVerifyWechat) {
        actions.append(button('解除绑定','link',() => unlinkIdentity(provider)));
      }
      row.append(actions.childElementCount ? actions : tag('span','已绑定','tag'));
    } else if (enabled) {
      const link = button('立即绑定','link');
      link.onclick = () => {
        if (needsVerification()) return;
        if (wx) busy(link,() => beginWechat('bind'));
        else emailPrompt('bind');
      };
      row.append(link);
    }
    $('identities').append(row);
  }
  const security = $('credential-settings');
  security.hidden = !me.canVerifyEmail || typeof me.passwordSet !== 'boolean';
  security.replaceChildren();
  if (!security.hidden) {
    const row = record('key','账号密码',me.passwordSet ? '已设置，可用邮箱和密码登录' : '设置后可用邮箱和密码登录','h2');
    const edit = button(me.passwordSet ? '修改密码' : '设置密码','link',() => editPassword(!me.passwordSet));
    edit.id = 'edit-password';
    row.append(edit);
    security.append(row);
  }
  $('verification-status').hidden = !me.canVerifyEmail && !me.canVerifyWechat;
  $('sessions').replaceChildren();
  const sorted = [...me.sessions].sort((a,b) => Number(b.current)-Number(a.current));
  for (const s of sorted) {
    const device = me.devices.find(d => d.id === s.deviceId);
    const title = device ? devices[device.platform] + ' · ' + device.label :
      '浏览器 · ' + (s.method === 'wechat' ? '微信登录' : s.method === 'password' ? '密码登录' : '邮箱登录');
    const row = record(device ? deviceGlyph(device.platform) : 'window',title);
    row.dataset.kind = device ? 'client' : 'browser';
    if (s.current) row.dataset.current = 'true';
    if (s.pendingReceipt) row.dataset.pending = 'true';
    if (s.pendingReceipt) row.querySelector('.record-title').append(tag('span','待客户端确认','session-state waiting'));
    const times = tag('p',undefined,'session-times');
    const stamps = s.pendingReceipt ? [['领取时间',s.startedAt,'started'],['确认期限',s.expiresAt,'until']] :
      [['登录时间',s.startedAt,'started'],['最近访问',s.seenAt,'seen'],['到期时间',s.expiresAt,'until']];
    for (const [label,at,style] of stamps) {
      const line = tag('span',label+' ',style);
      const stamp = tag('time',format.format(at));
      stamp.dateTime = new Date(at).toISOString();
      line.append(stamp);
      times.append(line);
    }
    row.querySelector('.record-main>div').append(times);
    if (s.current) row.append(tag('span','当前会话','tag'));
    else {
      const exit = button('退出','link',() => {
        if (row.isConnected && !row.hidden) revoke(s.id,title,s.startedAt,device?.id);
      });
      exit.setAttribute('aria-label','退出 ' + title + ' 的会话');
      row.append(exit);
    }
    $('sessions').append(row);
  }
  filterSessions();
}
function filterSessions() {
  // 只搜索界面中可读的标题。不持久化关键词，也不把会话编号放入 DOM。
  const list = $('sessions');
  const words = deviceWords($('session-search').value);
  const kind = $('session-type').value;
  const active = words.length > 0 || kind !== 'all';
  const total = list.childElementCount;
  let count = 0;
  for (const row of list.children) {
    const title = row.querySelector('.record-title').textContent.normalize('NFKC').toLowerCase();
    const sameKind = kind === 'all' || kind === row.dataset.kind ||
      (kind === 'other' && !row.dataset.current) || (kind === 'pending' && !!row.dataset.pending);
    row.hidden = !sameKind || !words.every(word => title.includes(word));
    if (!row.hidden) ++count;
  }
  list.hidden = !count;
  $('session-toggle').hidden = total < 3 && $('session-tools').hidden;
  $('clear-sessions').hidden = !active;
  $('session-matches').textContent = !active ? '' : count ?
    '显示 ' + count + ' / ' + total + ' 个会话' : '没有匹配的会话';
  // 全部退出还包括不可见的会话和待领取授权，筛选期间只提供单条退出。
  $('revoke-others').hidden = active || (total <= 1 && !state.me?.approvals.length);
}
function resetSessionFilter(collapse) {
  $('session-search').value = '';
  $('session-type').value = 'all';
  $('session-tools').hidden = collapse;
  $('session-toggle').setAttribute('aria-expanded', String(!collapse));
  $('session-toggle').querySelector('span').textContent = collapse ? '查找' : '收起';
  filterSessions();
}
function focusSessionToggle() {
  ($('session-toggle').hidden ? $('session-title') : $('session-toggle')).focus();
}
function revokeSession(id,deviceId) {
  // 始终只提交用户确认过的会话编号，设备重新登录后不撤销新会话。
  return updateProfile('sessions/revoke',{id},(me,outcome) => {
    if (id === 'others') {
      if (me.sessions.some(s => !s.current) || me.approvals.length)
        return '还有其他会话或待领取授权，请核对当前列表';
      return outcome === 'ok' ? '已退出其他会话' : '已核对，当前没有其他会话或待领取授权';
    }
    if (me.sessions.some(s => s.id === id)) return '此会话仍在列表中，请核对后再试';
    if (deviceId && me.sessions.some(s => s.deviceId === deviceId)) return '原会话已结束，这台设备有新的登录，请核对';
    return outcome === 'ok' ? '已退出登录会话' : '已核对，此会话已结束';
  });
}
function revoke(id,title,startedAt,deviceId) {
  const prompt = id === 'others' ? '其他浏览器和客户端将退出，待领取的设备授权也会取消。' :
    deviceId ? '只退出本次登录并停止同步，保留设备名称、登记记录和电脑名称。已建立的远控连接不受影响。' :
    '请核对登录设备和时间。退出后，该会话需要重新登录。';
  confirmAction(id === 'others' ? '退出其他会话？' : '退出此会话？',prompt,'确认退出',
    () => revokeSession(id,deviceId));
  if (id !== 'others') {
    const pending = state.me.sessions.find(s => s.id === id)?.pendingReceipt;
    const details = record('key',title,(pending ? '领取于 ' : '登录于 ') + format.format(startedAt));
    details.querySelector('.record-title').dir = 'auto';
    root.prepend(details);
  }
}
// 分页结果和账号资料分开保存，切换分类、页面或账号时丢弃先前请求的迟到结果。
const activityDay = new Intl.DateTimeFormat('zh-CN',{year:'numeric',month:'2-digit',day:'2-digit'});
const activityTime = new Intl.DateTimeFormat('zh-CN',{hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'});
let viewedEvents = null;
let eventSequence = 0;
let eventCategory = 'all';
const eventFilters = [...document.querySelectorAll('[data-events]')];
function eventIcon(type) {
  if (type.endsWith('_wechat')) return 'wechat';
  if (type.endsWith('_email')) return 'mail';
  if (type.endsWith('_device')) return 'device';
  if (type === 'approved' || type === 'cancel_approval') return 'key';
  if (type === 'logout' || type === 'revoke') return 'exit';
  return type === 'nickname' || type === 'registered' ? 'user' : 'activity';
}
function finishEvents() {
  $('events').removeAttribute('aria-busy');
  $('more-events').disabled = false;
  for (const el of eventFilters) el.removeAttribute('aria-busy');
}
function clearEvents() {
  eventSequence++;
  eventCategory = 'all';
  viewedEvents = null;
  finishEvents();
  $('events').replaceChildren();
  $('events-empty').hidden = true;
  $('session-hint').hidden = true;
  $('event-count').textContent = '';
  $('more-events').hidden = true;
  for (const el of eventFilters) el.setAttribute('aria-pressed',String(el.dataset.events === 'all'));
}
function displayEvents(category,items,cursor) {
  eventCategory = category;
  viewedEvents = {category,items,cursor};
  for (const el of eventFilters) el.setAttribute('aria-pressed',String(el.dataset.events === category));
  $('events').replaceChildren();
  for (const event of items) {
    const entry = record(eventIcon(event.type),events[event.type] || '账号操作', undefined, 'h2');
    const stamp = tag('time');
    stamp.append(tag('span',activityDay.format(event.at)),' ',tag('span',activityTime.format(event.at)));
    stamp.dateTime = new Date(event.at).toISOString();
    entry.append(stamp);
    $('events').append(entry);
  }
  $('session-hint').hidden = category !== 'login' || !items.length;
  $('events-empty').hidden = items.length > 0;
  $('more-events').hidden = !cursor;
  $('event-count').textContent = (cursor ? '已显示 ' : '共 ') + items.length + ' 条记录';
}
function renderEvents(me) {
  eventSequence++;
  finishEvents();
  if (state.route === 'activity' && eventCategory !== 'all') {
    readEvents(eventCategory).catch(errorText);
  } else displayEvents('all',me.events,me.eventCursor);
}
async function readEvents(category, append=false) {
  const me = state.me;
  if (!me || state.route !== 'activity') return;
  const previous = viewedEvents;
  if (append && (!previous?.cursor || previous.category !== category)) return;
  const turn = ++eventSequence;
  const current = () => turn === eventSequence && state.me === me && state.route === 'activity';
  eventCategory = category;
  finishEvents();
  $('events').setAttribute('aria-busy','true');
  $('more-events').disabled = true;
  eventFilters.find(el => el.dataset.events === category)?.setAttribute('aria-busy','true');
  try {
    const body = append ? {category,cursor:previous.cursor} : {category};
    const result = await request('account/activity',body,current);
    if (!current()) return;
    displayEvents(category,append ? previous.items.concat(result.items) : result.items,result.cursor);
    if (append) message('已加载 '+result.items.length+' 条活动记录');
  } catch (e) {
    if (!current() || e === superseded) return;
    // 请求中断时保留之前的列表、滚动位置和游标，用户可以主动重试。
    eventCategory = previous?.category || 'all';
    throw e;
  } finally {
    if (current()) finishEvents();
  }
}
function exportProfile() {
  if (needsVerification()) return;
  const id = state.me.userId;
  const note = '将下载 JSON 文件，包含昵称、公开 ID、脱敏邮箱、登录方式、登录设备、电脑名称和时间、协议记录，以及近 30 天内最近的 1000 条活动。请在自己的设备上下载并妥善保管。';
  confirmAction('下载账号资料？',note,'下载资料',async () => {
    const current = modalNumber;
    const data = await request('account/export',{confirmed:true});
    if (!dialog.open || modalNumber !== current || state.me?.userId !== id || data.userId !== id) return;
    const utc = n => new Date(n).toISOString();
    const doc = {
      版本:data.version, 导出时间:utc(data.exportedAt), 账号ID:data.userId, 昵称:data.nickname,
      注册时间:utc(data.createdAt), 邮箱:data.emailHint,
      ...(state.config.localQq ? {登录方式:'QQ 邮箱'} : {已绑定微信:data.wechatLinked}),
      协议记录:data.agreements.map(a => ({版本:a.revision, 同意时间:utc(a.acceptedAt)})),
      登录设备:data.devices.map(d => ({设备名称:d.label, 平台:devices[d.platform], 添加时间:utc(d.pairedAt), 最近访问:utc(d.seenAt)})),
      我的电脑:(data.computers || []).map(c => ({电脑名称:c.label, 平台:devices[c.platform], 加入时间:utc(c.joinedAt), 最近报告:utc(c.reportedAt)})),
      活动记录:data.events.map(e => ({操作:events[e.type] || '账号操作', 时间:utc(e.at)})),
      还有更早的活动:data.eventsTruncated,
    };
    const file = new Blob([JSON.stringify(doc,null,2)+'\n'],{type:'application/json;charset=utf-8'});
    const link = tag('a');
    link.download = 'QianLiMu-account-' + utc(data.exportedAt).slice(0,10) + '.json';
    link.href = URL.createObjectURL(file);
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(link.href),30000);
    dialog.close();
    message('已生成资料，请妥善保管下载文件');
    await refresh();
  });
}
// 先校验完整快照，再替换当前界面。局部缺项不能被误认为设备已移除、会话已结束。
function validProfile(me) {
  const name = value => typeof value === 'string' && value.trim() !== '';
  const time = value => Number.isSafeInteger(value) && value >= 0 && value <= 8640000000000000;
  const entries = (items,valid) => Array.isArray(items) && items.every(item => item && name(item.id) && valid(item))
    && new Set(items.map(item => item.id)).size === items.length;
  const platform = row => name(row.label) && Object.hasOwn(devices,row.platform);
  const browser = method => method === 'email' || method === 'wechat' || method === 'password';
  if (!me || !name(me.userId) || !name(me.nickname) || !browser(me.loginMethod) ||
      ![me.serverTime,me.createdAt,me.expiresAt,me.freshUntil].every(time) ||
      !Number.isSafeInteger(me.maxDevices) || me.maxDevices < 1 ||
      !(me.email === null || name(me.email)) ||
      ![me.wechat,me.canVerifyEmail,me.canVerifyWechat].every(value => typeof value === 'boolean') ||
      !entries(me.devices,d => platform(d) && time(d.seenAt) && time(d.pairedAt)) ||
      !(me.computers === undefined || (entries(me.computers,pc => platform(pc) &&
        ['windows','macos','linux'].includes(pc.platform) && Object.hasOwn(computerStates,pc.state) &&
        time(pc.reportedAt) && time(pc.validUntil)) && me.computers.length <= me.maxDevices)) ||
      !entries(me.approvals,a => platform(a) && time(a.approvedAt) && time(a.expiresAt)) ||
      !(me.reservedUntil === undefined || (Array.isArray(me.reservedUntil) && me.reservedUntil.every(time))) ||
      !Array.isArray(me.events) || !me.events.every(e => e && name(e.type) && time(e.at))) return false;
  const validSession = s => {
    if (typeof s.current !== 'boolean' || ![s.startedAt,s.seenAt,s.expiresAt].every(time) ||
        !(s.pendingReceipt === undefined || typeof s.pendingReceipt === 'boolean')) return false;
    if (s.deviceId === '') return browser(s.method) && !s.pendingReceipt && (!s.current || s.method === me.loginMethod);
    return !s.current && s.method === 'device' && me.devices.some(d => d.id === s.deviceId);
  };
  return entries(me.sessions,validSession) && me.sessions.filter(s => s.current).length === 1;
}
async function refresh(reauthenticated = false) {
  const sequence = ++profileRequest;
  const start = clockSample();
  let me;
  try {
    me = await request('me', undefined, () => sequence === profileRequest);
    if (sequence !== profileRequest) throw superseded;
    if (!validProfile(me)) throw new Error('profile_missing');
  } catch (e) {
    // 刷新失败仍保留上次核对时间。其他账号或更晚的读取不受旧请求影响。
    if (state.me && sequence === profileRequest && e !== superseded) {
      $('profile-warning').hidden = false;
      renderComputers(state.me);
      scheduleComputerRefresh(30000);
      scheduleApprovals(12000);
    }
    throw e;
  }
  const changed = state.me && (state.me.userId !== me.userId ||
    (!reauthenticated && currentSession(state.me) !== currentSession(me)));
  if (changed) {
    state.loginForDevice = false;
    state.route = 'overview';
    showLogin();
    message('登录状态已变化，请核对当前账号后重新操作');
  }
  // 登录、绑定或变更收件人后，改用账号标识和服务端提供的间隔，不在页面里保留原始地址。
  if (!state.me || state.me.email !== me.email) cooldown.clear();
  state.me = me;
  if (me.canVerifyEmail) rememberWait('linked/' + me.userId,me.emailRetryAfter);
  syncMailButtons();
  state.sessionLeft = countdown(me.expiresAt, me.serverTime, start, 12 * 3600000);
  state.freshLeft = countdown(me.freshUntil, me.serverTime, start, 10 * 60000);
  state.profileAge = elapsedSince(start);
  watchSession(false);
  if (!state.me) throw superseded;
  $('nickname').textContent = me.nickname;
  $('top-name').textContent = me.nickname;
  $('profile-link').hidden = false;
  // 两字中文名整体显示，避免“一”等单字看起来像操作符号。
  const shortName = /^\p{Script=Han}{2}$/u.test(me.nickname);
  $('avatar').classList.toggle('short-name', shortName);
  const fallback = shortName ? me.nickname : [...me.nickname][0];
  $('edit-avatar').disabled = typeof me.avatar !== 'string';
  showAvatar($('avatar'), me.avatar, fallback);
  $('user-no').textContent = 'ID  ' + me.userId;
  $('profile-warning').hidden = true;
  const stamp = $('profile-at');
  stamp.textContent = activityTime.format(me.serverTime);
  stamp.dateTime = new Date(me.serverTime).toISOString();
  stamp.title = format.format(me.serverTime);
  renderComputers(me);
  renderRecentEvents(me);
  renderDevices(me);
  renderSecurity(me);
  renderEvents(me);
  $('loading').hidden = true;
  $('login').hidden = true;
  $('dashboard').hidden = false;
  $('signout').hidden = false;
  $('login-form').reset();
  // 地址栏可能比 hashchange 事件先变化。资料迟到时保留用户刚打开的设备入口。
  // 切换账号后丢弃旧操作，重新由当前账号发起。
  if (!changed && !pairing && !state.loginForDevice && location.hash === '#activate') {
    addDevice();
  } else {
    showSection(state.route);
  }
}
function needsVerification(method) {
  if (hideExpiredSession()) return true;
  if (state.me && state.freshLeft() > 0 && (!method || method === state.me.loginMethod)) return false;
  verifyIdentity(method);
  return true;
}
function verifyIdentity(method) {
  const me = state.me;
  if (!me) return;
  openModal('重新验证身份');
  const resume = pairing;
  const allowMail = me.canVerifyEmail && (!method || method === 'email');
  const allowWx = me.canVerifyWechat && (!method || method === 'wechat');
  const note = method ? '为避免账号无法登录，请先验证将要保留的登录方式，再确认解绑。'
    : '验证后 10 分钟内可继续管理设备和账号。';
  root.append(tag('p',note));
  if (allowMail) {
    const {form,actions} = actionForm('验证身份',async () => {
      const current = modalNumber;
      if (!await submitOnce('email/verify-session', {code:code.value})) return;
      announceSession();
      const restore = dialog.open && modalNumber === current && resume;
      if (dialog.open && modalNumber === current) dialog.close();
      try {
        await refresh(true);
      } catch (e) {
        if (e === superseded || e.status === 401) throw e;
        showLogin();
        readyError('身份已验证。请恢复网络后重新加载，核对当前账号。');
        return;
      }
      if (state.me?.userId !== me.userId) return;
      if (restore && !dialog.open) addDevice();
      else if (!dialog.open) message('身份已验证，可继续操作');
    });
    const code = field(form,'验证码将发送至 '+me.email,'verify-code','6 位验证码','text',6);
    Object.assign(code, {inputMode:'numeric',pattern:'[0-9]{6}',autocomplete:'one-time-code'});
    const send = button('获取验证码','inline');
    code.parentElement.append(send);
    wireCode(send,null,code,'verify');
    form.append(actions);
    code.focus();
  }
  if (allowWx) {
    const wx = button('使用已绑定的微信验证','secondary full wx');
    wx.prepend(icon('wechat'));
    wx.id = 'verify-wx';
    wx.addEventListener('click',() => busy(wx,() => beginWechat('verify')));
    if (allowMail) root.append(tag('div','或','or'));
    root.append(wx);
    if (!allowMail) wx.focus();
  }
  if (!allowMail && !allowWx) {
    root.append(tag('p','当前没有可用的验证方式。请联系账号服务运营方。','dialog-tip'));
  }
}
function unlinkIdentity(provider) {
  const keep = provider === 'email' ? 'wechat' : 'email';
  if (needsVerification(keep)) return;
  const name = provider === 'email' ? '邮箱' : '微信';
  const next = keep === 'email' ? '邮箱' : '微信';
  confirmAction('解除'+name+'绑定？','解绑后请使用'+next+'登录。其他会话将全部退出，待领取的设备授权也会取消。',
    '确认解绑',() => change('identities/unlink',{provider},'已解除绑定'),true);
}
const recoveryUnavailable = '当前账号服务暂不支持直接找回密码。请用邮箱验证码登录，再到「账号安全」设置密码。';
function passwordField(form,title,id,hint,type='new-password') {
  const input = field(form,title,id,hint,'password');
  // 服务端按 Unicode 码点计数，浏览器不能按 UTF-16 长度截断用户输入。
  input.removeAttribute('maxlength');
  input.autocomplete = type;
  wirePasswordVisibility(input);
  return input;
}
function validNewPassword(next,confirm) {
  const count = [...next.value].length;
  if (count < 8 || count > 64 || !next.value.trim() || /[\p{Cc}\p{Cs}]/u.test(next.value)) {
    dialogNote('请输入 8 至 64 个字符，不能全为空格或包含控制字符。');
    next.focus();
    return false;
  }
  if (next.value !== confirm.value) {
    dialogNote('两次输入的新密码不一致。');
    confirm.focus();
    return false;
  }
  return true;
}
function recoverPassword() {
  if (signingIn || state.me || !state.config?.email || dialog.open) return;
  $('login-password').value = '';
  fieldFeedback($('login-password'));
  if (state.config.passwordRecovery !== true) {
    confirmAction('找回账号密码',recoveryUnavailable,'使用验证码登录',() => {
      dialog.close();
      loginMode(false);
      $('email').focus();
    });
    return;
  }
  openModal('找回账号密码');
  const tip = tag('p','请用已绑定的邮箱验证。重置后所有设备都要重新登录，远控密码不变。','dialog-tip');
  tip.id = 'recovery-tip';
  dialog.setAttribute('aria-describedby',tip.id);
  root.append(tip);
  // 验证次数按来源限流，换邮箱或重开弹窗仍须等待。取验证码和提交新密码分别计时。
  const limit = 'action/recovery/reset';
  let timer;
  const syncReset = () => {
    clearTimeout(timer);
    if (!form.isConnected) return;
    const submit = actions.lastElementChild;
    const left = Math.ceil((cooldown.get(limit)?.() || 0)/1000);
    if (left > 0) {
      submit.dataset.cooldown = '1';
      submit.disabled = true;
      submit.textContent = left <= 60 ? left + ' 秒后重试' : mailTime(left) + ' 后重试';
      timer = setTimeout(syncReset,500);
    } else {
      delete submit.dataset.cooldown;
      submit.disabled = submit.hasAttribute('aria-busy');
      submit.textContent = '重置密码';
    }
  };
  const {form,actions} = actionForm('重置密码',async () => {
    if (cooldown.get(limit)?.() > 0) {
      syncReset();
      return;
    }
    const challenge = getChallenge();
    if (!challenge) {
      dialogNote('请在本窗口获取找回密码的专用验证码。');
      (send.disabled ? email : send).focus();
      return;
    }
    if (!validNewPassword(next,confirm)) return;
    const address = email.value.trim();
    const controls = [...form.querySelectorAll('input,button:not([type=submit])'),$('dismiss')];
    const active = () => dialog.open && form.isConnected;
    controls.forEach(el => el.disabled = true);
    const stay = event => event.preventDefault();
    dialog.addEventListener('cancel',stay);
    try {
      const result = await request('password/recovery/reset',
        {email:address,challenge,code:code.value,newPassword:next.value},active);
      if (result?.reset !== true) throw new Error('incomplete_recovery');
    } catch (error) {
      if (error === superseded) return;
      if (error.status && error.status < 500) {
        if (error.status === 429) {
          rememberWait(limit,error.retry);
          syncReset();
          dialogNote('验证次数过多，请在倒计时结束后再重置密码。');
          return;
        }
        if (error.message === 'invalid_code') {
          dialogNote('请检查绑定邮箱和本次找回密码的验证码。验证码过期后需要重新获取。');
          code.disabled = false;
          code.select();
          return;
        }
        throw error;
      }
      // 结果不明时清除输入，提醒用户恢复网络后直接尝试新密码，不重放提交。
      lockForReview('暂时无法确认密码是否已重置。恢复网络后，请重新加载并尝试用新密码登录。');
      return;
    } finally {
      dialog.removeEventListener('cancel',stay);
      $('dismiss').disabled = false;
      if (active()) {
        controls.forEach(el => el.disabled = false);
        syncMailButtons();
      }
    }
    dialog.close();
    $('email').value = address;
    $('email').dispatchEvent(new Event('input',{bubbles:true}));
    loginMode(true);
    $('intro').textContent = '密码已重置，请使用新密码登录。';
    $('login-password').focus();
  });
  form.id = 'recovery-form';
  const email = field(form,'绑定邮箱','recovery-email',$('email').placeholder,'email',254);
  email.autocomplete = 'username';
  email.value = $('email').value;
  const code = field(form,'邮箱验证码','recovery-code','6 位验证码');
  Object.assign(code,{inputMode:'numeric',autocomplete:'one-time-code'});
  const send = button('获取验证码','inline');
  code.parentElement.append(send);
  const getChallenge = wireCode(send,email,code,'recovery');
  const next = passwordField(form,'新密码','new-password','8 至 64 个字符');
  const confirm = passwordField(form,'确认新密码','confirm-password','再次输入新密码');
  form.append(actions);
  syncReset();
  email.addEventListener('input',() => {
    maskPasswords();
    next.value = confirm.value = '';
    dialogNote('');
  });
  email.addEventListener('keydown',event => {
    if (event.key !== 'Enter' || event.isComposing) return;
    event.preventDefault();
    if (email.reportValidity()) (send.disabled ? code : send).focus();
  });
  (email.checkValidity() && !send.disabled ? send : email).focus();
}
function editPassword(useCode) {
  const me = state.me;
  if (!me?.canVerifyEmail || hideExpiredSession()) return;
  openModal(me.passwordSet ? (useCode ? '重置账号密码' : '修改账号密码') : '设置账号密码');
  root.append(tag('p','其他设备将退出登录。远控访问密码保持不变。','dialog-tip'));
  const {form,actions} = actionForm('保存密码', async () => {
    if (!validNewPassword(next,confirm)) return;
    await change('password/change', {currentPassword:current?.value,code:code?.value,newPassword:next.value}, '账号密码已更新');
  });
  let current, code;
  if (useCode) {
    code = field(form,'验证码将发送至 '+me.email,'password-code','6 位验证码');
    Object.assign(code, {inputMode:'numeric',autocomplete:'one-time-code'});
    const send = button('获取验证码','inline');
    code.parentElement.append(send);
    wireCode(send,null,code,'password');
  } else {
    current = passwordField(form,'当前密码','current-password','输入当前账号密码','current-password');
  }
  if (me.passwordSet) {
    form.append(button(useCode ? '使用当前密码验证' : '忘记密码？用邮箱验证','link password-alternative',() => {
      if (!form.querySelector('[aria-busy]')) editPassword(!useCode);
    }));
  }
  const next = passwordField(form,'新密码','new-password','8 至 64 个字符');
  const confirm = passwordField(form,'确认新密码','confirm-password','再次输入新密码');
  form.append(actions);
  (current || code).focus();
}

function changeMailbox() {
  if (needsVerification()) return;
  const me = state.me;
  openModal('更换登录邮箱');
  const tip = tag('p','更换后请用新邮箱登录。账号 ID、昵称和设备记录不变。其他会话会退出，待领取的设备授权会取消。','dialog-tip');
  tip.id = 'mail-change-tip';
  dialog.setAttribute('aria-describedby',tip.id);
  root.append(tip);
  const {form,actions} = actionForm('确认更换',async () => {
    const data = {email:mail.value.trim(),oldCode:oldCode.value,newCode:newCode.value};
    const controls = [...form.querySelectorAll('input,button.inline')];
    for (const el of controls) el.disabled = true;
    try {
      if (!await submitOnce('email/change',data)) return;
    } catch (error) {
      if (error === superseded) return;
      for (const el of controls) el.disabled = !!el.dataset.cooldown;
      throw error;
    }
    announceSession();
    cooldown.clear();
    dialog.close();
    try {
      await refresh(true);
      if (state.me?.userId === me.userId) message('登录邮箱已更换，其他会话已退出');
    } catch (error) {
      if (error === superseded || error.status === 401) throw error;
      showLogin();
      readyError('登录邮箱已更换。请恢复网络后重新加载，核对当前账号。');
    }
  });
  const qq = state.config.qqOnly && !state.config.testMailbox;
  const mail = field(form,qq ? '新 QQ 邮箱' : '新邮箱地址','change-address',
    state.config.testMailbox ? '例如 next@qianlimu.test' : (qq ? '请输入新的 QQ 邮箱' : '新邮箱地址或 QQ 号'),'email',254);
  const makeCode = old => {
    const title = old ? '原邮箱验证码' : '新邮箱验证码';
    const code = field(form,old ? title + ' · ' + me.email : title,
      old ? 'change-old' : 'change-new','6 位验证码','text',6);
    Object.assign(code, {inputMode:'numeric',pattern:'[0-9]{6}',autocomplete:'off'});
    const send = button('获取验证码','inline');
    send.id = old ? 'send-old' : 'send-new';
    send.setAttribute('aria-label','获取' + title);
    code.parentElement.append(send);
    wireCode(send,mail,code,old ? 'change_old' : 'change_new');
    return code;
  };
  const oldCode = makeCode(true);
  const newCode = makeCode(false);
  mail.addEventListener('input',() => dialogNote(''));
  form.append(actions);
  mail.focus();
}
function emailPrompt(purpose) {
  const close = purpose === 'close';
  const me = state.me;
  openModal(close ? '永久注销账号' : '绑定邮箱');
  const notice = close ? '注销后将永久删除账号、全部登录身份、设备关联和活动记录。此操作无法恢复。'
    : '验证新邮箱后，你就可以使用它登录当前微信账号。';
  root.append(tag('p',notice));
  const {form,actions} = actionForm(close ? '确认注销' : '完成绑定', async () => {
    if (close) {
      if (!await submitOnce('account/close',{code:code?.value, confirmation:confirmation.value})) return;
      announceSession();
      state.loginForDevice = false;
      showLogin();
      message('账号已注销');
    } else {
      await change('email/bind',{email:email.value.trim(),code:code.value},'邮箱绑定成功');
    }
  },close);
  let email,code,confirmation;
  if (!close) {
    const qq = state.config.qqOnly && !state.config.testMailbox;
    email = field(form,qq ? 'QQ 邮箱' : '邮箱地址','bind-mail',state.config.testMailbox ? '例如 demo@qianlimu.test' : (qq ? '请输入 QQ 邮箱' : '邮箱地址或 QQ 号'),'email',254);
  }
  if (!close || me.email) {
    code = field(form,close ? '验证码将发送至 '+me.email : '验证码','verify-code','6 位验证码','text',6);
    Object.assign(code, {inputMode:'numeric',pattern:'[0-9]{6}',autocomplete:'one-time-code'});
    const send = button('获取验证码','inline');
    code.parentElement.append(send);
    wireCode(send,email,code,purpose);
  }
  if (close) confirmation = field(form,'请完整输入“注销账号”','confirm-delete','注销账号','text',4);
  form.append(actions);
  form.querySelector('input').focus();
}
function deviceInput(input) {
  const group = '[A-HJ-NP-Za-hj-np-z2-9]{4}';
  input.pattern = group + '-?' + group;
  input.autocapitalize = 'characters';
  input.spellcheck = false;
  const invalid = '请核对 8 位登录码，其中不包含数字 0、1 或字母 I、O。';
  input.addEventListener('input', () => {
    const original = input.value;
    if (/^[A-Za-z0-9]{0,4}-?[A-Za-z0-9]{0,4}$/.test(original)) {
      const value = original.toUpperCase().replace('-','');
      const cursor = input.selectionStart;
      const formatted = value.replace(/^(.{4})(.+)$/,'$1-$2');
      if (original !== formatted) {
        input.value = formatted;
        const next = cursor > 4 ? cursor + formatted.length - original.length : cursor;
        input.setSelectionRange(next,next);
      }
    }
    input.setCustomValidity(input.validity.patternMismatch ? invalid : '');
  });
  input.addEventListener('paste', event => {
    if (!event.clipboardData) return;
    event.preventDefault();
    const value = event.clipboardData.getData('text/plain').trim();
    // 只接受一条完整设备码。不从链接、长串或其他附加文字中截取授权对象。
    if (!new RegExp('^' + group + '(?:\\s*[-‐‑–－]\\s*|\\s*)' + group + '$').test(value)) {
      input.value = '';
      input.setCustomValidity(invalid);
      input.reportValidity();
      return;
    }
    input.value = value.slice(0,4) + '-' + value.slice(-4);
    input.dispatchEvent(new Event('input',{bubbles:true}));
  });
}
function checkDeviceResult(detail) {
  pairing = false;
  showSection('devices');
  openModal('请核对登录结果');
  const current = modalNumber;
  root.append(tag('p','确认后没有收到完整的回复，客户端可能已经登录。请恢复网络后查看设备列表。'));
  const row = record(deviceGlyph(detail.platform),detail.label,devices[detail.platform]);
  row.querySelector('.record-title').dir = 'auto';
  root.append(row,tag('p','如非本人操作，请撤销等待领取的授权，或移除已登录的设备。','dialog-tip'));
  const actions = tag('div',undefined,'actions');
  const check = button('查看登录设备','primary',() => busy(check,async () => {
    // 请求可能已在服务端成功。恢复时只重读资料，避免再次提交同一设备码。
    clearDeviceFilter();
    await refresh();
    if (dialog.open && modalNumber === current) dialog.close();
  }));
  check.id = 'pair-check-result';
  actions.append(check);
  root.append(actions);
  check.focus();
}
function confirmDevice(input, detail, start) {
  openModal('确认这台设备');
  const current = modalNumber;
  const visible = () => dialog.open && modalNumber === current;
  const remaining = tag('p','','pair-remaining');
  remaining.id = 'pair-remaining';
  remaining.setAttribute('role','timer');
  // 客户端提供的名称只占独立文字区域。账号、平台与设备码使用各自的可信字段。
  const panel = tag('div',undefined,'pair-summary');
  const device = record(deviceGlyph(detail.platform),detail.label,devices[detail.platform]);
  device.querySelector('.record-title').dir = 'auto';
  const codeBox = tag('div',undefined,'pair-check');
  codeBox.id = 'pair-check';
  const code = tag('bdi',input.code);
  code.dir = 'ltr';
  code.id = 'pair-value';
  codeBox.append(tag('span','核对客户端登录码'),code,remaining);
  panel.append(device,codeBox);
  if (detail.registeredLabel) {
    // 已登记的名称由当前账号维护，与设备本次申请的名称分开呈现。
    const existing = tag('div',undefined,'pair-alias');
    existing.id = 'pair-alias';
    existing.append(tag('span','已登记名称'),tag('bdi',detail.registeredLabel));
    panel.append(existing);
  }
  const account = tag('div',undefined,'pair-account');
  account.id = 'pair-account';
  const identity = tag('div');
  const number = tag('bdi','ID ' + state.me.userId);
  number.dir = 'ltr';
  identity.append(tag('bdi',state.me.nickname),number);
  account.append(tag('span','将登录的账号'),identity);
  const safety = tag('p',detail.registeredLabel ?
    '重新登录会保留已登记的名称，并替换这台设备的旧会话。请核对本人发起的登录码，登录不会授予远程控制权限。' :
    '请确认登录由你本人发起，且登录码完全一致。登录账号不会授予远程控制权限。','pair-tip');
  safety.id = 'pair-tip';
  root.append(panel,account,safety);
  const description = detail.registeredLabel ? 'pair-check pair-alias pair-account pair-tip' : 'pair-check pair-account pair-tip';
  dialog.setAttribute('aria-describedby',description);
  // 以服务端的剩余时间为准，扣除本次请求耗时。最终仍由服务端原子校验是否可领取。
  const left = countdown(detail.expiresAt, detail.serverTime, start, 300000);
  let expired = false;
  const expire = () => {
    if (expired || !visible()) return;
    expired = true;
    clearTimeout(reviewTimer);
    code.remove();
    codeBox.firstElementChild.textContent = '本次确认已结束';
    remaining.textContent = '登录码已过期或已取消，请重新获取。';
    remaining.classList.add('danger');
    remaining.setAttribute('role','alert');
    const retry = button('重新输入','primary',addDevice);
    retry.id = 'pair-retry';
    const submit = review.actions.lastElementChild;
    const focused = submit === document.activeElement;
    submit.replaceWith(retry);
    if (focused) retry.focus();
  };
  const review = actionForm('确认登录',async () => {
    if (expired || !visible()) return;
    if (!(left() > 0)) { expire(); return; }
    clearTimeout(reviewTimer);
    const revision = authRevision;
    const cancel = review.actions.firstElementChild;
    cancel.textContent = '返回';
    remaining.textContent = '正在提交设备确认…';
    remaining.classList.remove('danger');
    try {
      await request('devices/approve',input);
    } catch (e) {
      if (e === superseded || revision !== authRevision) return;
      cancel.textContent = '取消';
      if (e.status === 404) { expire(); return; }
      if (!e.status || e.status >= 500) {
        if (visible()) checkDeviceResult(detail);
        else if (state.me && !dialog.open) message('未收到完整回复，请刷新并核对登录设备。');
        return;
      }
      tick();
      throw e;
    }
    if (visible()) {
      clearDeviceFilter();
      dialog.close();
    }
    if (!dialog.open) message('已确认，请返回千里目客户端');
    await refresh();
  });
  function tick() {
    if (!visible() || expired) return;
    const seconds = Math.ceil(left() / 1000);
    if (!(seconds > 0)) { expire(); return; }
    const pad = n => String(n).padStart(2,'0');
    remaining.textContent = '剩余确认时间  ' + pad(Math.floor(seconds/60)) + ':' + pad(seconds%60);
    remaining.classList.toggle('danger',seconds <= 30);
    reviewTimer = setTimeout(tick, Math.min(1000, Math.max(30, left() % 1000 + 10)));
  }
  review.actions.lastElementChild.setAttribute('aria-describedby',description);
  review.form.append(review.actions);
  review.actions.firstElementChild.focus();
  tick();
}
function addDevice() {
  if (!state.me) return;
  pairing = true;
  showSection('devices');
  if (needsVerification()) return;
  openModal('输入 8 位登录码');
  root.append(tag('p','在自己的千里目客户端选择「设备码登录」，在下方填写 8 位登录码。9 位设备码仅用于远程连接。'));
  const {form,actions} = actionForm('核对设备', async () => {
    const input = {code:code.value.trim().toUpperCase()};
    const challenge = modalNumber;
    const start = clockSample();
    const detail = await request('devices/review',input);
    if (!dialog.open || modalNumber !== challenge || input.code !== code.value.trim().toUpperCase()) return;
    confirmDevice(input,detail,start);
  });
  const code = field(form,'登录码','pair-code','XXXX-XXXX','text',9);
  deviceInput(code);
  form.append(actions);
  code.focus();
}
// 邮箱提交和微信跳转共用同一登录入口，避免网络慢时同时启动两次登录。
async function signIn(source, task) {
  if (signingIn || source.disabled || state.me || !$('agreed').reportValidity()) return;
  signingIn = true;
  // 邮箱登录提交后锁住本次输入，等待登录结果。微信跳转仍允许主动撤回同意。
  const byEmail = source === $('login-go');
  if (byEmail) {
    $('email').readOnly = $('code').readOnly = $('login-password').readOnly = true;
    $('agreed').disabled = $('send-code').disabled = true;
    $('login-label').textContent = '正在登录…';
    $('login-form').setAttribute('aria-busy','true');
  }
  const other = source === $('wx-go') ? $('login-go') : $('wx-go');
  other.disabled = true;
  try {
    await busy(source, task);
  } finally {
    signingIn = false;
    if (byEmail) {
      $('email').readOnly = $('code').readOnly = $('login-password').readOnly = false;
      $('agreed').disabled = false;
      $('login-label').textContent = '登录';
      $('login-form').removeAttribute('aria-busy');
      syncMailButtons();
    }
    other.disabled = !(other === $('wx-go') ? state.config.wechat : state.config.email);
  }
}

async function beginWechat(purpose) {
  const current = modalNumber;
  const valid = () => {
    if (current !== modalNumber) return false;
    if (purpose === 'login') return !dialog.open && !state.me && $('agreed').checked;
    if (purpose === 'bind') return !dialog.open && state.route === 'security' && !!state.me;
    return dialog.open && !!$('verify-wx') && !!state.me &&
      !root.querySelector('button[type=submit][aria-busy], [data-mail-action][aria-busy]');
  };
  if (!valid()) return;
  const data = await request('wechat/start', {purpose,agreement:state.config.agreement}, valid);
  const url = new URL(data.url);
  if (url.origin !== 'https://open.weixin.qq.com' || url.pathname !== '/connect/qrconnect'
      || url.username || url.password) throw new Error('redirect');
  try {
    // 只记录本标签页的入口和返回意图。授权码、微信状态及账号标识均不写入浏览器存储。
    sessionStorage.setItem('qlm-wechat', JSON.stringify({
      purpose, activate:state.loginForDevice || pairing, admin:purpose === 'login' && returnToAdmin, started:Date.now()
    }));
  } catch {
    // 禁止会话存储时仍可登录，返回后可在“登录设备”手动发起确认。
  }
  location.assign(url.href);
}
function takeWechatIntent() {
  try {
    const data = sessionStorage.getItem('qlm-wechat');
    sessionStorage.removeItem('qlm-wechat');
    sessionStorage.removeItem('qlm-activate');
    const intent = JSON.parse(data);
    if (['login','bind','verify'].includes(intent?.purpose) && typeof intent.activate === 'boolean'
      && Number.isSafeInteger(intent.started) && Date.now() >= intent.started
      && Date.now() - intent.started <= 300000) return intent;
  } catch {
    // 存储不可用或内容损坏时仍按服务端登录态展示，不恢复此前的设备操作。
  }
  return null;
}
function wechatFeedback(route, intent) {
  // 返回片段是导航提示，不是登录凭据。成功提示同时核对本页发起的用途和服务器最新资料。
  const me = state.me;
  const purpose = intent?.purpose;
  const login = route === 'wechat-ok' && purpose === 'login' && me?.loginMethod === 'wechat';
  const bound = route === 'wechat-bound' && purpose === 'bind' && me?.wechat;
  const verified = route === 'wechat-verified' && purpose === 'verify' && me?.loginMethod === 'wechat'
    && state.freshLeft() > 0;
  if (login || bound || verified) {
    announceSession();
    if (bound) message('微信绑定成功');
    if (verified) message('身份已验证，可继续操作');
    return;
  }
  if (me) {
    state.loginForDevice = false;
    if (route === 'wechat-bind-cancelled') message('本次微信绑定未完成，可在账号安全中重新绑定');
    else if (route === 'wechat-verify-cancelled') message('本次身份验证未完成，需要时请重新验证');
    else if (route === 'wechat-unavailable') message('微信授权暂时不可用。当前登录已保留，请稍后重试。');
    else if (route === 'wechat-error') message('微信授权未完成，请重新尝试或核对身份绑定');
  } else if (route === 'wechat-unavailable') {
    const alternative = state.config.email ? (state.config.qqOnly ? ' QQ 邮箱' : '邮箱') : '';
    $('wechat-note').textContent = '微信授权暂时不可用，请稍后重试。' +
      (alternative ? '已绑定' + alternative + '的用户也可用邮箱登录。' : '');
  } else if (route === 'wechat-login-cancelled' || route === 'wechat-error') {
    const choices = [];
    if (state.config.wechat) choices.push('重新扫码');
    if (state.config.email) choices.push(state.config.qqOnly ? '使用 QQ 邮箱登录' : '使用邮箱登录');
    $('wechat-note').textContent = '微信授权未完成。' + (choices.length ? '你可以' + choices.join('，或') + '。' : '');
  }
}
function documentPage(key) {
  const c = state.config;
  const wx = c.wechat || state.me?.wechat;
  const binding = c.localQq ? '账号和设备记录保存在本机。验证码通过 QQ 邮箱发送。浏览器会保存一个随机值，与本站的登录 Cookie 配对使用。清除站点数据后需要重新登录。' :
    c.testMailbox ? '本环境的模拟邮件只保存在本机测试信箱，约 5 分钟后清理。' : '使用邮箱登录时，将通过发信服务向你指定的邮箱发送一次性验证码。';
  const contact = c.operator && c.contact ? c.operator + ' · ' + c.contact : '当前为千里目开发预览，未开放线上运营。';
  if (key === 'help') {
    openModal('账号中心使用帮助');
    root.append(tag('h3','连接电脑需要先登录吗？'),tag('p','无需注册。打开千里目客户端，输入对方的 9 位设备码，再验证访问密码。请只连接获准使用的设备。'),
      tag('h3','如何使用同一个账号？'),tag('p',wx ? '先用原来的方式登录，再到「账号安全」绑定其他方式。用尚未绑定的微信或邮箱直接登录，可能会创建独立账号。千里目不会自动合并账号。' :
        (c.localQq ? '请在本机同一 Windows 用户下使用原来的 QQ 邮箱登录。账号不会自动同步到其他电脑。' : '首次验证会自动注册。已有账号请用原邮箱登录。要改用其他邮箱，请先登录并在「账号安全」更换邮箱，以保留原有电脑。')),
      tag('h3','如何添加电脑？'),tag('p','在目标电脑用同一邮箱登录千里目，选择「加入我的电脑」。在手机或另一台电脑打开「我的电脑」，选择在线电脑并验证远控密码。'),
      tag('h3','登录码和设备码有什么区别？'),tag('p','在「登录设备」输入客户端显示的 8 位登录码并核对设备名称，用来确认账号登录。9 位设备码只用于远程连接。'),
      tag('h3','怎样找到一台设备？'),tag('p','登记多台设备后，可以输入名称或平台，再按登录状态筛选。搜索只在本页进行，待领取授权会单独列出。改名或移除前请核对设备和时间。如果资料已变化，请查看最新结果后再操作。'),
      tag('h3','确认后还要做什么？'),tag('p','请保持客户端打开，等待它自动读取资料。领取后两分钟内没有确认，凭据会过期。恢复网络后，可以在上次核对时间旁点「刷新」，查看最新设备状态。'),
      tag('h3','退出登录和移除设备有什么区别？'),tag('p','退出登录保留设备名称和登记记录。移除设备还会释放名额并撤销该设备待领取的授权。这两项操作都不会中断已建立的远控连接。'),
      tag('h3','没有收到验证码？'),tag('p',c.testMailbox ? '演示环境使用 @qianlimu.test 测试地址。请查看预览启动窗口中的测试信箱，未向外部地址投递。' : '请核对邮箱拼写和垃圾邮件目录。验证码 5 分钟有效，仅能使用一次。发送后请等待 60 秒再试。'),
      tag('h3','忘记账号密码怎么办？'),tag('p',c.passwordRecovery ? '在「密码登录」选择「忘记密码」，用已绑定邮箱获取一次专用验证码。请在原窗口填写验证码和新密码，重置后使用新密码登录。远控访问密码不受影响。' : recoveryUnavailable),
      tag('h3','登录方式变更'),tag('p','在「账号安全」中选择「更换邮箱」，分别验证原邮箱和新邮箱，确认后其他会话将退出。'+(wx ? '若无法使用原邮箱，已绑定微信的用户可先用微信复核，解除旧邮箱后再绑定新邮箱。' : '请保持原邮箱可收信。')));
  } else if (key === 'terms') {
    openModal('千里目用户协议');
    root.append(tag('p','版本 '+c.agreement+' · '+contact),
      tag('h3','服务范围'),tag('p','账号中心提供登录、身份绑定、设备登记和会话管理。使用设备码连接不要求创建账号。'),
      tag('h3','账号与权限'),tag('p',(wx ? '请使用本人管理的邮箱和微信账号。' : '请使用本人管理的邮箱。')+'请勿透露验证码、登录码、访问密码或登录凭据。不得使用千里目连接未经许可的设备。'),
      tag('h3','设备管理'),tag('p','登录后可查看同账号电脑。主动加入后会同步名称和状态，远程控制仍需独立验证。移除电脑会停止同步，移除登录设备还会撤销对应账号会话。'),
      tag('h3','退出与注销'),tag('p','你可随时退出其他登录会话。在「账号安全」完成验证后可注销账号，注销后无法恢复。'));
  } else {
    openModal('千里目账号隐私政策');
    root.append(tag('p','版本 '+c.agreement+' · '+contact),
      tag('h3','登录信息'),tag('p','使用邮箱登录会保存已验证的邮箱地址。'+binding+(wx ? '如选择微信授权登录，将向微信开放平台请求授权并保留微信身份标识的摘要，用于识别账号。' : '')),
      tag('h3','个人资料'),tag('p','修改昵称或头像后会同步至本人登录的设备。账号密码只保存带随机盐的验证摘要，可通过已绑定邮箱重置。'),
      tag('h3','设备与访问记录'),tag('p','仅在主动确认登录时，登记设备名称、平台、随机安装标识摘要和访问时间。账号服务不接收屏幕内容、剪贴板、远程控制密码或系统密码。'),
      tag('h3','我的电脑'),tag('p','主动加入后保存电脑名称、关联设备、公钥摘要和最近报告时间，定期核对状态和签名。启用千里目 ID 时，服务核对识别码与设备公钥，匹配后保存当前识别码。只有同账号客户端选择在线电脑时才会获得识别码。退出发布会话即清理连接信息，移除电脑还会清理该关联。'),
      tag('h3','使用期限'),tag('p',(wx ? '邮箱验证码、登录码和微信授权状态' : '邮箱验证码和登录码')+'最多可用 5 分钟。浏览器会话最长 12 小时。设备领取凭据后需在两分钟内确认，确认后的有效期从领取时起算，最长 7 天。登录活动保留 30 天。为限制滥用，来源地址、邮箱等限流键以摘要形式短期保存。过期数据定期清理。'),
      tag('h3','你的选择'),tag('p','你可以下载账号资料、修改昵称、管理设备和登录方式、撤销登录或注销账号。下载文件由你自行保管。注销会删除当前服务中的资料、设备关联和活动记录。若要咨询数据处理情况，请联系运营方。'));
  }
  // 只有随官网发布的账号页包含这些链接。本机预览不向公网跳转。
  const full = document.getElementById('official-' + key);
  if (full) {
    const link = full.cloneNode(true);
    link.removeAttribute('id');
    link.textContent = '查看' + full.textContent + '全文 ↗';
    root.append(link);
  }
  const actions = tag('div',undefined,'actions');
  actions.append(button('知道了','secondary',() => dialog.close()));
  root.append(actions);
}

// 浏览器原生校验失败会拦截提交，此时也应收起已显示的密码。
document.addEventListener('invalid',maskPasswords,true);
document.addEventListener('submit',maskPasswords,true);
$('login-form').addEventListener('submit',event => {
  event.preventDefault();
  if (!state.config?.email) return;
  if ($('send-code').hasAttribute('aria-busy')) {
    message('请等验证码发送完成再登录');
    return;
  }
  signIn($('login-go'),async () => {
    const login = {email:$('email').value.trim(),agreement:state.config.agreement};
    const byPassword = !$('login-password').disabled;
    if (byPassword) login.password = $('login-password').value;
    else login.code = $('code').value;
    if (!await submitOnce(byPassword ? 'password/login' : 'email/login',login)) return;
    announceSession();
    try {
      await refresh();
    } catch (e) {
      if (e === superseded || e.status === 401) throw e;
      $('login-form').reset();
      readyError(byPassword ? '登录已完成，暂时无法加载资料。请恢复网络后重新加载。' :
        '邮箱验证已完成，暂时无法加载资料。请恢复网络后重新加载，避免重复使用验证码。');
      return;
    }
    if (continueToAdmin()) return;
    if (state.loginForDevice) {
      state.loginForDevice = false;
      addDevice();
    }
  });
});
dialog.addEventListener('close', () => {
  // 上一次关闭的事件可能晚于下一次打开，不能提前清理新弹窗或消耗它的焦点恢复。
  if (dialog.open) return;
  const origin = computerDialogOrigin;
  computerDialogOrigin = undefined;
  clearTimeout(reviewTimer);
  modalNumber++;
  clearModal();
  dialogNote('');
  if (pairing) {
    pairing = false;
    if (state.me) showSection('devices');
  }
  scheduleApprovals();
  scheduleComputerRefresh();
  if (origin && state.route === 'computers' && state.me && currentSession(state.me) === origin.session &&
      document.activeElement === document.body) {
    focusComputerAction(origin.action);
  }
});
$('dismiss').onclick = dismissDialog;
dialog.addEventListener('cancel',event => {
  if (!profileDraft) return;
  event.preventDefault();
  dismissDialog();
});
dialog.addEventListener('keydown',event => {
  if (!profileDraft || event.isComposing || event.defaultPrevented) return;
  // 浏览器连续的原生关闭请求可能无法取消。键盘返回在当前页面处理，长按不重复切换。
  if (event.key === 'Escape') {
    event.preventDefault();
    if (!event.repeat) dismissDialog();
    return;
  }
  if (!(event.ctrlKey || event.metaKey) || event.altKey || event.shiftKey ||
      event.key.toLowerCase() !== 's') return;
  event.preventDefault();
  const {form,submit} = profileDraft;
  if (!event.repeat && !form.hidden && !submit.disabled) form.requestSubmit(submit);
});
$('help').onclick = () => documentPage('help');
$('retry').onclick = $('check-availability').onclick = () => location.reload();
$('wx-go').onclick = () => signIn($('wx-go'),() => beginWechat('login'));
$('signout').onclick = () => busy($('signout'),async () => {
  if (!await submitOnce('logout',{})) return;
  announceSession();
  history.replaceState(null, '', location.pathname);
  state.loginForDevice = false;
  state.route = 'overview';
  showLogin();
  message('已退出登录');
});
$('add').onclick = $('empty-add').onclick = $('shortcut-pair').onclick = addDevice;
for (const el of document.querySelectorAll('[data-enroll]')) el.onclick = showEnrollment;
for (const el of document.querySelectorAll('[data-go]')) el.onclick = () => {
  if (el.dataset.go === 'computers') {
    clearComputerSearch(el.dataset.filter);
    filterComputers();
  }
  if (el.dataset.go === 'devices') clearDeviceFilter();
  navigate(el.dataset.go);
};
// 只接管当前管理列表的查找。登录表单、弹窗、输入法和浏览器的页面搜索保持原行为。
const accountSearch = new Map([
  ['computers',$('computer-search')], ['devices',$('device-search')], ['security',$('session-search')]
]);
const findKey = /Mac|iPhone|iPad/.test(navigator.platform) ? '⌘ K' : 'Ctrl K';
for (const input of accountSearch.values()) {
  input.setAttribute('aria-keyshortcuts','Control+K Meta+K');
  const hint = tag('kbd',findKey,'find-key');
  hint.setAttribute('aria-hidden','true');
  input.after(hint);
}
$('session-toggle').setAttribute('aria-keyshortcuts','Control+K Meta+K');
document.addEventListener('keydown',event => {
  if (event.defaultPrevented || !state.me || dialog.open || event.isComposing || event.altKey || event.shiftKey ||
      event.ctrlKey === event.metaKey || event.key.toLowerCase() !== 'k') return;
  const input = accountSearch.get(state.route);
  const active = document.activeElement;
  if (!input || (active !== input && (active?.isContentEditable || active?.matches('input,textarea')))) return;
  const expand = input === $('session-search') && $('session-tools').hidden;
  const action = expand ? $('session-toggle') : input;
  if (!action.getClientRects().length || action.disabled) return;
  event.preventDefault();
  if (event.repeat) return;
  if (expand) action.click();
  input.focus({preventScroll:true});
  input.select();
  const bounds = input.getBoundingClientRect();
  if (bounds.top < 0 || bounds.bottom + 120 > (window.visualViewport?.height || window.innerHeight))
    input.scrollIntoView({block:'center'});
});
for (const [name,clear] of [['computer','clear-computers'],['device','clear-devices']]) {
  $(name + '-search').addEventListener('keydown',event => {
    if (event.key !== 'Escape' || event.isComposing || event.defaultPrevented || dialog.open) return;
    if (!event.target.value && $(name + '-state').value === 'all') return;
    event.preventDefault();
    $(clear).click();
  });
}
$('computer-order').onchange = $('computer-state').onchange = $('computer-search').oninput = filterComputers;
$('clear-computers').onclick = () => {
  clearComputerSearch();
  filterComputers();
  $('computer-search').focus();
};
$('rename').onclick = () => rename(null);
$('edit-avatar').onclick = editAvatar;
$('device-search').oninput = $('device-state').onchange = filterDevices;
$('clear-devices').onclick = () => {
  clearDeviceFilter();
  ($('device-tools').hidden ? $('add') : $('device-search')).focus();
};
$('refresh').onclick = () => busy($('refresh'),eventCategory === 'all' ? refresh : () => readEvents(eventCategory));
function checkProfile() {
  if (!state.me || document.hidden || dialog.open || hideExpiredSession()) return;
  // 手动刷新和恢复联网都由本次读取重新安排轮询，不能让旧定时器插入另一份资料。
  clearTimeout(approvalTimer);
  clearTimeout(computerTimer);
  return busy($('profile-refresh'),refresh);
}
$('profile-refresh').onclick = checkProfile;
// 网络事件只触发资料读取，不能重放验证码、授权或退出等写操作。回环服务仍允许手动核对。
window.addEventListener('offline',() => {
  clearTimeout(approvalTimer);
  clearTimeout(computerTimer);
  if (state.me && !hideExpiredSession()) {
    $('profile-warning').hidden = false;
    renderComputers(state.me);
  }
});
window.addEventListener('online',() => {
  if (!$('profile-warning').hidden) checkProfile();
});
$('session-toggle').onclick = () => {
  const opening = $('session-tools').hidden;
  resetSessionFilter(!opening);
  if (opening) {
    $('session-search').focus({preventScroll:true});
    // 从窄屏下半部展开时，把搜索框和首条结果一起移到固定导航栏上方。
    const panel = $('session-tools').getBoundingClientRect();
    if (panel.top < 0 || panel.bottom + 200 > (window.visualViewport?.height || window.innerHeight))
      $('session-title').scrollIntoView({block:'start'});
  } else focusSessionToggle();
};
$('session-search').oninput = $('session-type').onchange = filterSessions;
$('clear-sessions').onclick = () => {
  resetSessionFilter(false);
  $('session-search').focus();
};
$('session-search').onkeydown = event => {
  if (event.key !== 'Escape' || event.isComposing) return;
  event.preventDefault();
  const collapse = !event.target.value && $('session-type').value === 'all';
  resetSessionFilter(collapse);
  if (collapse) focusSessionToggle();
};
$('revoke-others').onclick = () => {
  if (!$('revoke-others').hidden) revoke('others');
};
$('manage-sessions').onclick = () => {
  if (!state.me || hideExpiredSession()) return;
  resetSessionFilter(true);
  showSection('security');
  const title = $('session-title');
  title.focus({preventScroll:true});
  title.scrollIntoView({block:'center'});
  refresh().catch(errorText);
};
$('more-events').onclick = () => readEvents(eventCategory,true).catch(errorText);
for (const el of eventFilters) el.onclick = () => {
  if (el.dataset.events !== eventCategory) readEvents(el.dataset.events).catch(errorText);
};
$('account-export').onclick = exportProfile;
$('verify-session').onclick = () => verifyIdentity();
$('close-account').onclick = () => { if (!needsVerification()) emailPrompt('close'); };
for (const el of document.querySelectorAll('[data-section]')) el.onclick = () => navigate(el.dataset.section);
for (const el of document.querySelectorAll('[data-doc]')) el.onclick = () => documentPage(el.dataset.doc);
wireCode($('send-code'),$('email'),$('code'),'login');
wireLoginForm();

async function boot() {
  try {
    const route = location.hash.slice(1);
    state.route = routes.includes(route) ? route : 'overview';
    state.config = await request('config');
    $('demo').hidden = !state.config.testMailbox;
    const returning = route.startsWith('wechat-') && location.hash === '#' + route;
    const intent = returning ? takeWechatIntent() : null;
    if (returning) {
      returnToAdmin = intent?.purpose === 'login' && intent.admin === true &&
        location.pathname === '/account/' && !intent.activate;
      if (['wechat-bound','wechat-verified','wechat-bind-cancelled','wechat-verify-cancelled'].includes(route)
        || (['wechat-error','wechat-unavailable'].includes(route) && ['bind','verify'].includes(intent?.purpose))) state.route = 'security';
      state.loginForDevice = !!intent?.activate && (
        (intent.purpose === 'login' && ['wechat-ok','wechat-login-cancelled','wechat-error','wechat-unavailable'].includes(route))
        || (intent.purpose === 'verify' && route === 'wechat-verified')
      );
      history.replaceState(null, '', location.pathname);
    }
    try {
      if (state.config.signedIn) await refresh();
      else showLogin();
    } catch (e) {
      if (e.status !== 401) throw e;
      showLogin();
    }
    if (returning && !state.config.localQq) wechatFeedback(route,intent);
    if ((!returning || (route === 'wechat-ok' && state.me?.loginMethod === 'wechat')) && continueToAdmin()) return;
    if (state.me && state.loginForDevice) {
      state.loginForDevice = false;
      addDevice();
    } else if ((route === 'terms' || route === 'privacy') && !dialog.open) {
      // 从客户端打开独立服务的说明时，沿用网页显示的版本和本机发信配置。
      if (location.hash === '#' + route) history.replaceState(null, '', location.pathname);
      documentPage(route);
    }
  } catch (e) {
    if (e !== superseded) readyError('无法连接账号服务。请确认服务已启动，并通过配置的地址访问。');
  }
}
window.addEventListener('hashchange',() => {
  const activate = location.hash === '#activate';
  if (!state.me) {
    // 在首次加载配置或资料期间也接收跳转。用户返回时同步撤销意图。
    state.loginForDevice = activate;
    if (routes.includes(location.hash.slice(1))) state.route = location.hash.slice(1);
    returnToAdmin = location.pathname === '/account/' && location.hash === '#admin';
    if (state.config) showLoginIntent();
  } else if (activate) {
    if (!pairing) addDevice();
  } else if (pairing && dialog.open) {
    dialog.close();
  } else if (!dialog.open && routes.includes(location.hash.slice(1))) {
    navigate(location.hash.slice(1));
  }
});
window.addEventListener('pagehide',maskPasswords);
window.addEventListener('pageshow',e => { if (e.persisted) location.reload(); });
document.addEventListener('visibilitychange',() => {
  if (!document.hidden) syncMailButtons();
  if (document.hidden) {
    maskPasswords();
    clearTimeout(approvalTimer);
    clearTimeout(computerTimer);
  }
  else if (state.me) {
    watchSession();
    if (state.me) refresh().catch(errorText);
  }
});
boot();
