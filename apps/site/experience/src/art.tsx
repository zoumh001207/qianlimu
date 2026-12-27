import { useId } from 'react'
import { faApple, faAndroid, faLinux, faWindows, faAppStoreIos } from '@fortawesome/free-brands-svg-icons'
import {
  ArrowLeftRight,
  AudioLines,
  Compass,
  FileSpreadsheet,
  FileText,
  Folder,
  Image as ImageIcon,
  Laptop,
  LayoutGrid,
  Mail,
  Monitor,
  MonitorSmartphone,
  UserRound,
  Music2,
  Play,
  Presentation,
  Settings,
  ShieldCheck,
} from 'lucide-react'
import { art, type Device, type Picture, type RemoteFile } from './data'
import { useOrbit } from './state'

export function Mark({ size = 38 }: { size?: number }) {
  return <img className="mark" src={art.mark} alt="" width={size} height={size} aria-hidden="true" />
}
export function Brand({ small = false }: { small?: boolean }) {
  const { go, remote, current, setModal } = useOrbit()
  return (
    <button
      className={'brand' + (small ? ' compact' : '')}
      onClick={() =>
        remote && current ? setModal({ type: 'end', device: current, select: 'home' }) : go('home')
      }
      aria-label="千里目首页"
    >
      <Mark size={small ? 30 : 40} />
      <span>千里目</span>
    </button>
  )
}
export type OS = 'Windows' | 'macOS' | 'Linux' | 'Android' | 'iOS'
const logos = { Windows: faWindows, macOS: faApple, Linux: faLinux, Android: faAndroid, iOS: faAppStoreIos }
export function OSIcon({ os, size = 19 }: { os: OS; size?: number }) {
  if (os === 'Windows')
    return (
      <svg width={size} height={size} viewBox="0 0 20 20" fill="currentColor" aria-hidden="true">
        <path d="M1 1h8.4v8.4H1zm9.7 0H19v8.4h-8.3zM1 10.7h8.4V19H1zm9.7 0H19V19h-8.3z" />
      </svg>
    )
  const [w, h, , , d] = logos[os].icon
  return (
    <svg width={size} height={size} viewBox={'0 0 ' + w + ' ' + h} fill="currentColor" aria-hidden="true">
      <path d={d as string} />
    </svg>
  )
}
export function Battery() {
  return (
    <svg width="24" height="12" viewBox="0 0 27 13" fill="none" aria-hidden="true">
      <rect
        x=".65"
        y=".65"
        width="23"
        height="11.7"
        rx="3.3"
        stroke="currentColor"
        opacity=".5"
        strokeWidth="1.3"
      />
      <rect x="2.25" y="2.3" width="19.7" height="8.3" fill="currentColor" rx="1.8" />
      <path d="M25 4v5c1-1 1.3-1.8 1.3-2.5S26 5.1 25 4" fill="currentColor" />
    </svg>
  )
}
export function SignalBars() {
  return (
    <svg width="18" height="14" viewBox="0 0 20 16" fill="currentColor" aria-hidden="true">
      {[5, 8, 11, 14].map((v, i) => (
        <rect key={i} x={i * 5 + 1} y={15 - v} width="3.5" height={v} rx="1" />
      ))}
    </svg>
  )
}
export function Scenery({ pic, className = '' }: { pic: Picture; className?: string }) {
  if (pic === 'wave')
    return (
      <span aria-hidden="true" className={'wallpaper abstract ' + className}>
        <i />
        <i />
        <i />
        <i />
      </span>
    )
  return (
    <img
      className={'wallpaper ' + className}
      src={art[pic]}
      alt=""
      width="1536"
      height="1024"
      draggable={false}
    />
  )
}
export function Avatar() {
  return (
    <span className="avatar" aria-hidden="true">
      <UserRound size={22} />
    </span>
  )
}
export function DeviceThumb({ d }: { d: Device }) {
  const { client } = useOrbit()
  // 电脑端的演示设备没有保存桌面截图，列表和卡片都显示设备图标。
  if (client === 'pc') {
    return (
      <span className="device-thumb device-glyph" aria-hidden="true">
        <Laptop />
      </span>
    )
  }
  return (
    <span className={'device-thumb ' + (d.local ? 'laptop' : '')}>
      <span>
        <Scenery pic={d.pic} />
      </span>
    </span>
  )
}
export function Pointer({ className = '' }: { className?: string }) {
  return (
    <svg className={'pointer ' + className} viewBox="0 0 41 44" fill="none" aria-hidden="true">
      <path
        d="M5.5 2.7C4 1.75 2 3.15 2.45 4.98L10.7 39.8c.42 1.9 2.94 2.2 3.89.54l7.17-12.69 14.56-1.5c2.12-.2 2.78-2.95 1.1-4.12Z"
        fill="currentColor"
        stroke="#fff"
        strokeWidth="3.1"
        strokeLinejoin="round"
      />
    </svg>
  )
}
export function FolderArt() {
  const id = useId()
  return (
    <svg viewBox="0 0 64 54" className="folder-art" fill="none" aria-hidden="true">
      <defs>
        <linearGradient id={id} x1="28" y1="12" x2="30" y2="52" gradientUnits="userSpaceOnUse">
          <stop stopColor="#78ddff" />
          <stop offset="1" stopColor="#1f9dff" />
        </linearGradient>
      </defs>
      <path d="M2 6C2 3 3.5 2 7 2h16l6 6h28c3 0 5 2 5 5v32c0 3-2 5-5 5H7a5 5 0 0 1-5-5Z" fill="#1696ec" />
      <rect x="4" y="11" width="56" height="27" rx="2" fill="#def7ff" />
      <rect
        x="1"
        y="13"
        width="62"
        height="38"
        rx="5"
        fill={'url(#' + id + ')'}
        stroke="#68c2ef"
        strokeWidth=".8"
      />
    </svg>
  )
}
export function FileGlyph({ file }: { file: RemoteFile }) {
  const Icon = { pic: ImageIcon, note: FileText, pdf: FileText, slide: Presentation, table: FileSpreadsheet }[
    file.kind
  ]
  return (
    <span className={'file-glyph ' + file.kind}>
      <Icon size={21} strokeWidth={1.8} />
    </span>
  )
}
export function AppGlyph({ id }: { id: string }) {
  const Icon = {
    music: Music2,
    mail: Mail,
    browser: Compass,
    settings: Settings,
    chat: AudioLines,
    play: Play,
    grid: LayoutGrid,
    transfer: ArrowLeftRight,
  }[id]
  return (
    <span className={'app-glyph app-' + id} aria-hidden="true">
      {id === 'files' ? (
        <svg viewBox="0 0 50 50" fill="none">
          <path d="M31 0c-8 10-8 22-8 28h7c0 10 3 17 6 22H50V0Z" fill="white" />
          <path d="M13 14v5m24-5v5M12 32q13 10 26-1" stroke="#082047" strokeWidth="2.4" strokeLinecap="round" />
        </svg>
      ) : id === 'photos' ? (
        <span className="petals">
          {Array.from({ length: 8 }, (_, i) => (
            <i key={i} />
          ))}
        </span>
      ) : id === 'notes' ? (
        <span />
      ) : id === 'orbit' ? (
        <Mark />
      ) : id === 'calendar' ? (
        <b>16</b>
      ) : Icon ? (
        <Icon strokeWidth={1.8} />
      ) : null}
    </span>
  )
}
export const dockItems = ['files', 'browser', 'mail', 'photos', 'notes', 'music', 'settings', 'orbit']
export const featureIcons = [Monitor, MonitorSmartphone, Folder, ShieldCheck]
export const features = [
  {
    name: '远程控制',
    desc: '根据网络切换画质',
    detail: '进入远程桌面，随时在自动、流畅、高清和超清之间切换。网络条件变化时，也可以优先保证操作流畅。',
    action: '试试远程桌面',
  },
  {
    name: '跨设备访问',
    desc: '用手机操作电脑',
    detail:
      '用手机掌控桌面。轻点打开文件，滑动触控板移动光标，横屏查看细节。在同一个演示里，PC 和手机共用一份设备列表。',
    action: '打开手机 App',
  },
  {
    name: '双向传输',
    desc: '在两端收发文件',
    detail:
      '在本机和远端之间选取示例文件，查看实时进度，随时暂停或继续。传输完成后，可从记录里打开示例文件进行预览。',
    action: '试试传文件',
  },
  {
    name: '连接授权',
    desc: '选择观看或控制',
    detail:
      '可关闭本机连接、刷新临时验证码，或在收到连接请求时逐次确认。邀请别人查看画面时，还可以选择“仅观看”。',
    action: '查看连接设置',
  },
]
export function FeatureArt({ index }: { index: number }) {
  const id = useId()
  const c = [
    ['#81d5ff', '#2165ff', '#123cdf'],
    ['#bfacff', '#885aff', '#5222da'],
    ['#ffda83', '#ff9521', '#ed5d13'],
    ['#63ebdb', '#13bb9d', '#008168'],
  ][index]
  return (
    <svg aria-hidden="true" viewBox="0 0 80 80" className={'feature-art fa' + index} fill="none">
      <defs>
        <linearGradient id={id + 'a'} x1="12" y1="13" x2="61" y2="68" gradientUnits="userSpaceOnUse">
          <stop stopColor={c[0]} />
          <stop offset=".64" stopColor={c[1]} />
          <stop offset="1" stopColor={c[2]} />
        </linearGradient>
        <linearGradient id={id + 'b'} x1="12" y1="9" x2="65" y2="64" gradientUnits="userSpaceOnUse">
          <stop stopColor="white" stopOpacity=".83" />
          <stop offset="1" stopColor={c[0]} stopOpacity=".65" />
        </linearGradient>
      </defs>
      {index === 0 && (
        <g transform="rotate(-9 40 40)">
          <rect
            x="16"
            y="16"
            height="46"
            width="56"
            rx="10"
            fill={c[0]}
            opacity=".45"
            transform="translate(-4,-5)"
          />
          <rect x="15" y="17" height="46" width="56" rx="10" fill={'url(#' + id + 'a)'} />
          <path
            d="M46 22.5 28 42h12l-3 14L57 35H44l5-12Z"
            fill="white"
            stroke="white"
            strokeWidth="1.3"
            strokeLinejoin="round"
          />
          <path d="M6 32h12M2 41h12M7 50h12" stroke={c[0]} strokeWidth="4.3" strokeLinecap="round" />
          <path d="M22 18h41" stroke="white" opacity=".52" strokeWidth="1.3" />
        </g>
      )}
      {index === 1 && (
        <g transform="skewY(-5) translate(0 3)">
          <path d="M23 61h25M32 60v-9h8v9" stroke={c[0]} fill={c[0]} strokeWidth="4" strokeLinecap="round" />
          <rect x="6" y="14" width="56" height="40" rx="7" fill={'url(#' + id + 'a)'} />
          <rect x="10" y="18" width="48" height="31" rx="4" fill={'url(#' + id + 'b)'} />
          <path d="M11 45q15 1 30-26h12L36 47H12Z" fill="white" opacity=".25" />
          <rect
            x="43"
            y="28"
            width="27"
            height="42"
            rx="6.5"
            stroke="white"
            strokeWidth="2"
            fill={'url(#' + id + 'a)'}
          />
          <path d="M53 64h7" stroke="white" strokeWidth="2.5" strokeLinecap="round" />
        </g>
      )}
      {index === 2 && (
        <g transform="rotate(-8 40 40)">
          <path d="M9 23q0-8 8-8h15l8 8h23q7 0 7 7v26H9Z" fill={c[2]} />
          <rect x="14" y="22" width="51" height="33" rx="5" fill="#fff1c8" />
          <path d="M8 33c0-4 3-7 7-7h50q7 0 7 7l-3 25q-.5 7-8 7H19q-7 0-8-7Z" fill={'url(#' + id + 'a)'} />
          <path
            d="M26 47V36m0 0-5 5m5-5 5 5M49 42v12m0 0-5-5m5 5 5-5"
            transform="translate(3 0)"
            stroke="white"
            strokeWidth="4"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </g>
      )}
      {index === 3 && (
        <g transform="rotate(9 40 40)">
          <path d="M12 20Q27 18 40 9q14 9 28 11v15q0 24-28 36Q12 59 12 35Z" fill={'url(#' + id + 'a)'} />
          <path d="M17 25q12-3 23-10v49Q17 54 17 35Z" fill="white" opacity=".18" />
          <path
            d="m28 39 8 8 17-18"
            stroke="white"
            strokeWidth="5.7"
            strokeLinejoin="round"
            strokeLinecap="round"
          />
        </g>
      )}
    </svg>
  )
}
