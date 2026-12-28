'use strict';
// 截图全部来自本次本机测试。仅切换静态图片，不访问账号服务或系统剪贴板。
const gallery = {
  web: [
    ['login', '本机测试信箱'],
    ['login-simulated', 'QQ 邮箱与微信登录 · 模拟授权环境'],
    ['login-wechat-only', '仅开通微信 · 模拟授权环境'],
    ['login-wechat-return', '手机浏览器 · 扫码中断后改用 QQ 邮箱'],
    ['login-disabled', '暂停账号登录 · 局域网直连仍可使用'],
    ['login-390', '手机浏览器 · 测试邮箱', 'security-phone', '手机浏览器 · 登录与安全'],
  ],
  desktop: [
    ['portal-empty', 'Windows · 首次使用局域网直连'],
    ['portal-home', 'Windows · 查看最近连接的设备'],
    ['portal-intro', '旧版账号中心 · 服务地址'],
    ['portal-checked', '旧版服务检查 · 测试信箱'],
    ['portal-qq', '旧版服务检查 · QQ 邮箱和微信均可用的示例'],
    ['portal-disabled', '旧版服务检查 · 暂未开通登录'],
    ['portal-named', '申请登录 · 填写本次设备名称'],
    ['portal-wait', '设备码 · 等待浏览器确认'],
    ['portal-confirming', '确认登录 · 首次读取资料时短暂断网'],
    ['portal-ready', '已登录 · 账号资料和登录到期时间'],
  ],
  android: [
    ['android-home', 'Android 15 · 首次使用 IP 直连'],
    ['android-intro', '旧版 Android 15 · 账号服务配置', 'android-checked', '临时 HTTPS 站点 · QQ 邮箱登录'],
    ['android-pending', 'Android 15 · 设备码等待浏览器确认'],
    ['android-signed', 'Android 15 · 登录成功与移除设备', 'android-revoked', '会话已撤销'],
  ],
  admin: [
    ['devices', '管理已授权的登录设备'],
    ['device-filter-phone', '手机浏览器 · 按名称、平台和登录状态筛选'],
    ['device-signout-phone', '手机浏览器 · 退出单台设备并保留登记名称'],
    ['pair', '核对设备码和将要登录的账号'],
    ['pair-again', '重新登录 · 对照本次申请和已登记的名称'],
    ['pair-again-phone', '手机浏览器 · 核对已登记设备'],
    ['pair-390', '手机浏览器 · 核对设备码', 'pending-compact', '手机浏览器 · 撤销待领取的授权'],
    ['pending', '逐项撤销待领取的授权'],
    ['receipt-compact', '手机浏览器 · 核对客户端确认期限'],
    ['security', '登录方式和会话管理'],
    ['change-email', '更换邮箱 · 核对原邮箱和新邮箱'],
    ['change-email-phone', '手机浏览器 · 更换登录邮箱'],
    ['reauth-both', '邮箱或微信身份复核 · 模拟授权环境'],
    ['activity', '近 30 天的账号活动'],
    ['activity-login-phone', '手机浏览器 · 筛选登录与验证记录'],
  ],
};
// 左侧按原始比例展示画面，右侧目录用简短标题指明每一步的状态。
const tours = {
  web: {
    title:'网页注册与登录',
    hint:'本机预览使用测试邮箱。选择下方画面，可查看 QQ 邮箱与微信的模拟登录流程。',
    steps:['测试邮箱登录','QQ 邮箱与微信登录','仅微信登录','扫码中断后切换邮箱','暂停账号登录','手机浏览器登录'],
  },
  desktop: {
    title:'Windows 客户端',
    hint:'这里展示旧版操作截图。新版登录可选密码、验证码或设备码，地址配置已移出登录窗口。',
    steps:['局域网直连','最近连接','旧版地址配置','旧版测试信箱','查看可用登录方式','登录暂未开放','填写设备名称','核对设备码','等待网络恢复','查看账号资料'],
  },
  android: {
    title:'Android 客户端',
    hint:'这里展示旧版操作截图。新版可在「我的」登录，管理头像、昵称、设备名和账号密码。',
    steps:['IP 直连','旧版账号设置','在浏览器确认','管理手机登录'],
  },
  admin: {
    title:'设备与登录安全',
    hint:'查看已登录设备、核对新设备申请，或按时间查找账号活动。远程控制仍要单独验证。',
    steps:['我的设备','筛选已登记设备','退出单台设备','核对设备码','确认重新登录','手机核对已登记设备','手机确认与撤销授权','待领取的授权','客户端确认期限','登录方式与会话','更换绑定邮箱','手机更换邮箱','再次验证身份','最近的账号活动','筛选登录记录'],
  },
};
const get = id => document.getElementById(id);
// 预先标注单张竖屏场景，图片还在解码时也能一次完成布局。
const portraits = new Set([
  'login-wechat-return','android-home','android-pending','device-filter-phone','device-signout-phone',
  'pair-again-phone','receipt-compact','change-email-phone','activity-login-phone',
]);
let active = 'web', slide = 0;
function show(index) {
  const list = gallery[active];
  slide = (index + list.length) % list.length;
  const [file, title, side, description] = list[slide];
  get('gallery').setAttribute('aria-labelledby', active);
  get('shot').src = get('large').href = 'images/' + file + '.png';
  get('shot').alt = title;
  get('second').hidden = !side;
  get('gallery').classList.toggle('dual', !!side);
  get('gallery').classList.toggle('portrait', !side && portraits.has(file));
  if (side) {
    get('side').src = get('second').href = 'images/' + side + '.png';
    get('side').alt = description;
  }
  const tour = tours[active];
  get('tour-title').textContent = tour.title;
  get('tour-hint').textContent = tour.hint;
  get('counter').textContent = (slide + 1) + ' / ' + list.length;
  get('caption').textContent = title + (description ? '，' + description : '');
  get('large').setAttribute('aria-label', '查看原图，' + title);
  if (side) get('second').setAttribute('aria-label', '查看原图，' + description);

  const dots = get('dots');
  if (dots.dataset.tour !== active) {
    dots.dataset.tour = active;
    dots.replaceChildren();
    list.forEach((entry, i) => {
      const dot = document.createElement('button');
      dot.type = 'button';
      dot.textContent = tour.steps[i] || entry[1];
      dot.setAttribute('aria-label', dot.textContent + '，' + (i + 1) + ' / ' + list.length);
      dot.addEventListener('click', () => show(i));
      dot.addEventListener('keydown', event => {
        const jump = {ArrowDown:1, ArrowUp:-1, ArrowRight:1, ArrowLeft:-1, Home:-i, End:list.length-1-i}[event.key];
        if (jump === undefined) return;
        event.preventDefault();
        show(i + jump);
        dots.children[slide].focus({preventScroll:true});
        keepFocusVisible();
      });
      dots.append(dot);
    });
  }
  [...dots.children].forEach((item, i) => {
    item.setAttribute('aria-current', String(i === slide));
    item.tabIndex = i === slide ? 0 : -1;
  });
  revealSelection();
}
// 换图和旋转屏幕时只滚动目录，保留页面上方的阅读位置。
function revealSelection() {
  const dots = get('dots');
  const current = dots.children[slide];
  const left = current.offsetLeft;
  if (left < dots.scrollLeft) dots.scrollLeft = left;
  if (left + current.offsetWidth > dots.scrollLeft + dots.clientWidth) {
    dots.scrollLeft = left + current.offsetWidth - dots.clientWidth;
  }
  const top = current.offsetTop;
  if (top < dots.scrollTop) dots.scrollTop = top;
  if (top + current.offsetHeight > dots.scrollTop + dots.clientHeight) {
    dots.scrollTop = top + current.offsetHeight - dots.clientHeight;
  }
}
const tabs = [...document.querySelectorAll('[role=tab]')];
function select(tab) {
  active = tab.id;
  for (const t of tabs) {
    t.setAttribute('aria-selected', String(t === tab));
    t.tabIndex = t === tab ? 0 : -1;
  }
  show(0);
}
tabs.forEach((tab, i) => {
  tab.addEventListener('click', () => select(tab));
  tab.addEventListener('keydown', event => {
    const jump = {ArrowRight:1, ArrowDown:1, ArrowLeft:-1, ArrowUp:-1, Home:-i, End:tabs.length-1-i}[event.key];
    if (jump === undefined) return;
    event.preventDefault();
    const target = tabs[(i + jump + tabs.length) % tabs.length];
    select(target);
    target.focus();
  });
});
get('prev').onclick = () => show(slide - 1);
get('next').onclick = () => show(slide + 1);
show(0);
function keepFocusVisible() {
  const choice = get('dots').children[slide];
  if (choice === document.activeElement) {
    choice.scrollIntoView({block:'nearest', inline:'nearest', behavior:'instant'});
  }
}
window.addEventListener('resize', () => {
  revealSelection();
  keepFocusVisible();
});

// 查看大图时单独展开并列的两张截图。关闭后保留原有分组、焦点和页面滚动位置。
const viewer = get('viewer');
const stage = get('viewer-stage');
let pictures = [], picture = 0;
function setActualSize(enabled) {
  stage.classList.toggle('actual', enabled);
  get('viewer-zoom').setAttribute('aria-pressed', String(enabled));
  get('zoom-label').textContent = enabled ? '适应窗口' : '实际大小';
  stage.scrollTo({left:0,top:0,behavior:'instant'});
}
function showPicture(index) {
  picture = (index + pictures.length) % pictures.length;
  const [file, title] = pictures[picture];
  get('viewer-image').src = get('viewer-original').href = 'images/' + file + '.png';
  get('viewer-image').alt = title;
  get('viewer-title').textContent = title;
  get('viewer-count').textContent = (picture + 1) + ' / ' + pictures.length;
  setActualSize(false);
}
for (const link of [get('large'),get('second')]) {
  link.addEventListener('click', event => {
    if (typeof viewer.showModal !== 'function' || event.ctrlKey || event.metaKey ||
        event.shiftKey || event.altKey || event.button !== 0) return;
    event.preventDefault();
    pictures = gallery[active].flatMap(([file, title, side, description]) =>
      side ? [[file, title], [side, description]] : [[file, title]]);
    const target = gallery[active][slide][link === get('large') ? 0 : 2];
    showPicture(pictures.findIndex(entry => entry[0] === target));
    viewer.showModal();
  });
}
get('close-viewer').onclick = () => viewer.close();
get('viewer-prev').onclick = () => showPicture(picture - 1);
get('viewer-next').onclick = () => showPicture(picture + 1);
get('viewer-zoom').onclick = () => setActualSize(!stage.classList.contains('actual'));
get('viewer-image').onclick = () => get('viewer-zoom').click();
viewer.addEventListener('keydown', event => {
  // 按原尺寸查看时，方向键优先让用户平移长图。
  if (event.ctrlKey || event.metaKey || event.altKey || event.shiftKey ||
      (stage.classList.contains('actual') && stage === document.activeElement)) return;
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault();
    showPicture(picture + (event.key === 'ArrowLeft' ? -1 : 1));
  }
});
viewer.addEventListener('click', event => {
  if (event.target !== viewer) return;
  const bounds = viewer.getBoundingClientRect();
  if (event.clientX < bounds.left || event.clientX > bounds.right ||
      event.clientY < bounds.top || event.clientY > bounds.bottom) viewer.close();
});

const nav = get('nav-toggle');
function toggleMenu(open) {
  nav.setAttribute('aria-expanded', String(open));
  nav.setAttribute('aria-label', open ? '关闭导航' : '打开导航');
}
nav.onclick = () => toggleMenu(nav.getAttribute('aria-expanded') !== 'true');
document.addEventListener('click', event => {
  if (!nav.contains(event.target)) toggleMenu(false);
});
document.addEventListener('focusin', event => {
  if (!event.target.closest('header')) toggleMenu(false);
});
document.addEventListener('keydown', event => {
  if (event.key === 'Escape' && nav.getAttribute('aria-expanded') === 'true') {
    toggleMenu(false);
    nav.focus();
  }
});
window.matchMedia('(max-width: 820px)').addEventListener('change', () => toggleMenu(false));
document.querySelectorAll('.downloads a[download]').forEach(link => {
  const bytes = Number(link.dataset.bytes);
  if (Number.isSafeInteger(bytes) && bytes > 0) {
    link.querySelector('.size').textContent = link.getAttribute('href').split('.').pop().toUpperCase() +
      '  ·  ' + (bytes / 1048576).toFixed(1) + ' MiB';
  }
});

function enablePackageChecks() {
  const selectFiles = get('select-files');
  const input = get('check-files');
  const reset = get('clear-check');
  const summary = get('check-summary');
  const list = get('check-results');
  const items = new Map([...document.querySelectorAll('.downloads a[download]')].map(link => [
    link.getAttribute('href'), {
      title:link.querySelector('b').textContent,
      bytes:Number(link.dataset.bytes), sha:link.dataset.sha256
    }
  ]));
  if (!globalThis.crypto?.subtle || !File.prototype.arrayBuffer || items.size !== 3 ||
      [...items.values()].some(item => !Number.isSafeInteger(item.bytes) || item.bytes < 1 ||
        item.bytes > 256 * 1024 * 1024 || !/^[0-9a-f]{64}$/.test(item.sha))) {
    summary.textContent = '当前浏览器无法自动核对，请使用上方的 SHA-256 清单手动核对。';
    selectFiles.hidden = true;
    return;
  }
  let revision = 0;
  function clear() {
    revision++;
    input.value = '';
    list.replaceChildren();
    summary.textContent = '尚未选择安装包';
    selectFiles.disabled = false;
    reset.hidden = true;
  }
  function show(title,state,details) {
    const row = document.createElement('li');
    row.dataset.state = state;
    const name = document.createElement('b');
    name.textContent = title;
    const output = document.createElement('span');
    output.textContent = details;
    row.append(name,output);
    list.append(row);
  }
  selectFiles.addEventListener('click',() => input.click());
  reset.addEventListener('click',() => {
    clear();
    selectFiles.focus();
  });
  // 只读取用户选中的同名、同大小文件。依次计算摘要，不上传文件，也不在本地保存路径。
  input.addEventListener('change',async () => {
    const files = Array.from(input.files);
    if (!files.length) return;
    clear();
    const current = revision;
    reset.hidden = false;
    if (files.length > items.size || new Set(files.map(file => file.name)).size !== files.length ||
        files.some(file => !items.has(file.name))) {
      summary.textContent = '文件名与本版清单不符或重复，未读取文件。请选择上方列出的原名 ZIP 或 APK。';
      return;
    }
    selectFiles.disabled = true;
    let passed = 0;
    for (const [index,file] of files.entries()) {
      const item = items.get(file.name);
      summary.textContent = '正在核对 ' + (index + 1) + ' / ' + files.length + ' · ' + item.title;
      if (file.size !== item.bytes) {
        show(item.title,'error','文件大小不符，请重新获取');
        continue;
      }
      try {
        const data = await file.arrayBuffer();
        if (current !== revision) return;
        const bytes = new Uint8Array(await crypto.subtle.digest('SHA-256',data));
        if (current !== revision) return;
        const actual = Array.from(bytes,b => b.toString(16).padStart(2,'0')).join('');
        if (actual === item.sha) {
          passed++;
          show(item.title,'ok','SHA-256 一致');
        } else {
          show(item.title,'error','摘要不符，请勿运行');
        }
      } catch {
        if (current !== revision) return;
        show(item.title,'error','无法读取，请重新选择本机文件');
      }
    }
    selectFiles.disabled = false;
    summary.textContent = '本次选择 ' + files.length + ' 个文件，' + passed + ' 个与清单一致' +
      (passed === files.length ? '。' : '。请勿运行未通过核对的文件。');
  });
  // 返回缓存页面时不继续显示上次选择的结果。
  window.addEventListener('pagehide',clear);
  clear();
}
enablePackageChecks();
