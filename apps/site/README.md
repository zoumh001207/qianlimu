# 千里目官网

[官网](https://qlm.zoumh.com/)和[账号中心](https://qlm.zoumh.com/account/)共用项目的独立 HTTPS 入口。官网采用静态 HTML、CSS 和 JavaScript，图片、字体及脚本均由本站提供。资源来源和字体许可见[视觉资源说明](VISUALS.md)。

| 入口 | 内容 |
| --- | --- |
| [产品介绍](https://qlm.zoumh.com/) | 支持的平台、局域网默认行为、跨网络选项、授权和示例画面 |
| [下载与内测](https://qlm.zoumh.com/download/) | Windows、Android 两类邮件申请，标注签名状态和适用范围 |
| [使用教程](https://qlm.zoumh.com/guide/) | 校验、安装、网络模式、登录、设备确认、故障排查 |
| [服务支持](https://qlm.zoumh.com/support/) | 客服、反馈、投诉、资料导出、注销、删除请求与人工协助 |
| [用户协议](https://qlm.zoumh.com/terms/) · [隐私政策](https://qlm.zoumh.com/privacy/) | 官网内测说明、权利渠道、留存与境外处理提示 |
| [开源许可与源码](https://qlm.zoumh.com/open-source/) | GPL-3.0-only 原文、版权归属、对应源码的独立申请渠道 |
| [账号中心](https://qlm.zoumh.com/account/) | 公网 QQ 邮箱验证、设备登记与会话管理 |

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
- [build_site.py](build_site.py) 集中声明来源、运营方、联系邮箱、内测版本及七类邮件模板。它只复制明确列出的资源。公开页不得引用工作树路径、仓库登录地址、运维资料或未经核验的文件。
- [site.js](site.js) 负责公开页面切换、旧版账号链接、窄屏导航、连接演示、复制及目录定位。正文、三步图解和邮件模板在脚本关闭时仍可阅读。站内片段映射采用白名单，避免把未知参数带入账号中心。
- [连接演示](https://qlm.zoumh.com/#demo) 只切换示例截图上标框的位置，不发起实际连接。更换截图时同步核对 [site.css](site.css) 中三个步骤的相对坐标。手机端、桌面端均应核验直接选择步骤、下一步与重新演示。
- 账号入口复用[现有账号页](../account/src/main/resources/static/)。只在官网构建时加入官网和完整条款链接、境外处理提示与附加样式。原账号条款版本由服务端控制，和官网文本发布日期分开。更改实质性账号条款时应同步更新服务版本、完整文本及用户确认流程。
- 产品图来自[桌面测试示例](../../docs/images/qianlimu-home.png)。不要替换为包含真实账号、地址或密码的截图。保留现有原作者版权、Lucide 图标许可和 GPL 原文。

## 菜单切换

七个公开页面各有独立网址。构建器为当前页输出完整正文，将其余六页的正文放在页尾的 `<template>` 内。浏览器首次打开后，普通点击直接替换当前正文，同步网址、标题、说明和导航高亮。前进和后退复用原来的节点并恢复阅读位置。直接访问、刷新、在新标签页打开以及禁用脚本时仍可使用普通链接。

账号中心单独加载。仅将无查询参数的同站公开页面加入快速切换范围，账号片段、邮件、外链和文件下载保留原行为。请勿把账号信息、动态响应、密钥或实际用户资料加入页面模板。公网网关只为固定静态文件启用 gzip。离线测试逐页核对模板和直达页的正文，并将每页 gzip 压缩后的 HTML 限制在 24 KiB 以内。

验收时从首页依次点击下载、教程、支持、开源、产品介绍，然后重复一次。检查是否有额外的网页请求、当前栏目是否正确、手机导航能否自动收起。再从连接演示进入完整教程，连续后退和前进，检查演示步骤、章节与阅读位置。若从内页首次切到首页，浏览器会按需加载该设备尺寸的首页图片及字体。

## 构建与发布核验

```powershell
python.exe -I -B -X utf8 apps/site/build_site.py
python.exe -I -B -X utf8 apps/site/build_site.py --manifest
python.exe -I -B -X utf8 apps/account/deploy/edge/check_site.py
```

构建目录是 `build/qianlimu-site/<摘要前16位>/`。清单按文件名排序，SHA-256 以实际字节为准。第二条命令把 UTF-8 清单写在发布目录的同级，使用 LF 换行。构建器拒绝重用存在额外文件、链接或内容变化的同名目录。发布时仅复制本次生成目录内的公开文件，另将校验清单保存在私有暂存区。生产网关操作见[维护与回退](../account/deploy/edge/README.md)。

最后一条命令会向生产域名发出匿名 GET，比较当前工作树的渲染结果与公网内容。它会在工作树尚未发布、返回内容被代理改写或运营资料和服务配置不一致时失败。

## 运营前检查

[运营与反馈处理说明](OPERATIONS.md)列出了个人信息请求、投诉和源码申请的处理方法，以及扩大开放范围前需要确认的事项。运行下列命令只在本机确认已验收的内测批次，不会生成、解压或上传客户端和源码文件。

```powershell
python.exe -I -B -X utf8 apps/site/verify_beta.py
```

官网代码和运维说明均不属于网页构建的公开产物。当前下载区及对应源码仅提供邮件联系入口，不提供客户端包、账号服务包、源码快照或仓库访问权。
