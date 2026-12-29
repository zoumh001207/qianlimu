'use strict';

(() => {
  // 老客户端在根路径带设备授权片段。切换栏目后也要检查当下的路径，避免误转其他页面上的同名锚点。
  const account = new Set(['#activate', '#overview', '#computers', '#devices', '#security', '#activity',
    '#wechat-bound', '#wechat-verified', '#wechat-bind-cancelled', '#wechat-verify-cancelled',
    '#wechat-ok', '#wechat-login-cancelled', '#wechat-error', '#wechat-unavailable']);
  function follow() {
    if ((location.pathname !== '/' && location.pathname !== '/index.html') || !account.has(location.hash))
      return false;
    location.replace('/account/' + location.hash);
    return true;
  }
  if (follow()) return;
  window.addEventListener('hashchange', follow);

  const header = document.querySelector('.mast');
  // 新首页独立绘制，旧授权链接仍由上面的统一入口处理。
  if (!header) return;
  const menu = document.querySelector('.nav-button');
  const nav = document.querySelector('#navigation');
  const compact = window.matchMedia('(max-width: 860px)');
  function setMenu(open) {
    menu.hidden = !compact.matches;
    menu.setAttribute('aria-expanded', String(open));
    menu.setAttribute('aria-label', open ? '关闭导航' : '打开导航');
    nav.hidden = compact.matches && !open;
  }
  const close = () => setMenu(false);
  close();
  compact.addEventListener('change', close);
  menu.addEventListener('click', () => setMenu(nav.hidden));
  nav.addEventListener('click', close);
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && compact.matches && !nav.hidden) {
      close();
      menu.focus();
    }
  });
  for (const event of ['click', 'focusin']) {
    document.addEventListener(event, e => {
      if (compact.matches && !nav.hidden && !header.contains(e.target)) close();
    });
  }
  window.addEventListener('pageshow', close);

  const notice = document.querySelector('.notice');
  let noticeTimer;
  function tell(message) {
    clearTimeout(noticeTimer);
    notice.textContent = message;
    noticeTimer = setTimeout(() => { notice.textContent = ''; }, 3200);
  }

  // 明确分享的系统链接优先于当前平台，设备识别不触发下载，也不替用户猜测芯片架构。
  function detectedSystem() {
    const ua = navigator.userAgent;
    if (/iPad|iPhone|iPod/i.test(ua) || (/Macintosh/i.test(ua) && navigator.maxTouchPoints > 1)) return 'iOS';
    if (/HarmonyOS|OpenHarmony/i.test(ua)) return 'HarmonyOS';
    if (/Android/i.test(ua)) return 'android';
    if (/Windows/i.test(ua)) return 'windows';
    if (/Macintosh|Mac OS X/i.test(ua)) return 'macos';
    if (/Linux/i.test(ua)) return 'linux';
    return '';
  }

  // 构建器从已核验的发布清单写入当前包。地址不匹配时隐藏入口，不给出过期结论。
  const releaseFiles = {"https://qlm.zoumh.com/dl/qianlimu-win-x64-portable-v1.7.16-20261229.zip":{"label":"Windows 便携版 v1.7.16","bytes":35654865,"sha256":"270af4891f632d1d8c164ed012398f77840389873dc820bdbf9485d067ea56d2"},"https://qlm.zoumh.com/dl/qianlimu-win-x64-v1.7.16-20261229.exe":{"label":"Windows 安装版 v1.7.16","bytes":25970478,"sha256":"3e7ff9cdf67b3439d4e58d2b6c0bc334bb16855410ce1d2f981df51546bd0e4e"},"https://qlm.zoumh.com/dl/qianlimu-macos-arm64-v1.7.16-20261229.pkg":{"label":"macOS Apple 芯片版 v1.7.16","bytes":31249697,"sha256":"8f9188f21385ddfaa6778f159a9de9d0a7eabcf45c130ad41d72301851bc1469"},"https://qlm.zoumh.com/dl/qianlimu-macos-x64-v1.7.16-20261229.pkg":{"label":"macOS Intel 版 v1.7.16","bytes":34302128,"sha256":"8468ab67e6f292f26d95a8e2679434172afacb6ddcd31c6878ce2359b3d13009"},"https://qlm.zoumh.com/dl/qianlimu-linux-amd64-v1.7.16-20261229.deb":{"label":"Linux x86_64 版 v1.7.16","bytes":27896428,"sha256":"fa4b3d1d51971956d2f3a1974f0e1bb0767414b33d6d8925e0da23e6a6a1f5dc"},"https://qlm.zoumh.com/dl/qianlimu-linux-arm64-v1.7.16-20261229.deb":{"label":"Linux ARM64 版 v1.7.16","bytes":25845736,"sha256":"a72e3c687c944b56a1ff3f2c5a83f62e708ebd0e663baf730d65c543da324482"},"https://qlm.zoumh.com/dl/qianlimu-android-arm64-v1.7.16-20261229.apk":{"label":"Android ARM64 版 v1.7.16","bytes":28402077,"sha256":"cba9f69743255264ea84aff2ae4f67fd24185f5cab954cd7aa81d3e244304247"}};
  let selectPackagePanel = () => {};
  window.addEventListener('pagehide', () => selectPackagePanel());

  function bindPackageCheck(host) {
    const box = host.querySelector('.package-check');
    if (!box || !window.crypto?.subtle || !window.File?.prototype.arrayBuffer) return;
    const result = box.querySelector('[role="status"]');
    let panel, packages, revision = 0;
    function report(state, text) {
      result.dataset.state = state;
      result.textContent = text;
    }
    selectPackagePanel = active => {
      if (panel === active) return;
      panel = active;
      revision++;
      report('', '');
      const links = panel ? [...panel.querySelectorAll('a[download]')] : [];
      packages = links.map(link => releaseFiles[link.href]);
      box.hidden = !packages.length || packages.some(item => !item);
    };

    box.querySelector('button').addEventListener('click', () => {
      if (box.hidden || !panel) return;
      report('', '');
      const current = ++revision;
      const valid = () => current === revision && box.isConnected;
      // 仅在明确点击后选择文件。选择器不进入页面缓存，核对结束后不保留文件名或内容。
      const input = document.createElement('input');
      input.type = 'file';
      input.addEventListener('change', async () => {
        const file = input.files?.[0];
        input.value = '';
        if (!file || !valid()) return;
        // Web Crypto 一次读入整个文件，先排除错误版本或过大的文件。
        const candidates = packages.filter(item => item.bytes === file.size);
        if (!candidates.length) {
          report('warning', '文件大小不符。请核对系统和版本，确认下载已完成。');
          return;
        }
        report('busy', '正在核对文件…');
        try {
          const buffer = await file.arrayBuffer();
          if (!valid()) return;
          const bytes = new Uint8Array(await window.crypto.subtle.digest('SHA-256', buffer));
          if (!valid()) return;
          const digest = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
          const match = candidates.find(item => item.sha256 === digest);
          if (match) report('ok', '内容与 ' + match.label + ' 一致。安装时仍请留意系统的签名提示。');
          else report('warning', '文件内容不符。请勿运行这个文件，确认版本后重新下载。');
        } catch {
          if (valid()) report('warning', '暂时无法读取文件。请确认下载完成，再重新选择。');
        }
      }, {once: true});
      input.click();
    });
  }

  function syncDownload() {
    const host = document.querySelector('[data-downloads]');
    if (!host) return;
    const system = detectedSystem();
    const panels = [...host.querySelectorAll('.release-options section')];
    const valid = name => panels.some(item => item.id === name);
    const shared = location.hash.slice(1);
    const previewOnly = system === 'iOS' || system === 'HarmonyOS';
    const fallback = valid(system) || previewOnly ? system : 'windows';
    const active = valid(shared) ? shared : (shared && host.dataset.active) || fallback;
    host.dataset.active = active;
    for (const panel of panels) panel.hidden = panel.id !== active;
    selectPackagePanel(panels.find(panel => !panel.hidden));
    for (const link of host.querySelectorAll('.platform-jump a')) {
      if (link.hash === '#' + active) link.setAttribute('aria-current', 'true');
      else link.removeAttribute('aria-current');
    }
    host.querySelector('.scan-android').hidden = active !== 'android';
    const unsupported = host.querySelector('.other-platform');
    unsupported.hidden = !previewOnly || active !== system;
    if (!unsupported.hidden) unsupported.querySelector('span').textContent = system;
  }
  window.addEventListener('hashchange', syncDownload);
  window.addEventListener('pageshow', syncDownload);

  function bindDownloads(host) {
    bindPackageCheck(host);
    const links = [...host.querySelectorAll('.platform-jump a')];
    for (const [index, link] of links.entries()) {
      link.addEventListener('click', event => {
        if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
        try {
          if (location.hash !== link.hash) window.history.pushState(null, '', link.hash);
        } catch { return; }
        event.preventDefault();
        syncDownload();
      });
      link.addEventListener('keydown', event => {
        if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
        const next = {ArrowRight: index + 1, ArrowLeft: index - 1, Home: 0, End: links.length - 1}[event.key];
        if (typeof next !== 'number') return;
        event.preventDefault();
        const target = links[(next + links.length) % links.length];
        target.focus();
        target.click();
      });
    }
    syncDownload();
  }

  // 正文节点会复用，表单模板和演示只在第一次展示时绑定事件。
  // 使用教程保留完整的可链接正文。索引只从当前文章产生，查询词不写入地址、存储或请求。
  let resetGuide;
  function openGuideTopic() {
    if (!location.hash) return;
    const target = document.getElementById(location.hash.slice(1));
    if (target?.matches?.('summary[id]')) target.parentElement.open = true;
  }
  function bindGuide(box) {
    // 无脚本时只保留目录和完整正文，不出现无法操作的输入框。
    const field = document.createElement('div');
    field.className = 'guide-input';
    const input = document.createElement('input');
    input.type = 'search';
    input.autocomplete = 'off';
    input.spellcheck = false;
    input.maxLength = 96;
    input.enterKeyHint = 'search';
    input.placeholder = '查找教程，如密码、传文件';
    input.setAttribute('aria-label', '搜索教程');
    input.setAttribute('aria-keyshortcuts', '/');
    input.setAttribute('aria-controls', 'guide-results');
    const clear = document.createElement('button');
    clear.type = 'button';
    clear.textContent = '清空';
    clear.setAttribute('aria-label', '清空搜索');
    const key = document.createElement('kbd');
    key.setAttribute('aria-hidden', 'true');
    key.textContent = '/';
    const results = document.createElement('div');
    results.id = 'guide-results';
    const status = document.createElement('div');
    status.setAttribute('role', 'status');
    field.append(input, key, clear);
    box.append(field, status, results);

    const topics = {
      'install': '下载客户端 安装 环境 系统要求',
      'install-windows': '安装 解压 便携版 windows win x64 下载',
      'install-android': '安装 安卓 手机 app apk arm64 更新 升级 下载',
      'install-mac': '安装 苹果 Mac Intel Apple 芯片 下载',
      'install-linux': '安装 Linux 下载',
      'connect': '远程控制 设备号 识别码 连接码 远控码 访问密码 设备码连接 第一次连接',
      'recent': '收藏 添加设备 连接记录 查找电脑 最近连接 搜索设备',
      'walkthrough': '怎么连接 教程 演示图 连接步骤',
      'remote': '安卓 手机连电脑 手机控制电脑 移动端 快速连接 平板',
      'mobile-consent': '安卓 Android 隐私政策 隐私授权 拒绝联网 没同意 启用设备码 重新联网 撤回授权',
      'keyboard': '键盘输入 快捷键 快捷键管理 自定义组合键 组词 符号功能 Win键',
      'account': '账号服务地址 登录服务 登录注册 帐号 账号密码登录 密码登录 邮箱登录 邮箱注册 绑定设备 我的电脑',
      'profile': '改密码 修改密码 忘记密码 找回密码 密码重置 换头像 修改头像 改昵称 修改昵称 设备名 个人中心 修改邮箱 更换邮箱 退出登录',
      'find-sessions': '网页登录设备 会话查找 登录记录 退出其他设备 查找电脑 Ctrl+K Command+K',
      'codes': '验证码 登录码 设备码 数字 区别 六位 八位 九位 授权码',
      'transfer': '传文件 收文件 发文件 发送文件 保存文件 收到的文件 文件在哪 文件保存位置 接收目录 安卓传输 下载文件',
      'transfer-review': '需关注 传输失败 传输中断 取消传输 传输取消 保存失败 未保存 待保存 保存结果未确认 同名文件 停止发送',
      'settings': '高级选项 首选项 服务器地址 自启动 代理设置 远程声音 画质 帧率 剪贴板',
      'permission': '结束连接 断开远控 退出会话 关闭远控 安全',
      'offline': '连不上 连接不上 连接失败 无法连接 设备离线 找不到设备 连不通',
      'reconnect': '卡顿 延迟 断线 掉线 画面不动 卡死 经常断线',
      'email-code': '收不到验证码 验证码收不到 邮箱收不到 收不到邮件 验证码没收到 QQ邮箱',
      'login-code': '登录码错误 登录码失效 授权错误 登录码过期',
      'remove-data': '清空记录 删除账号 注销账户 删除数据 客服 举报投诉',
    };
    const normalize = text => text.normalize('NFKC').toLowerCase();
    const fold = text => normalize(text).replace(/[\s、,。?！!「」·-]+/g, '');
    const entries = [];
    for (const section of box.closest('article').querySelectorAll('section')) {
      const heading = section.querySelector('h2');
      if (!heading) continue;
      function add(target, body = '') {
        const title = target.textContent.trim();
        const group = target === heading ? '' : heading.textContent.trim();
        const item = {target, title, group, name: fold(title), hints: fold(topics[target.id] || ''),
          parent: fold(group), labels: [], body};
        entries.push(item);
        return item;
      }
      let current = add(heading);
      for (const part of section.children) {
        if (part === heading) continue;
        if (part.matches('h3[id]')) {
          current = add(part);
        } else if (part.querySelector('h3[id]')) {
          const group = add(part.querySelector('h3[id]'), fold(part.textContent));
          group.labels = [...part.querySelectorAll('dt')].map(term => fold(term.textContent));
        } else if (part.matches('details') && part.querySelector('summary[id]')) {
          const summary = part.querySelector('summary');
          add(summary, fold(part.textContent));
        } else {
          current.body += '\n' + fold(part.textContent);
        }
      }
    }

    function score(entry, words) {
      let value = 0;
      for (const word of words) {
        if (entry.name === word) value += 14;
        else if (entry.name.includes(word)) value += 8;
        else if (entry.labels.some(label => label.includes(word))) value += 7;
        else if (entry.hints.includes(word)) value += 5;
        else if (entry.body.includes(word)) value += 2;
        else if (!entry.parent.includes(word)) return 0;
      }
      if (entry.labels.includes(words.join(''))) value += 12;
      else if (words.length > 1 && entry.body.includes(words.join(''))) value += 4;
      return value;
    }

    function update() {
      // 6 位和 60 秒、12 位是不同概念，数字与量词作为同一项匹配。
      const words = normalize(input.value).replace(/(\d)\s+(?=位)/g, '$1').split(/[\s、,]+/).map(fold).filter(Boolean);
      clear.hidden = !input.value;
      key.hidden = !clear.hidden;
      results.replaceChildren();
      results.hidden = true;
      status.textContent = '';
      if (!words.length) return;
      const matches = entries.map(entry => ({entry, value: score(entry, words)}))
        .filter(hit => hit.value > 0).sort((a, b) => b.value - a.value);
      status.textContent = matches.length ? '找到 ' + matches.length + ' 条教程' : '没有找到相关步骤，试试“密码”或“文件”。';
      for (const {entry} of matches) {
        const link = document.createElement('a');
        link.href = '#' + entry.target.id;
        const title = document.createElement('span');
        title.textContent = entry.title;
        link.append(title);
        if (entry.group) {
          const category = document.createElement('small');
          category.textContent = entry.group;
          link.append(category);
        }
        link.addEventListener('click', event => {
          if (event.button !== 0 || event.metaKey || event.ctrlKey || event.altKey || event.shiftKey) return;
          event.preventDefault();
          // 先撤下搜索结果再定位。重复选择同一锚点时，浏览器不会再次触发 hashchange。
          resetGuide();
          if (entry.target.matches('summary')) entry.target.parentElement.open = true;
          if (location.hash !== link.hash) location.hash = link.hash;
          entry.target.focus({preventScroll: true});
          entry.target.scrollIntoView({block: 'start', behavior: 'instant'});
        });
        results.append(link);
      }
      results.hidden = !matches.length;
      results.scrollTop = 0;
    }

    resetGuide = () => {
      input.value = '';
      update();
    };
    input.addEventListener('input', update);
    clear.addEventListener('click', () => {
      resetGuide();
      input.focus();
    });
    box.addEventListener('keydown', event => {
      if (event.defaultPrevented || event.isComposing || event.keyCode === 229 ||
          event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
      if (event.key === 'Escape' && input.value) {
        event.preventDefault();
        resetGuide();
        input.focus();
      } else if (event.key === 'Enter' && event.target === input && !results.hidden) {
        event.preventDefault();
        results.firstElementChild.click();
      } else if (['ArrowDown', 'ArrowUp'].includes(event.key) && !results.hidden) {
        const down = event.key === 'ArrowDown';
        const link = event.target.closest('a');
        if (!link && event.target !== input) return;
        event.preventDefault();
        if (link) (down ? link.nextElementSibling || input : link.previousElementSibling || input).focus();
        else (down ? results.firstElementChild : results.lastElementChild).focus();
      }
    });
    document.addEventListener('keydown', event => {
      if (!box.isConnected || event.key !== '/' || event.defaultPrevented || event.repeat || event.isComposing ||
          event.ctrlKey || event.metaKey || event.altKey || event.shiftKey || event.target.isContentEditable ||
          event.target.closest?.('input, textarea, select, dialog')) return;
      event.preventDefault();
      input.focus();
      input.select();
    });
    window.addEventListener('hashchange', openGuideTopic);
    box.hidden = false;
    update();
    openGuideTopic();
  }

  function activate(root) {
    const guide = root.querySelector('.guide-search');
    if (guide) bindGuide(guide);
    const host = root.querySelector('[data-downloads]');
    if (host) bindDownloads(host);
    const toggle = root.querySelector('.contents-toggle');
    if (toggle) {
      const contents = root.querySelector('.contents');
      toggle.hidden = false;
      const expand = open => toggle.setAttribute('aria-expanded', String(open));
      toggle.addEventListener('click', () => expand(toggle.getAttribute('aria-expanded') !== 'true'));
      contents.addEventListener('click', event => {
        if (event.target.closest('a')) expand(false);
      });
      contents.addEventListener('keydown', event => {
        if (event.key === 'Escape' && compact.matches) {
          expand(false);
          toggle.focus();
        }
      });
    }
    // 仅复制当前按钮对应的公开数据。权限不足时选中原文，便于手动复制。
    for (const action of root.querySelectorAll('[data-template], [data-address]')) {
      action.hidden = false;
      action.addEventListener('click', async () => {
        const draft = action.closest('.draft');
        const target = draft ? draft.querySelector('.letter') : action.parentElement.querySelector('a');
        const text = draft ? target.textContent : action.dataset.address;
        try {
          await navigator.clipboard.writeText(text);
          tell(draft ? '邮件模板已复制，请在邮箱中核对后发送' : '客服邮箱已复制');
        } catch {
          if (draft) draft.querySelector('details').open = true;
          const selection = window.getSelection();
          if (selection) selection.selectAllChildren(target);
          target.scrollIntoView({block: 'nearest'});
          tell('浏览器未允许复制，请手动复制选中的文字');
        }
      });
    }

    // 演示只切换截图上的标记。禁用脚本时，原有的三段说明和原图链接仍可使用。
    const tour = root.querySelector('[data-tour]');
    if (tour) {
      const titles = [...tour.querySelectorAll('.steps strong')];
      const advance = tour.querySelector('[data-advance]');
      const status = tour.querySelector('.demo-status');
      let current = 0;
      const controls = titles.map((title, index) => {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = title.textContent;
        button.setAttribute('aria-describedby', 'detail-' + (index + 1));
        title.nextElementSibling.id = 'detail-' + (index + 1);
        title.replaceWith(button);
        button.addEventListener('click', () => showStep(index));
        return button;
      });
      function showStep(index) {
        current = index;
        tour.dataset.step = String(index + 1);
        controls.forEach((button, i) => button.setAttribute('aria-pressed', String(i === index)));
        status.textContent = (index + 1) + ' / ' + controls.length + '　' + controls[index].textContent;
        advance.querySelector('span').textContent = index === controls.length - 1 ? '重新演示' : '下一步';
      }
      advance.addEventListener('click', () => showStep((current + 1) % controls.length));
      advance.hidden = false;
      showStep(0);
    }
  }

  // 滚动和展开事件只绑定一次，切换后只跟踪当前页面的目录。
  let links = [];
  let titles = [];
  let active = -1;
  let queued = false;
  let alignContents = false;
  function refreshContents() {
    links = [...document.querySelectorAll('.contents a')];
    titles = links.map(link => document.getElementById(link.hash.slice(1)));
    active = links.findIndex(link => link.hasAttribute('aria-current'));
    realignContents();
  }
  function markSection() {
    queued = false;
    if (!links.length) return;
    let index = 0;
    titles.forEach((title, i) => {
      if (title.getBoundingClientRect().top <= 128) index = i;
    });
    const scrollRange = document.documentElement.scrollHeight - window.innerHeight;
    if (scrollRange > 2 && scrollRange - window.scrollY <= 2) index = titles.length - 1;
    if (index === active && !alignContents) return;
    alignContents = false;
    if (index !== active) {
      if (active >= 0) links[active].removeAttribute('aria-current');
      links[index].setAttribute('aria-current', 'location');
      active = index;
    }
    // 只滚动低高度桌面的目录。用户在用键盘选择章节时，保留其当前位置。
    const item = links[index];
    const menu = item.parentElement;
    if (compact.matches || !menu || menu.scrollHeight <= menu.clientHeight || menu.contains(document.activeElement)) return;
    const bounds = menu.getBoundingClientRect();
    const section = item.getBoundingClientRect();
    if (section.top < bounds.top) menu.scrollTop -= Math.ceil(bounds.top - section.top);
    else if (section.bottom > bounds.bottom) menu.scrollTop += Math.ceil(section.bottom - bounds.bottom);
  }
  function realignContents() {
    alignContents = true;
    queueMark();
  }
  function queueMark() {
    if (!links.length || queued) return;
    queued = true;
    window.requestAnimationFrame(markSection);
  }
  window.addEventListener('scroll', queueMark, {passive: true});
  window.addEventListener('resize', realignContents);
  window.addEventListener('pageshow', realignContents);
  document.addEventListener('toggle', queueMark, true);
  activate(document);
  refreshContents();

  // 页面初次加载即有完整正文和普通链接。浏览器不支持模板或历史记录时沿用原生导航。
  const templates = document.querySelectorAll('template[data-path]');
  if (!templates.length || !window.history?.pushState || !templates[0].content) return;
  const canonical = document.querySelector('link[rel="canonical"]');
  const description = document.querySelector('meta[name="description"]');
  const original = new URL(canonical.href);
  let current = {
    path: original.pathname, section: document.body.className, title: document.title,
    description: description.content, main: document.getElementById('main'), ready: true,
  };
  const pages = new Map([[current.path, current]]);
  for (const template of templates) {
    const main = template.content.firstElementChild;
    if (main?.tagName !== 'MAIN') return;
    pages.set(template.dataset.path, {...template.dataset, main, ready: false});
  }

  // 始终只有一份正文挂在页面上，避免跨栏目同名锚点冲突。保留原始节点和展开状态。
  function show(page) {
    close();
    if (current === page) {
      syncDownload();
      if (resetGuide) openGuideTopic();
      return;
    }
    if (resetGuide) resetGuide();
    clearTimeout(noticeTimer);
    notice.textContent = '';
    selectPackagePanel();
    current.main.replaceWith(page.main);
    current = page;
    document.body.className = page.section;
    document.title = page.title;
    description.content = page.description;
    canonical.href = original.origin + page.path;
    for (const item of nav.querySelectorAll('a')) {
      if (item.pathname === page.path) item.setAttribute('aria-current', 'page');
      else item.removeAttribute('aria-current');
    }
    if (!page.ready) {
      activate(page.main);
      page.ready = true;
    }
    syncDownload();
    if (resetGuide) openGuideTopic();
    refreshContents();
  }

  document.addEventListener('click', event => {
    // 保留新标签页、下载、外链、邮箱、账号中心和当前页锚点的原生行为。
    if (event.defaultPrevented || event.button !== 0 || event.altKey || event.ctrlKey ||
        event.metaKey || event.shiftKey) return;
    const link = event.target.closest?.('a[href]');
    if (!link || link.hasAttribute('download') || link.target || link.origin !== location.origin ||
        link.search || link.getAttribute('href').startsWith('#')) return;
    const page = pages.get(link.pathname);
    if (!page || (link.pathname === '/' && account.has(link.hash))) return;
    if (link.href !== location.href) {
      // 部分浏览器会拒绝频繁写入历史记录，这时交还给原链接完成跳转。
      try {
        window.history.pushState(null, '', link.pathname + link.hash);
      } catch {
        return;
      }
    }
    event.preventDefault();
    show(page);
    const target = link.hash && document.getElementById(link.hash.slice(1));
    const focus = target && target.matches?.('h2[tabindex="-1"]') ? target : page.main;
    focus.focus({preventScroll: true});
    if (target) target.scrollIntoView({behavior: 'instant', block: 'start'});
    else window.scrollTo({top: 0, left: 0, behavior: 'instant'});
    queueMark();
  });
  window.addEventListener('popstate', () => {
    // 先同步正文，浏览器再恢复该条历史记录的阅读位置。
    const page = pages.get(location.pathname.replace(/\/index\.html$/, '/'));
    if (page) show(page);
  });
})();
