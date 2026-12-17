import { renderToStaticMarkup } from 'react-dom/server'
import { Site } from './web'
import { Provider } from './state'
export { publicArt, standalone } from './offline'

// 构建时输出真实首页正文，让浏览器在下载脚本之前就能绘制首屏。
export function homepage() {
  return renderToStaticMarkup(
    <Provider>
      <Site />
    </Provider>,
  ).replace(/<link rel="preload".*?\/>/g, '')
}
