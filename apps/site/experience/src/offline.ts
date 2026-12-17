// 导出时只读取随版本发布的固定资源，不读取浏览器缓存中的设备信息或账号资料。
export const publicArt: Record<string, string> = {
  mark: '/qianlimu.svg',
  island: '/orbit-island.webp',
  peak: '/orbit-peak.webp',
  sky: '/orbit-sky.webp',
  train: '/orbit-train.webp',
  family: '/orbit-family.webp',
  cafe: '/orbit-cafe.webp',
}

export function standalone(
  key: 'app' | 'pc' | 'home',
  art: Record<string, string>,
  css: string,
  script: string,
  notices: string,
) {
  const safe = (text: string) => text.replace(/<\/script/gi, '<\\/script')
  return `<!doctype html><html lang="zh-CN" data-entry="${key}"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#f4f9ff"><link rel="icon" href="${art.mark}"><title>千里目 · 近在手边</title>
<style id="theme">${css}</style></head><body><div id="root"></div>
<script type="text/plain" id="licenses">${safe(notices)}</script>
<script id="bundle">window.orbitArt=${JSON.stringify(art)};${safe(script)}</script></body></html>`
}

export async function offlinePage(key: 'pc' | 'app') {
  if (window.orbitArt) {
    return (
      '<!doctype html><html lang="zh-CN" data-entry="' +
      key +
      '"><head>' +
      document.head.innerHTML +
      '</head><body><div id="root"></div>' +
      document.getElementById('licenses')!.outerHTML +
      document.getElementById('bundle')!.outerHTML +
      '</body></html>'
    )
  }
  const get = async (url: string) => {
    const r = await fetch(url, { credentials: 'omit', redirect: 'error' })
    if (!r.ok) throw new Error('体验版资源暂时不可用')
    return r
  }
  const encode = async (url: string) => {
    const blob = await (await get(url)).blob()
    return new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result))
      reader.onerror = () => reject(reader.error)
      reader.readAsDataURL(blob)
    })
  }
  const [css, js, notices, pairs] = await Promise.all([
    get('/orbit.css').then((r) => r.text()),
    get('/orbit.js').then((r) => r.text()),
    get('/orbit-license.txt').then((r) => r.text()),
    Promise.all(Object.entries(publicArt).map(async ([key, path]) => [key, await encode(path)])),
  ])
  const art = Object.fromEntries(pairs)
  const fonts = Array.from(new Set(css.match(/\/orbit-(?:cn-\d+|manrope)\.woff2/g) ?? []))
  const fontFiles = await Promise.all(fonts.map(async (path) => [path, await encode(path)]))
  let style = css.replaceAll(publicArt.sky, art.sky)
  for (const [path, data] of fontFiles) style = style.replaceAll(path, data)
  return standalone(key, art, style, js, notices)
}
