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
  Star,
  UserRound,
  Wifi,
  X,
} from 'lucide-react'
import { Avatar, Battery, Scenery, SignalBars } from './art'
import {
  AccountEntry,
  DeviceRow,
  DeviceOrderSelect,
  ModeSelect,
  HistoryPanel,
  NoResults,
  Preferences,
  Tool,
  TransferHub,
} from './common'
import {
  cleanID,
  clockText,
  deviceMatcher,
  deviceStatus,
  orderDevices,
  type DeviceOrder,
  isWebsite,
} from './data'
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
  const { byID, request, validateID, setModal, draft, updateDraft } = useOrbit()
  const { value, mode } = draft
  const setValue = (value: string) => updateDraft({ value })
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
    request(byID(cleanID(value))!, mode, true, 'app')
  }
  return (
    <form className="app-quick" onSubmit={submit}>
      <Scenery pic="peak" className="connection-art" />
      <div className="quick-top">
        <button
          type="button"
          className="quick-title"
          onClick={() => {
            setErr('')
            setModal({ type: 'quick' })
          }}
        >
          快速连接
          <ChevronRight size={16} />
        </button>
        <ModeSelect inline />
      </div>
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
        <button
          aria-label={mode === 'view' ? '发起连接 · 仅观看' : '发起连接'}
          className="quick-go"
          type="submit"
        >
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
  const { devices, recentDevices, state, setModal, draft, close, toast } = useOrbit()
  const [searching, setSearching] = useState(false)
  const [order, setOrder] = useState<DeviceOrder>('在线优先')
  const [homeOnline, setHomeOnline] = useState(false)
  const [directoryOnline, setDirectoryOnline] = useState(false)
  const [favoritesOnly, setFavoritesOnly] = useState(false)
  const [keyword, setKeyword] = useState('')
  const searchButton = useRef<HTMLButtonElement>(null)
  const starFilter = useRef<HTMLButtonElement>(null)
  const first = recentDevices[0]
  const onlineOnly = searching ? directoryOnline : homeOnline
  const setOnlineOnly = searching ? setDirectoryOnline : setHomeOnline
  const starred = searching && favoritesOnly
  const noFavorites = starred && !devices.some((device) => device.favorite)
  const matches = deviceMatcher(keyword)
  const filtered = devices
    .filter((d) => (searching ? matches(d) : d.id !== first?.id))
    .filter((d) => !starred || d.favorite)
    .filter((d) => !onlineOnly || deviceStatus(d, state.prefs.allow) === '在线')
  const visible = searching ? orderDevices(filtered, order, recentDevices, state.prefs.allow) : filtered
  function clearFilters() {
    setKeyword('')
    setFavoritesOnly(false)
    setOnlineOnly(false)
  }
  function openSearch() {
    setSearching(true)
  }
  function afterSave() {
    clearFilters()
    close()
    toast('已保存设备，首次连接时需要验证')
  }
  function closeSearch() {
    setSearching(false)
    clearFilters()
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
              placeholder="名称或设备码"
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
          <DeviceOrderSelect compact order={order} onChange={setOrder} />
          <button className="link" onClick={closeSearch}>
            取消
          </button>
        </div>
      ) : (
        <div className="mobile-top">
          <h1>我的设备</h1>
          {isWebsite && <AccountEntry compact />}
          <button
            ref={searchButton}
            className="icon-btn"
            aria-label="搜索设备"
            title="搜索设备"
            onClick={openSearch}
          >
            <Search size={22} />
          </button>
          <Tool label="添加设备" onClick={() => setModal({ type: 'add', onSaved: afterSave })}>
            <Plus size={26} />
          </Tool>
        </div>
      )}
      {!searching && <AppQuick />}
      {!searching && first && (
        <>
          <div className="app-section">
            <h2>最近连接</h2>
            {draft.mode === 'view' && <span className="view-indicator">仅观看</span>}
            <button onClick={openSearch}>
              全部设备
              <ChevronRight size={14} />
            </button>
          </div>
          <div className="mobile-recent">
            <DeviceRow device={first} />
          </div>
        </>
      )}
      <div className="app-section minor">
        <h2 aria-live="polite" aria-atomic="true">
          {starred ? '收藏' : searching || !first ? '全部设备' : '其他设备'}
          <span>{visible.length}</span>
        </h2>
        {searching && (
          <button
            ref={starFilter}
            className="icon-btn filter-star"
            aria-label="只看收藏"
            title="只看收藏"
            aria-pressed={favoritesOnly}
            onClick={() => setFavoritesOnly(!favoritesOnly)}
          >
            <Star size={19} fill={favoritesOnly ? 'currentColor' : 'none'} />
          </button>
        )}
        <button className="filter-online" aria-pressed={onlineOnly} onClick={() => setOnlineOnly(!onlineOnly)}>
          <i>{onlineOnly ? <Check size={11} /> : null}</i>只看在线
        </button>
      </div>
      {visible.length ? (
        <div className="mobile-list">
          {visible.map((d) => (
            <DeviceRow
              device={d}
              key={d.id}
              directory={searching}
              onUnfavorite={starred ? () => starFilter.current?.focus({ preventScroll: true }) : undefined}
            />
          ))}
        </div>
      ) : (
        <NoResults
          title={
            noFavorites
              ? '还没有收藏'
              : keyword
                ? '没有匹配的设备'
                : onlineOnly
                  ? '暂无在线设备'
                  : '暂无其他设备'
          }
          desc={
            noFavorites
              ? '重置筛选后，点击设备旁的星标即可收藏。'
              : keyword
                ? '检查设备名或设备码，或者重置筛选。'
                : onlineOnly
                  ? '关闭“只看在线”即可查看其他设备。'
                  : '点击右上角的加号添加设备。'
          }
          onClear={keyword || onlineOnly || starred ? clearFilters : undefined}
        />
      )}
    </>
  )
}
function AppProfile() {
  const { setModal, hasSessionHint } = useOrbit()
  return (
    <>
      <div className="profile-banner">
        <Avatar />
        <div>
          <b>{isWebsite ? (hasSessionHint ? '在线体验' : '访客体验') : '离线体验'}</b>
          <small>仅使用演示数据</small>
        </div>
        {isWebsite ? (
          <AccountEntry compact />
        ) : (
          <button className="btn soft small" onClick={() => setModal({ type: 'guide' })}>
            体验指南
          </button>
        )}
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
    <div className="mobile-app">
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
    </div>
  )
}
function AppIntro() {
  const { request, setModal, primary } = useOrbit()
  const shortcuts = [
    {
      icon: MonitorSmartphone,
      name: '远程控制',
      desc: '连接' + primary.name + '，试试触控板',
      run: () => request(primary, 'control'),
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
      <div className="intro-title">
        手机在手，
        <br />
        电脑随行<span>。</span>
      </div>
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
      <div className="intro-title">{route.mode === 'view' ? '仅观看' : '触控远程桌面'}</div>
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
  const { remote, wide, route, current } = useOrbit()
  const [screen, setScreen] = useState<HTMLDivElement | null>(null)
  return (
    <main
      className={'app-stage' + (wide ? ' app-wide' : '') + (remote ? ' mobile-session' : '')}
      tabIndex={-1}
      id="workspace"
    >
      {remote && (
        <h1 className="sr-heading">
          {route.dual ? '双屏联动' : route.mode === 'view' ? '仅观看' : '触控远程桌面'} · {current?.name}
        </h1>
      )}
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
    </main>
  )
}
