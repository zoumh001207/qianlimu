import { useState } from 'react'
import {
  ArrowDownToLine,
  ArrowUpRight,
  Eye,
  FolderSync,
  Maximize,
  Monitor,
  MousePointer2,
  Smartphone,
} from 'lucide-react'
import { FileGlyph, FolderArt, Pointer, Scenery } from './art'
import { modeLabels, remoteFiles, type Mode } from './data'
import { useOrbit } from './state'

const choices = [
  { mode: 'control', icon: MousePointer2, hint: '试试操作桌面' },
  { mode: 'view', icon: Eye, hint: '试试仅观看' },
  { mode: 'send', icon: FolderSync, hint: '试试传文件' },
] as const

// 首屏预览与体验区用同一份设备和示例文件，切换模式本身不会发起连接。
export function Showcase() {
  const { go, request, primary } = useOrbit()
  const [mode, choose] = useState<Mode>('control')
  const selected = choices.find((item) => item.mode === mode)!
  const open = () => request(primary, mode, false, window.innerWidth < 760 ? 'app' : 'pc')
  return (
    <div className="showcase" role="group" aria-label="远程桌面交互演示">
      <div className="demo-window">
        <div className="demo-cap">
          <div className="demo-lights" aria-hidden="true">
            <i />
            <i />
            <i />
          </div>
          <strong>
            <Monitor />
            {primary.name}
          </strong>
          <span>演示</span>
        </div>
        <button className={'demo-screen screen-' + mode} onClick={open}>
          <Scenery pic="island" />
          <span className="demo-scene" key={mode} aria-hidden="true">
            {mode === 'control' && (
              <>
                <span className="demo-folder">
                  <FolderArt />
                  项目资料
                </span>
                <span className="demo-pointer">
                  <Pointer />
                  <span>我的手机</span>
                </span>
              </>
            )}
            {mode === 'view' && (
              <span className="view-hint">
                <Eye />
                仅观看 · 不会操作对方设备
              </span>
            )}
            {mode === 'send' && (
              <span className="example-files">
                <strong>从远程电脑取回文件</strong>
                {remoteFiles.slice(0, 3).map((file) => (
                  <span key={file.id}>
                    <FileGlyph file={file} />
                    {file.name}
                    <small>{file.size}</small>
                    <ArrowDownToLine />
                  </span>
                ))}
              </span>
            )}
          </span>
          <span className="demo-cta">
            <Maximize />
            {selected.hint}
            <ArrowUpRight />
          </span>
        </button>
        <div role="group" className="demo-modes" aria-label="选择演示模式">
          {choices.map(({ mode: value, icon: Icon }) => (
            <button key={value} aria-pressed={mode === value} onClick={() => choose(value)}>
              <Icon />
              {modeLabels[value]}
            </button>
          ))}
          <span className="mode-separator" />
          <button
            className="device-shortcut"
            aria-label="打开 PC 客户端"
            title="打开 PC 客户端"
            onClick={() => go('pc')}
          >
            <Monitor />
          </button>
          <button
            className="device-shortcut"
            aria-label="打开手机 App"
            title="打开手机 App"
            onClick={() => go('app')}
          >
            <Smartphone />
          </button>
        </div>
      </div>
    </div>
  )
}
