import { readFile, writeFile, readdir, mkdir } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createRequire } from 'node:module'
import { build, transform } from 'esbuild'
process.chdir(dirname(fileURLToPath(import.meta.url)))
const require = createRequire(import.meta.url)
const read = (path) => readFile(path, 'utf8')
const file = (path) => (path === '/qianlimu.svg' ? '../../desktop/resources/brand/qianlimu.svg' : 'art' + path)
const encode = async (path, mime) => 'data:' + mime + ';base64,' + (await readFile(path)).toString('base64')
await mkdir('bundle', { recursive: true })
await mkdir('demo', { recursive: true })
const releases = JSON.parse(await read('../releases.json'))
const dl = (key, label) => {
  const { name, bytes } = releases.files[key]
  const version = name.match(/-v(\d+\.\d+\.\d+)-\d{8}\.(?:exe|zip|apk|pkg|deb)$/)?.[1]
  if (!version || (key !== 'android' && version !== releases.version)) {
    throw new Error('请核对客户端下载版本 ' + name)
  }
  return { label, file: name, version, size: (bytes / 1048576).toFixed(1) + ' MiB' }
}
const downloads = {
  Windows: [dl('portable', '便携版'), dl('installer', '安装版')],
  macOS: [dl('mac_arm', 'Apple 芯片'), dl('mac_intel', 'Intel')],
  Linux: [dl('linux_amd64', 'x86_64'), dl('linux_arm64', 'ARM64')],
  Android: [dl('android', '下载 APK')],
  iOS: [],
}
const options = {
  bundle: true,
  write: false,
  jsx: 'automatic',
  charset: 'utf8',
  legalComments: 'none',
  define: {
    'process.env.NODE_ENV': '"production"',
    __QLM_DOWNLOADS__: JSON.stringify(downloads),
  },
}
const preview = await build({
  ...options,
  entryPoints: ['src/prerender.tsx'],
  platform: 'node',
  format: 'cjs',
  packages: 'external',
})
const out = {}
Function('module', 'require', preview.outputFiles[0].text)(out, require)
const { homepage, standalone, publicArt } = out.exports
await writeFile('bundle/splash.html', homepage())
const script = (
  await build({ ...options, entryPoints: ['src/main.tsx'], minify: true, target: ['chrome108', 'safari16.4'] })
).outputFiles[0].text
await writeFile('bundle/orbit.js', script)
const fonts =
  '@font-face{font-family:Manrope;font-style:normal;font-weight:200 800;font-display:swap;src:url(/orbit-manrope.woff2) format("woff2")}' +
  (await read('art/characters.css'))
const latin = 'node_modules/@fontsource-variable/manrope/files/manrope-latin-wght-normal.woff2'
await writeFile('bundle/orbit-manrope.woff2', await readFile(latin))
const sheets = ['base', 'art', 'web', 'client', 'app', 'remote', 'shared', 'handheld', 'dual']
const style = fonts + (await Promise.all(sheets.map((k) => read('src/' + k + '.css')))).join('\n')
const css = (await transform(style, { minify: true, loader: 'css', target: 'chrome108' })).code
await writeFile('bundle/orbit.css', css)
const packages = [
  '@fontsource-variable/manrope',
  '@fontsource-variable/noto-sans-sc',
  'lucide-react',
  'react',
  'scheduler',
  'react-dom',
  '@fortawesome/free-brands-svg-icons',
]
const licenses = (
  await Promise.all(
    packages.map(async (name) => {
      const root = 'node_modules/' + name + '/'
      const license = (await readdir(root)).find((n) => /^licen[cs]e/i.test(n))
      if (!license) throw new Error('缺少许可文件 ' + name)
      return name + '\n' + (await read(root + license))
    }),
  )
).join('\n\n')
await writeFile('bundle/orbit-license.txt', licenses)
// 同一套源文件输出网站和离线体验版，两者的品牌与交互不会分叉。
const artwork = Object.fromEntries(
  await Promise.all(
    Object.entries(publicArt).map(async ([key, path]) => [
      key,
      await encode(file(path), key === 'mark' ? 'image/svg+xml' : 'image/webp'),
    ]),
  ),
)
let offlineCSS = css
  .replaceAll('/orbit-sky.webp', artwork.sky)
  .replaceAll('/orbit-manrope.woff2', await encode(latin, 'font/woff2'))
for (const path of new Set(css.match(/\/orbit-cn-\d+\.woff2/g) ?? []))
  offlineCSS = offlineCSS.replaceAll(path, await encode(file(path), 'font/woff2'))
await writeFile('demo/千里目.html', standalone('home', artwork, offlineCSS, script, licenses))
for (const [title, entry] of [
  ['PC 客户端', 'pc'],
  ['手机 App', 'app'],
  ['双屏联动', 'duo'],
]) {
  const u = './千里目.html#' + entry
  await writeFile(
    'demo/' + title + '.html',
    `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta http-equiv="refresh" content="0;url=${u}"><title>千里目 · ${title}</title><a href="${u}">体验${title}</a></html>`,
  )
}
console.log('主页资源已生成，独立体验文件 ' + resolve('demo/千里目.html'))
