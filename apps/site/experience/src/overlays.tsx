import { offlinePage } from './offline'
import { isWebsite } from './data'
import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import {
  ArrowLeftRight,
  ArrowRight,
  ArrowUpRight,
  Check,
  ChevronRight,
  Copy,
  Download,
  Eye,
  KeyRound,
  LoaderCircle,
  LockKeyhole,
  Monitor,
  MonitorUp,
  Pencil,
  Power,
  ShieldCheck,
  Smartphone,
  Upload,
  X,
} from 'lucide-react'
import {
  cleanID,
  formatID,
  type Device,
  type Mode,
  type Client,
  extraID,
  modeLabels,
  localFiles,
  remoteLibrary,
} from './data'
import { useOrbit, type DialogState } from './state'
import { Mark, DeviceThumb, FeatureArt, features, OSIcon, type OS, FileGlyph } from './art'
import { Favorite, Online, Tool, DeviceRow, TransferItem } from './common'
import { LocalInfo, ConnectForm } from './client'
import { FileContent, SaveExample } from './documents'
import { systems } from './web'

const titles: Record<DialogState['type'], string> = {
  guide: '体验指南',
  download: '下载中心',
  quick: '用设备码连接',
  mine: '本机信息',
  add: '添加设备',
  feature: '产品功能',
  about: '关于千里目',
  device: '设备详情',
  rename: '修改设备名称',
  connect: '验证连接',
  permission: '收到连接请求',
  link: '正在连接',
  sleep: '设备已离线',
  transfer: '文件传输',
  end: '断开远程连接',
  chooseTransfer: '选择远程设备',
  removeTransfer: '取消传输',
  preview: '文件预览',
  reset: '恢复初始数据',
  clear: '清空连接记录',
}
function Guide() {
  const { primary, request, client, setModal, remote, route, close } = useOrbit()
  if (remote)
    return (
      <div className="about-copy">
        <Mark size={44} />
        <h3>远程桌面操作</h3>
        <p>
          {route.mode === 'view'
            ? '当前为仅观看会话。可以调整画质、声音或显示方向。'
            : '单击“项目资料”查看文件，点击“出发清单”编辑便签。通过工具栏传输文件、修改画质或标注屏幕。'}
        </p>
        <p>
          {route.dual
            ? '电脑与手机显示同一张桌面。滑动触控板移动光标，轻点执行单击，也可以直接在任一屏幕上操作。'
            : client === 'app'
              ? '在触控板内滑动移动光标，轻点单击。点击键盘可直接编辑便签。'
              : '按 Esc 可依次退出标注、关闭当前窗口或离开全屏。'}
        </p>
        <button className="btn primary full" onClick={close}>
          返回会话
        </button>
      </div>
    )
  const rows = [
    {
      icon: Monitor,
      name: '体验远程控制',
      text: '点开“' + primary.name + '”，打开文件夹、切换照片，在便签里写两行字。',
      action: () => request(primary),
    },
    {
      icon: KeyRound,
      name: '试试设备码连接',
      text: '使用设备码 526 918 370 和演示验证码 681429。也可在 PC 端查看本机号码，再到手机端输入。',
      action: () => setModal({ type: 'quick' }),
    },
    {
      icon: ArrowLeftRight,
      name: '在两端之间传文件',
      text: '从资料里挑选文件，试试暂停和继续。传输完成后，可以在记录里查看内容。',
      action: () => setModal({ type: 'transfer', device: primary, from: client }),
    },
  ]
  return (
    <>
      <div className="guide-head">
        <Mark size={46} />
        <div>
          <b>欢迎体验千里目</b>
          <p>电脑和手机共用一套演示数据。</p>
        </div>
      </div>
      <div className="guide-list">
        {rows.map(({ icon: Icon, name, text, action }) => (
          <button onClick={action} key={name}>
            <Icon size={22} />
            <span>
              <b>{name}</b>
              <small>{text}</small>
            </span>
            <ChevronRight size={18} />
          </button>
        ))}
      </div>
      <p className="quiet">
        <ShieldCheck size={15} />
        在浏览器内模拟。不会接入真实设备或读取本地文件。
      </p>
    </>
  )
}
function About() {
  const { close } = useOrbit()
  return (
    <div className="about-copy">
      <Mark size={62} />
      <h3>千里目</h3>
      <p>官网、PC 客户端与手机 App 的交互演示。</p>
      <p>
        所有设备、连接、画质参数与传输进度均为示例。浏览器仅在本地保存你的演示操作。无需输入真实密码或设备信息。
      </p>
      <button className="btn primary full" onClick={close}>
        知道了
      </button>
    </div>
  )
}
function DownloadDemo({ initial }: { initial?: OS }) {
  const { go, toast } = useOrbit()
  const [os, choose] = useState<OS>(
    initial || (matchMedia('(max-width:700px)').matches ? 'Android' : 'Windows'),
  )
  const phone = os === 'iOS' || os === 'Android'
  const key = phone ? 'app' : 'pc'
  const title = phone ? '手机 App' : 'PC 客户端'
  const available = os === 'Windows' || os === 'macOS' || os === 'Linux' || os === 'Android'
  const [saving, setSaving] = useState(false)
  async function save() {
    setSaving(true)
    try {
      const html = await offlinePage(key)
      const url = URL.createObjectURL(new Blob([html], { type: 'text/html;charset=utf-8' }))
      const a = document.createElement('a')
      a.download = '千里目-' + title + '-体验版.html'
      a.href = url
      document.body.appendChild(a)
      a.click()
      a.remove()
      setTimeout(() => URL.revokeObjectURL(url), 10000)
      toast('已请求浏览器保存离线体验版')
    } catch {
      toast('体验文件暂时无法保存，请检查网络后重试。')
    } finally {
      setSaving(false)
    }
  }
  return (
    <>
      <p className="dialog-desc">选择平台，体验对应的界面。</p>
      <div className="choose-os">
        {systems.map((o) => (
          <button aria-pressed={o === os} key={o} onClick={() => choose(o)}>
            <OSIcon os={o} size={25} />
            {o}
          </button>
        ))}
      </div>
      <div className="package-desc">
        <Mark size={48} />
        <span>
          <b>{title}体验版</b>
          <small>离线 HTML 文件 · 内含三端演示</small>
        </span>
      </div>
      <p className="helper">使用浏览器打开即可。此版本仅供交互体验，不包含原生安装包。</p>
      <div className="dialog-actions">
        <button className="btn secondary" disabled={saving} onClick={save}>
          <Download size={17} />
          {saving ? '正在打包…' : '保存体验版'}
        </button>
        <button className="btn primary" onClick={() => go(key)}>
          直接体验
          <ArrowRight size={17} />
        </button>
      </div>
      {isWebsite && (
        <a className="package-channel" href={available ? '/download/#' + os.toLowerCase() : '/download/'}>
          {available ? '下载 ' + os + ' 客户端' : '查看已发布的客户端'} <ArrowUpRight size={16} />
        </a>
      )}
    </>
  )
}
function Feature({ index }: { index: number }) {
  const { go, request, primary, setModal } = useOrbit()
  const f = features[index]
  const action = [
    () => request(primary),
    () => go('app'),
    () => setModal({ type: 'transfer', device: primary, from: 'pc' }),
    () => go('pc/settings'),
  ][index]
  return (
    <div className="about-copy">
      <FeatureArt index={index} />
      <h3>{f.name}</h3>
      <p>{f.detail}</p>
      <button className="btn primary full" onClick={action}>
        {f.action}
        <ArrowRight size={17} />
      </button>
    </div>
  )
}
function Confirm({
  text,
  yes,
  onYes,
  danger = true,
  no = '取消',
  onNo,
}: {
  text: string
  yes: string
  onYes: () => void
  danger?: boolean
  no?: string
  onNo?: () => void
}) {
  const { close } = useOrbit()
  return (
    <>
      <p className="confirm-copy">{text}</p>
      <div className="dialog-actions">
        <button className="btn secondary" onClick={onNo || close}>
          {no}
        </button>
        <button className={'btn ' + (danger ? 'danger' : 'primary')} onClick={onYes}>
          {yes}
        </button>
      </div>
    </>
  )
}
function AddDevice() {
  const { validateID, byID, state, request, setModal } = useOrbit()
  const [id, setID] = useState('')
  const [name, setName] = useState('')
  const [err, setErr] = useState('')
  const guest = state.devices.some((d) => d.id === extraID)
  function submit(e: React.FormEvent) {
    e.preventDefault()
    const code = cleanID(id)
    const error = validateID(code)
    if (error) {
      setErr(error)
      return
    }
    if (state.devices.some((d) => d.id === code)) {
      setErr('设备已经在列表中，可以直接连接。')
      return
    }
    const target = byID(code)!
    request({ ...target, name: name.trim() || target.name }, 'control', true)
  }
  return (
    <form className="form-stack" onSubmit={submit}>
      <p className="dialog-desc">用对方提供的设备码验证并连接。首次连接后，设备会保存在列表中。</p>
      <label>
        设备码
        <input
          placeholder="输入 9 位设备码"
          aria-label="添加设备码"
          inputMode="numeric"
          maxLength={15}
          value={id}
          onChange={(e) => {
            setID(e.target.value)
            setErr('')
          }}
        />
      </label>
      {err && (
        <p className="field-error" role="alert">
          {err}
        </p>
      )}
      <label>
        备注名（选填）
        <input
          placeholder="例如 小林的电脑"
          value={name}
          maxLength={18}
          onChange={(e) => setName(e.target.value)}
        />
      </label>
      {guest ? (
        <button
          type="button"
          className="helper-box clickable"
          onClick={() => setModal({ type: 'device', device: byID(extraID)! })}
        >
          已添加演示设备，查看详情
          <ChevronRight size={16} />
        </button>
      ) : (
        <button
          className="helper-box clickable"
          type="button"
          onClick={() => {
            setID(formatID(extraID))
            setErr('')
          }}
        >
          填入新设备码 {formatID(extraID)}
          <ArrowUpRight size={17} />
        </button>
      )}
      <button className="btn primary full">验证并连接</button>
    </form>
  )
}
function Rename({ device: d }: { device: Device }) {
  const { setDevice, setModal, toast } = useOrbit()
  const [val, setVal] = useState(d.name)
  const [err, setErr] = useState(false)
  return (
    <form
      className="form-stack"
      onSubmit={(e) => {
        e.preventDefault()
        if (!val.trim()) {
          setErr(true)
          return
        }
        setDevice(d.id, { name: val.trim() })
        setModal({ type: 'device', device: { ...d, name: val.trim() } })
        toast('设备名称已更新')
      }}
    >
      <label>
        设备名称
        <input
          value={val}
          data-focus="1"
          onChange={(e) => {
            setVal(e.target.value)
            setErr(false)
          }}
          maxLength={18}
        />
      </label>
      {err && (
        <p className="field-error" role="alert">
          请填写设备名称
        </p>
      )}
      <div className="dialog-actions">
        <button type="button" className="btn secondary" onClick={() => setModal({ type: 'device', device: d })}>
          取消
        </button>
        <button type="submit" className="btn primary">
          保存
        </button>
      </div>
    </form>
  )
}
function DeviceSummary({ device: d, tools = false }: { device: Device; tools?: boolean }) {
  const { setModal } = useOrbit()
  return (
    <div className="device-summary">
      <DeviceThumb d={d} />
      <div>
        <div>
          <b className="ellipsis">{d.name}</b>
          {tools && (
            <Tool label="重命名" onClick={() => setModal({ type: 'rename', device: d })}>
              <Pencil size={15} />
            </Tool>
          )}
        </div>
        <span>
          {d.model}
          <Online device={d} />
        </span>
      </div>
      {tools && <Favorite device={d} />}
    </div>
  )
}
function DeviceDetails({ device }: { device: Device }) {
  const { request, state, byID, copy, go } = useOrbit()
  const d = byID(device.id) || device
  const blocked = d.local && !state.prefs.allow
  return (
    <>
      <DeviceSummary device={d} tools />
      <div className="detail-code">
        <span>设备码</span>
        <b>{formatID(d.id)}</b>
        <Tool label="复制设备码" onClick={() => copy(d.id)}>
          <Copy size={16} />
        </Tool>
      </div>
      {blocked ? (
        <>
          <p className="helper-box">已关闭本机连接。请到 PC 客户端的设置中允许连接本机。</p>
          <button className="btn primary full" onClick={() => go('pc/settings')}>
            打开 PC 设置
          </button>
        </>
      ) : (
        <div className="device-choices">
          <button className="btn primary full" onClick={() => request(d)}>
            <MonitorUp size={18} />
            {d.online ? '远程控制' : '唤醒设备'}
          </button>
          <div className="dialog-actions">
            <button className="btn soft" onClick={() => request(d, 'view')}>
              <Eye size={17} />
              仅观看
            </button>
            <button className="btn soft" onClick={() => request(d, 'send')}>
              <ArrowLeftRight size={17} />
              文件传输
            </button>
          </div>
        </div>
      )}
    </>
  )
}
function Authenticate({ device: d, mode, from }: { device: Device; mode: Mode; from: Client }) {
  const { request } = useOrbit()
  const [value, setValue] = useState(''),
    [err, setErr] = useState('')
  const ref = useRef<HTMLInputElement>(null)
  function submit(e: React.FormEvent) {
    e.preventDefault()
    if (value.trim() !== d.code) {
      setErr(!value ? '请输入演示验证码' : '验证码不正确，请使用下方的演示验证码')
      ref.current?.focus()
      return
    }
    request(d, mode, false, from)
  }
  return (
    <form className="form-stack" onSubmit={submit} autoComplete="off">
      <DeviceSummary device={d} />
      <div className="auth-type">
        <LockKeyhole size={16} />
        {modeLabels[mode]}
        <span>{formatID(d.id)}</span>
      </div>
      <label>
        临时验证码
        <input
          ref={ref}
          data-focus="1"
          inputMode="numeric"
          autoComplete="off"
          className="otp"
          maxLength={6}
          aria-label="临时验证码"
          aria-invalid={!!err}
          placeholder="请输入 6 位验证码"
          value={value}
          onChange={(e) => {
            setValue(e.target.value)
            setErr('')
          }}
        />
      </label>
      {err && (
        <p className="field-error" role="alert">
          {err}
        </p>
      )}
      <button
        type="button"
        className="helper-box clickable"
        onClick={() => {
          setValue(d.code)
          setErr('')
          ref.current?.focus()
        }}
      >
        填入演示验证码 {d.code}
        <ArrowUpRight size={17} />
      </button>
      <button className="btn primary full">确认连接</button>
    </form>
  )
}
function LinkInProgress({ device: d, mode, from }: { device: Device; mode: Mode; from: Client }) {
  const { start, close } = useOrbit()
  useEffect(() => {
    const timer = window.setTimeout(() => start(d, mode, from), 900)
    return () => clearTimeout(timer)
  }, [d.id, mode, from])
  return (
    <div className="linking" aria-live="polite">
      <div className="link-art">
        {from === 'pc' ? <Monitor size={33} /> : <Smartphone size={32} />}
        <span>
          <i />
          <i />
          <i />
        </span>
        <DeviceThumb d={d} />
      </div>
      <h3>正在连接{d.name}</h3>
      <p>建立模拟会话 · {modeLabels[mode]}</p>
      <button className="btn secondary full" onClick={close}>
        取消连接
      </button>
    </div>
  )
}
function SleepDevice({
  device: d,
  mode,
  from,
  validated,
}: {
  device: Device
  mode: Mode
  from: Client
  validated?: boolean
}) {
  const { setDevice, request, close } = useOrbit()
  const [loading, setLoading] = useState(false)
  useEffect(() => {
    if (!loading) return
    const timer = window.setTimeout(() => {
      setDevice(d.id, { online: true })
      request({ ...d, online: true }, mode, !validated, from)
    }, 900)
    return () => clearTimeout(timer)
  }, [loading])
  return (
    <>
      <DeviceSummary device={d} />
      <p className="confirm-copy">
        {loading ? '正在模拟唤醒，请稍候…' : '这台设备当前离线。唤醒后，可以继续这次连接。'}
      </p>
      <div className="dialog-actions">
        <button className="btn secondary" onClick={close}>
          取消
        </button>
        <button className="btn primary" disabled={loading} onClick={() => setLoading(true)}>
          {loading ? <LoaderCircle className="spin" size={18} /> : <Power size={17} />}{' '}
          {loading ? '唤醒中' : '模拟唤醒'}
        </button>
      </div>
    </>
  )
}
function TransferDialog({ device: d, select }: { device: Device; select?: string }) {
  const { state, send } = useOrbit()
  const [dir, setDir] = useState<'get' | 'put'>('get')
  const [ids, pick] = useState<string[]>(select && select !== 'queue' ? [select] : [])
  const [err, setErr] = useState(false)
  const [queue, setQueue] = useState(select === 'queue')
  const library = dir === 'put' ? localFiles : remoteLibrary(state, d.id)
  const chosen = library.filter((f) => ids.includes(f.id))
  const tasks = state.transfers.filter((t) => t.host === d.id)
  function toggle(id: string) {
    pick((a) => (a.includes(id) ? a.filter((x) => x !== id) : [...a, id]))
    setErr(false)
  }
  function begin() {
    if (chosen.length === 0) {
      setErr(true)
      return
    }
    send(chosen, dir, d.id)
  }
  return (
    <div className="transfer-dialog">
      <div className="transfer-head">
        <Monitor size={17} />
        <b className="ellipsis">{d.name}</b>
        {tasks.length > 0 && (
          <button className="link" onClick={() => setQueue((v) => !v)}>
            {queue ? '选择文件' : '传输记录 (' + tasks.length + ')'}
          </button>
        )}
      </div>
      {queue ? (
        <div className="queue-list">
          {tasks.map((t) => (
            <TransferItem key={t.id} t={t} mini />
          ))}
        </div>
      ) : (
        <>
          <div className="seg transfer-tabs">
            <button
              aria-pressed={dir === 'get'}
              onClick={() => {
                setDir('get')
                pick([])
                setErr(false)
              }}
            >
              <Download size={16} />
              接收文件
            </button>
            <button
              aria-pressed={dir === 'put'}
              onClick={() => {
                setDir('put')
                pick([])
                setErr(false)
              }}
            >
              <Upload size={16} />
              发送文件
            </button>
          </div>
          <div className="pick-hint">
            <span>{dir === 'get' ? '远程电脑的文件' : '本机的示例文件'}</span>
            <button
              className="link"
              onClick={() => {
                pick(ids.length === library.length ? [] : library.map((f) => f.id))
                setErr(false)
              }}
            >
              {ids.length === library.length ? '取消全选' : '全选'}
            </button>
          </div>
          <div className="file-picks">
            {library.map((f) => (
              <button role="checkbox" aria-checked={ids.includes(f.id)} key={f.id} onClick={() => toggle(f.id)}>
                <FileGlyph file={f} />
                <span>
                  <b>{f.name}</b>
                  <small>{f.size}</small>
                </span>
                <i>{ids.includes(f.id) && <Check size={14} />}</i>
              </button>
            ))}
          </div>
          {err && (
            <p className="field-error" role="alert">
              请至少选一个文件
            </p>
          )}
          <button className="btn primary full" onClick={begin}>
            开始传输{ids.length > 0 ? ' (' + ids.length + ')' : ''}
          </button>
        </>
      )}
    </div>
  )
}
function ModalContent({ m }: { m: DialogState }) {
  const {
    patch,
    devices,
    client,
    self,
    pairFromMobile,
    request,
    authorize,
    setTransfer,
    reset,
    toast,
    close,
    disconnect,
  } = useOrbit()
  const mode = ('mode' in m && m.mode) || 'control'
  const from = ('from' in m && m.from) || client
  switch (m.type) {
    case 'guide':
      return <Guide />
    case 'about':
      return <About />
    case 'download':
      return <DownloadDemo initial={m.os} />
    case 'feature':
      return <Feature index={m.index} />
    case 'quick':
      return <ConnectForm phone />
    case 'mine':
      return (
        <>
          <LocalInfo />
          <p className="helper">在手机上输入上方设备码与验证码，即可模拟连接这台电脑。</p>
          <button className="btn primary full" onClick={pairFromMobile}>
            <Smartphone size={17} />
            用手机连接本机
          </button>
        </>
      )
    case 'add':
      return <AddDevice />
    case 'rename':
      return <Rename device={m.device} />
    case 'device':
      return <DeviceDetails device={m.device} />
    case 'connect':
      return <Authenticate device={m.device.local ? self : m.device} mode={mode} from={from} />
    case 'sleep':
      return <SleepDevice device={m.device} mode={mode} from={from} validated={m.validated} />
    case 'permission':
      return (
        <>
          <div className="helper-box">模拟被控电脑上的授权提示</div>
          <Confirm
            text={'林知夏的手机请求以“' + modeLabels[mode] + '”方式连接' + m.device.name + '。'}
            danger={false}
            no="拒绝"
            onNo={() => {
              close()
              toast('本机已拒绝这次连接')
            }}
            yes="同意连接"
            onYes={() => authorize(m.device, mode, from)}
          />
        </>
      )
    case 'link':
      return <LinkInProgress device={m.device} mode={mode} from={from} />
    case 'end':
      return (
        <Confirm
          text={'将结束与“' + m.device.name + '”的会话。便签和模拟传输记录会保留。'}
          no="继续使用"
          yes="断开连接"
          onYes={() => disconnect(m.select)}
        />
      )
    case 'chooseTransfer':
      return (
        <>
          <p className="dialog-desc">选择一台电脑，收取或发送示例文件。</p>
          <div className="choose-device">
            {devices.map((d) => (
              <DeviceRow device={d} key={d.id} onPick={() => request(d, 'send')} />
            ))}
          </div>
        </>
      )
    case 'transfer':
      return <TransferDialog device={m.device} select={m.select} />
    case 'preview':
      return (
        <>
          <p className="preview-file-name">{m.file.name}</p>
          <FileContent file={m.file} host={m.host} />
          <SaveExample file={m.file} host={m.host} />
        </>
      )
    case 'clear':
      return (
        <Confirm
          text="PC 和手机里的连接记录会一起清空。已保存的设备与文件不会受到影响。"
          yes="清空记录"
          onYes={() => {
            patch({ events: [], historyCleared: true })
            close()
            toast('已清空连接记录')
          }}
        />
      )
    case 'removeTransfer':
      return (
        <Confirm
          text="取消当前传输？之后可以在传输列表里重新开始。"
          no="保留任务"
          yes="取消传输"
          onYes={() => {
            setTransfer(m.id, { state: 'canceled' })
            close()
            toast('已取消传输')
          }}
        />
      )
    case 'reset':
      return (
        <Confirm
          text="设备、便签、传输、连接记录和偏好设置都将恢复为初始示例，当前演示中的更改会丢失。"
          yes="恢复初始数据"
          onYes={reset}
        />
      )
    default:
      return null
  }
}

export function Overlays({ embedded = false }: { embedded?: boolean }) {
  const { modal: m, close, message } = useOrbit()
  const pane = useRef<HTMLDivElement>(null)
  const wasOpen = !!m
  useLayoutEffect(() => {
    if (!wasOpen) return
    const origin = document.activeElement
    const previous = document.body.style.overflow
    const oldPadding = document.body.style.paddingRight
    if (innerWidth > document.documentElement.clientWidth)
      document.body.style.paddingRight = innerWidth - document.documentElement.clientWidth + 'px'
    document.body.style.overflow = 'hidden'
    function trap(e: KeyboardEvent) {
      if (e.key === 'Escape') {
        e.preventDefault()
        e.stopPropagation()
        close()
        return
      }
      if (e.key !== 'Tab' || !pane.current) return
      const controls = Array.from(
        pane.current.querySelectorAll<HTMLElement>(
          'button:not([disabled]),input:not([disabled]),textarea,select,[href],[tabindex="0"]',
        ),
      ).filter((n) => n.getClientRects().length)
      if (!controls.length) {
        e.preventDefault()
        pane.current.focus()
        return
      }
      const here = controls.indexOf(document.activeElement as HTMLElement)
      if (here < 0 || (!e.shiftKey && here === controls.length - 1) || (e.shiftKey && here === 0)) {
        e.preventDefault()
        controls[e.shiftKey ? controls.length - 1 : 0].focus()
      }
    }
    document.addEventListener('keydown', trap, true)
    return () => {
      document.removeEventListener('keydown', trap, true)
      document.body.style.overflow = previous
      document.body.style.paddingRight = oldPadding
      if (origin instanceof HTMLElement && origin.isConnected) origin.focus({ preventScroll: true })
    }
  }, [wasOpen])
  useLayoutEffect(() => {
    if (!pane.current || !m) return
    pane.current.scrollTop = 0
    const preferred = pane.current.querySelector<HTMLElement>('[data-focus]')
    if (preferred && !matchMedia('(pointer:coarse)').matches) preferred.focus({ preventScroll: true })
    else pane.current.focus({ preventScroll: true })
  }, [m?.type])
  return (
    <>
      {m && (
        <div
          className={'modal-layer ' + (embedded ? 'embedded' : '')}
          onMouseDown={(e) => {
            if (e.target === e.currentTarget) close()
          }}
        >
          <div
            className={'popup pop-' + m.type}
            role="dialog"
            aria-label={titles[m.type]}
            tabIndex={-1}
            aria-modal="true"
            ref={pane}
          >
            <div className="popup-title">
              {m.type !== 'link' && <h2>{titles[m.type]}</h2>}
              <Tool label="关闭对话框" onClick={close}>
                <X size={20} />
              </Tool>
            </div>
            <ModalContent key={m.type} m={m} />
          </div>
        </div>
      )}
      <div
        className={'toast-slot' + (embedded ? ' embedded' : '')}
        role="status"
        aria-live="polite"
        aria-atomic="true"
      >
        {message && <span key={message}>{message}</span>}
      </div>
    </>
  )
}
