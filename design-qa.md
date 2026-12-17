# 千里目公网内测下载页验收

本次查看本地交付包中的 [下载页](build/outputs/QianLiMu-1.7.10-public-beta/index.html)。页面使用项目的 [山水背景](apps/desktop/resources/brand/panorama.webp)、[品牌标志](apps/desktop/resources/brand/qianlimu.svg) 和 [Windows 界面原图](docs/images/qianlimu-home.png)。对照基准为现有应用与插画，没有另行提供整页设计稿。页面路径由临时回环 HTTP 服务提供，验收后关闭。

## 使用路径

1. 首屏同时展示 Windows 便携包、Android 测试包、架构、体积及签名状态。[桌面截图](build/qianlimu-checks/rtc-guide/desktop.jpg) 与 [手机截图](build/qianlimu-checks/rtc-guide/phone.jpg) 均能看到两个下载入口。
2. 默认展开局域网说明。选择「两端使用不同网络」后可查看两端开启 ID 的方法。[连接说明截图](build/qianlimu-checks/rtc-guide/connect.jpg) 中的手机按钮与客户端简体中文资源一致。
3. 展开「怎样关闭公网连接」能看到 Windows 与 Android 的恢复方法。「如何在 Windows 上核对」会显示完整 PowerShell 命令。[校验截图](build/qianlimu-checks/rtc-guide/check.jpg) 中较长的命令与摘要可换行。
4. 验证了 10 个清单内文件的回环下载及 SHA-256。没有通过网页执行安装包或申请系统权限。

Windows 组件图标和两端中继设置更新后，已重新生成安装包并逐项回读 10 份文件和总包。最终页增加了一项中继排查问答，更新了文件摘要，首屏布局和图片不变。旧截图仅用于布局对照。核验下载文件请使用本次随附的[校验清单](build/outputs/QianLiMu-1.7.10-public-beta/SHA256SUMS.txt)和[总包摘要](build/outputs/QianLiMu-1.7.10-public-beta.zip.sha256)。

## Android 中继设置

[设置卡片实测图](build/qianlimu-checks/rtc-guide/android-relay.png)来自隔离模拟器的真实应用控件，在开关动画结束后由控件绘制，尺寸 974 × 325 像素。英文环境下，开关、三项协议名称及选中项 TCP 均清晰可见，文字没有遮挡或截断。仪器测试核对了开关状态以及退出再进入时保存的选择。该图仅覆盖中继设置卡片，未采集设备其他界面。

## 尺寸和图像证据

| 视口与状态 | DOM 尺寸和原图 | 浏览器保存的 JPEG |
| --- | --- | --- |
| 1280 × 720 首屏 | 设备像素比 1.5，内容宽 1265 CSS 像素，应用图原始 1056 × 768，实际图片内容宽 561 CSS 像素 | 1265 × 712 |
| 390 × 844 首屏、展开说明 | 设备像素比约 1，内容宽 375 CSS 像素，图片内容宽 336 CSS 像素 | 375 × 812 |
| 320 × 680 首屏 | 设备像素比约 1，内容宽 305 CSS 像素，图片内容宽 273 CSS 像素 | [305 × 648](build/qianlimu-checks/rtc-guide/phone-narrow.jpg) |
| 应用图片与页面并排对照 | 左侧为原图，右侧为页面实际窄栏渲染，图像保留原始宽高比 | [1264 × 1192](build/qianlimu-checks/rtc-guide/compare.jpg) |

以上均使用浏览器直接输出，按 CSS 布局宽度检查，无图片重绘、拉伸或拼接。背景原画尺寸 1380 × 460，桌面居中铺满，手机保留右侧山景。主界面截图在页面内等比显示，可点击打开原图。

## 修复与局限

首轮 320 像素宽时，介绍文字末尾单独换行。[首轮 390 像素截图](build/qianlimu-checks/rtc-guide/first-mobile.jpg) 显示签名提示紧邻背景接缝。已缩短首句、留出独立的提示空间并调整插画上边缘。相同宽度复查后，下载按钮和连接说明能完整显示，页面没有水平溢出。未发现阻断使用的视觉问题。

交付页没有页面脚本。对照用的临时双栏框架中出现一次 MutationObserver 报错，单独检查交付页未出现相同错误，对照图已经完成加载。检查覆盖浏览器可访问性树、图像、交互状态和尺寸，未进行真人读屏测试或完整无障碍认证。浏览器标签页、视口覆盖、临时服务和控制会话已结束。

final result: passed

## 千里目账号与电脑管理 · 2026 年 12 月 15 日

- Windows 客户端通过 Slint 原生界面渲染和输入测试。检查了 704 × 512 的紧凑窗口、942 × 612 的工作区、QQ 邮箱登录、设备码入口、加入电脑、电脑列表和最近连接。测试图使用合成数据，保存在本机 `build/qianlimu-checks/snapshots/`。
- Windows x64 的 `QianLiMu.exe` 已完成本地链接，内建的 `--slint-renderer-probe` 在软件渲染后退出成功。[首页](docs/images/qianlimu-home.png)和[我的电脑](docs/images/qianlimu-computers.png)均来自当前 Slint 界面。
- `recent_favorites_test` 验证星标持久化、修改时间不变、重复连接、记录损坏和取消收藏。`slint_popup_render_test` 验证点星标和切换收藏筛选不会发起远控。电脑列表里的日期为设备上次上报状态的时间，主控记录的日期为上次连接时间。
- 网页管理平台使用回环预览和模拟账号，在 320、375、768、820、1024、1440 像素宽度检查五个栏目。检验了同页切换、在线筛选、搜索、改名回读、添加步骤和窄屏布局。浏览器预览没有接入真实邮箱。
- 独立服务的用户协议与隐私政策在未登录和已登录的页面都可查看。本机 QQ 和演示信箱的未登录测试仅允许读取配置，不提交账号信息。
- 两个独立 Windows 账号客户端进程和 Android 网络模块通过临时 HTTPS 站点验证邮箱登录、签名同步、仅控制端选择电脑、切换页面取消连接以及移除后失效。信令在线状态使用合成测试数据。没有因此建立真实远控会话或验证跨网画面。
- 用 Windows 源码脚本 `apps/account/windows/start-preview.cmd` 启动本机预览，核对测试信箱、管理页面、协议、隐私政策和静态资源。脚本仅在本机提供演示服务，退出后确认端口 18581 已释放。
- 在本机 WSL 的两个独立网络命名空间运行 MiniRTC 直连测试，IPv4、IPv6 和模拟延迟与丢包三项均通过。640 × 360 的 H.264 合成画面约为 30 帧/秒。加延迟与丢包的 16 秒测试收到 480 帧，键鼠消息、四轮剪贴板往返和 2,097,300 字节文件校验通过。以上数据仅用于本机回归。
- 本次未在 Android 真机或实体双机上运行，未制作新安装包，也未更新线上账号站与信令服务。
