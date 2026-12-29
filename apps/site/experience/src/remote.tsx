import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import {
  ArrowLeftRight,
  Check,
  ChevronDown,
  ChevronUp,
  Eye,
  FolderOpen,
  Keyboard,
  Maximize,
  Minimize,
  MonitorCog,
  MousePointer2,
  Pencil,
  PhoneOff,
  RotateCw,
  Touchpad,
  Trash2,
  Undo2,
  Volume2,
  VolumeX,
  X,
} from 'lucide-react'
import { createPortal } from 'react-dom'
import { useOrbit } from './state'
import { type Quality, qualityLabels, qualityMeta, duration } from './data'
import { Pointer, Scenery, SignalBars } from './art'
import { Tool } from './common'
import { DesktopApps, useDesktopState, type DeskApp } from './desk'

type Point = { x: number; y: number }
type Line = { d: string; color: string }
const colors = ['#ff434b', '#ffde32', '#08eebf', '#ffffff']
function Time({ started }: { started: number }) {
  const [now, setTime] = useState(Date.now())
  useEffect(() => {
    const tick = window.setInterval(() => setTime(Date.now()), 1000)
    return () => clearInterval(tick)
  }, [])
  return <span className="session-clock">{duration(Math.max(0, Math.floor((now - started) / 1000)))}</span>
}
function QualityMenu({ pick, chosen }: { pick: (q: Quality) => void; chosen: Quality }) {
  return (
    <div className="quality-menu" role="group" aria-label="画质设置">
      <b>画面质量</b>
      {(Object.keys(qualityLabels) as Quality[]).map((q) => (
        <button key={q} aria-pressed={q === chosen} onClick={() => pick(q)}>
          <span>{qualityLabels[q]}</span>
          <small>{qualityMeta[q]}</small>
          {q === chosen && <Check size={16} />}
        </button>
      ))}
      <p>此处为演示画质，参数仅供体验。</p>
    </div>
  )
}
function TouchPad({
  move,
  click,
  disabled,
}: {
  move: (delta: Point) => void
  click: () => void
  disabled: boolean
}) {
  const origin = useRef<{ point: Point; id: number; amount: number } | null>(null)
  function onDown(e: React.PointerEvent) {
    if (e.button !== 0 || disabled) return
    origin.current = { point: { x: e.clientX, y: e.clientY }, amount: 0, id: e.pointerId }
    e.currentTarget.setPointerCapture(e.pointerId)
  }
  function onMove(e: React.PointerEvent) {
    const start = origin.current
    if (!start || start.id !== e.pointerId) return
    const dx = e.clientX - start.point.x,
      dy = e.clientY - start.point.y
    start.amount += Math.abs(dx) + Math.abs(dy)
    start.point = { x: e.clientX, y: e.clientY }
    if (start.amount > 3) move({ x: dx * 1.36, y: dy * 1.36 })
  }
  return (
    <div className="trackpad-wrap">
      <div className="pad-top">
        <span>{disabled ? '仅观看' : '触控板'}</span>
        {!disabled && (
          <span>
            <MousePointer2 size={13} />
            轻点单击，滑动移动
          </span>
        )}
      </div>
      <button
        aria-label={disabled ? '当前会话无法操作桌面' : '远程触控板，也可以直接点上方的桌面'}
        className="trackpad"
        disabled={disabled}
        onPointerDown={onDown}
        onPointerMove={onMove}
        onPointerUp={(e) => {
          if (origin.current?.id === e.pointerId && origin.current.amount < 7) click()
          origin.current = null
        }}
        onPointerCancel={() => (origin.current = null)}
        onClick={(e) => {
          if (e.detail === 0) click()
        }}
        onKeyDown={(e) => {
          const step: Record<string, Point> = {
            ArrowUp: { x: 0, y: -10 },
            ArrowDown: { x: 0, y: 10 },
            ArrowLeft: { x: -10, y: 0 },
            ArrowRight: { x: 10, y: 0 },
          }
          if (step[e.key]) {
            e.preventDefault()
            move(step[e.key])
          }
        }}
      >
        {disabled ? (
          <>
            <Eye size={28} />
            <span>当前会话无法操作桌面</span>
          </>
        ) : (
          <>
            <Touchpad size={29} />
            <span>也可以直接点上方的桌面</span>
          </>
        )}
      </button>
    </div>
  )
}
function desktopMode() {
  return window.matchMedia('(max-width:700px)').matches
}
function useCompact() {
  const [compact, setCompact] = useState(desktopMode())
  useEffect(() => {
    const resize = () => setCompact(desktopMode())
    window.addEventListener('resize', resize)
    return () => window.removeEventListener('resize', resize)
  }, [])
  return compact
}
export function Remote({ peer = null }: { peer?: HTMLDivElement | null }) {
  const {
    state,
    route,
    current,
    client,
    active,
    wide,
    setWide,
    expanded,
    setExpanded,
    setModal,
    modal,
    toast,
  } = useOrbit()
  const device = current!
  const phone = client === 'app',
    narrow = useCompact(),
    compact = phone || narrow
  const view = route.mode === 'view'
  const [app, open] = useState<DeskApp | null>(null)
  const [quality, pick] = useState<Quality>(state.prefs.quality)
  const [sound, setSound] = useState(state.prefs.sound)
  const workspace = useDesktopState(app, sound, setSound)
  const otherDesk = useRef<HTMLDivElement>(null),
    otherCursor = useRef<HTMLDivElement>(null)
  const [menu, setMenu] = useState(false),
    [tools, showTools] = useState(true)
  const [drawing, draw] = useState(false),
    [lines, setLines] = useState<Line[]>([]),
    [color, setColor] = useState(colors[0])
  const activeLine = useRef<Line | null>(null)
  const desk = useRef<HTMLDivElement>(null),
    cursor = useRef<HTMLDivElement>(null),
    qualityBox = useRef<HTMLDivElement>(null)
  const start = useRef(Date.now())
  const location = useRef<Point>({ x: -1, y: -1 })
  const [launchTime] = useState(Date.now() - 300)
  const tasks = state.transfers.filter(
    (t) => t.host === device.id && t.state !== 'canceled' && (t.state !== 'done' || t.added > launchTime),
  )
  // 同批的小文件先完成时，进度浮层仍应展示正在传输或等待继续的任务。
  const ongoing = tasks.find((t) => t.state === 'running')
  const currentTask = ongoing || tasks.find((t) => t.state === 'paused') || tasks[0]
  const newestId = tasks[0]?.id
  const [hiddenTask, hideTask] = useState('')
  const qualityText = qualityLabels[quality]
  function leave() {
    setModal({ type: 'end', device })
  }
  function zoom() {
    setMenu(false)
    if (phone) setWide(!wide)
    else if (compact) {
      setExpanded(!expanded)
      setWide(!wide)
    } else setExpanded(!expanded)
  }
  function showFiles(id?: string) {
    setMenu(false)
    if (view) {
      toast('仅观看模式下不能传输文件')
      return
    }
    setModal({ type: 'transfer', device, select: id, from: client })
  }
  function keyboard() {
    if (view) return
    setMenu(false)
    if (drawing) draw(false)
    open('notes')
    workspace.min(false)
    window.setTimeout(() => {
      document.getElementById('orbit-notes')?.focus()
    }, 80)
  }
  function switchQuality(q: Quality) {
    pick(q)
    setMenu(false)
    toast('已切换至' + qualityLabels[q] + (q === 'auto' ? '画质' : ' · ' + qualityMeta[q]))
  }
  function switchSound() {
    setSound(!sound)
    toast(sound ? '远程声音已关闭' : '远程声音已开启，可在程序坞播放音乐')
  }
  useEffect(() => {
    function key(e: KeyboardEvent) {
      if (modal || e.defaultPrevented || e.isComposing) return
      if (e.key === 'Escape') {
        e.preventDefault()
        if (menu) setMenu(false)
        else if (drawing) {
          draw(false)
          setLines([])
        } else if (app) open(null)
        else if (wide || expanded) {
          setExpanded(false)
          setWide(false)
        } else leave()
      }
      if (!view && app === 'notes' && (e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
        e.preventDefault()
        toast('便签已自动保存')
      }
    }
    function outside(e: PointerEvent) {
      if (menu && !qualityBox.current?.contains(e.target as Node)) setMenu(false)
    }
    document.addEventListener('keydown', key)
    document.addEventListener('pointerdown', outside)
    return () => {
      document.removeEventListener('keydown', key)
      document.removeEventListener('pointerdown', outside)
    }
  }, [menu, drawing, app, modal, wide, expanded, view])
  useEffect(() => {
    if (currentTask?.state !== 'done') return
    const tick = window.setTimeout(() => hideTask(newestId), 4300)
    return () => clearTimeout(tick)
  }, [newestId, currentTask?.state])
  function size(mirror = false) {
    const el = mirror ? otherDesk.current : desk.current
    return { w: el?.clientWidth || 1, h: el?.clientHeight || 1 }
  }
  function point(x: number, y: number, mirror = false) {
    const { w, h } = size(mirror),
      box = (mirror ? otherDesk : desk).current!.getBoundingClientRect()
    if (Math.abs(box.width - h) < 1 && Math.abs(box.height - w) < 1 && Math.abs(h - w) > 4)
      return { x: y - box.top, y: box.right - x }
    return { x: ((x - box.left) * w) / box.width, y: ((y - box.top) * h) / box.height }
  }
  function move(x: number, y: number, mirror = false) {
    if (!cursor.current || !desk.current || view || drawing) return
    const source = mirror ? otherDesk.current : desk.current
    const target = mirror ? desk.current : otherDesk.current
    if (!source || !source.clientWidth) return
    const { w, h } = size(mirror)
    const nx = Math.max(0, Math.min(w - 3, x)),
      ny = Math.max(0, Math.min(h - 3, y))
    const paint = (item: HTMLDivElement | null, px: number, py: number) => {
      if (!item) return
      item.style.left = px + 'px'
      item.style.top = py + 'px'
      item.classList.add('moved')
    }
    paint(mirror ? otherCursor.current : cursor.current, nx, ny)
    let tx = nx,
      ty = ny
    if (target && target.clientWidth) {
      const src = source.getBoundingClientRect(),
        dst = target.getBoundingClientRect()
      tx = (nx / w) * target.clientWidth
      ty = (ny / h) * target.clientHeight
      // 桌面和手机触控目标的大小不同，命中图标时将光标对齐到另一端对应控件。
      const sel = 'button,input,textarea'
      const node = document.elementFromPoint(src.left + nx, src.top + ny)?.closest<HTMLElement>(sel)
      if (node && source.contains(node)) {
        const index = Array.from(source.querySelectorAll(sel)).indexOf(node)
        const match = target.querySelectorAll(sel)[index] as HTMLElement | undefined
        if (match && match.offsetWidth > 0) {
          const to = match.getBoundingClientRect(),
            from = node.getBoundingClientRect()
          tx =
            to.left - dst.left + to.width * Math.min(1, Math.max(0, (src.left + nx - from.left) / from.width))
          ty = to.top - dst.top + to.height * Math.min(1, Math.max(0, (src.top + ny - from.top) / from.height))
        }
      }
      paint(mirror ? cursor.current : otherCursor.current, tx, ty)
    }
    location.current = mirror ? { x: tx, y: ty } : { x: nx, y: ny }
  }
  function delta(d: Point) {
    const { w, h } = size(),
      pos = location.current
    move((pos.x < 0 ? w * 0.535 : pos.x) + d.x, (pos.y < 0 ? h * 0.47 : pos.y) + d.y)
  }
  function clickAt() {
    if (!desk.current || view || drawing) return
    const box = desk.current.getBoundingClientRect(),
      { w, h } = size()
    const { x, y } = location.current
    const nx = x < 0 ? w * 0.535 : x,
      ny = y < 0 ? h * 0.47 : y
    const node = document.elementFromPoint(box.left + (nx * box.width) / w, box.top + (ny * box.height) / h)
    const target = node?.closest<HTMLElement>('button,input,textarea')
    if (target && desk.current.contains(target)) {
      target.focus({ preventScroll: true })
      target.click()
    } else open(null)
  }
  useLayoutEffect(() => {
    const resizer = new ResizeObserver(() => {
      const { x, y } = location.current
      if (x >= 0) {
        const { w, h } = size()
        if (x > w || y > h) move(0.51 * w, 0.49 * h)
      }
    })
    if (desk.current) resizer.observe(desk.current)
    return () => resizer.disconnect()
  }, [])
  function penPoint(e: React.PointerEvent) {
    const mirror = e.currentTarget.parentElement === otherDesk.current
    const p = point(e.clientX, e.clientY, mirror),
      { w, h } = size(mirror)
    return ((p.x / w) * 1000).toFixed(1) + ' ' + ((p.y / h) * 625).toFixed(1)
  }
  function beginLine(e: React.PointerEvent<SVGSVGElement>) {
    if (e.button !== 0) return
    const p = penPoint(e)
    const stroke = { d: 'M' + p + ' L' + p, color }
    activeLine.current = stroke
    e.currentTarget.setPointerCapture(e.pointerId)
    setLines((l) => [...l.slice(-59), stroke])
  }
  function extendLine(e: React.PointerEvent<SVGSVGElement>) {
    if (!activeLine.current) return
    const stroke = { ...activeLine.current, d: activeLine.current.d + ' L' + penPoint(e) }
    activeLine.current = stroke
    setLines((l) => [...l.slice(0, -1), stroke])
  }
  function toggleDraw() {
    draw(!drawing)
    setLines([])
    setMenu(false)
  }
  const status = (
    <div className="session-info">
      <span>
        <i className="dot" />
        <strong className="ellipsis">{device.name}</strong>
        {view && (
          <b className="view-tag">
            <Eye size={13} />
            仅观看
          </b>
        )}
      </span>
      <span className="session-stats">
        <SignalBars />
        16 ms
        <i />
        <Time started={active?.start || start.current} />
      </span>
    </div>
  )
  const qualityPicker = (
    <div className="q-control" ref={qualityBox}>
      <button
        className="bar-action"
        aria-label={'选择画质，' + qualityText}
        aria-expanded={menu}
        onClick={() => setMenu(!menu)}
      >
        <MonitorCog size={20} />
        <span>{qualityText}</span>
        {!compact && <ChevronDown size={13} />}
      </button>
      {menu && <QualityMenu chosen={quality} pick={switchQuality} />}
    </div>
  )
  const rotate = (
    <button
      className="bar-action"
      aria-label={compact ? (wide ? '竖屏' : '横屏') : expanded ? '退出全屏' : '全屏'}
      onClick={zoom}
    >
      {compact ? <RotateCw size={21} /> : expanded ? <Minimize size={19} /> : <Maximize size={19} />}
      <span>{compact ? (wide ? '竖屏' : '横屏') : expanded ? '退出全屏' : '全屏'}</span>
    </button>
  )
  const fileButton = (
    <button
      className="bar-action"
      disabled={view}
      onClick={() => showFiles()}
      aria-label={compact ? '文件传输' : '传文件，文件传输'}
    >
      <FolderOpen size={20} />
      <span>{compact ? '文件' : '传文件'}</span>
      {ongoing && <i className="indicator" />}
    </button>
  )
  const speaker = (
    <button
      className="bar-action"
      aria-pressed={sound}
      onClick={switchSound}
      aria-label={sound ? '关闭远程声音' : '静音，开启远程声音'}
    >
      {sound ? <Volume2 size={20} /> : <VolumeX size={20} />}
      <span>{sound ? '声音' : '静音'}</span>
    </button>
  )
  const pen = (
    <button disabled={view} className="bar-action" aria-pressed={drawing} onClick={toggleDraw}>
      <Pencil size={19} />
      <span>{drawing ? '结束标注' : '标注'}</span>
    </button>
  )
  const end = (
    <button className="bar-action end-session" aria-label="断开连接" onClick={leave}>
      <PhoneOff size={18} />
      <span>断开</span>
    </button>
  )
  const readOnly = () => toast('当前为仅观看模式，无法操作远程电脑')
  // 一次模拟会话可以在两个视口中操作。桌面内容共用，坐标按尺寸换算。
  function world(mirror: boolean) {
    const canvas = mirror ? otherDesk : desk
    const toLocal = (x: number, y: number) => point(x, y, mirror)
    const mirrorSize = () => size(mirror)
    function updatePointer(e: React.PointerEvent<HTMLDivElement>) {
      const p = toLocal(e.clientX, e.clientY)
      move(p.x, p.y, mirror)
    }
    return (
      <div
        className={
          'desktop-world quality-' +
          quality +
          (mirror ? ' secondary-desktop' : '') +
          (drawing ? ' drawing-now' : '') +
          (app ? ' has-window' : '')
        }
        ref={canvas}
        onPointerMove={(e) => {
          if (e.pointerType === 'mouse' && (!compact || mirror || peer) && !drawing && !view) updatePointer(e)
        }}
        onPointerDown={(e) => {
          if (view) return
          if (e.target === canvas.current) open(null)
          if (!drawing) updatePointer(e)
        }}
        onClickCapture={(e) => {
          if (view) {
            e.stopPropagation()
            e.preventDefault()
            readOnly()
          }
        }}
      >
        <Scenery pic={device.pic} className="remote-wall" />
        <DesktopApps
          device={device}
          app={app}
          open={open}
          workspace={workspace}
          onFile={showFiles}
          point={toLocal}
          size={mirrorSize}
          mirror={mirror}
        />
        <div className="remote-cursor" ref={mirror ? otherCursor : cursor}>
          <Pointer />
          <span>{view ? '对方光标' : client === 'app' ? '我的手机' : '我的电脑'}</span>
        </div>
        {drawing && (
          <svg
            className="ink-layer"
            viewBox="0 0 1000 625"
            preserveAspectRatio="none"
            aria-label="桌面标注画布"
            onPointerDown={beginLine}
            onPointerMove={extendLine}
            onPointerUp={() => (activeLine.current = null)}
            onPointerCancel={() => (activeLine.current = null)}
          >
            {lines.map((l, i) => (
              <path
                key={i}
                d={l.d}
                fill="none"
                stroke={l.color}
                strokeWidth="4.5"
                strokeLinecap="round"
                strokeLinejoin="round"
              />
            ))}
          </svg>
        )}
      </div>
    )
  }
  return (
    <div
      className={
        'session ' +
        (compact ? 'handheld' : 'workstation') +
        (wide ? ' rotated' : '') +
        (view ? ' read-only' : '') +
        (drawing ? ' drawing' : '') +
        (app ? ' has-window' : '') +
        (tools ? '' : ' bar-hidden')
      }
    >
      {compact ? (
        <div className="mobile-remote-head">
          {status}
          {end}
        </div>
      ) : (
        <div className="desktop-tools">
          {tools && (
            <div className="session-toolbar">
              {status}
              <i />
              {qualityPicker}
              {fileButton}
              {speaker}
              {pen}
              {rotate}
              <i />
              {end}
            </div>
          )}
          <button
            className="collapse-tools"
            aria-label={tools ? '收起工具栏' : '展开工具栏'}
            onClick={() => {
              showTools(!tools)
              setMenu(false)
            }}
          >
            {tools ? (
              <ChevronUp size={15} />
            ) : (
              <>
                <ChevronDown size={16} />
                {device.name}
              </>
            )}
          </button>
        </div>
      )}
      {world(false)}
      {peer && createPortal(world(true), peer)}
      {drawing && (
        <div className="ink-actions">
          <span>
            {colors.map((c, i) => (
              <button
                key={c}
                style={{ background: c }}
                aria-label={['红色', '黄色', '绿色', '白色'][i] + '画笔'}
                aria-pressed={color === c}
                onClick={() => setColor(c)}
              >
                {color === c && <Check size={14} />}
              </button>
            ))}
          </span>
          <Tool label="撤销一笔" onClick={() => setLines((l) => l.slice(0, -1))} disabled={!lines.length}>
            <Undo2 size={18} />
          </Tool>
          <Tool label="清空标注" onClick={() => setLines([])} disabled={!lines.length}>
            <Trash2 size={17} />
          </Tool>
          <button className="link" onClick={toggleDraw}>
            完成
          </button>
        </div>
      )}
      {compact && (
        <>
          {drawing ? (
            <div className="trackpad-wrap annotating">
              <div className="pad-top">
                <span>屏幕标注</span>
              </div>
              <div className="trackpad">
                <Pencil size={26} />
                <span>在上方的桌面上拖动，画出标记</span>
              </div>
            </div>
          ) : (
            <TouchPad move={delta} click={clickAt} disabled={view} />
          )}
          <div className="phone-tools">
            <button className="bar-action" aria-label="键盘输入" disabled={view} onClick={keyboard}>
              <Keyboard size={21} />
              <span>键盘</span>
            </button>
            {fileButton}
            {qualityPicker}
            {speaker}
            {pen}
            {rotate}
          </div>
        </>
      )}
      {currentTask && hiddenTask !== newestId && !view && !drawing && !menu && (
        <div className="session-transfer">
          <button onClick={() => showFiles('queue')}>
            <ArrowLeftRight size={17} />
            <span className="ellipsis">{currentTask.file.name}</span>
            <b>
              {currentTask.state === 'done'
                ? '已完成'
                : currentTask.state === 'paused'
                  ? '已暂停'
                  : currentTask.progress + '%'}
            </b>
          </button>
          <Tool label="隐藏传输进度" onClick={() => hideTask(newestId)}>
            <X size={15} />
          </Tool>
        </div>
      )}
    </div>
  )
}
