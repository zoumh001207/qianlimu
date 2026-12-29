// 用内存中的页面元素替身测试路由和复制，不打开浏览器、系统剪贴板或邮件应用。
import {readFileSync} from 'node:fs';
import {createHash, webcrypto} from 'node:crypto';
import vm from 'node:vm';
import test from 'node:test';
import assert from 'node:assert/strict';

const siteSource = readFileSync(new URL('site.js', import.meta.url), 'utf8');
const script = new vm.Script(siteSource);

function element(fields = {}) {
  const handlers = {};
  return {
    ...fields, handlers,
    addEventListener(name, action) {
      const previous = handlers[name];
      handlers[name] = previous ? event => { previous(event); return action(event); } : action;
    },
    setAttribute(name, value) { this[name] = value; },
    removeAttribute(name) { delete this[name]; },
  };
}

function page(pathname, hash, denied = false, tour = null, setup, program = script) {
  const navigations = [];
  const copied = [];
  const selected = [];
  const menu = element();
  const nav = element();
  const notice = {};
  const letter = {textContent: '公开模板', scrollIntoView() {}};
  const details = {open: false};
  const draft = {querySelector: selector => selector === '.letter' ? letter : details};
  const action = element({hidden: true, closest: () => draft});
  const actions = {'.mast': element(), '.nav-button': menu, '#navigation': nav, '.notice': notice, '[data-tour]': tour};
  const location = new URL(pathname + '?unused=1' + hash, 'https://preview.invalid');
  location.replace = url => navigations.push(url);
  const document = element({
    createElement: tag => element({tag}),
    querySelector: selector => actions[selector],
    querySelectorAll: selector => selector.includes('data-template') ? [action] : [],
  });
  const media = element({matches: true});
  const window = element({
    matchMedia: () => media,
    getSelection: () => ({selectAllChildren: target => selected.push(target.textContent)}),
  });
  const navigator = {clipboard: {writeText: async text => {
    if (denied) throw new Error('模拟浏览器拒绝写入');
    copied.push(text);
  }}};
  setup?.({actions, location, document, window, nav});
  program.runInNewContext({URL, location, document, window, navigator, clearTimeout() {}, setTimeout() {}});
  return {location, window, document, menu, media, nav, action, details, notice, navigations, copied, selected};
}

test('设备确认与管理片段只跳转至同站账号页，不携带查询参数', () => {
  for (const path of ['/', '/index.html']) {
    for (const hash of ['#activate', '#devices', '#activity', '#security']) {
      assert.deepEqual(page(path, hash).navigations, ['/account/' + hash]);
    }
  }
  const initial = page('/', '');
  initial.location.hash = '#activate';
  initial.window.handlers.hashchange();
  assert.deepEqual(initial.navigations, ['/account/#activate']);
});

test('其他页面、未知片段和附加参数不会触发跳转', () => {
  for (const fragment of ['#main', '#top', '#activate?code=1', '#devices/extra', '#%61ctivate', '#https://example.invalid']) {
    assert.deepEqual(page('/', fragment).navigations, []);
  }
  assert.deepEqual(page('/support/', '#devices').navigations, []);
});

test('连接演示支持按步骤直达、下一步和重新演示，且不导航或读写剪贴板', () => {
  const labels = ['查看本机设备码', '输入对方设备码', '发起连接并验证'];
  const titles = labels.map(textContent => ({
    textContent, nextElementSibling: {}, replaceWith(control) { this.control = control; },
  }));
  const nextLabel = {};
  const next = element({hidden: true, querySelector: () => nextLabel});
  const status = {};
  const tour = {
    dataset: {},
    querySelector: selector => selector === '[data-advance]' ? next : status,
    querySelectorAll: selector => selector === '.steps strong' ? titles : [],
  };
  const state = page('/', '#demo', false, tour);
  function expectStep(index) {
    assert.equal(tour.dataset.step, String(index + 1));
    assert.equal(status.textContent, (index + 1) + ' / 3　' + labels[index]);
    assert.equal(nextLabel.textContent, index === 2 ? '重新演示' : '下一步');
    for (const [i, title] of titles.entries()) {
      assert.equal(title.control.tag, 'button');
      assert.equal(title.control.type, 'button');
      assert.equal(title.control['aria-pressed'], String(index === i));
      assert.equal(title.control['aria-describedby'], title.nextElementSibling.id);
    }
  }
  assert.equal(next.hidden, false);
  expectStep(0);
  next.handlers.click();
  expectStep(1);
  titles[2].control.handlers.click();
  expectStep(2);
  next.handlers.click();
  expectStep(0);
  assert.deepEqual(state.navigations, []);
  assert.deepEqual(state.copied, []);
});

test('移动菜单在切换布局后重置，宽屏恢复导航', () => {
  const {nav, menu, media} = page('/guide/', '');
  assert.equal(nav.hidden, true);
  menu.handlers.click();
  assert.equal(menu['aria-expanded'], 'true');
  assert.equal(nav.hidden, false);
  nav.handlers.click();
  assert.equal(nav.hidden, true);
  media.matches = false;
  media.handlers.change();
  assert.equal(menu.hidden, true);
  assert.equal(nav.hidden, false);
});

test('只有点击才复制，成功时不跳转或自动发信', async () => {
  const state = page('/download/', '');
  assert.deepEqual(state.copied, []);
  await state.action.handlers.click();
  assert.deepEqual(state.copied, ['公开模板']);
  assert.deepEqual(state.navigations, []);
  assert.match(state.notice.textContent, /已复制/);
});

test('复制权限不足时展开并选中模板，便于手工复制', async () => {
  const state = page('/support/', '#report', true);
  await state.action.handlers.click();
  assert.equal(state.details.open, true);
  assert.deepEqual(state.selected, ['公开模板']);
  assert.deepEqual(state.copied, []);
  assert.match(state.notice.textContent, /手动复制/);
});

// 只提供导航需要的节点和历史记录，未提供网络、外部窗口或存储接口。
function menuPage() {
  const stack = [], scrolled = [], focused = [], bound = [];
  const items = ['/', '/download/', '/guide/'].map(pathname => element({pathname}));
  const canonical = {href: 'https://example.invalid/'};
  const description = {content: '首页介绍'};
  function main(name) {
    return {
      tagName: 'MAIN', name,
      replaceWith(node) { assert.equal(visible, this); visible = node; },
      focus(options) { assert.ok(options.preventScroll); focused.push(name); },
      querySelector() { return null; },
      querySelectorAll() { bound.push(name); return []; },
    };
  }
  const home = main('home');
  let visible = home;
  const templates = ['download', 'guide'].map(section => ({
    dataset: {path: '/' + section + '/', title: section, section, description: section + '介绍'},
    content: {firstElementChild: main(section)},
  }));
  const state = page('/', '', false, null, ({actions, location, document, window, nav}) => {
    actions['link[rel="canonical"]'] = canonical;
    actions['meta[name="description"]'] = description;
    actions['.mast'].contains = () => true;
    nav.querySelectorAll = () => items;
    document.body = {className: 'home'};
    document.title = '首页';
    document.querySelectorAll = selector => selector === 'template[data-path]' ? templates : [];
    document.getElementById = id => {
      if (id === 'main') return visible;
      if (['connect', 'lan'].includes(id) && visible.name === 'guide') return {scrollIntoView: () => scrolled.push(id)};
    };
    window.scrollTo = options => scrolled.push(options.top);
    window.history = {pushState(data, title, href) {
      stack.push(href);
      location.href = new URL(href, location).href;
    }};
  });
  function click(href, event = {}, attrs = {}) {
    const link = Object.assign(new URL(href, state.location), {
      getAttribute: () => href, hasAttribute: key => Object.hasOwn(attrs, key), target: attrs.target,
    });
    let intercepted = false;
    state.document.handlers.click({
      target: {closest: () => link}, button: 0, preventDefault() { intercepted = true; }, ...event,
    });
    return intercepted;
  }
  function pop(path) {
    state.location.href = new URL(path, state.location).href;
    state.window.handlers.popstate();
  }
  return {...state, click, pop, canonical, description, items, stack, scrolled, focused, bound};
}

test('旧版收藏的局域网教程链接仍能滚动到新版连接步骤', () => {
  const s = menuPage();
  assert.ok(s.click('/guide/#lan'));
  assert.equal(s.scrolled.at(-1), 'lan');
  assert.equal(s.document.title, 'guide');
});

test('菜单同页切换同步正文、标题、网址、焦点和栏目高亮，重复点击不堆积历史', () => {
  const s = menuPage();
  s.menu.handlers.click();
  assert.ok(s.click('/download/'));
  assert.ok(s.nav.hidden);
  assert.equal(s.document.title, 'download');
  assert.equal(s.document.body.className, 'download');
  assert.equal(s.description.content, 'download介绍');
  assert.equal(s.canonical.href, 'https://example.invalid/download/');
  assert.equal(s.location.href, 'https://preview.invalid/download/');
  assert.ok(s.click('/download/'));
  assert.ok(s.click('/guide/#connect'));
  assert.deepEqual(s.items.map(item => item['aria-current']), [undefined, undefined, 'page']);
  assert.deepEqual(s.focused, ['download', 'download', 'guide']);
  assert.deepEqual(s.scrolled, [0, 0, 'connect']);
  assert.deepEqual(s.stack, ['/download/', '/guide/#connect']);
  assert.deepEqual(s.navigations, []);
});

test('前进、后退复用原节点且交给浏览器还原位置，返回首页仍能识别设备片段', () => {
  const s = menuPage();
  s.click('/download/');
  s.click('/guide/');
  s.location.hash = '#devices';
  s.window.handlers.hashchange();
  assert.deepEqual(s.navigations, []);
  for (const path of ['/download/', '/guide/', '/download/', '/index.html']) s.pop(path);
  assert.equal(s.document.title, '首页');
  assert.equal(s.description.content, '首页介绍');
  assert.equal(s.canonical.href, 'https://example.invalid/');
  assert.deepEqual(s.items.map(item => item['aria-current']), ['page', undefined, undefined]);
  assert.deepEqual(s.stack, ['/download/', '/guide/']);
  assert.deepEqual(s.scrolled, [0, 0]);
  assert.deepEqual(s.bound, ['download', 'guide']);
  s.location.hash = '#devices';
  s.window.handlers.hashchange();
  assert.deepEqual(s.navigations, ['/account/#devices']);
});

test('保留账号、外链、邮件、文件、页内目录、组合键和浏览器历史写入失败时的原生跳转', () => {
  const s = menuPage();
  for (const href of ['/account/', '/account/#security', '/#activate', '#demo', '/desktop.png',
    '/guide/?topic=test', '/unknown/', 'mailto:service@example.invalid', 'https://example.invalid/guide/']) {
    assert.equal(s.click(href), false, href);
  }
  for (const key of ['altKey', 'ctrlKey', 'metaKey', 'shiftKey', 'defaultPrevented']) {
    assert.equal(s.click('/guide/', {[key]: true}), false, key);
  }
  assert.equal(s.click('/guide/', {button: 1}), false);
  assert.equal(s.click('/guide/', {}, {download: ''}), false);
  assert.equal(s.click('/guide/', {}, {target: '_blank'}), false);
  s.window.history.pushState = () => { throw new Error('浏览器禁止修改历史记录'); };
  assert.equal(s.click('/guide/'), false);
  assert.equal(s.document.title, '首页');
  assert.deepEqual(s.stack, []);
  assert.deepEqual(s.focused, []);
  assert.deepEqual(s.bound, []);
});

// 使用两份同样大小的样本，核对结果必须由内容决定，不能只看文件名或大小。
function downloads({supported = true, stale = false} = {}) {
  const records = {};
  for (const name of ['portable', 'installer', 'android']) {
    records[name] = {label: name, bytes: 4, sha256: createHash('sha256').update(name.slice(0, 4)).digest('hex')};
  }
  const program = new vm.Script(siteSource.replace('const releaseFiles = {};', 'const releaseFiles = ' + JSON.stringify(records) + ';'));
  const button = element(), result = element({dataset: {}});
  const box = element({hidden: true, isConnected: true, querySelector: name => name === 'button' ? button : result});
  const panel = (id, ...items) => element({id, querySelectorAll: () => items.map(href => ({href}))});
  const systems = [panel('windows', 'portable', stale ? 'older' : 'installer'), panel('android', 'android')];
  const host = element({
    dataset: {},
    querySelector: name => name === '.package-check' ? box : element(),
    querySelectorAll: name => name === '.release-options section' ? systems : [],
  });
  const inputs = [];
  const view = page('/download/', '#windows', false, null, ({actions, window, document}) => {
    actions['[data-downloads]'] = host;
    if (supported) window.crypto = webcrypto;
    window.File = class { arrayBuffer() {} };
    document.createElement = tag => element({tag, click() { inputs.push(this); }});
  }, program);
  async function choose(file) {
    button.handlers.click();
    const input = inputs.at(-1);
    assert.equal(input.type, 'file');
    input.files = [file];
    await input.handlers.change();
    assert.equal(input.value, '');
  }
  return {...view, box, inputs, result, choose};
}

test('核对入口只在浏览器支持且版本完全匹配时出现，不主动读取文件', () => {
  for (const options of [{supported: false}, {stale: true}, {}]) {
    const state = downloads(options);
    assert.equal(state.box.hidden, options.stale === true || options.supported === false);
    assert.equal(state.inputs.length, 0);
    assert.equal(state.navigations.length, 0);
  }
});

test('本地核对区分同大小不同内容的包，跳过无关大文件，失败可重选', async () => {
  const {result, choose} = downloads();
  let reads = 0;
  await choose({size: 2 ** 34, arrayBuffer() { ++reads; }});
  assert.equal(reads, 0);
  assert.match(result.textContent, /大小不符/);
  await choose({size: 4, async arrayBuffer() { throw new Error('文件被移动'); }});
  assert.match(result.textContent, /无法读取/);
  await choose({size: 4, name: 'portable', arrayBuffer: async () => Buffer.from('test')});
  assert.match(result.textContent, /内容不符/);
  await choose({size: 4, name: 'portable', arrayBuffer: async () => Buffer.from('inst')});
  assert.equal(result.dataset.state, 'ok');
  assert.match(result.textContent, /installer/);
  assert.doesNotMatch(result.textContent, /portable/);
});

test('切换系统、重选或离开页面后，上一份文件的迟到结果失效', async () => {
  const {window, location, result, choose} = downloads();
  let release;
  const slow = () => choose({size: 4, arrayBuffer: () => new Promise(done => { release = done; })});
  let pending = slow();
  assert.equal(result.dataset.state, 'busy');
  location.hash = '#android';
  window.handlers.hashchange();
  release(Buffer.from('port'));
  await pending;
  assert.equal(result.textContent, '');
  pending = slow();
  await choose({size: 4, arrayBuffer: async () => Buffer.from('andr')});
  release(Buffer.from('test'));
  await pending;
  assert.match(result.textContent, /android/);
  pending = slow();
  window.handlers.pagehide();
  release(Buffer.from('andr'));
  await pending;
  assert.equal(result.textContent, '');
});
