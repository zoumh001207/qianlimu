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
  return value.replace(/[\s-]/g, '')
}
export function matchesDevice(device: Device, query: string) {
  const compact = (value: string) => cleanID(value).toLowerCase()
  const key = compact(query)
  return [device.name, device.model, device.os, device.id].some((field) => compact(field).includes(key))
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
  const pre =
    d.toDateString() === new Date().toDateString() ? '今天' : d.getMonth() + 1 + '月' + d.getDate() + '日'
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
    a: '在 PC 客户端或手机 App 的设备列表里点击“工作室的 Mac”就能体验远控。也可以在快速连接里输入 526 918 370，再用演示验证码 681429 连接这台电脑。',
  },
  {
    q: '手机上怎么移动鼠标和输入文字？',
    a: '连上电脑后，在触控板内滑动就能移动指针，轻点执行单击。也可以直接点画面中的文件，打开便签后输入文字。横屏时画面更大。',
  },
  {
    q: '如何把电脑上的文件取回手机？',
    a: '在手机底部选择“传输”，新建传输并选中远程设备，切换到“接收文件”，选择文件后开始传输。进度完成后，可以在记录里查看示例文件。',
  },
  {
    q: '对方能在什么情况下操作我的电脑？',
    a: '演示中，开启“允许连接本机”后，可以在手机上用本机设备码和验证码模拟连接。开启“每次连接需要我确认”能体验同意或拒绝请求，也可选择“仅观看”体验只读会话。',
  },
  {
    q: '体验版会读取这台电脑上的文件吗？',
    a: '这个原型只使用内置的示例文件和虚拟设备。编辑的便签、设备名称、偏好及会话记录只保留在当前浏览器里，可在设置中恢复初始状态。',
  },
]
declare global {
  interface Window {
    orbitArt?: Record<string, string>
  }
}
export const isWebsite = typeof window === 'undefined' || !window.orbitArt
export const art = (typeof window !== 'undefined' && window.orbitArt) || publicArt
