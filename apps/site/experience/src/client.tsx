import React, { useEffect, useRef, useState } from 'react'
import {
  ArrowLeftRight,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  CircleHelp,
  Copy,
  Eye,
  EyeOff,
  History,
  LayoutGrid,
  Maximize2,
  Minus,
  Monitor,
  MonitorSmartphone,
  MonitorUp,
  PanelLeft,
  Plus,
  RefreshCw,
  Settings,
  Square,
  Star,
  X,
} from 'lucide-react'
import {
  AccountEntry,
  DeviceCard,
  DeviceOrderSelect,
  ListSearch,
  DemoHint,
  Favorite,
  HistoryPanel,
  ModeSelect,
  More,
  NoResults,
  Online,
  Preferences,
  ProfileChip,
  Tool,
  TransferHub,
} from './common'
import { DeviceThumb, Mark, OSIcon } from './art'
import {
  cleanID,
  formatID,
  homeID,
  offID,
  isWebsite,
  deviceMatcher,
  orderDevices,
  type DeviceOrder,
  type Device,
} from './data'
import { useOrbit } from './state'
import { Remote } from './remote'

const pcNav = [
  { id: 'control', name: '远程控制', icon: MonitorUp },
  { id: 'devices', name: '我的设备', icon: MonitorSmartphone },
  { id: 'transfers', name: '文件传输', icon: ArrowLeftRight },
  { id: 'history', name: '连接记录', icon: History },
  { id: 'settings', name: '设置', icon: Settings },
]
function PcNavButton({ item }: { item: (typeof pcNav)[number] }) {
  const { route, go, state } = useOrbit()
  const running = state.transfers.filter((t) => t.state === 'running').length
  const Icon = item.icon
  return (
    <button
      className="pc-nav-action"
      aria-current={route.tab === item.id ? 'page' : undefined}
      onClick={() => go('pc/' + item.id)}
      title={item.name}
    >
      <Icon size={20} />
      <span>{item.name}</span>
      {item.id === 'transfers' && running > 0 && <i aria-hidden="true">{running}</i>}
    </button>
  )
}
function Sidebar() {
  const { setModal } = useOrbit()
  return (
    <aside className="pc-sidebar">
      <div className="pc-brand">
        <Mark size={32} />
        <b>千里目</b>
      </div>
      <nav aria-label="电脑客户端菜单">
        {pcNav.slice(0, -1).map((item) => (
          <PcNavButton key={item.id} item={item} />
        ))}
      </nav>
      <div className="pc-side-bottom">
        <button className="pc-nav-action" onClick={() => setModal({ type: 'guide' })} title="使用帮助">
          <CircleHelp size={20} />
          <span>使用帮助</span>
        </button>
        <PcNavButton item={pcNav[4]} />
        <ProfileChip />
      </div>
    </aside>
  )
}
export function LocalInfo() {
  const {
    self,
    state: { prefs },
    copy,
    setDevice,
    toast,
    setPrefs,
  } = useOrbit()
  const [show, setShow] = useState(false)
  function refresh() {
    const code = String(
      ((Number(self.code) - 100000 + 137421 + Math.floor(Math.random() * 370000)) % 900000) + 100000,
    )
    setDevice(self.id, { code })
    setShow(true)
    toast('临时验证码已刷新，原验证码已失效')
  }
  return (
    <div className="local-info">
      <div className="local-heading">
        <h2>本机信息</h2>
        <button
          className="allow-state"
          aria-pressed={prefs.allow}
          onClick={() => {
            setPrefs({ allow: !prefs.allow })
            toast(prefs.allow ? '已关闭本机连接' : '本机已允许连接')
          }}
          title={prefs.allow ? '点击关闭本机连接' : '点击允许连接本机'}
        >
          <i className={'dot' + (prefs.allow ? '' : ' off')} />
          {prefs.allow ? '允许连接' : '连接已关闭'}
        </button>
      </div>
      <div className="identity-block">
        <span>本机设备码</span>
        <div>
          <strong>{formatID(self.id)}</strong>
          <Tool label="复制本机设备码" onClick={() => copy(self.id)}>
            <Copy size={17} />
          </Tool>
        </div>
      </div>
      <div className="identity-block code-block">
        <span>临时验证码</span>
        <div>
          <strong className={show ? '' : 'hidden-code'}>{show ? self.code : '••••••'}</strong>
          <Tool label={show ? '隐藏验证码' : '显示验证码'} onClick={() => setShow(!show)}>
            {show ? <EyeOff size={18} /> : <Eye size={18} />}
          </Tool>
          <Tool label="复制验证码" onClick={() => copy(self.code, '验证码')}>
            <Copy size={16} />
          </Tool>
          <Tool label="刷新验证码" onClick={refresh}>
            <RefreshCw size={16} />
          </Tool>
        </div>
      </div>
    </div>
  )
}
export function ConnectForm({ phone = false }: { phone?: boolean }) {
  const { devices, request, validateID, byID, client, self, draft, updateDraft } = useOrbit()
  const { value: val, mode } = draft
  const setVal = (value: string) => updateDraft({ value })
  const [err, setErr] = useState('')
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const input = useRef<HTMLInputElement>(null)
  const choices = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    const outside = (e: PointerEvent) => {
      if (!box.current?.contains(e.target as Node)) setOpen(false)
    }
    window.addEventListener('pointerdown', outside)
    return () => window.removeEventListener('pointerdown', outside)
  }, [open])
  function navigate(e: React.KeyboardEvent<HTMLDivElement>) {
    if (e.nativeEvent.isComposing) return
    if (e.key === 'Escape' && open) {
      e.preventDefault()
      e.stopPropagation()
      setOpen(false)
      input.current?.focus()
      return
    }
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return
    e.preventDefault()
    const down = e.key === 'ArrowDown'
    setOpen(true)
    requestAnimationFrame(() => {
      const buttons = choices.current?.querySelectorAll('button')
      if (!buttons?.length) return
      const index = Array.from(buttons).findIndex((item) => item === document.activeElement)
      const next =
        index < 0
          ? down
            ? 0
            : buttons.length - 1
          : (index + (down ? 1 : -1) + buttons.length) % buttons.length
      buttons[next].focus()
    })
  }
  const validate = (s: string) => validateID(s, client)
  function submit(e: React.FormEvent) {
    e.preventDefault()
    setOpen(false)
    const error = validate(val)
    if (error) {
      setErr(error)
      input.current?.focus()
      return
    }
    request(byID(cleanID(val))!, mode, true, client)
  }
  function pick(d: Device) {
    setVal(formatID(d.id))
    setErr('')
    setOpen(false)
    input.current?.focus()
  }
  const field = 'code-input-' + (phone ? 'mobile' : 'pc')
  return (
    <form className="connect-form" onSubmit={submit} noValidate>
      {!phone && <h2>连接远程设备</h2>}
      <div
        className="device-input-wrap"
        ref={box}
        onKeyDown={navigate}
        onBlur={(e) => {
          if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) setOpen(false)
        }}
      >
        <div className={'device-input ' + (err ? 'error' : '')}>
          <input
            aria-label="远程设备码"
            autoComplete="off"
            inputMode="numeric"
            ref={input}
            placeholder="输入或选择 9 位设备码"
            value={val}
            onChange={(e) => {
              const v = e.target.value
              setVal(v)
              setOpen(false)
              if (err) setErr(validate(v))
            }}
            aria-describedby={err || !phone ? field : undefined}
            aria-invalid={!!err}
          />
          {val && (
            <Tool
              label="清空设备码"
              onClick={() => {
                setVal('')
                setErr('')
                input.current?.focus()
              }}
            >
              <X size={15} />
            </Tool>
          )}
          <button
            type="button"
            aria-label="选择演示设备码"
            title="选择演示设备码"
            aria-expanded={open}
            aria-controls={open ? field + '-choices' : undefined}
            className="icon-btn device-menu-toggle"
            onClick={() => setOpen(!open)}
          >
            {open ? <ChevronUp size={19} /> : <ChevronDown size={19} />}
          </button>
        </div>
        {err ? (
          <p className="field-error" role="alert" id={field}>
            {err}
          </p>
        ) : (
          !phone && (
            <p className="connect-tip" id={field}>
              下拉选择演示设备，无需输入真实设备码
            </p>
          )
        )}
        {open && (
          <div className="recent-list" ref={choices} id={field + '-choices'} role="group" aria-label="演示设备">
            <span>选择一台演示设备</span>
            {devices.map((d) => (
              <button key={d.id} type="button" onClick={() => pick(d)}>
                <OSIcon os={d.os} size={16} />
                <b className="ellipsis">{d.name}</b>
                <span>{formatID(d.id)}</span>
              </button>
            ))}
          </div>
        )}
      </div>
      <ModeSelect />
      {phone && (
        <div className="sample-pick">
          <span>试用设备码</span>
          {devices.slice(0, 2).map((d) => (
            <button key={d.id} type="button" onClick={() => pick(d)}>
              {formatID(d.id)}
            </button>
          ))}
          {client === 'app' && (
            <button className="sample-local" type="button" onClick={() => pick(self)}>
              <Monitor size={15} />
              PC 本机　{formatID(self.id)}
            </button>
          )}
        </div>
      )}
      <button className="btn primary full" type="submit">
        {mode === 'view' ? '发起连接 · 仅观看' : '发起连接'}
      </button>
    </form>
  )
}
function ControlPanel() {
  const { go, recentDevices, pairFromMobile, draft } = useOrbit()
  return (
    <div className="pc-home">
      <div className="pair-grid">
        <LocalInfo />
        <ConnectForm />
      </div>
      <div className="section-title">
        <h2>最近连接</h2>
        {draft.mode === 'view' && <span className="view-indicator">仅观看</span>}
        <button className="plain-action favorites-link" onClick={() => go('pc/devices/favorites')}>
          <Star size={15} />
          收藏
        </button>
        <button className="plain-action" onClick={() => go('pc/devices')}>
          全部设备
          <ChevronRight size={16} />
        </button>
      </div>
      {recentDevices.length ? (
        <div className="device-cards">
          {recentDevices.slice(0, 3).map((d) => (
            <DeviceCard device={d} key={d.id} />
          ))}
        </div>
      ) : (
        <NoResults title="还没有连接记录" desc="成功连接后，这里会显示最近的远程设备。" />
      )}
      <div className="pc-footnote">
        <DemoHint />
        <button onClick={pairFromMobile}>
          <MonitorSmartphone size={15} />
          用手机连接本机
          <ChevronRight size={15} />
        </button>
      </div>
    </div>
  )
}
const filters = [
  { label: '全部设备', key: undefined, match: () => true },
  { label: '在线', key: 'online', match: (d: Device) => d.online },
  { label: '收藏', key: 'favorites', match: (d: Device) => d.favorite },
  { label: '我的电脑', key: 'account', match: (d: Device) => d.id === homeID || d.id === offID },
]
export function DeviceLibrary() {
  const { devices, state, recentDevices, request, setModal, route, go } = useOrbit()
  const [order, setOrder] = useState<DeviceOrder>('在线优先')
  const filter = filters.find((item) => item.key === route.deviceFilter) ?? filters[0]
  const [query, setQuery] = useState('')
  const [grid, setGrid] = useState(false)
  const matches = deviceMatcher(query)
  const visible = devices.filter((d) => filter.match(d) && matches(d))
  const show =
    filter.key === 'account' ? visible : orderDevices(visible, order, recentDevices, state.prefs.allow)
  const emptyFavorites = !query && filter.key === 'favorites'
  const afterSave = () => {
    setQuery('')
    go('pc/devices')
  }
  return (
    <section className="device-library">
      <div className="hub-tools device-filter">
        <div className="hub-tabs" role="group" aria-label="筛选设备">
          {filters.map(({ label, key, match }) => {
            const count = devices.filter(match).length
            return (
              <button
                key={label}
                aria-pressed={filter.key === key}
                onClick={() => go(key ? 'pc/devices/' + key : 'pc/devices')}
              >
                {label} {count > 0 && <span>{count}</span>}
              </button>
            )
          })}
        </div>
        <div className="device-filter-actions">
          <ListSearch label="搜索设备" hint="设备名或设备码" value={query} onChange={setQuery} />
          {filter.key !== 'account' && <DeviceOrderSelect order={order} onChange={setOrder} />}
          <Tool label={grid ? '切换列表视图' : '切换网格视图'} pressed={grid} onClick={() => setGrid(!grid)}>
            {grid ? <PanelLeft size={18} /> : <LayoutGrid size={18} />}
          </Tool>
          <button className="btn primary small" onClick={() => setModal({ type: 'add', onSaved: afterSave })}>
            <Plus size={16} />
            添加设备
          </button>
        </div>
      </div>
      {show.length ? (
        grid ? (
          <div className="device-cards">
            {show.map((d) => (
              <DeviceCard key={d.id} device={d} />
            ))}
          </div>
        ) : (
          <div className="list-panel">
            {show.map((d) => (
              <div className="library-device" key={d.id}>
                <button
                  className="library-pick"
                  title={d.name + ' · ' + formatID(d.id)}
                  onClick={() => request(d)}
                >
                  <DeviceThumb d={d} />
                  <span className="event-name">
                    <b className="ellipsis">{d.name}</b>
                    <small className="library-model">{d.model}</small>
                    <small className="library-code">{formatID(d.id)}</small>
                    <Online device={d} />
                  </span>
                </button>
                <span className="list-id">{formatID(d.id)}</span>
                <Online device={d} />
                <Favorite device={d} />
                <button className="btn small soft" onClick={() => request(d)}>
                  {d.online ? '远程控制' : '唤醒设备'}
                </button>
                <More device={d} />
              </div>
            ))}
          </div>
        )
      ) : (
        <NoResults
          title={emptyFavorites ? '还没有收藏的设备' : '没有找到设备'}
          desc={
            emptyFavorites
              ? '点击设备上的星标，就能在这里快速找到它。'
              : '检查输入的名称或设备码，也可以更改筛选条件。'
          }
          onClear={() => {
            setQuery('')
            go('pc/devices')
          }}
        />
      )}
    </section>
  )
}
export function PcClient() {
  const { route, remote, expanded, setExpanded, go, current } = useOrbit()
  const [min, setMin] = useState(false)
  useEffect(() => setMin(false), [route])
  const title = pcNav.find((n) => n.id === route.tab)?.name || '远程控制'
  return (
    <main
      className={'pc-stage' + (remote ? ' session-stage' : '') + (expanded ? ' window-max' : '')}
      id="workspace"
      tabIndex={-1}
    >
      {remote && (
        <h1 className="sr-heading">
          {route.mode === 'view' ? '仅观看' : '远程控制'} · {current?.name}
        </h1>
      )}
      {!remote && min && <h1 className="sr-heading">千里目已最小化</h1>}
      {remote ? (
        <div className="pc-window remote-shell">
          <Remote key={route.host + '-' + route.mode} />
        </div>
      ) : min ? (
        <button className="minimized" onClick={() => setMin(false)}>
          <Mark size={36} />
          <span>
            <b>千里目</b>
            <small>点击还原窗口</small>
          </span>
          <Maximize2 size={18} />
        </button>
      ) : (
        <div className="pc-window">
          <Sidebar />
          <div className="pc-body">
            <div className="pc-titlebar">
              <h1>{title}</h1>
              {isWebsite && <AccountEntry compact />}
              <div className="window-tools">
                <Tool
                  label="最小化"
                  onClick={() => {
                    setMin(true)
                    setExpanded(false)
                  }}
                >
                  <Minus size={17} />
                </Tool>
                <Tool label={expanded ? '还原窗口' : '最大化'} onClick={() => setExpanded(!expanded)}>
                  <Square size={14} />
                </Tool>
                <Tool
                  label="关闭客户端"
                  css="window-close"
                  onClick={() => {
                    setExpanded(false)
                    go('home')
                  }}
                >
                  <X size={17} />
                </Tool>
              </div>
            </div>
            <div className="pc-content" key={route.tab}>
              {route.tab === 'devices' ? (
                <DeviceLibrary />
              ) : route.tab === 'transfers' ? (
                <TransferHub />
              ) : route.tab === 'history' ? (
                <HistoryPanel />
              ) : route.tab === 'settings' ? (
                <Preferences />
              ) : (
                <ControlPanel />
              )}
            </div>
          </div>
        </div>
      )}
    </main>
  )
}
