import type { OS } from './art'
import { useAccountEntry } from './account-entry'
import React, { createContext, useContext, useEffect, useRef, useState } from 'react'
import {
  type Client,
  type Device,
  type Mode,
  type Platform,
  type Store,
  type Preferences,
  type RemoteFile,
  type SessionEvent,
  type Transfer,
  cleanID,
  formatID,
  extraID,
  mainID,
  selfID,
  guestDevice,
  deviceList,
  initialStore,
  makeId,
  transferTime,
} from './data'
export type DialogState =
  | { type: 'download'; os?: OS }
  | { type: 'guide' | 'reset' | 'mine' | 'quick' | 'about' | 'chooseTransfer' }
  | { type: 'clear'; snapshot: string; count: number }
  | { type: 'add'; onSaved: () => void }
  | {
      type: 'connect' | 'permission' | 'sleep' | 'device' | 'rename' | 'link' | 'transfer' | 'end'
      device: Device
      mode?: Mode
      from?: Client
      validated?: boolean
      select?: string
    }
  | { type: 'feature'; index: number }
  | { type: 'preview'; host: string; file: RemoteFile }
  | { type: 'removeTransfer'; id: string; queueHost?: string }
export type Route = {
  platform: Platform
  tab: string
  host?: string
  mode?: Mode
  dual?: boolean
  deviceFilter?: 'online' | 'favorites' | 'account'
}
const knownPC = ['control', 'devices', 'transfers', 'history', 'settings', 'remote']
const knownApp = ['devices', 'transfers', 'history', 'profile', 'remote']
function routeFromHash(): Route {
  if (typeof location === 'undefined') return { platform: 'home', tab: 'home' }
  if (location.hash === '#demo')
    return { platform: 'app', tab: 'remote', host: mainID, mode: 'control', dual: true }
  const [platform, tab, host, rawMode] = location.hash.slice(1).split('/')
  const key = platform || document.documentElement.dataset.entry
  if (key === 'duo') return { platform: 'app', tab: 'remote', host: mainID, mode: 'control', dual: true }
  if (key === 'pc' || key === 'app') {
    const pages = key === 'pc' ? knownPC : knownApp
    const target = pages.includes(tab) ? tab : pages[0]
    if (key === 'pc' && target === 'devices')
      return {
        platform: key,
        tab: target,
        deviceFilter: host === 'favorites' || host === 'online' || host === 'account' ? host : undefined,
      }
    return { platform: key, tab: target, host, mode: rawMode === 'view' ? 'view' : 'control' }
  }
  return { platform: 'home', tab: platform || 'home' }
}
const KEY = 'qianlimu-experience-v1'
function restore() {
  try {
    const cached = JSON.parse(localStorage.getItem(KEY) || 'null') as Store | null
    if (cached?.devices?.some((d) => d.id === mainID) && cached.prefs && cached.transfers && cached.events)
      return cached
  } catch {}
  return initialStore()
}
// 输入内容和选中的权限仅保留在当前页面，电脑与手机各自维护草稿。
export type ConnectionMode = Exclude<Mode, 'send'>
type Draft = { value: string; mode: ConnectionMode }
const emptyDrafts: Record<Client, Draft> = {
  app: { value: '', mode: 'control' },
  pc: { value: '', mode: 'control' },
}
type Change = Partial<Store> | ((s: Store) => Store)

// 定时器在后台窗口会被限速。提交用户操作前也要按当前时刻结算进度。
function advanceTransfer(t: Transfer, now: number): Transfer {
  if (t.state !== 'running') return t
  const elapsed = now - (t.since ?? t.added)
  const progress = Math.max(t.progress, Math.min(100, Math.floor((elapsed * 100) / transferTime(t))))
  if (progress === t.progress && progress < 100) return t
  return { ...t, progress, state: progress >= 100 ? 'done' : 'running' }
}

function inQueue(tasks: Transfer[], host: string, direction: Transfer['direction'], file: RemoteFile) {
  return tasks.some(
    (t) =>
      t.host === host &&
      t.direction === direction &&
      t.file.id === file.id &&
      (t.state === 'running' || t.state === 'paused'),
  )
}

function useOrbitState() {
  const hasSessionHint = useAccountEntry()
  const [state, update] = useState<Store>(restore)
  const [route, setRoute] = useState<Route>(routeFromHash)
  const [modal, setModal] = useState<DialogState | null>(null)
  const [message, setMessage] = useState('')
  const [wide, setWide] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const [returnPath, setReturnPath] = useState('')
  const [drafts, setDrafts] = useState(emptyDrafts)
  const [active, setActive] = useState<Omit<SessionEvent, 'seconds'> | null>(null)
  const toastRef = useRef<number>(0)
  const routeNotice = useRef<{ hash: string; text: string } | null>(null)
  // 浏览器本地只共享演示数据，路由、弹窗与光标留在各自窗口。
  const live = useRef(state)
  const lastSaved = useRef('')
  const patch = (change: Change) => {
    let before = live.current
    try {
      const latest = localStorage.getItem(KEY)
      if (latest && latest !== lastSaved.current) {
        before = restore()
        lastSaved.current = latest
      }
    } catch {}
    const next = typeof change === 'function' ? change(before) : { ...before, ...change }
    if (next === before && before === live.current) return
    live.current = next
    const encoded = JSON.stringify(next)
    try {
      if (encoded !== lastSaved.current) localStorage.setItem(KEY, encoded)
      lastSaved.current = encoded
    } catch {}
    update(next)
  }
  const setPrefs = (values: Partial<Preferences>) => patch((s) => ({ ...s, prefs: { ...s.prefs, ...values } }))
  const setDevice = (id: string, values: Partial<Device>) =>
    patch((s) => ({ ...s, devices: s.devices.map((d) => (d.id === id ? { ...d, ...values } : d)) }))
  function transferSession(host: string) {
    return remote && current?.id === host && active?.host === host ? active.id : undefined
  }
  function updateTransfer(id: string, action: 'pause' | 'resume' | 'cancel' | 'retry') {
    let notice = '任务状态已更新，请查看传输列表'
    patch((s) => {
      const now = Date.now()
      const transfers = s.transfers.map((t) => advanceTransfer(t, now))
      const index = transfers.findIndex((item) => item.id === id)
      if (index < 0) return s
      const t = transfers[index]
      let next: Transfer | undefined
      if (t.state === 'running' && action === 'pause') next = { ...t, state: 'paused' }
      if (t.state === 'paused' && action === 'resume')
        next = { ...t, state: 'running', since: now - (t.progress * transferTime(t)) / 100 }
      if ((t.state === 'running' || t.state === 'paused') && action === 'cancel')
        next = { ...t, state: 'canceled' }
      if (t.state === 'canceled' && action === 'retry') {
        // 每次重试分配新编号，其他窗口保留的旧确认框只能操作原来的任务。
        if (inQueue(transfers, t.host, t.direction, t.file)) notice = '该文件已在传输队列中'
        else next = { ...t, id: makeId(), added: now, since: now, state: 'running', progress: 0 }
      }
      if (t.state === 'done') notice = '文件已传输完成'
      if (next) {
        // 从其他窗口或独立队列继续时，以最后一次启动的位置为准。
        next.session = next.state === 'running' ? transferSession(t.host) : undefined
        if (action === 'retry') {
          transfers.splice(index, 1)
          transfers.unshift(next)
        } else transfers[index] = next
        notice = action === 'cancel' ? '已取消传输' : ''
      }
      return { ...s, transfers }
    })
    toast(notice)
  }
  const toast = (msg: string) => {
    window.clearTimeout(toastRef.current)
    setMessage(msg)
    if (msg) toastRef.current = window.setTimeout(() => setMessage(''), 3000)
  }
  const close = () => setModal(null)
  function go(path: string, notice = '') {
    close()
    routeNotice.current = null
    if (location.hash === '#' + path) {
      setRoute(routeFromHash())
      toast(notice)
      return
    }
    // 提示只交给目标页面，避免延迟计时器覆盖用户刚执行的下一步操作。
    if (notice) routeNotice.current = { hash: '#' + path, text: notice }
    location.hash = path
  }
  useEffect(() => {
    function onHash() {
      setRoute(routeFromHash())
      setModal(null)
      const pending = routeNotice.current
      routeNotice.current = null
      toast(pending?.hash === location.hash ? pending.text : '')
      setWide(false)
      window.scrollTo({ top: 0, behavior: 'instant' })
    }
    window.addEventListener('hashchange', onHash)
    return () => {
      window.removeEventListener('hashchange', onHash)
      window.clearTimeout(toastRef.current)
    }
  }, [])
  useEffect(() => {
    function sync() {
      try {
        const encoded = localStorage.getItem(KEY)
        if (!encoded || encoded === lastSaved.current) return
        lastSaved.current = encoded
        live.current = restore()
        update(live.current)
      } catch {}
    }
    function storageChange(e: StorageEvent) {
      if (e.key === KEY) sync()
    }
    window.addEventListener('storage', storageChange)
    window.addEventListener('pageshow', sync)
    sync()
    return () => {
      window.removeEventListener('storage', storageChange)
      window.removeEventListener('pageshow', sync)
    }
  }, [])
  const running = state.transfers.some((t) => t.state === 'running')
  useEffect(() => {
    if (!running) return
    const tick = window.setInterval(() => {
      const now = Date.now()
      patch((s) => {
        const transfers = s.transfers.map((t) => advanceTransfer(t, now))
        return transfers.every((t, i) => t === s.transfers[i]) ? s : { ...s, transfers }
      })
    }, 165)
    return () => window.clearInterval(tick)
  }, [running])
  const client: Client =
    route.platform === 'app' ||
    (route.platform === 'home' &&
      typeof window !== 'undefined' &&
      window.matchMedia('(max-width:700px)').matches)
      ? 'app'
      : 'pc'
  const draft = drafts[client]
  function updateDraft(change: Partial<Draft>, target: Client = client) {
    setDrafts((old) => ({ ...old, [target]: { ...old[target], ...change } }))
  }
  const self = state.devices.find((d) => d.id === selfID)!
  const primary = state.devices.find((d) => d.id === mainID)!
  const devices = state.devices.filter((d) => client === 'app' || !d.local)
  // 同一台演示设备只保留最近的一次连接。清空记录后不再用初始示例填充，也不把收藏当成连接。
  const visited = new Set(state.events.map((event) => event.host))
  if (!state.historyCleared) {
    for (const device of deviceList) if (!device.local) visited.add(device.id)
  }
  const recentDevices = Array.from(visited)
    .map((id) => devices.find((device) => device.id === id))
    .filter((device): device is Device => !!device && !device.savedOnly)
  const current = state.devices.find((d) => d.id === route.host && !d.savedOnly)
  const remote = route.tab === 'remote' && !!current
  useEffect(() => {
    if (route.tab === 'remote' && !current) {
      history.replaceState(null, '', '#' + client)
      setRoute(routeFromHash())
      close()
    }
  }, [route, current?.id])
  useEffect(() => {
    if (
      active &&
      (!remote || current?.id !== active.host || route.platform !== active.from || route.mode !== active.mode)
    ) {
      const now = Date.now()
      const event = { ...active, seconds: Math.max(1, Math.round((now - active.start) / 1000)) }
      patch((s) => ({
        ...s,
        events: [event, ...s.events].slice(0, 50),
        // 离开前重新计算进度，已完成、其他设备和其他窗口独立启动的任务保持原状。
        transfers: s.transfers.map((t): Transfer => {
          if (t.host !== active.host || t.session !== active.id) return t
          const task = advanceTransfer(t, now)
          return { ...task, session: undefined, state: task.state === 'running' ? 'paused' : task.state }
        }),
      }))
      setActive(null)
    }
    if (
      remote &&
      current &&
      (!active || active.host !== current.id || active.from !== client || route.mode !== active.mode)
    ) {
      setActive({
        id: makeId(),
        host: current.id,
        from: client,
        start: Date.now(),
        mode: route.mode || 'control',
      })
    }
    if (!remote) setWide(false)
  }, [route, remote])
  useEffect(() => {
    document.title =
      route.platform === 'home'
        ? '千里目 · 近在手边'
        : (remote ? current?.name + ' · ' : '') +
          (route.dual ? '双屏联动' : client === 'pc' ? 'PC 客户端' : '手机 App') +
          ' · 千里目'
    if (route.platform !== 'home') document.getElementById('workspace')?.focus({ preventScroll: true })
  }, [route])
  const byID = (id: string) =>
    state.devices.find((d) => d.id === id) || (id === extraID ? guestDevice : undefined)
  // 只允许保存预设的体验设备。多标签页同时添加时保留率先写入的备注和收藏。
  function saveDemoDevice(name: string) {
    let saved = false
    patch((s) => {
      if (s.devices.some((item) => item.id === extraID)) return s
      saved = true
      const device = { ...guestDevice, name: name.trim() || guestDevice.name, savedOnly: true }
      return { ...s, devices: [...s.devices, device] }
    })
    return saved
  }
  function validateID(input: string, from: Client = client) {
    const id = cleanID(input)
    if (!/^\d{9}$/.test(id)) return '请输入 9 位数字设备码'
    if (id === selfID && from === 'pc') return '这是本机设备码，请切换到手机 App 连接本机'
    if (!byID(id)) return '找不到这台设备，试试演示设备码 526 918 370'
    if (id === selfID && !state.prefs.allow) return '这台电脑已关闭“允许连接本机”，请先在 PC 设置中开启'
    return ''
  }
  function request(device: Device, mode: Mode = draft.mode, verify = false, from: Client = client) {
    if (!device.online) {
      setModal({ type: 'sleep', device, mode, from, validated: !verify })
      return
    }
    if (device.local && !state.prefs.allow) {
      setModal({ type: 'device', device })
      return
    }
    if (verify || device.savedOnly) {
      setModal({ type: 'connect', device, mode, from })
      return
    }
    if (device.local && state.prefs.confirm) {
      setModal({ type: 'permission', device, mode, from })
      return
    }
    authorize(device, mode, from)
  }
  function authorize(device: Device, mode: Mode, from: Client) {
    if (device.local && !live.current.prefs.allow) {
      setModal({ type: 'device', device })
      return
    }
    patch((s) => {
      const entry = s.devices.find((d) => d.id === device.id)
      if (!entry) return { ...s, devices: [...s.devices, device] }
      if (!entry.savedOnly) return s
      return { ...s, devices: s.devices.map((d) => (d.id === device.id ? { ...d, savedOnly: false } : d)) }
    })
    setModal({ type: mode === 'send' ? 'transfer' : 'link', device, mode, from })
  }
  function start(device: Device, mode: Mode, from: Client) {
    if (device.local && !live.current.prefs.allow) {
      setModal({ type: 'device', device })
      return
    }
    const path = route.platform === 'home' ? 'home' : location.hash.slice(1) || client
    setReturnPath(path.includes('remote') ? from : path)
    setDevice(device.id, { last: '刚刚' })
    go(from + '/remote/' + device.id + '/' + mode)
  }
  function disconnect(destination?: string) {
    const path = destination || returnPath || client
    setReturnPath('')
    setExpanded(false)
    setWide(false)
    close()
    history.replaceState(null, '', '#' + path)
    setRoute(routeFromHash())
    window.scrollTo({ top: 0, behavior: 'instant' })
    toast('已断开远程连接')
  }
  function pairFromMobile() {
    updateDraft({ value: formatID(selfID) }, 'app')
    go('app')
  }
  function enterDual() {
    if (route.dual) {
      setWide(false)
      return
    }
    setReturnPath(route.platform === 'home' ? 'home' : remote ? client : location.hash.slice(1) || client)
    setExpanded(false)
    go('duo')
  }
  function send(files: RemoteFile[], direction: Transfer['direction'], host: string) {
    let added = 0
    patch((s) => {
      const now = Date.now()
      const transfers = s.transfers.map((t) => advanceTransfer(t, now))
      const tasks = files
        .filter((file) => !inQueue(transfers, host, direction, file))
        .map((file): Transfer => ({
          id: makeId(),
          host,
          direction,
          file,
          session: transferSession(host),
          added: now,
          progress: 0,
          state: 'running',
        }))
      added = tasks.length
      return { ...s, transfers: [...tasks, ...transfers] }
    })
    const skipped = files.length - added
    const notice = !added
      ? '所选文件已在传输队列中'
      : added + ' 个文件已加入传输队列' + (skipped ? '，跳过 ' + skipped + ' 个重复任务' : '')
    if (!remote) go(((modal && 'from' in modal && modal.from) || client) + '/transfers', notice)
    else {
      close()
      toast(notice)
    }
  }
  function reset() {
    setWide(false)
    setExpanded(false)
    setActive(null)
    setReturnPath('')
    setDrafts(emptyDrafts)
    patch(initialStore())
    close()
    if (remote) go(client, '已恢复初始演示数据')
    else toast('已恢复初始演示数据')
  }
  async function copy(value: string, name = '设备码') {
    try {
      await navigator.clipboard.writeText(value)
      toast(name + '已复制')
    } catch {
      const box = document.createElement('textarea')
      box.value = value
      box.style.position = 'fixed'
      box.style.opacity = '0'
      document.body.append(box)
      box.select()
      let success = false
      try {
        success = document.execCommand('copy')
      } catch {}
      box.remove()
      toast(success ? name + '已复制' : '请选中并手动复制 ' + value)
    }
  }
  return {
    hasSessionHint,
    draft,
    updateDraft,
    pairFromMobile,
    enterDual,
    state,
    patch,
    setDevice,
    updateTransfer,
    setPrefs,
    client,
    route,
    modal,
    setModal,
    close,
    go,
    request,
    authorize,
    saveDemoDevice,
    byID,
    validateID,
    copy,
    message,
    toast,
    devices,
    recentDevices,
    self,
    primary,
    current,
    remote,
    start,
    disconnect,
    send,
    reset,
    active,
    wide,
    setWide,
    expanded,
    setExpanded,
  }
}
const OrbitContext = createContext<ReturnType<typeof useOrbitState> | null>(null)
export function Provider({ children }: { children: React.ReactNode }) {
  const value = useOrbitState()
  return <OrbitContext.Provider value={value}>{children}</OrbitContext.Provider>
}
export function useOrbit() {
  const ctx = useContext(OrbitContext)
  if (!ctx) throw new Error('未初始化演示状态')
  return ctx
}
