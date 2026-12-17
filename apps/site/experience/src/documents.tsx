import { Download, ArrowRight } from 'lucide-react'
import { art, defaultNote, type RemoteFile } from './data'
import { useOrbit } from './state'

export function FileContent({ file, host }: { file: RemoteFile; host: string }) {
  const { state } = useOrbit()
  if (file.kind === 'pic')
    return (
      <div className="photo-preview">
        <img src={art[file.picture!]} alt={file.name} />
      </div>
    )
  if (file.kind === 'note') return <pre className="note-preview">{state.notes[host] ?? defaultNote}</pre>
  if (file.kind === 'table')
    return (
      <div className="sheet-preview">
        <h3>两人海岛旅行预算</h3>
        <table>
          <thead>
            <tr>
              <th>项目</th>
              <th>数量</th>
              <th>金额</th>
            </tr>
          </thead>
          <tbody>
            <tr>
              <td>往返船票</td>
              <td>2 人</td>
              <td>¥ 320</td>
            </tr>
            <tr>
              <td>民宿</td>
              <td>2 晚</td>
              <td>¥ 760</td>
            </tr>
            <tr>
              <td>餐饮</td>
              <td>3 天</td>
              <td>¥ 580</td>
            </tr>
          </tbody>
          <tfoot>
            <tr>
              <th colSpan={2}>合计</th>
              <th>¥ 1,660</th>
            </tr>
          </tfoot>
        </table>
      </div>
    )
  if (file.kind === 'slide')
    return (
      <div className="slides-preview">
        <img src={art.sky} alt="" />
        <h3>向海风出发</h3>
        <p>夏季海岛摄影项目提案</p>
      </div>
    )
  return (
    <div className="plan-preview">
      <div>
        <img src={art.island} alt="海岛灯塔" />
        <h3>海岛旅行计划</h3>
      </div>
      <section>
        <b>第一天</b>
        <span>
          码头 <ArrowRight /> 灯塔 <ArrowRight /> 海边民宿
        </span>
      </section>
      <section>
        <b>第二天</b>
        <span>
          海岸步道 <ArrowRight /> 观景台 <ArrowRight /> 沙滩
        </span>
      </section>
      <section>
        <b>第三天</b>
        <span>
          海边日出 <ArrowRight /> 老街 <ArrowRight /> 返程
        </span>
      </section>
    </div>
  )
}
export function SaveExample({ file, host }: { file: RemoteFile; host: string }) {
  const { state, toast } = useOrbit()
  if (!['pic', 'note'].includes(file.kind)) return null
  function save() {
    const link = document.createElement('a')
    link.href =
      file.kind === 'pic'
        ? art[file.picture!]
        : 'data:text/plain;charset=utf-8,' + encodeURIComponent(state.notes[host] ?? defaultNote)
    link.download = file.name
    document.body.append(link)
    link.click()
    link.remove()
    toast('已请求浏览器保存示例文件')
  }
  return (
    <button className="btn soft full" onClick={save}>
      <Download size={17} />
      保存示例文件到本机
    </button>
  )
}
