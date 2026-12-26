import React, { useEffect, useRef, useState } from 'react'
import {
  Check,
  ChevronLeft,
  ChevronRight,
  Download,
  Folder,
  Maximize2,
  Minus,
  Pause,
  Play,
  Search,
  StickyNote,
  Wifi,
  X,
} from 'lucide-react'
import { AppGlyph, Battery, FileGlyph, FolderArt, OSIcon, Scenery } from './art'
import {
  art,
  clockText,
  defaultNote,
  photos,
  remoteLibrary,
  type Picture,
  type RemoteFile,
  type Device,
} from './data'
import { FileContent } from './documents'
import { useOrbit } from './state'

export type DeskApp = 'files' | 'notes' | 'photos' | 'settings' | 'preview' | 'music'
const names: Record<DeskApp, string> = {
  files: '项目资料',
  notes: '出发清单',
  photos: '照片',
  settings: '桌面背景',
  preview: '文件预览',
  music: '音乐',
}
const apps: DeskApp[] = ['files', 'photos', 'notes', 'music', 'settings']
type Point = { x: number; y: number }
interface DeskProps {
  device: Device
  app: DeskApp | null
  open: (id: DeskApp | null) => void
  mirror: boolean
  workspace: ReturnType<typeof useDesktopState>
  onFile: (id?: string) => void
  point: (x: number, y: number) => Point
  size: () => { w: number; h: number }
}

export function DesktopIcons({ open, covered }: { open: (v: DeskApp) => void; covered: boolean }) {
  return (
    <div className={'desk-icons' + (covered ? ' behind-window' : '')}>
      <button onClick={() => open('files')}>
        <FolderArt />
        <span>项目资料</span>
      </button>
      <button onClick={() => open('notes')}>
        <AppGlyph id="notes" />
        <span>出发清单</span>
      </button>
      <button onClick={() => open('photos')}>
        <span className="pic-icon">
          <Scenery pic="island" />
        </span>
        <span>海岛照片</span>
      </button>
    </div>
  )
}
export function SystemBar({ os, app, active }: { os: Device['os']; app: DeskApp | null; active: boolean }) {
  const [time, setTime] = useState(clockText())
  useEffect(() => {
    const handle = window.setInterval(() => setTime(clockText()), 12000)
    return () => clearInterval(handle)
  }, [])
  return (
    <div className="system-bar" aria-hidden="true">
      <OSIcon os={os} size={13} />
      <b>{app && active ? names[app] : os === 'macOS' ? '访达' : '桌面'}</b>
      <i />
      <Wifi size={14} />
      <Battery />
      <b>{time}</b>
    </div>
  )
}
function usePlayer(sound: boolean, setSound: (v: boolean) => void, app: DeskApp | null) {
  const [playing, setPlaying] = useState(false)
  const [part, setPart] = useState(0)
  const { toast } = useOrbit()
  const audio = useRef<AudioContext | null>(null)
  const current = useRef(0)
  function toggle() {
    if (playing) {
      setPlaying(false)
      return
    }
    if (!sound) setSound(true)
    try {
      if (!audio.current) audio.current = new AudioContext()
      void audio.current.resume()
      setPlaying(true)
    } catch {
      toast('当前浏览器无法播放演示声音')
    }
  }
  useEffect(() => {
    const ctx = audio.current
    if (!ctx || !playing || !sound) return
    const gain = ctx.createGain()
    gain.gain.value = 0.115
    gain.connect(ctx.destination)
    const melody = [
      659.26, 587.33, 493.88, 392, 440, 493.88, 587.33, 0, 493.88, 440, 392, 329.63, 293.66, 329.63, 392, 0,
      440, 493.88, 523.25, 659.26, 587.33, 493.88, 440, 0, 392, 440, 493.88, 293.66, 329.63, 392, 392, 0,
    ]
    function note() {
      const n = current.current
      if (n >= melody.length) {
        current.current = 0
        setPart(0)
        setPlaying(false)
        return
      }
      if (melody[n]) {
        const osc = ctx!.createOscillator(),
          env = ctx!.createGain(),
          t = ctx!.currentTime
        osc.type = 'sine'
        osc.frequency.value = melody[n]
        env.gain.setValueAtTime(0.001, t)
        env.gain.exponentialRampToValueAtTime(0.7, t + 0.04)
        env.gain.exponentialRampToValueAtTime(0.001, t + 0.84)
        osc.connect(env)
        env.connect(gain)
        osc.start(t)
        osc.stop(t + 0.9)
      }
      current.current += 1
      setPart(current.current)
    }
    note()
    const tick = window.setInterval(note, 420)
    return () => {
      clearInterval(tick)
      gain.disconnect()
    }
  }, [playing, sound])
  useEffect(() => {
    if (!sound) setPlaying(false)
  }, [sound])
  useEffect(() => {
    if (app !== 'music') setPlaying(false)
  }, [app])
  useEffect(
    () => () => {
      if (audio.current) void audio.current.close()
    },
    [],
  )
  return { playing, part, toggle }
}
function Song({ playing, part, toggle }: ReturnType<typeof usePlayer>) {
  return (
    <div className="song">
      <img src={art.island} alt="" />
      <div>
        <h3>海风来信</h3>
        <p>千里目 · 试听片段</p>
        <div className="song-progress">
          <i style={{ width: (part / 32) * 100 + '%' }} />
        </div>
        <button className="btn primary" onClick={toggle}>
          {playing ? <Pause size={18} /> : <Play size={18} />}
          {playing ? '暂停' : '播放'}
        </button>
      </div>
    </div>
  )
}
function DeskFiles({
  device,
  showFile,
  query,
  set,
}: {
  device: Device
  showFile: (f: RemoteFile) => void
  query: string
  set: (v: string) => void
}) {
  const { state } = useOrbit()
  const files = remoteLibrary(state, device.id)
  const view = files.filter((f) => f.name.toLowerCase().includes(query.trim().toLowerCase()))
  return (
    <div className="finder">
      <aside>
        <b>常用位置</b>
        <span>
          <Folder size={16} />
          项目资料
        </span>
      </aside>
      <div className="finder-main">
        <div className="finder-head">
          <span>{view.length} 个项目</span>
          <label>
            <Search size={14} />
            <input
              value={query}
              onChange={(e) => set(e.target.value)}
              placeholder="搜索文件"
              aria-label="搜索远程文件"
            />
          </label>
        </div>
        <div className="finder-files">
          {view.map((f) => (
            <button key={f.id} onClick={() => showFile(f)}>
              {f.kind === 'pic' ? <img alt="" src={art[f.picture!]} /> : <FileGlyph file={f} />}
              <span>{f.name}</span>
            </button>
          ))}
        </div>
        {!view.length && <p className="folder-empty">未找到文件，请换个关键词。</p>}
      </div>
    </div>
  )
}

function DeskPhotos({
  index,
  choose,
  onFile,
}: {
  index: number
  choose: (n: number) => void
  onFile: (id: string) => void
}) {
  const { state, current } = useOrbit()
  const gallery = photos.filter((p) => remoteLibrary(state, current!.id).some((f) => f.id === p.id))
  const photo = gallery[index] || gallery[0]
  return (
    <div className="gallery">
      <div className="gallery-photo">
        <img src={art[photo.picture!]} alt={photo.name} />
        <button aria-label="上一张" onClick={() => choose((index + gallery.length - 1) % gallery.length)}>
          <ChevronLeft size={20} />
        </button>
        <button aria-label="下一张" onClick={() => choose((index + 1) % gallery.length)}>
          <ChevronRight size={20} />
        </button>
      </div>
      <div className="gallery-tools">
        {gallery.map((p, i) => (
          <button key={p.id} aria-label={p.name} aria-pressed={index === i} onClick={() => choose(i)}>
            <img alt="" src={art[p.picture!]} />
          </button>
        ))}
        <span>{photo.name}</span>
        <button className="link" onClick={() => onFile(photo.id)}>
          <Download size={16} />
          取回
        </button>
      </div>
    </div>
  )
}
function DeskNotes({ device: d, mirror }: { device: Device; mirror: boolean }) {
  const { state, patch } = useOrbit()
  const memo = state.notes[d.id] ?? defaultNote
  return (
    <div className="note-app">
      <div className="note-title">
        <StickyNote size={18} />
        <b>出发清单</b>
        <span>
          <Check size={15} />
          自动保存
        </span>
      </div>
      <textarea
        id={mirror ? 'orbit-monitor-notes' : 'orbit-notes'}
        aria-label="编辑远程便签"
        value={memo}
        maxLength={4000}
        placeholder="在这里写点什么…"
        onChange={(e) => {
          const value = e.target.value
          patch((s) => ({ ...s, notes: { ...s.notes, [d.id]: value } }))
        }}
      />
    </div>
  )
}
function Backgrounds({ device: d }: { device: Device }) {
  const { setDevice } = useOrbit()
  const list: [Picture, string][] = [
    ['island', '海岛灯塔'],
    ['peak', '雪山日落'],
    ['wave', '紫色涟漪'],
    ['sky', '云端'],
  ]
  return (
    <div className="wallpaper-choices">
      {list.map(([id, name]) => (
        <button key={id} aria-pressed={d.pic === id} onClick={() => setDevice(d.id, { pic: id })}>
          <Scenery pic={id} />
          <span>
            {name}
            {d.pic === id && <Check size={16} />}
          </span>
        </button>
      ))}
    </div>
  )
}
// 两块屏幕使用同一份窗口状态与播放器，便签按设备保存。
export function useDesktopState(app: DeskApp | null, sound: boolean, setSound: (v: boolean) => void) {
  const [offset, place] = useState<Point>({ x: 0, y: 0 })
  const [maximized, max] = useState(false)
  const [minimized, min] = useState(false)
  const [photo, choosePhoto] = useState(0)
  const [preview, setPreview] = useState<RemoteFile>()
  const [query, setQuery] = useState('')
  const player = usePlayer(sound, setSound, app)
  useEffect(() => {
    min(false)
    place({ x: 0, y: 0 })
    max(false)
    setQuery('')
  }, [app])
  return {
    offset,
    place,
    maximized,
    max,
    minimized,
    min,
    photo,
    choosePhoto,
    preview,
    setPreview,
    query,
    setQuery,
    player,
  }
}
export function DesktopApps({ device: d, app, open, workspace, mirror, onFile, point, size }: DeskProps) {
  const {
    offset,
    place,
    maximized,
    max,
    minimized,
    min,
    photo,
    choosePhoto,
    preview,
    setPreview,
    query,
    setQuery,
    player,
  } = workspace
  const dragging = useRef<{ id: number; x: number; y: number } | null>(null)
  const windowRef = useRef<HTMLDivElement>(null)

  function launch(next: DeskApp | null) {
    open(next)
    min(false)
    if (!next || next !== app) {
      place({ x: 0, y: 0 })
      max(false)
    }
  }
  function showFile(f: RemoteFile) {
    if (f.kind === 'note') launch('notes')
    else if (f.kind === 'pic') {
      choosePhoto(
        Math.max(
          0,
          photos.findIndex((p) => p.id === f.id),
        ),
      )
      launch('photos')
    } else {
      setPreview(f)
      launch('preview')
    }
  }
  function startDrag(e: React.PointerEvent<HTMLDivElement>) {
    if (maximized || e.button !== 0 || (e.target as HTMLElement).closest('button')) return
    const p = point(e.clientX, e.clientY)
    const { w, h } = size()
    dragging.current = { id: e.pointerId, x: p.x - offset.x * w, y: p.y - offset.y * h }
    e.currentTarget.setPointerCapture(e.pointerId)
  }
  function move(e: React.PointerEvent<HTMLDivElement>) {
    const origin = dragging.current
    if (!origin || origin.id !== e.pointerId || !windowRef.current) return
    const p = point(e.clientX, e.clientY),
      { w, h } = size()
    const box = windowRef.current
    const maxX = Math.max(0, (w - box.offsetWidth) / 2 - 3)
    const maxY = Math.max(0, (h - box.offsetHeight) / 2 - 4)
    place({
      x: Math.max(-maxX, Math.min(maxX, p.x - origin.x)) / w,
      y: Math.max(-maxY * 0.8, Math.min(maxY * 0.74, p.y - origin.y)) / h,
    })
  }
  const apple = d.os === 'macOS'
  const visible = app && !minimized
  const { w, h } = size()
  const compact = w < 560
  const translateX = compact ? Math.min(0.028, Math.max(-0.028, offset.x)) : offset.x
  const translateY = compact ? Math.min(0.043, Math.max(-0.043, offset.y)) : offset.y
  return (
    <>
      <SystemBar os={d.os} app={app} active={!minimized} />
      {(!visible || !maximized) && <DesktopIcons open={launch} covered={!!visible} />}
      {visible && (
        <div
          className={
            'desk-window win-' +
            app +
            (maximized ? ' win-max' : '') +
            (apple ? ' apple-window' : ' other-window')
          }
          ref={windowRef}
          style={{
            transform: maximized
              ? 'translate(0,0)'
              : 'translate(' + translateX * w + 'px,' + translateY * h + 'px)',
          }}
        >
          <div
            className="desk-top"
            onPointerDown={startDrag}
            onPointerMove={move}
            onPointerUp={() => (dragging.current = null)}
            onPointerCancel={() => (dragging.current = null)}
            onDoubleClick={(e) => {
              if (!(e.target as HTMLElement).closest('button')) max(!maximized)
            }}
          >
            <div className="desk-dots">
              <button aria-label="关闭远程窗口" title="关闭" onClick={() => launch(null)}>
                <X />
              </button>
              <button aria-label="最小化远程窗口" title="最小化" onClick={() => min(true)}>
                <Minus />
              </button>
              <button
                aria-label={maximized ? '还原远程窗口' : '放大远程窗口'}
                title="缩放"
                onClick={() => max(!maximized)}
              >
                <Maximize2 />
              </button>
            </div>
            <h2>{app === 'preview' ? preview?.name : names[app!]}</h2>
            {(app === 'preview' || app === 'photos' || app === 'notes') && (
              <button className="desk-back" aria-label="返回项目资料" onClick={() => launch('files')}>
                <ChevronLeft size={16} />
                资料
              </button>
            )}
          </div>
          <div className="desk-app-content">
            {app === 'files' && <DeskFiles device={d} showFile={showFile} query={query} set={setQuery} />}
            {app === 'photos' && <DeskPhotos index={photo} choose={choosePhoto} onFile={onFile} />}
            {app === 'notes' && <DeskNotes device={d} mirror={mirror} />}
            {app === 'preview' && preview && (
              <div className="doc-window">
                <FileContent file={preview} host={d.id} />
                <button className="link" onClick={() => onFile(preview.id)}>
                  <Download size={16} />
                  取回这份文件
                </button>
              </div>
            )}
            {app === 'settings' && <Backgrounds device={d} />}
            {app === 'music' && <Song {...player} />}
          </div>
        </div>
      )}
      <div className={'desk-dock ' + (apple ? 'mac-dock' : 'win-dock') + (visible ? ' has-app' : '')}>
        {!apple && <OSIcon os={d.os} />}
        {apps.map((id) => (
          <button
            key={id}
            aria-label={'打开' + names[id]}
            title={names[id]}
            aria-pressed={app === id && !minimized}
            onClick={() => launch(id)}
          >
            <AppGlyph id={id} />
          </button>
        ))}
        <i />
        <button aria-label="远程桌面文件传输" title="文件传输" onClick={() => onFile()}>
          <AppGlyph id="orbit" />
        </button>
      </div>
    </>
  )
}
