import { publicArt } from './offline'
export type Platform = 'home' | 'pc' | 'app'
export type Client = Exclude<Platform, 'home'>
export type Mode = 'control' | 'view' | 'send'
export type Quality = 'auto' | 'smooth' | 'hd' | 'ultra'
export type Picture = 'island' | 'peak' | 'sky' | 'wave'
export type AppFile = 'files' | 'notes' | 'photos' | 'settings' | 'deck'
export interface Device {
  id: string
  name: string
  os: 'macOS' | 'Windows' | 'Linux'
  model: string
  code: string
  pic: Picture
  online: boolean
  favorite: boolean
  last: string
  local?: boolean
  savedOnly?: boolean
}
export type RemoteFile = {
  id: string
  name: string
  kind: 'pic' | 'note' | 'pdf' | 'slide' | 'table'
  size: string
  picture?: Picture
}
export type Transfer = {
  id: string
  host: string
  direction: 'get' | 'put'
  file: RemoteFile
  added: number
  since?: number
  // 仅标记本次演示中启动任务的会话，独立文件传输页创建的任务不受断开影响。
  session?: string
  progress: number
  state: 'running' | 'paused' | 'done' | 'canceled'
}
export type SessionEvent = {
  id: string
  host: string
  mode: Mode
  start: number
  seconds: number
  from: Client
}
export type Preferences = { quality: Quality; sound: boolean; allow: boolean; confirm: boolean }
export interface Store {
  devices: Device[]
  events: SessionEvent[]
  historyCleared: boolean
  transfers: Transfer[]
  notes: Record<string, string>
  prefs: Preferences
}
export const mainID = '526918370'
export const homeID = '318472905'
export const offID = '704186329'
export const selfID = '862459731'
export const extraID = '167320948'
export const deviceList: Device[] = [
  {
    id: mainID,
    name: '工作室的 Mac',
    os: 'macOS',
    model: 'Mac Studio',
    code: '681429',
    pic: 'island',
    online: true,
    favorite: true,
    last: '刚刚',
  },
  {
    id: homeID,
    name: '家里的电脑',
    os: 'Windows',
    model: 'Windows 11',
    code: '291560',
    pic: 'peak',
    online: true,
    favorite: false,
    last: '今天 09:26',
  },
  {
    id: offID,
    name: '旅行笔记本',
    os: 'Windows',
    model: 'Windows 11',
    code: '963208',
    pic: 'wave',
    online: false,
    favorite: false,
    last: '昨天 18:42',
  },
  {
    id: selfID,
    name: '我的办公本',
    os: 'Windows',
    model: 'Windows 11',
    code: '735218',
    pic: 'sky',
    online: true,
    favorite: false,
    last: '此电脑',
    local: true,
  },
]
export const guestDevice: Device = {
  id: extraID,
  name: '小林的电脑',
  os: 'Linux',
  model: 'Ubuntu',
  code: '528301',
  pic: 'sky',
  online: true,
  favorite: false,
  last: '新设备',
}
export const qualityLabels: Record<Quality, string> = {
  auto: '自动',
  smooth: '流畅',
  hd: '高清',
  ultra: '超清',
}
export const qualityMeta: Record<Quality, string> = {
  auto: '根据连接情况调整',
  smooth: '720p · 30 帧',
  hd: '1080p · 60 帧',
  ultra: '4K · 60 帧',
}
export const modeLabels: Record<Mode, string> = { control: '远程控制', view: '仅观看', send: '文件传输' }
export const photos: RemoteFile[] = [
  { id: 'lighthouse', name: '海岛灯塔.webp', kind: 'pic', picture: 'island', size: '1.8 MB' },
  { id: 'mountain', name: '雪山日落.webp', kind: 'pic', picture: 'peak', size: '2.6 MB' },
  { id: 'clouds', name: '云端.webp', kind: 'pic', picture: 'sky', size: '863 KB' },
]
export const remoteFiles: RemoteFile[] = [
  { id: 'deck', name: '海岛旅行计划.pdf', kind: 'pdf', size: '8.2 MB' },
  photos[0],
  photos[1],
  { id: 'memo', name: '出发清单.txt', kind: 'note', size: '1 KB' },
]
export const localFiles: RemoteFile[] = [
  { id: 'brief', name: '项目提案.pptx', kind: 'slide', size: '16.8 MB' },
  { id: 'budget', name: '旅行预算.xlsx', kind: 'table', size: '256 KB' },
  photos[2],
]
export const defaultNote =
  '海岛拍摄清单\n\n周五 08:30  到码头取票\n先去灯塔，再沿海岸线走到观景台。\n\n☑ 带上相机和三脚架\n☐ 备份照片到电脑\n☐ 把旅行计划发给小满'
export function initialStore(): Store {
  return {
    devices: deviceList,
    events: [],
    historyCleared: false,
    transfers: [],
    notes: {},
    prefs: { quality: 'auto', sound: true, allow: true, confirm: false },
  }
}
export function formatID(id: string) {
  return id.replace(/(\d{3})(?=\d)/g, '$1 ')
}
export function cleanID(value: string) {
  return value.replace(/[０-９]/g, (v) => String.fromCharCode(v.charCodeAt(0) - 0xfee0)).replace(/[\s-]/g, '')
}
export function deviceStatus(device: Device, allow: boolean) {
  return device.local && !allow ? '已关闭连接' : device.online ? '在线' : '离线'
}
export const deviceOrders = ['在线优先', '最近连接', '设备名称'] as const
export type DeviceOrder = (typeof deviceOrders)[number]
const nameOrder = new Intl.Collator('zh-CN', { numeric: true, sensitivity: 'accent' })

// 只重排当前列表的副本。未连接过的手动添加设备留在最近连接末尾。
export function orderDevices(list: Device[], order: DeviceOrder, recent: Device[], allow: boolean) {
  const sorted = [...list]
  if (order === '设备名称') return sorted.sort((a, b) => nameOrder.compare(a.name, b.name))
  if (order === '最近连接') {
    const rank = new Map(recent.map((device, index) => [device.id, index]))
    return sorted.sort((a, b) => (rank.get(a.id) ?? recent.length) - (rank.get(b.id) ?? recent.length))
  }
  const online = (device: Device) => Number(deviceStatus(device, allow) === '在线')
  return sorted.sort((a, b) => online(b) - online(a))
}

// 名称和其他展示字段可以组合查找。设备码的相邻数字段必须作为一个连续片段出现。
function fieldMatcher(query: string) {
  const normalize = (value: string) =>
    value
      .normalize('NFKC')
      .toLowerCase()
      .replace(/[‐‑‒–—]/g, '-')
      .replace(/\s+/g, ' ')
      .trim()
  const words = normalize(query).match(/[0-9-]+(?: [0-9-]+)*(?= |$)|\S+/g) ?? []
  const terms = words.map((word) => ({
    text: word.replaceAll(' ', ''),
    code: /^[0-9 -]+$/.test(word) ? cleanID(word) : '',
  }))
  return (id: string, fields: string[]) => {
    if (!terms.length) return true
    const compact = fields.map((field) => normalize(field).replaceAll(' ', ''))
    return terms.every(
      ({ text, code }) => (code && id.includes(code)) || compact.some((field) => field.includes(text)),
    )
  }
}
export function deviceMatcher(query: string) {
  const matches = fieldMatcher(query)
  return (device: Device) => matches(device.id, [device.name, device.model, device.os])
}
export function historyMatcher(query: string) {
  const matches = fieldMatcher(query)
  return (event: SessionEvent, device: Device) =>
    matches(device.id, [
      device.name,
      device.os,
      device.model,
      modeLabels[event.mode],
      event.from === 'pc' ? '电脑端' : '手机端',
    ])
}
// 示例记录按开关展示，时间根据本页打开时刻计算。只比较实际会话和示例开关，
// 不因其他页面的传输进度、收藏或设备备注变化撤掉用户的确认。
export function historySnapshot({ historyCleared, events }: Store) {
  return JSON.stringify([historyCleared, events])
}
// 展示和搜索只使用公开的九位设备码，未知设备不展示内部任务标识。
export function transferCode(host: string) {
  return /^\d{9}$/.test(host) ? formatID(host) : ''
}
export function transferMatcher(query: string) {
  const matches = fieldMatcher(query)
  // 不检索任务标识、内部文件键或会话标识。
  return (transfer: Transfer, peer?: Device) =>
    matches(transferCode(transfer.host) ? transfer.host : '', [transfer.file.name, peer?.name ?? ''])
}
// 传输进度以起始时刻计算，多个标签页同时预览也不会叠加速度。
export function transferTime(t: Transfer) {
  return t.file.size.includes('KB') ? 3300 : 5600
}
export function makeId() {
  return Date.now().toString(36) + Math.random().toString(36).slice(2, 6)
}
export function duration(seconds: number) {
  return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
    .map((n) => String(n).padStart(2, '0'))
    .join(':')
}
export function clockText(ts = Date.now()) {
  const d = new Date(ts)
  return [d.getHours(), d.getMinutes()].map((n) => String(n).padStart(2, '0')).join(':')
}
export function stamp(ts: number) {
  const d = new Date(ts)
  const now = new Date()
  const year = d.getFullYear() === now.getFullYear() ? '' : d.getFullYear() + '年'
  const pre =
    d.toDateString() === now.toDateString() ? '今天' : year + (d.getMonth() + 1) + '月' + d.getDate() + '日'
  return pre + ' ' + clockText(ts)
}
export function remoteLibrary(s: Store, host: string) {
  const extra = s.transfers
    .filter((t) => t.host === host && t.state === 'done' && t.direction === 'put')
    .map((t) => t.file)
  return Array.from(new Map([...remoteFiles, ...extra].map((f) => [f.id, f])).values())
}
export const topics = [
  {
    q: '怎么连接另一台电脑？',
    a: '在被控电脑上点「启用设备码」，等蓝色卡片显示「允许连接」。在另一台电脑或手机上输入 9 位设备码，选择连接方式并验证访问密码。两台设备都要联网，无需注册账号。',
  },
  {
    q: '支持哪些平台？',
    a: '下载中心提供 Windows、macOS、Linux 和 Android 客户端。Android 目前用作控制端。iOS 和鸿蒙尚未发布安装包。',
  },
  {
    q: '便携版和安装版怎么选？',
    a: '在 Windows 上临时帮忙时，选择便携版，解压后即可运行。经常使用的电脑可以选择安装版，按向导完成安装，以后从开始菜单打开即可。',
  },
  {
    q: '对方能在什么情况下操作我的电脑？',
    a: '只有你允许的连接才能进入。可以要求每次连接先确认，也可以选择仅观看。协助结束后请主动断开，不要把访问密码发给陌生人。',
  },
  {
    q: '在线体验会读取这台电脑上的文件吗？',
    a: '不会。在线体验只使用内置的示例文件和虚拟设备。编辑的便签、设备名称、偏好及会话记录只保留在当前浏览器里，可在设置中恢复初始状态。',
  },
]
declare global {
  interface Window {
    orbitArt?: Record<string, string>
  }
}
export const isWebsite = typeof window === 'undefined' || !window.orbitArt
type Downloads = Record<string, { label: string; file: string; version: string; size: string }[]>
declare const __QLM_DOWNLOADS__: Downloads
export const clientDownloads: Downloads = typeof __QLM_DOWNLOADS__ !== 'undefined' ? __QLM_DOWNLOADS__ : {}
export const art = (typeof window !== 'undefined' && window.orbitArt) || publicArt
