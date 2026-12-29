const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require(process.argv[2]);
const root = process.argv[3];
let timers = new Map(), nextTimer = 0;
function load(name) {
  const exports = {};
  vm.runInNewContext(ts.transpileModule(fs.readFileSync(path.join(root, name + '.ets'), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 }
  }).outputText, { exports, console, setTimeout: fn => { timers.set(++nextTimer, fn); return nextTimer; },
    clearTimeout: id => timers.delete(id), Date, Map, Set, Number, Math, JSON,
    require: name => { if (name.startsWith('./')) return load(name.slice(2)); throw Error(name); } });
  return exports;
}
const workspace = load('WorkspaceModel');
// 用可用窗口的逻辑宽度校验手机、平板和窄屏布局，查询也要支持已分组的设备码。
assert.equal(workspace.workspaceInset, 18);
assert.deepEqual([320, 360, 390, 412, 768].map(width => Math.round(workspace.workspaceCoverHeight(width))),
  [115, 122, 133, 140, 205]);
assert.equal(workspace.workspaceWideWidth, 760);
assert.equal(workspace.workspaceMaximumWidth, 1200);
assert.equal(workspace.workspaceFormattedId('526918370'), '526 918 370');
assert.equal(workspace.workspaceDeviceId('526 918 370'), '526918370');
assert.equal(workspace.workspaceDeviceId('５２６　９１８ 370'), '526918370');
assert.equal(workspace.workspaceDeviceId(' １２３４５６７８９０ '), ' １２３４５６７８９０ ');
for (const value of ['192.168.1.1:9876', '[::1]:9876', 'office.local', 'abc 123']) {
  assert.equal(workspace.workspaceDeviceId(value), value);
  assert.equal(workspace.workspaceFormattedId(value), value);
}
for (const needle of ['', '526 918', '  mac ', '家里', '工作']) {
  assert.equal(workspace.workspaceMatches(needle, '526918370', 'Mac Studio', '家里的电脑', ['工作室']), true);
}
assert.equal(workspace.workspaceMatches('不存在', '526918370', 'Mac Studio', '家里的电脑', []), false);
// 名称、设备别名、系统和分组可分别命中，设备码必须按输入顺序连续命中。
const matchesDevice = (query) => workspace.workspaceMatches(query, '526918370', 'Desk Studio', '家里的电脑',
  ['工作室', '设计 2'], 'macos');
for (const query of ['家里 ５２６　９１８', '工作室 526‑918 Mac', 'ＳＴＵＤＩＯ 设计２', 'DESKstudio', '526 - 918 37']) {
  assert.equal(matchesDevice(query), true, query);
}
for (const query of ['家里 526 370', '918-526', '家里 526 windows', 'Studio家里', 'Mac工作室', '--', '526 918 3700']) {
  assert.equal(matchesDevice(query), false, query);
}
assert.equal(workspace.workspaceDeviceId('526-918-370'), '526-918-370');
const historyPage = workspace.WorkspaceSection.History;
assert.equal(workspace.workspaceCanClearHistory(historyPage, false, '', 0, undefined), true);
for (const args of [[historyPage, true, '', 0], [historyPage, false, '家里', 0],
  [historyPage, false, '', 1], [historyPage, false, '', 0, ''], [historyPage, false, '', 0, '工作室'],
  [workspace.WorkspaceSection.Devices, false, '', 0]]) {
  assert.equal(workspace.workspaceCanClearHistory(...args), false);
}
const { RemoteViewport, MouseInput, TouchInput, VideoSettings, NetworkStatistics, RecentPresence, asciiKey } = load('ControllerModels');
// 不同宽度、键盘与缩放状态必须共享同一坐标变换。
for (const width of [320, 360, 390, 412, 600]) {
  const area = new RemoteViewport();
  area.fit(width, 844, 1920, 1080);
  assert.equal(workspace.workspacePortraitFits(width, 844, area.baseHeight), true);
  area.portraitHeader = workspace.workspaceSessionHeader;
  assert.equal(area.top(), 73);
  assert.equal(area.contains(0, 72), false);
  assert.equal(area.contains(0, 73), true);
  assert.equal(area.y(73 + area.height() / 2), 0.5);
  assert.equal(area.contains(0, 73 + area.height()), false);
  area.setKeyboardBounds({ x: 0, y: 510, width, height: 334, bottomAligned: true });
  assert.equal(area.top(), area.baseTop);
  area.setKeyboardBounds();
  assert.equal(area.top(), 73);
  // 在同一高度的任意位置缩放时，纵向变换必须一致。
  const centered = new RemoteViewport();
  centered.fit(width, 844, 1920, 1080);
  centered.portraitHeader = workspace.workspaceSessionHeader;
  centered.zoom(2, width / 2, 73 + area.height() / 2);
  area.zoom(2, width / 3, 73 + area.height() / 2);
  assert.equal(area.top(), centered.top());
  assert.equal(area.hasPortraitHeader(), false);
  assert.equal(area.top(), area.baseTop - area.baseHeight / 2 + area.offsetY);
  area.zoom(0.5, width / 2, 200);
  assert.equal(area.top(), 73);
  area.fit(844, width, 1920, 1080);
  assert.equal(area.hasPortraitHeader(), false);
  assert.equal(area.top(), area.baseTop);
}
assert.equal(workspace.workspacePortraitFits(390, 490, 218), false);
assert.equal(workspace.workspacePortraitFits(390, 491, 218), true);
assert.equal(workspace.workspacePortraitFits(270, 844, 152), false);
assert.equal(workspace.workspacePortraitFits(390, 844, 840), false);
assert.equal(workspace.workspaceElapsed(10200, 9000), '00:00:00');
assert.equal(workspace.workspaceElapsed(140, 3723280), '01:02:03');
const ink = new workspace.WorkspaceInk();
assert.equal(ink.begin(7, 40, 20), true);
assert.equal(ink.begin(8, 9, 9), false);
assert.equal(ink.append(8, 9, 9), false);
for (let n = 0; n < 2100; n++) ink.append(7, n, n);
assert.equal(ink.strokes[0].length, 2048);
ink.end();
for (let n = 0; n < 150; n++) { ink.begin(n, n, n); ink.end(); }
assert.equal(ink.strokes.length, 128);
ink.undo(); assert.equal(ink.strokes.length, 127);
ink.clear(); assert.equal(ink.strokes.length, 0);
assert.equal(ink.append(7, 0, 0), false);
const viewport = new RemoteViewport(); viewport.fit(320, 200, 1920, 1080);
assert.equal(viewport.baseHeight, 180); assert.equal(viewport.top(), 10);
const before = viewport.x(100); viewport.zoom(2, 100, 100); assert.equal(viewport.x(100), before);
viewport.zoom(100, 160, 100); assert.equal(viewport.scale, 10);
viewport.pan(1e6, -1e6); assert.equal(viewport.offsetX, viewport.baseWidth * 4.5);
viewport.zoom(.00001, 160, 100); assert.equal(viewport.scale, 1); assert.equal(viewport.offsetX, 0);
assert(!viewport.contains(100, 0)); assert.equal(viewport.x(-100), 0);
const packets = [];
const mouse = new MouseInput((x, y, flag, wheel) => packets.push({ x, y, flag, wheel }));
const touch = new TouchInput(viewport, mouse);
function input(kind, points = []) { if (kind === 'down') touch.begin(); touch.touch(points.map(([x,y]) => ({x,y})), kind); }
input('down', [[100,100]]); input('move', [[120,100]]); input('up');
assert(packets.every(p => p.flag === 0)); // Relative movement never drags.
packets.length = 0; input('down', [[100,100]]); input('up'); assert.deepEqual(packets.map(p => p.flag), [1,2]);
packets.length = 0; input('down', [[100,100]]); touch.hold(); input('up'); assert.deepEqual(packets.map(p => p.flag), [1,2]);
touch.relative = false; packets.length = 0;
input('down', [[100,100]]); input('move', [[120,100]]); input('move', [[400,300]]); input('up');
assert.deepEqual(packets.map(p => p.flag), [0,0]); assert.equal(packets.at(-1).x, 1);
packets.length = 0;
input('down', [[100,100]]); input('down', [[100,100],[200,100]]); input('move', [[80,100],[220,100]]);
input('up', [[80,100]]); input('move', [[90,110]]); input('up');
assert(viewport.scale > 1); assert(packets.every(p => p.flag === 0));
viewport.reset(); packets.length = 0;
input('down', [[100,100]]); input('down', [[100,100],[200,100]]); input('move', [[100,125],[200,125]]); input('up');
assert.equal(packets.filter(p => p.flag === 7).length, 1);
mouse.button(true, true); const revision = mouse.revision;
packets.length = 0; input('down', [[100,100]]); input('move', [[110,100]]); input('up');
assert(mouse.left); assert(packets.every(p => p.flag === 0)); assert.equal(mouse.revision, revision);
mouse.button(false, true); mouse.drag(32,0,320,180); mouse.release();
assert.equal(packets.at(-2).flag, 2); assert.equal(packets.at(-1).flag, 4);
assert.equal(asciiKey('a'), 65); assert.equal(asciiKey('A'), 321); assert.equal(asciiKey('!'), 305); assert.equal(asciiKey('中'), 0);
const settings = new VideoSettings(1, 1280); assert.equal(settings.selection.quality, 0);
assert.equal(settings.begin({quality:1,frameRate:30,preference:1}), -1); settings.support(true);
const one = {quality:2,frameRate:60,preference:0}, two = {quality:1,frameRate:30,preference:2};
const id1 = settings.begin(one), id2 = settings.begin(two);
settings.receive(one, id1, true); assert(settings.pending); assert.equal(settings.applied.quality, 2);
settings.receive(two, id2, false); assert(!settings.pending); assert.equal(settings.selection.quality, 2);
const id3 = settings.begin(two); settings.expire(id2); assert(settings.pending); settings.expire(id3); assert.equal(settings.selection.quality, 2);
settings.receive(two,id3+1,true); assert.equal(settings.selection.quality,2);
settings.requestId = 0xffffffff; settings.appliedRequestId = 0xffffffff;
const wrapped = settings.begin(two); assert.equal(wrapped,0); settings.receive(two,wrapped,true); assert.equal(settings.selection.preference,2);
settings.support(false); assert(!settings.pending);
const network = new NetworkStatistics();
const traffic = {inbound:8000000,outbound:10000,loss:.02};
network.receive({rtt:40,mode:0,srtp:true,video:traffic,audio:traffic,data:traffic,total:traffic}, 100);
network.receive({rtt:80,mode:1,srtp:false,video:traffic,audio:traffic,data:traffic,total:traffic}, 200);
assert.equal(network.rtt,50); assert.equal(network.mode(201),'TURN 中继'); assert.equal(network.mode(3200),'—');
network.frame(6,7000,1920,1080,200); network.frame(6,1,1920,1080,250); assert.equal(network.fps(250),6); assert.equal(network.latency(250),7000);
assert.equal(network.fps(1200),0); network.reset(); assert.equal(network.width,0);
const subscriptions = []; const presence = new RecentPresence(ids => subscriptions.push([...ids]));
presence.watch(['111111111'],0); presence.connect(true,10); assert.equal(subscriptions.length,1);
presence.receive({type:'presence_update',id:'111111111',online:true},20); assert(!presence.online('111111111',21));
presence.receive({type:'presence',devices:[{id:'111111111',online:true},{id:'222222222',online:true}]},30);
assert(presence.online('111111111',31)); assert(!presence.online('222222222',31)); assert(!presence.online('111111111',60030));
presence.tick(30010); assert.equal(subscriptions.length,2); presence.connect(false,40000); presence.connect(true,41000); assert(!presence.online('111111111',41001));
const { AnnouncementInbox } = load('AnnouncementInbox');
const { announcementSpans, announcementByteLength, isAnnouncementURL } = load('AnnouncementText');
const spans = announcementSpans('说明\r\n[下载](HTTP://example.com/a(b))；https://example.com/end. <b>普通文本</b>');
assert.equal(spans.map(p=>p.text).join(''),'说明\n下载；https://example.com/end. <b>普通文本</b>');
assert.deepEqual(Array.from(spans.filter(p=>p.url),p=>p.url),['HTTP://example.com/a(b)','https://example.com/end']);
assert(!isAnnouncementURL('javascript:alert(1)'));assert(!isAnnouncementURL('https://a\\b'));assert(!isAnnouncementURL('https://'));
assert.equal(announcementByteLength('中'.repeat(80)),240);assert.equal(announcementByteLength('😀'),4);
const requests = []; const saved = new Map(); let failSave = false;
const inbox = new AnnouncementInbox(r => requests.push({...r}), s => saved.get(s) ?? '{}', (s,v) => { if(failSave)throw Error(); saved.set(s,v); });
inbox.configure('server:9099:identity'); inbox.connect(true);
function answer(request, entries, total, revision=1) { inbox.receive({type:'announcements',request_id:request.request_id,summary_only:request.summary_only,offset:request.offset,total,catalog_revision:revision,items:entries}); }
const entries = Array.from({length:21},(_,i)=>({id:i+1,revision:1,title:`Title ${i+1}`,body:'Body',updated_at:1700000000}));
const first = requests.at(-1); answer(first,entries,21); assert.equal(requests.at(-1).summary_only,false);
answer(requests.at(-1),entries.slice(0,20),21); assert.equal(inbox.items.length,20); assert.equal(inbox.unread,21);
inbox.markRead(inbox.items[0]); assert.equal(inbox.unread,20);
failSave = true; inbox.dismiss(inbox.items[0]); assert.equal(inbox.total,21); assert(inbox.saveFailed);
failSave = false; inbox.dismiss(inbox.items[0]); answer(requests.at(-1),entries.slice(20),21); assert.equal(inbox.items.length,20); assert.equal(inbox.total,20);
const stale = requests.at(-1); inbox.refresh(); answer(stale,[],0); assert(inbox.loading); answer(requests.at(-1),entries.map(e=>({...e,revision:2})),21,2);
answer(requests.at(-1),entries.slice(0,20).map(e=>({...e,revision:2})),21,2); assert.equal(inbox.unread,21);
inbox.more(); answer(requests.at(-1),entries.slice(20).map(e=>({...e,revision:2})),21,2); assert.equal(inbox.items.length,21);
inbox.connect(false); const count=requests.length; inbox.more(); assert.equal(requests.length,count);
inbox.connect(true); for(const timer of [...timers.values()])timer(); assert(inbox.failed);
inbox.configure('utf8');inbox.connect(true);answer(requests.at(-1),[entries[0]],1);
answer(requests.at(-1),[{...entries[0],title:'中'.repeat(81)}],1);assert(inbox.failed);assert.equal(inbox.items.length,0);
console.log('PASS: mobile viewport/gestures, shared button ownership, keyboard, video ACK ordering, network expiry, presence and announcement pagination/revisions');
