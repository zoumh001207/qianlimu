import React, { useEffect, useState } from 'react'
import {
  ArrowDownLeft,
  ArrowLeftRight,
  ArrowUpRight,
  CheckCircle2,
  ChevronRight,
  SlidersHorizontal,
  UserRound,
  CircleHelp,
  Clock3,
  FolderOpen,
  Globe,
  History,
  Monitor,
  MonitorSmartphone,
  MoreHorizontal,
  Pause,
  Play,
  Plus,
  RotateCcw,
  Search,
  ShieldCheck,
  Smartphone,
  Star,
  Trash2,
  X,
} from 'lucide-react'
import { Avatar, Brand, DeviceThumb, FileGlyph, FolderArt, OSIcon } from './art'
import {
  type Device,
  type DeviceOrder,
  deviceOrders,
  historyMatcher,
  historySnapshot,
  transferCode,
  transferMatcher,
  isWebsite,
  type Quality,
  type SessionEvent,
  type Transfer,
  type Platform,
  duration,
  deviceStatus,
  formatID,
  homeID,
  mainID,
  modeLabels,
  qualityLabels,
  stamp,
} from './data'
import { useOrbit } from './state'
export function Tool({
  label,
  onClick,
  children,
  css = '',
  pressed,
  disabled = false,
}: {
  label: string
  onClick: () => void
  children: React.ReactNode
  css?: string
  pressed?: boolean
  disabled?: boolean
}) {
  return (
    <button
      type="button"
      className={'icon-btn ' + css}
      disabled={disabled}
      aria-label={label}
      aria-pressed={pressed}
      title={label}
      onClick={onClick}
    >
      {children}
    </button>
  )
}
export function Switcher() {
  const { go, route, setModal, current, remote, enterDual } = useOrbit()
  const list = [
    ['home', '官网', Globe],
    ['pc', 'PC 客户端', Monitor],
    ['app', '手机 App', Smartphone],
  ] as const
  function jump(p: Platform) {
    if (remote && current) {
      setModal({ type: 'end', device: current, select: p })
      return
    }
    go(p)
  }
  return (
    <header className="preview-bar">
      <Brand small />
      <nav className="seg preview-tabs" aria-label="切换体验端">
        {list.map(([id, label, Icon]) => (
          <button
            key={id}
            onClick={() => jump(id)}
            aria-current={!route.dual && route.platform === id ? 'page' : undefined}
            className={!route.dual && route.platform === id ? 'is-on' : ''}
          >
            <Icon size={17} />
            {label}
          </button>
        ))}
        <button
          className={'dual-tab' + (route.dual ? ' is-on' : '')}
          aria-current={route.dual ? 'page' : undefined}
          onClick={() => {
            if (remote && current && !route.dual) setModal({ type: 'end', device: current, select: 'duo' })
            else enterDual()
          }}
        >
          <MonitorSmartphone size={18} />
          双屏联动
        </button>
      </nav>
      <button
        className="plain-action preview-help"
        aria-label="体验指南"
        onClick={() => setModal({ type: 'guide' })}
      >
        <CircleHelp size={18} />
        <span>体验指南</span>
      </button>
    </header>
  )
}
export function Toggle({
  label,
  value,
  onChange,
  detail,
  disabled = false,
}: {
  label: string
  value: boolean
  onChange: (v: boolean) => void
  detail?: string
  disabled?: boolean
}) {
  return (
    <div className="setting-row">
      <div>
        <b>{label}</b>
        {detail && <small>{detail}</small>}
      </div>
      <button
        role="switch"
        aria-label={label}
        aria-checked={value}
        disabled={disabled}
        onClick={() => onChange(!value)}
        className="toggle"
      >
        <i />
      </button>
    </div>
  )
}
export function Online({ device: d }: { device: Device }) {
  const { state } = useOrbit()
  const name = deviceStatus(d, state.prefs.allow)
  return (
    <span className={'status-tag ' + (name === '在线' ? '' : 'off')}>
      <i className={'dot ' + (name === '在线' ? '' : 'off')} />
      {name}
    </span>
  )
}
export function Favorite({ device: d, onUnfavorite }: { device: Device; onUnfavorite?: () => void }) {
  const { setDevice, toast } = useOrbit()
  return (
    <Tool
      label={d.favorite ? '取消收藏' + d.name : '收藏' + d.name}
      pressed={d.favorite}
      css={'favorite ' + (d.favorite ? 'favorited' : '')}
      onClick={() => {
        setDevice(d.id, { favorite: !d.favorite })
        if (d.favorite) onUnfavorite?.()
        toast(d.favorite ? '已取消收藏' : '已收藏 ' + d.name)
      }}
    >
      <Star fill={d.favorite ? 'currentColor' : 'none'} size={18} />
    </Tool>
  )
}
export function More({ device: d }: { device: Device }) {
  const { setModal } = useOrbit()
  return (
    <Tool label={d.name + '的更多选项'} onClick={() => setModal({ type: 'device', device: d })}>
      <MoreHorizontal size={22} />
    </Tool>
  )
}
export function DeviceCard({ device: d }: { device: Device }) {
  const { request, state, draft } = useOrbit()
  const connectLabel = draft.mode === 'view' ? '仅观看' : '立即连接'
  const status = deviceStatus(d, state.prefs.allow)
  return (
    <article className={'device-card' + (d.online ? '' : ' offline')}>
      <button
        className="card-image"
        onClick={() => request(d)}
        aria-label={
          (d.online ? '连接' : '唤醒') + d.name + '，' + status + ' ' + (d.online ? connectLabel : '唤醒设备')
        }
      >
        <DeviceThumb d={d} />
        <Online device={d} />
        <span className="connect-hover">
          <span>
            {d.online ? connectLabel : '唤醒设备'}
            <ArrowUpRight size={16} />
          </span>
        </span>
      </button>
      <Favorite device={d} />
      <div className="card-bottom">
        <button className="device-caption" onClick={() => request(d)}>
          <OSIcon os={d.os} size={21} />
          <span>
            <b className="ellipsis">{d.name}</b>
            <small className="ellipsis">{d.model}</small>
          </span>
        </button>
        <More device={d} />
      </div>
    </article>
  )
}
export function DeviceRow({
  device: d,
  onPick,
  directory = false,
  onUnfavorite,
}: {
  device: Device
  onPick?: (d: Device) => void
  directory?: boolean
  onUnfavorite?: () => void
}) {
  const { request, state } = useOrbit()
  const status = deviceStatus(d, state.prefs.allow)
  const action = onPick ? '选择' : status === '已关闭连接' ? '查看' : d.online ? '连接' : '唤醒'
  const detail = directory ? formatID(d.id) : d.model
  return (
    <div className={'device-row' + (directory ? ' directory-row' : '')}>
      <button
        className="device-pick"
        onClick={() => (onPick ? onPick(d) : request(d))}
        aria-label={action + d.name + ' ' + status + ' ' + detail + (d.favorite && !onPick ? ' 已收藏' : '')}
      >
        <DeviceThumb d={d} />
        <span>
          <b className="ellipsis">{d.name}</b>
          <small>
            <Online device={d} />
            <span>{detail}</span>
          </small>
        </span>
        {onPick && <ChevronRight size={17} />}
      </button>
      {directory && <Favorite device={d} onUnfavorite={onUnfavorite} />}
      {!directory && !onPick && d.favorite && (
        <Star className="pinned-mark" size={16} fill="currentColor" aria-hidden="true" />
      )}
      {!onPick && <More device={d} />}
    </div>
  )
}
export function ModeSelect({ inline = false }: { inline?: boolean }) {
  const { draft, updateDraft, go, client } = useOrbit()
  const modes = (
    <div className="mode-select" role="group" aria-label="连接方式">
      {(['control', 'view'] as const).map((mode) => (
        <button
          type="button"
          aria-pressed={draft.mode === mode}
          onClick={() => updateDraft({ mode })}
          key={mode}
        >
          {modeLabels[mode]}
        </button>
      ))}
    </div>
  )
  if (inline) return modes
  return (
    <div className="connect-modes">
      {modes}
      <button type="button" className="transfer-link" onClick={() => go(client + '/transfers')}>
        <ArrowLeftRight size={16} />
        文件传输
      </button>
    </div>
  )
}
export function AccountEntry({ compact = false }: { compact?: boolean }) {
  const { hasSessionHint } = useOrbit()
  const title = hasSessionHint ? '账号中心' : '登录账号'
  return (
    <a
      className={compact ? 'mobile-account' : 'profile-chip'}
      aria-label={title + '（新窗口打开官网）'}
      href="/account/"
      target="_blank"
      rel="noopener noreferrer"
    >
      {compact ? <UserRound size={18} /> : <Avatar />}
      <span>
        <b>{compact ? (hasSessionHint ? '账号' : '登录') : title}</b>
        {!compact && <small>{hasSessionHint ? '管理登录设备' : '官网账号中心'}</small>}
      </span>
      {!compact && <ChevronRight size={16} />}
    </a>
  )
}
export function DeviceOrderSelect({
  order,
  onChange,
  compact = false,
}: {
  order: DeviceOrder
  onChange: (order: DeviceOrder) => void
  compact?: boolean
}) {
  return (
    <label
      className={'device-order' + (compact ? ' compact' : '')}
      data-active={order !== deviceOrders[0]}
      title={'设备排序 · ' + order}
    >
      {compact && <SlidersHorizontal size={19} aria-hidden />}
      <select aria-label="设备排序" value={order} onChange={(e) => onChange(e.target.value as DeviceOrder)}>
        {deviceOrders.map((name) => (
          <option key={name}>{name}</option>
        ))}
      </select>
    </label>
  )
}
export function ListSearch({
  label,
  hint,
  value,
  onChange,
}: {
  label: string
  hint: string
  value: string
  onChange: (value: string) => void
}) {
  const field = React.useRef<HTMLInputElement>(null)
  function reset() {
    onChange('')
    field.current?.focus()
  }
  return (
    <div className="search small">
      <Search size={16} aria-hidden />
      <input
        ref={field}
        aria-label={label}
        value={value}
        onKeyDown={(e) => {
          if (e.key === 'Escape' && !e.nativeEvent.isComposing && value) {
            e.preventDefault()
            reset()
          }
        }}
        onChange={(e) => onChange(e.target.value)}
        placeholder={hint}
      />
      {value && (
        <Tool label="清空搜索" onClick={reset}>
          <X size={15} />
        </Tool>
      )}
    </div>
  )
}
export function NoResults({ title, desc, onClear }: { title: string; desc: string; onClear?: () => void }) {
  return (
    <div className="empty-block">
      <span>
        <Search size={30} />
      </span>
      <h2>{title}</h2>
      <p>{desc}</p>
      {onClear && (
        <button className="link" onClick={onClear}>
          重置筛选
        </button>
      )}
    </div>
  )
}
export function ProfileChip() {
  const { setModal } = useOrbit()
  if (isWebsite) return <AccountEntry />
  return (
    <button className="profile-chip" aria-label="本机信息 离线体验" onClick={() => setModal({ type: 'mine' })}>
      <Avatar />
      <span>
        <b>本机信息</b>
        <small>离线体验</small>
      </span>
      <ChevronRight size={16} />
    </button>
  )
}

export function Preferences({ phone = false }: { phone?: boolean }) {
  const {
    state: { prefs },
    setPrefs,
    setModal,
  } = useOrbit()
  return (
    <div className="preferences">
      <h2>画面与声音</h2>
      <div className="setting-group">
        <div className="setting-row">
          <div>
            <b>默认画质</b>
            <small>连接远程桌面时使用</small>
          </div>
          <select
            aria-label="默认画质"
            value={prefs.quality}
            onChange={(e) => setPrefs({ quality: e.target.value as Quality })}
          >
            {Object.entries(qualityLabels).map(([key, v]) => (
              <option key={key} value={key}>
                {v}
              </option>
            ))}
          </select>
        </div>
        <Toggle
          label="远程声音"
          detail="播放远程电脑上的声音"
          value={prefs.sound}
          onChange={(sound) => setPrefs({ sound })}
        />
      </div>
      {!phone && (
        <>
          <h2>本机访问</h2>
          <div className="setting-group">
            <Toggle
              label="允许连接本机"
              detail="关闭后，其他设备无法连接这台电脑"
              value={prefs.allow}
              onChange={(allow) => setPrefs({ allow })}
            />
            <Toggle
              label="每次连接需要我确认"
              detail="在本机同意后，其他设备才能接入"
              disabled={!prefs.allow}
              value={prefs.confirm}
              onChange={(confirm) => setPrefs({ confirm })}
            />
          </div>
        </>
      )}
      <h2>关于与数据</h2>
      <div className="setting-group">
        <button className="setting-row" onClick={() => setModal({ type: 'about' })}>
          <b>关于千里目</b>
          <span>
            交互体验版
            <ChevronRight size={17} />
          </span>
        </button>
        <button className="setting-row red" onClick={() => setModal({ type: 'reset' })}>
          <b>恢复初始演示数据</b>
          <RotateCcw size={17} />
        </button>
      </div>
    </div>
  )
}
export function TransferItem({ t, mini = false }: { t: Transfer; mini?: boolean }) {
  const { byID, updateTransfer, setModal } = useOrbit()
  const d = byID(t.host)
  const receiving = t.direction === 'get'
  const running = t.state === 'running'
  const paused = t.state === 'paused'
  const done = t.state === 'done'
  const peer = (receiving ? '来自 ' : '发往 ') + (d?.name || '远程设备')
  const deviceCode = transferCode(t.host)
  const detail = running
    ? t.progress + '%'
    : paused
      ? '已暂停 · ' + t.progress + '%'
      : done
        ? '已完成'
        : '已取消'
  const Icon = receiving ? ArrowDownLeft : ArrowUpRight
  function preview() {
    if (done) setModal({ type: 'preview', host: t.host, file: t.file })
  }
  return (
    <div
      className={'transfer-item ' + t.state + (mini ? ' mini' : '')}
      role="group"
      aria-label={[t.file.name, peer, deviceCode, detail].filter(Boolean).join('，')}
    >
      <FileGlyph file={t.file} />
      <div className="task-copy">
        {done ? (
          <button className="ellipsis" onClick={preview}>
            {t.file.name}
          </button>
        ) : (
          <b className="ellipsis">{t.file.name}</b>
        )}
        <small>
          <Icon size={13} />
          <span className="ellipsis">{peer}</span>
          {deviceCode && <bdi className="task-peer-code">{deviceCode}</bdi>}
          <span className="file-length">{t.file.size}</span>
        </small>
        {(paused || running) && (
          <span
            className="task-track"
            role="progressbar"
            aria-label={t.file.name + '进度'}
            aria-valuenow={t.progress}
          >
            <span style={{ width: t.progress + '%' }} />
          </span>
        )}
      </div>
      <div className="task-status">
        {done && <CheckCircle2 size={15} />}
        <span>{detail}</span>
      </div>
      <div className="task-tools">
        {paused || running ? (
          <>
            <Tool
              label={paused ? '继续传输' : '暂停传输'}
              onClick={() => updateTransfer(t.id, paused ? 'resume' : 'pause')}
            >
              {paused ? <Play size={16} /> : <Pause size={16} />}
            </Tool>
            <Tool
              label="取消传输"
              onClick={() =>
                setModal({ type: 'removeTransfer', id: t.id, queueHost: mini ? t.host : undefined })
              }
            >
              <X size={16} />
            </Tool>
          </>
        ) : done ? (
          <Tool label={'查看' + t.file.name} onClick={preview}>
            <FolderOpen size={18} />
          </Tool>
        ) : (
          <Tool label="重新传输" onClick={() => updateTransfer(t.id, 'retry')}>
            <RotateCcw size={16} />
          </Tool>
        )}
      </div>
    </div>
  )
}
export function TransferHub() {
  const { state, setModal, byID } = useOrbit()
  const [filter, set] = useState(0)
  const [query, setQuery] = useState('')
  const matches = transferMatcher(query)
  function reset() {
    set(0)
    setQuery('')
  }
  useEffect(() => {
    if (state.transfers[0]?.state === 'running') reset()
  }, [state.transfers[0]?.id])
  // 暂停的演示任务可以继续，仍归在传输中。已取消的任务可在需关注里重新传输。
  const tabs = ['全部', '传输中', '已完成']
  if (filter === 3 || state.transfers.some((t) => t.state === 'canceled')) tabs.push('需关注')
  const list = state.transfers.filter((t) => {
    const group = t.state === 'canceled' ? 3 : t.state === 'done' ? 2 : 1
    return (filter === 0 || filter === group) && matches(t, byID(t.host))
  })
  return (
    <section className="hub">
      <div className="hub-tools transfer-tools">
        <div className="hub-tabs" aria-label="传输列表" role="group">
          {tabs.map((t, i) => (
            <button key={t} aria-pressed={filter === i} onClick={() => set(i)}>
              {t}
            </button>
          ))}
        </div>
        <button className="btn primary small" onClick={() => setModal({ type: 'chooseTransfer' })}>
          <Plus size={17} />
          新建传输
        </button>
        {state.transfers.length > 0 && (
          <ListSearch label="搜索传输" hint="文件名、设备或设备码" value={query} onChange={setQuery} />
        )}
      </div>
      {list.length ? (
        <div className="list-panel">
          {list.map((t) => (
            <TransferItem key={t.id} t={t} />
          ))}
        </div>
      ) : query.trim() && state.transfers.length > 0 ? (
        <NoResults title="没有匹配的文件" desc="换个文件名、设备名或设备码再试。" onClear={reset} />
      ) : filter === 3 ? (
        <NoResults title="没有需要关注的传输" desc="已取消的文件可在此重新传输。" onClear={reset} />
      ) : (
        <div className="empty-block">
          <span className="big-folder">
            <FolderArt />
          </span>
          <h2>{filter === 0 ? '还没有传输记录' : filter === 1 ? '目前没有传输任务' : '还没有已完成的文件'}</h2>
          <p>在本机与远程电脑之间收发示例文件</p>
          <button className="btn soft" onClick={() => setModal({ type: 'chooseTransfer' })}>
            <ArrowLeftRight size={17} />
            选择设备传文件
          </button>
        </div>
      )}
    </section>
  )
}
export function HistoryPanel() {
  const { state, request, setModal, byID, client } = useOrbit()
  const [filter, setFilter] = useState(0)
  const [sample] = useState<SessionEvent[]>(() => [
    {
      id: 'eg1',
      host: mainID,
      mode: 'control',
      start: Date.now() - 55 * 60 * 1000,
      seconds: 1783,
      from: 'app',
    },
    { id: 'eg2', host: homeID, mode: 'view', start: Date.now() - 5.8 * 3600 * 1000, seconds: 653, from: 'pc' },
    {
      id: 'eg3',
      host: mainID,
      mode: 'control',
      start: Date.now() - 28 * 3600 * 1000,
      seconds: 4312,
      from: 'pc',
    },
  ])
  const list = [...state.events, ...(state.historyCleared ? [] : sample)].filter((e) => byID(e.host))
  const [query, setQuery] = useState('')
  const matches = historyMatcher(query)
  const scoped = filter !== 0 || !!query.trim()
  const filtered = list.filter(
    (e) => (filter === 0 || e.from === (filter === 1 ? 'pc' : 'app')) && matches(e, byID(e.host)!),
  )
  function reset() {
    setFilter(0)
    setQuery('')
  }
  // 另一端清空了全部记录时，下一次连接不应被旧条件隐藏。
  useEffect(() => {
    if (!list.length) reset()
  }, [list.length])
  return (
    <section className="hub">
      <div className="hub-tools history-tools">
        <div className="hub-tabs" role="group" aria-label="按连接来源筛选">
          {['全部', '电脑端', '手机端'].map((v, i) => (
            <button key={i} aria-pressed={filter === i} onClick={() => setFilter(i)}>
              {v}
            </button>
          ))}
        </div>
        {list.length > 0 && (
          <>
            <ListSearch label="搜索连接记录" hint="设备、设备码或连接方式" value={query} onChange={setQuery} />
            {scoped ? (
              <button className="plain-action reset-history" onClick={reset}>
                重置筛选
              </button>
            ) : (
              <button
                className="plain-action"
                onClick={() =>
                  setModal({ type: 'clear', snapshot: historySnapshot(state), count: list.length })
                }
              >
                <Trash2 size={15} aria-hidden />
                清空记录
              </button>
            )}
          </>
        )}
      </div>
      {scoped && list.length > 0 && (
        <p className="history-count" role="status">
          匹配 {filtered.length} 条，共 {list.length} 条记录
        </p>
      )}
      {filtered.length ? (
        <div className="list-panel">
          {filtered.map((e) => {
            const d = byID(e.host)!
            return (
              <div className="event-row" key={e.id}>
                <DeviceThumb d={d} />
                <div className="event-name">
                  <b className="ellipsis">{d.name}</b>
                  <small className="event-code">{formatID(d.id)}</small>
                  <small className="event-stamp">{stamp(e.start)}</small>
                </div>
                <div className="event-detail">
                  <b>{modeLabels[e.mode]}</b>
                  <small>{e.from === 'app' ? '手机端' : '电脑端'}发起</small>
                </div>
                <span className="event-duration">
                  <Clock3 size={15} />
                  {duration(e.seconds)}
                  <span className="event-mode">{modeLabels[e.mode]}</span>
                </span>
                {client === 'pc' && d.local ? (
                  <button className="btn soft small" onClick={() => setModal({ type: 'mine' })}>
                    本机信息
                  </button>
                ) : (
                  <button className="btn soft small" onClick={() => request(d, e.mode)}>
                    重新连接
                  </button>
                )}
              </div>
            )
          })}
        </div>
      ) : list.length ? (
        <NoResults title="没有匹配的记录" desc="试试其他设备名称、设备码或连接方式。" />
      ) : (
        <div className="empty-block">
          <span>
            <History size={32} />
          </span>
          <h2>暂无连接记录</h2>
          <p>结束远控后，可以在这里查看会话时长。</p>
        </div>
      )}
    </section>
  )
}
export function DemoHint() {
  return (
    <span className="demo-hint">
      <ShieldCheck size={15} />
      仅连接演示设备
    </span>
  )
}
