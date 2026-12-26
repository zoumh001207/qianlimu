import React, { useEffect, useRef, useState } from 'react'
import {
  ArrowRight,
  ArrowLeftRight,
  Check,
  ChevronRight,
  CircleHelp,
  History,
  KeyRound,
  Monitor,
  MonitorSmartphone,
  MousePointer2,
  MousePointerClick,
  Plus,
  Search,
  ShieldCheck,
  Smartphone,
  UserRound,
  Wifi,
  X,
} from 'lucide-react'
import { Avatar, Battery, Plane, SignalBars } from './art'
import { DeviceCard, DeviceRow, HistoryPanel, NoResults, Preferences, Tool, TransferHub } from './common'
import { cleanID, clockText, formatID, matchesDevice } from './data'
import { useOrbit } from './state'
import { Remote } from './remote'
import { Overlays } from './overlays'
const appNav = [
  { id: 'devices', name: '设备', title: '我的设备', icon: Monitor },
  { id: 'transfers', name: '传输', title: '文件传输', icon: ArrowLeftRight },
  { id: 'history', name: '记录', title: '连接记录', icon: History },
  { id: 'profile', name: '我的', title: '我的', icon: UserRound },
]
function StatusBar() {
  const [time, setTime] = useState(clockText())
  useEffect(() => {
    const handle = window.setInterval(() => setTime(clockText()), 10000)
    return () => window.clearInterval(handle)
  }, [])
  return (
    <div className="phone-system" aria-hidden="true">
      <strong>{time}</strong>
      <span className="phone-island" />
      <span>
        <SignalBars />
        <Wifi size={16} strokeWidth={3} />
        <Battery />
      </span>
    </div>
  )
}
function AppNav() {
  const { state, go, route } = useOrbit()
  const running = state.transfers.some((t) => t.state === 'running')
  return (
    <nav className="app-nav" aria-label="手机菜单">
      {appNav.map((item) => {
        const Icon = item.icon
        return (
          <button
            key={item.id}
            onClick={() => go('app/' + item.id)}
            aria-current={route.tab === item.id ? 'page' : undefined}
          >
            <Icon size={22} />
            <span>{item.name}</span>
            {item.id === 'transfers' && running && <i />}
          </button>
        )
      })}
    </nav>
  )
}
function AppQuick() {
  const { byID, request, validateID, setModal, prefill, setPrefill } = useOrbit()
  const [value, setValue] = useState(() => formatID(prefill))
  useEffect(() => {
    if (prefill) setPrefill('')
  }, [])
  const [err, setErr] = useState('')
  const ref = useRef<HTMLInputElement>(null)
  function submit(e: React.FormEvent) {
    e.preventDefault()
    if (!value.trim()) {
      setModal({ type: 'quick' })
      return
    }
    const error = validateID(value, 'app')
    if (error) {
      setErr(error)
      ref.current?.focus()
      return
    }
    request(byID(cleanID(value))!, 'control', true, 'app')
  }
  return (
    <form className="app-quick" onSubmit={submit}>
      <svg className="mobile-trail" viewBox="0 0 230 98" fill="none" aria-hidden="true">
        <path
          d="M10 72C111 49 119 2 89 21C55 46 169 76 189 9"
          stroke="#fff"
          opacity=".45"
          strokeDasharray="3 5"
          strokeWidth="1.3"
          strokeLinecap="round"
        />
      </svg>
      <Plane white />
      <button type="button" className="quick-title" onClick={() => setModal({ type: 'quick' })}>
        快速连接
        <ChevronRight size={16} />
      </button>
      <div className="quick-field">
        <input
          aria-label="输入设备码"
          value={value}
          ref={ref}
          onChange={(e) => {
            setValue(e.target.value)
            if (err) setErr(validateID(e.target.value, 'app'))
          }}
          inputMode="numeric"
          autoComplete="off"
          maxLength={15}
          placeholder="输入 9 位演示设备码"
          aria-invalid={!!err}
          aria-describedby={err ? 'mobile-error' : undefined}
        />
        {value && (
          <Tool
            label="清空设备码"
            onClick={() => {
              setValue('')
              setErr('')
              ref.current?.focus()
            }}
          >
            <X size={15} />
          </Tool>
        )}
        <button aria-label="发起连接" className="quick-go" type="submit">
          <ArrowRight size={21} />
        </button>
      </div>
      {err && (
        <div id="mobile-error" className="app-error" role="alert">
          {err}
        </div>
      )}
    </form>
  )
}
function DeviceHome() {
  const { devices, state, setModal } = useOrbit()
  const [searching, setSearching] = useState(false)
  const [filter, setFilter] = useState(false)
  const [keyword, setKeyword] = useState('')
  const searchButton = useRef<HTMLButtonElement>(null)
  const first =
    devices.find((d) => d.id === state.events[0]?.host && d.online) ||
    devices.find((d) => d.favorite && d.online) ||
    devices[0]
  const visible = devices
    .filter((d) => (searching ? matchesDevice(d, keyword) : d.id !== first.id))
    .filter((d) => !filter || d.online)
  function openSearch() {
    setSearching(true)
  }
  function closeSearch() {
    setSearching(false)
    setKeyword('')
    requestAnimationFrame(() => searchButton.current?.focus())
  }
  return (
    <>
      {searching ? (
        <div className="mobile-top search-top">
          <div className="search">
            <Search size={18} />
            <input
              autoFocus
              type="search"
              value={keyword}
              placeholder="搜索设备名或设备码"
              aria-label="搜索设备"
              onChange={(e) => setKeyword(e.target.value)}
              onKeyDown={(e) => {
                if (e.key !== 'Escape' || e.nativeEvent.isComposing) return
                e.preventDefault()
                if (keyword) setKeyword('')
                else closeSearch()
              }}
            />
          </div>
          <button className="link" onClick={closeSearch}>
            取消
          </button>
        </div>
      ) : (
        <div className="mobile-top">
          <h1>我的设备</h1>
          <button
            ref={searchButton}
            className="icon-btn"
            aria-label="搜索设备"
            title="搜索设备"
            onClick={openSearch}
          >
            <Search size={22} />
          </button>
          <Tool label="添加设备" onClick={() => setModal({ type: 'add' })}>
            <Plus size={26} />
          </Tool>
        </div>
      )}
      {!searching && (
        <>
          <AppQuick />
          <div className="app-section">
            <h2>最近连接</h2>
            <button onClick={openSearch}>
              全部设备
              <ChevronRight size={14} />
            </button>
          </div>
          <DeviceCard device={first} large />
        </>
      )}
      <div className="app-section minor">
        <h2>
          {searching ? '全部设备' : '其他设备'}
          <span>{visible.length}</span>
        </h2>
        <button className="filter-online" aria-pressed={filter} onClick={() => setFilter(!filter)}>
          <i>{filter ? <Check size={11} /> : null}</i>只看在线
        </button>
      </div>
      {visible.length ? (
        <div className="mobile-list">
          {visible.map((d) => (
            <DeviceRow device={d} key={d.id} />
          ))}
        </div>
      ) : (
        <NoResults
          title={keyword ? '没有匹配的设备' : filter ? '暂无其他在线设备' : '暂无其他设备'}
          desc={
            keyword
              ? '检查设备名或设备码，或者重置筛选。'
              : filter
                ? '关闭“只看在线”即可查看离线设备。'
                : '点击右上角的加号添加设备。'
          }
          onClear={() => {
            setKeyword('')
            setFilter(false)
          }}
        />
      )}
    </>
  )
}
function AppProfile() {
  const { setModal } = useOrbit()
  return (
    <>
      <div className="profile-banner">
        <Avatar />
        <div>
          <b>林知夏</b>
          <small>个人空间</small>
        </div>
        <button className="btn soft small" onClick={() => setModal({ type: 'guide' })}>
          体验指南
        </button>
      </div>
      <Preferences phone />
      <p className="profile-foot">
        <ShieldCheck size={14} />
        所有操作仅在虚拟设备中演示
      </p>
    </>
  )
}
function AppScreen() {
  const { route, setModal } = useOrbit()
  return (
    <main className="mobile-app">
      <StatusBar />
      <div className="mobile-scroll" key={route.tab}>
        {route.tab === 'devices' ? (
          <DeviceHome />
        ) : (
          <>
            <div className="mobile-top">
              <h1>{appNav.find((t) => t.id === route.tab)?.title}</h1>
              <Tool label="使用帮助" onClick={() => setModal({ type: 'guide' })}>
                <CircleHelp size={22} />
              </Tool>
            </div>
            {route.tab === 'transfers' ? (
              <TransferHub />
            ) : route.tab === 'history' ? (
              <HistoryPanel />
            ) : (
              <AppProfile />
            )}
          </>
        )}
      </div>
      <AppNav />
    </main>
  )
}
function AppIntro() {
  const { request, setModal, primary } = useOrbit()
  const shortcuts = [
    {
      icon: MonitorSmartphone,
      name: '远程控制',
      desc: '连接' + primary.name + '，试试触控板',
      run: () => request(primary),
    },
    {
      icon: KeyRound,
      name: '用设备码连接',
      desc: '在手机上连接 PC 客户端',
      run: () => setModal({ type: 'quick' }),
    },
    {
      icon: ArrowLeftRight,
      name: '双向传文件',
      desc: '从电脑取回一份旅行计划',
      run: () => setModal({ type: 'transfer', device: primary, from: 'app', select: 'deck' }),
    },
  ]
  return (
    <aside className="app-intro">
      <h1>
        手机在手，
        <br />
        电脑随行<span>。</span>
      </h1>
      <div className="app-shortcuts">
        {shortcuts.map(({ icon: Icon, name, desc, run }) => (
          <button key={name} onClick={run}>
            <span>
              <Icon size={23} />
            </span>
            <span>
              <b>{name}</b>
              <small>{desc}</small>
            </span>
            <ChevronRight size={18} />
          </button>
        ))}
      </div>
    </aside>
  )
}
function RemoteIntro() {
  const { current, route, setModal } = useOrbit()
  return (
    <aside className="app-intro tips-intro">
      <h1>{route.mode === 'view' ? '仅观看' : '触控远程桌面'}</h1>
      <p>
        已连接到{current?.name}。{route.mode === 'view' ? '当前只能查看画面。' : '点图标即可打开。'}
      </p>
      {route.mode !== 'view' && (
        <div className="tip-list">
          <div>
            <MousePointer2 />
            <span>滑动触控板移动光标，轻点进行单击。</span>
          </div>
          <div>
            <Smartphone />
            <span>点击横屏，放大远程画面。</span>
          </div>
          <div>
            <ArrowLeftRight />
            <span>在底部工具栏收发文件，或打开便签。</span>
          </div>
        </div>
      )}
      <button className="btn secondary" onClick={() => setModal({ type: 'end', device: current! })}>
        断开连接
      </button>
    </aside>
  )
}
function LinkedMonitor({ setScreen }: { setScreen: (el: HTMLDivElement | null) => void }) {
  const { current, modal } = useOrbit()
  return (
    <div className="dual-computer" aria-label="联动电脑" role="region" inert={!!modal}>
      <div className="dual-title">
        <span className="ellipsis">{current?.name}</span>
        <small>
          <i className="dot" />
          双屏已连接
        </small>
      </div>
      <div className="dual-hardware">
        <div className="dual-display" ref={setScreen} />
        <div className="monitor-neck" />
        <div className="monitor-foot" />
      </div>
      <div className="dual-instruction">
        <MousePointerClick size={18} />
        <span>滑动右侧触控板移动光标，或在任一屏幕上打开文件。</span>
      </div>
    </div>
  )
}
export function MobileClient() {
  const { remote, wide, route } = useOrbit()
  const [screen, setScreen] = useState<HTMLDivElement | null>(null)
  return (
    <div
      className={'app-stage' + (wide ? ' app-wide' : '') + (remote ? ' mobile-session' : '')}
      tabIndex={-1}
      id="workspace"
    >
      {!wide &&
        (route.dual ? <LinkedMonitor setScreen={setScreen} /> : remote ? <RemoteIntro /> : <AppIntro />)}
      <section className="phone-body" aria-label="千里目手机 App">
        <div className="phone-glass">
          {remote ? (
            <Remote key={route.dual ? 'duo' : route.host + '-' + route.mode} peer={screen} />
          ) : (
            <AppScreen />
          )}
          <div className="home-bar" aria-hidden="true" />
          <Overlays embedded />
        </div>
      </section>
    </div>
  )
}
