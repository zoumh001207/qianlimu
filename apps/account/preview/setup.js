'use strict';
// 只处理站点名称和本页核对进度。没有密钥输入框，不读取或写入浏览器持久存储。
const $ = id => document.getElementById(id);
const details = {
  both:'先用一种方式注册，再在“登录与安全”绑定另一种方式。两次独立注册会产生不同账号。',
  qq:'使用 @qq.com 地址接收六位验证码。发件方使用你配置的 SMTP 服务，用户无需提供邮箱密码。',
  wechat:'通过微信网站应用扫码注册或登录。此选择关闭邮箱投递，已有用户应先核对其他可用的登录方式。',
};
const groups = [
  ['基础环境', 'all', [
    ['独立的正式环境', '准备专用数据库、摘要密钥和恢复密钥，确认备份可在隔离环境中恢复。不要沿用测试信箱的数据或密钥。'],
    ['HTTPS 站点与证书', '验证证书和域名归属。反向代理保留 Host 和 Origin，禁止记录回调参数、请求正文、Cookie 与令牌。'],
    ['运营主体与用户联系渠道', '核对 QLM_OPERATOR、QLM_CONTACT、协议和隐私说明，明确账号注销和备份保留期限。'],
  ]],
  ['QQ 邮箱验证码', 'qq', [
    ['发信服务与发件地址', '核对 QLM_SMTP_HOST、QLM_SMTP_PORT 和 QLM_SMTP_FROM。本项目对 465 使用直接 TLS，其他端口要求 STARTTLS。'],
    ['独立的发信凭据', '由运营方在服务端设置 QLM_SMTP_USER 和 QLM_SMTP_PASSWORD。不要把凭据写入客户端、聊天记录或代码仓库。'],
    ['真实收件验收', '只用获准的测试邮箱，检查发件人、正文、到达时间和垃圾邮件目录。核对首次注册、再次登录、过期、重复使用和重发间隔。'],
  ]],
  ['微信扫码登录', 'wechat', [
    ['可用的网站应用', '核对网站登录能力和回调域名。将同一个应用的 AppID 与 AppSecret 分别配置为 QLM_WECHAT_ID 和 QLM_WECHAT_SECRET，密钥只留在服务端。'],
    ['扫码与回调验收', '请求范围为 snsapi_login。用获准的测试账号核对扫码同意、取消、额度或网络异常、重复回调和过期后重新发起。'],
  ]],
  ['两种方式共用账号', 'both', [
    ['先绑定，再切换登录方式', '邮箱注册后绑定微信，退出再扫码。再以另一测试账号验证微信注册和邮箱绑定。分别确认账号 ID、昵称和设备列表未改变。'],
    ['保留可用的登录方式', '确认已绑定身份不能被其他账号抢占，解除绑定前需要复核，最后一种可用的登录方式不能直接删除。'],
  ]],
  ['上线前验收', 'all', [
    ['核对配置和账号权限', '运行对应的只读检查，核对登录页入口和公开资料。用临时设备验证授权、超时、移除和单独退出。账号登录不授予远程控制权限。'],
    ['注销和回退演练', '确认注销后的会话不可用，检查备份恢复与应用回退流程。正式启用前另行完成审批和真实服务验收。'],
  ]],
];

function element(name, text) {
  const el = document.createElement(name);
  if (text !== undefined) el.textContent = text;
  return el;
}
for (const [title, flag, tasks] of groups) {
  const group = element('section');
  group.dataset.channel = flag;
  group.append(element('h3',title));
  for (const [name, description] of tasks) {
    const label = element('label');
    const mark = element('input');
    mark.type = 'checkbox';
    mark.autocomplete = 'off';
    const item = element('span');
    item.append(element('b',name), element('span',description));
    label.append(mark,item);
    group.append(label);
  }
  $('groups').append(group);
}

function resetChecks() {
  for (const mark of $('groups').querySelectorAll('input')) mark.checked = false;
  progress();
}
function progress() {
  const marks = [...$('groups').querySelectorAll(':scope > section:not([hidden]) input')];
  const done = marks.filter(el => el.checked).length;
  $('meter').max = marks.length;
  $('meter').value = done;
  $('count').textContent = done + ' / ' + marks.length;
  $('clear').disabled = !$('groups').querySelector(':checked');
  $('progress-note').textContent = done === marks.length
    ? '本页已全部勾选。实际服务状态以正式环境验收为准。'
    : '仅记录本页手动勾选的项目。刷新或关闭即清空。';
}

function siteInfo(text) {
  const value = text.trim();
  if (!value) return {};
  // 先按原文检查主机名，禁止 URL 解析器把带账号、路径或数字 IP 的输入静默改写为另一个站点。
  const match = /^(?:https:\/\/)?([a-z0-9.-]+)(?::([1-9][0-9]{0,4}))?\/?$/i.exec(value);
  const fail = {error:'请填写完整公开域名。不要附加路径、账号、查询参数或片段。'};
  if (!match || match[1].length > 253 || Number(match[2] || 443) > 65535) return fail;
  const domain = match[1].toLowerCase();
  const labels = domain.split('.');
  if (labels.length < 2 || !/^[a-z]{2,63}$/.test(labels.at(-1)) ||
      labels.some(label => !/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label)) ||
      /(?:^|\.)(?:localhost|local|internal|home|lan|invalid|test|example|arpa|onion)$/.test(domain)) return fail;
  const authority = domain + (match[2] && match[2] !== '443' ? ':' + match[2] : '');
  try {
    if (new URL('https://' + authority).host !== authority) return fail;
  } catch { return fail; }
  return {domain, authority, origin:'https://' + authority, example:/(?:^|\.)example\.(?:org|com|net)$/.test(domain)};
}

function row(key, value) {
  const item = element('div');
  const data = element('dd', value);
  data.dir = 'auto';
  item.append(element('dt',key),data);
  $('settings').append(item);
}

function render() {
  const mode = document.querySelector('input[name=mode]:checked').value;
  const wx = mode !== 'qq';
  const site = siteInfo($('site').value);
  $('site').setAttribute('aria-invalid', String(!!site.error));
  $('site-error').textContent = site.error || (site.example ? '这是演示域名。正式接入时请换为自行管理的站点。' : '');
  $('site-error').hidden = !site.example && !site.error;
  $('summary').textContent = details[mode];
  for (const group of $('groups').children) {
    const flag = group.dataset.channel;
    group.hidden = flag !== 'all' && flag !== mode && mode !== 'both';
  }
  $('settings').replaceChildren();
  row('QLM_ORIGIN', site.origin || '待填写');
  row('QLM_AUTHORITY', site.authority || '待填写');
  row('QLM_DELIVERY', mode === 'wechat' ? 'disabled' : 'smtp');
  if (mode !== 'wechat') row('QLM_QQ_ONLY','true');
  $('callback').hidden = !wx;
  if (wx && site.origin) $('redirect').replaceChildren(site.origin, element('wbr'), '/api/v1/wechat/callback');
  else $('redirect').textContent = '填写域名后生成';
  $('domain-note').textContent = '授权回调域名　' + (wx && site.domain || '待填写');
  $('command').textContent = 'python3 -B check_config.py --expect ' + mode;
  $('select').disabled = !site.origin || !wx;
  $('select').textContent = '选中回调地址';
  progress();
}
$('select').onclick = () => {
  if ($('select').disabled) return;
  const range = document.createRange();
  range.selectNodeContents($('redirect'));
  const selected = window.getSelection();
  if (!selected) return;
  selected.removeAllRanges();
  selected.addRange(range);
  $('select').textContent = '已选中，可复制';
};
$('clear').onclick = resetChecks;
$('print').onclick = () => window.print();
$('groups').addEventListener('change', progress);
for (const mode of document.querySelectorAll('input[name=mode]')) mode.addEventListener('change', render);
$('site').addEventListener('input', () => { resetChecks(); render(); });
$('example').onclick = () => {
  $('site').value = 'account.example.com';
  resetChecks();
  render();
};
function clearPage() {
  $('site').value = '';
  document.querySelector('input[value=both]').checked = true;
  resetChecks();
  render();
}
window.addEventListener('pagehide', clearPage);
window.addEventListener('pageshow', clearPage);
clearPage();
