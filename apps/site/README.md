# 千里目官网

[官网](https://qlm.zoumh.com/)和[账号中心](https://qlm.zoumh.com/account/)共用项目的独立 HTTPS 入口。官网采用静态 HTML、CSS 和 JavaScript，图片、字体及脚本均由本站提供。资源来源和字体许可见[视觉资源说明](VISUALS.md)。

| 入口 | 内容 |
| --- | --- |
| [产品介绍](https://qlm.zoumh.com/) | 官网、桌面与手机交互体验、双屏联动、账号登录和内测入口 |
| [下载中心](https://qlm.zoumh.com/download/) | 自动选择系统，支持分享指定平台、查看架构与安装要求，可扫码打开安卓下载页，也可在浏览器本机核对下载文件 |
| [使用教程](https://qlm.zoumh.com/guide/) | 查找安装、连接、账号、快捷键、传文件和故障排查步骤，可直达折叠的答案 |
| [服务支持](https://qlm.zoumh.com/support/) | 客服、反馈、投诉、资料导出、注销、删除请求与人工协助 |
| [用户协议](https://qlm.zoumh.com/terms/) · [隐私政策](https://qlm.zoumh.com/privacy/) | 官网内测说明、权利渠道、留存与境外处理提示 |
| [开源许可与源码](https://qlm.zoumh.com/open-source/) | GPL-3.0-only 原文、版权归属、对应源码下载和补领渠道 |
| [账号中心](https://qlm.zoumh.com/account/) | 公网邮箱验证、设备登记与会话管理 |

### 核对已下载的客户端

在[下载中心](https://qlm.zoumh.com/download/)选择对应系统，点「核对下载文件」，选择刚下载的原始文件。便携版选未解压的 ZIP。浏览器先比对文件大小，再在本机计算 SHA-256，只显示匹配的版本或不一致的原因。网页不会上传文件或保存文件名。换系统、重选文件或离开下载页后，旧的结果会失效。

如果内容不符，请核对系统和版本，重新下载对应的文件。内容一致只说明与当前下载记录相符，请继续留意系统的签名提示。需要完整清单时，可从[开源许可与源码](https://qlm.zoumh.com/open-source/)获取。

构建时，脚本会把七个当前下载地址、大小和摘要写入生成的 `site.js`。若浏览器不支持本机核对，或缓存中的脚本与当前下载地址不一致，入口会隐藏，原下载操作仍可使用。

## 修改与预览

在仓库根目录执行。使用 Python 3.11 或更高版本的标准库，脚本不读取邮件或服务器凭据。

```powershell
python.exe -I -B -X utf8 apps/site/test_site.py -v
python.exe -I -B -X utf8 apps/account/tests/test_edge.py -v
node.exe --check apps/site/site.js
node.exe --test apps/site/site.test.mjs
node.exe --check apps/account/src/main/resources/static/portal.js
python.exe -I -B -X utf8 apps/site/preview.py
```

预览器只监听 `127.0.0.1` 的临时端口，按终端给出的地址访问，修改模板后刷新即可。预览器使用模拟的匿名服务资料，没有登录、发信和资料操作接口。不要填写实际邮箱或验证码。用 Ctrl+C 停止预览。页面上的写邮件链接会请求打开默认邮件应用，最终由使用者手动发送。

- [pages](pages) 存放各页正文，[layout.html](layout.html) 统一导航、标题、页脚和无障碍跳转。长文目录由正文的二级标题生成，修改锚点时请同步站内链接。
- [build_site.py](build_site.py) 集中声明来源、运营方、联系邮箱及五类邮件模板，并从发布清单读取版本。它只复制明确列出的资源。公开页不得引用工作树路径、仓库登录地址、运维资料或未经核验的文件。
- [site.js](site.js) 负责内页切换、旧版账号链接、窄屏导航、教程图解、复制及目录定位。正文、三步图解和邮件模板在脚本关闭时仍可阅读。站内片段映射采用白名单，避免把未知参数带入账号中心。
- [使用教程](pages/guide.html)里的搜索只读取当前文章，不发请求。按 `/` 聚焦，输入「改密码」「连不上」或「安装 安卓」后按 Enter，方向键可选择其他结果，Esc 清空。外部链接可直接带章节锚点，例如 [收不到验证码](https://qlm.zoumh.com/guide/#email-code)。更新标题时请保留原锚点，并核对 [site.js](site.js) 中的常用说法。无脚本时可直接使用目录和折叠标题。
- [教程图解](pages/guide.html)展示「本机信息」「对方地址」「发起连接」三个位置。更换截图时同步核对 [site.css](site.css) 中三个步骤的相对坐标。手机端、桌面端均应核验直接选择步骤、下一步与重新演示。
- 账号入口复用[现有账号页](../account/src/main/resources/static/)。只在官网构建时加入官网和完整条款链接、境外处理提示与附加样式。原账号条款版本由服务端控制，和官网文本发布日期分开。更改实质性账号条款时应同步更新服务版本、完整文本及用户确认流程。
- 产品图来自[桌面测试示例](../../docs/images/qianlimu-workspace-lan.png)。不要替换为包含真实账号、地址或密码的截图。保留现有原作者版权、Lucide 图标许可和 GPL 原文。

## 官网和客户端交互体验

[首页源码](experience/src)由 React 和 TypeScript 编写。开发时在仓库根目录执行以下命令。仅更新说明文档和内页时可直接使用上面的 Python 预览流程。

```powershell
Push-Location apps/site/experience
npm.cmd ci
npm.cmd run verify
Pop-Location
```

- `npm run build` 进行类型检查，输出首页正文、CSS、脚本和许可到 [bundle](experience/bundle)，同时生成 `demo/千里目.html` 和三个快捷入口。保持 `bundle` 和 [art](experience/art) 随源码一起更新，Python 构建和现有网关部署都直接使用这些文件。
- `npm run verify` 还会运行交互、双屏联动、分辨率、无障碍和官网集成测试。测试使用本机 Chrome、Edge 或 Chromium，可用 `CHROME_PATH` 指定可执行文件。浏览器进程和临时预览服务在完成后关闭。
- 单独复查文件传输时，先运行 `npm run build`，再运行 `node checks/transfers.mjs`。测试在离线浏览器中打开 PC 和手机演示，检查取消确认期间完成、跨窗口重试、重复提交和多文件进度。
- 首页的 `#pc`、`#app`、`#duo` 和 `#demo` 分别进入桌面、手机和双屏体验。模拟连接、验证码、传输和演示文件都在浏览器本地处理。离线版可双击打开，客户端安装包下载和真实账号入口位于在线站点。
- 客户端与交互体验使用相同的逻辑尺寸。1440 × 900 的视口对应 1156 × 746 的 PC 工作区，1280 × 720 对应 1152 × 615。手机按可用宽度布局，适配系统状态栏、手势区和横屏。窗口尺寸变更后，同时核验 [网页尺寸测试](experience/checks/layout.mjs)和[本机软件渲染测试](../desktop/tests/slint_popup_render_test.cpp)。

## 菜单切换

首页、公共内页和账号中心分别加载。首页预先输出正文，无脚本时也提供下载、教程和账号链接。账号相关的旧片段由 `site.js` 识别并转到账号中心。

下载、教程、支持、用户协议、隐私政策和开源许可各有独立地址。构建器为每个内页输出当前正文，将其余五页正文放在页尾的 `<template>` 内。内页之间的普通点击直接替换正文，并同步网址、标题、说明、目录和导航高亮。前进、后退恢复原节点及阅读位置。外链、下载和带查询参数的链接沿用浏览器行为。

内页模板只包含公开资料。离线测试逐页核对模板和直达页的正文，并检查压缩后的 HTML 体积。

## 构建与发布核验

```powershell
python.exe -I -B -X utf8 apps/site/build_site.py
python.exe -I -B -X utf8 apps/site/build_site.py --manifest
python.exe -I -B -X utf8 apps/account/deploy/edge/check_site.py
python.exe -I -B -X utf8 apps/site/verify_downloads.py
```

构建目录是 `build/qianlimu-site/<摘要前16位>/`。清单按文件名排序，SHA-256 以实际字节为准。第二条命令把 UTF-8 清单写在发布目录的同级，使用 LF 换行。构建器拒绝重用存在额外文件、链接或内容变化的同名目录。发布时仅复制本次生成目录内的公开文件，另将校验清单保存在私有暂存区。生产网关操作见[维护与回退](../account/deploy/edge/README.md)。

`check_site.py` 通过生产域名核对当前工作树渲染结果、压缩协商和匿名账号配置。`verify_downloads.py` 检查两份校验清单，再逐个检查附件头和大小。加 `--full` 可流式读取所有当前和历史包，逐一计算 SHA-256，不保存或执行文件。

[releases.json](releases.json) 保存桌面版版本号、构建日期以及各文件的名称、字节数和 SHA-256。六个桌面包和对应源码应使用同一版本与日期。Android 可以单独保留上一版，需要同时保留文件名中版本和日期匹配的源码。切换 Android 主下载前，用 `apksigner verify --verbose --print-certs` 验证新旧正式 APK 的签名及证书指纹。构建器能拦截清单中已知的测试包，实际证书仍需核验。

修改清单后先在 `apps/site/experience` 运行 `npm run verify`，再运行官网构建和测试。首页弹窗和下载中心的文件名不一致时，构建会停止。`site-app/` 是静态预览副本，更新它时要逐字节核对本次构建目录。发布时先就位安装包、源码和带版本及日期的校验清单，再切换网页。保留既有版本的文件和清单，同时维护 `SHA256SUMS.txt`。校验清单按文件名排序，每行由摘要、两个空格、文件名和 LF 组成。操作顺序可参考[历史发布记录](../../docs/QIANLIMU-DEPLOYMENT-20261217.md)。

## 运营前检查

[运营与反馈处理说明](OPERATIONS.md)列出了个人信息请求、投诉和源码申请的处理方法，以及扩大开放范围前需要确认的事项。运行下列命令只在本机确认已验收的内测批次，不会生成、解压或上传客户端和源码文件。

```powershell
python.exe -I -B -X utf8 apps/site/verify_beta.py
```

`verify_beta.py` 专用于 2026 年 12 月 13 日存档。当前安装包及对应源码由独立下载目录提供。网站构建目录不包含服务器运行配置、账号服务包、仓库凭据或私有发布记录。
