# 千里目远程桌面

[官网](https://qlm.zoumh.com/) · [内测申请](https://qlm.zoumh.com/download/) · [使用教程](https://qlm.zoumh.com/guide/) · [服务支持](https://qlm.zoumh.com/support/) · [用户协议](https://qlm.zoumh.com/terms/) · [隐私政策](https://qlm.zoumh.com/privacy/) · [获取对应版本源码](https://qlm.zoumh.com/open-source/#source)

千里目（QianLiMu）基于 [CrossDesk v1.7.10](https://github.com/kunkundi/crossdesk/tree/v1.7.10) 二次开发。项目标识为 `qianlimu`，Windows 主程序为 `QianLiMu.exe`。原版的许可证、作者版权声明和第三方组件许可随项目保留，详见 [LICENSE](../LICENSE) 及客户端的“关于”页面。

## 同一局域网内连接

1. 在获准访问的被控电脑上启动千里目，打开 IP 直连界面，查看局域网地址、端口和直连密码。
2. 在控制端输入被控电脑显示的地址，例如 `192.168.1.20:52888`。省略端口时默认使用 `52888`，更改过端口时请按界面显示的值填写。
3. 输入被控端的 IP 直连密码并完成验证。需要确认设备指纹时，请先和被控端核对。

默认不向公共信令服务注册设备 ID，不使用公共中继，也不自动检查更新。输入域名时会调用系统解析器，直连只尝试其中符合局域网范围的地址。要避免域名查询，可以直接填写局域网 IP。

直连支持 IPv4 私有地址、IPv6 唯一本地地址、链路本地地址以及与本机网卡同一子网的单播地址。发起和接收连接都检查实际对端地址。公司内网或虚拟网卡也可能使用这些地址，仍需核实设备指纹并妥善保管密码。请勿将监听端口映射到公网。

![千里目局域网直连首页，使用示例设备和地址](images/qianlimu-home.png)

图中的设备名称、地址和密码均为界面测试数据。

桌面端和 Android、iOS、HarmonyOS 移动控制端共用直连协议。命令行及 MCP 的设备 ID 会话需要显式提供自建服务器地址。没有服务器时，请使用图形客户端的 IP 直连功能。

## 跨网络内测

内测专用包与普通构建分开提供，首次启动均保持仅 IP 直连。Windows 版完整解压到新的可写目录，在「设置 → 连接模式」选择「ID/IP 双模式」并保存。安卓控制端在「设置 → 服务器」选择「填入千里目公网内测地址」，点「完成」并确认联网授权。控制端输入被控电脑提供的 9 位设备 ID，按提示验证访问密码。账号中心与设备 ID 分开管理。首次测试建议勾选「仅观看」。

默认允许直连和中继自动选路。排查连接时，可在两端「设置」启用「强制中继连接」，再选 UDP / TCP、TCP 或 UDP。Windows 要保存设置。单独切换传输协议不会授予联网权限或启用账号登录。重新验证连接后，在连接统计中检查实际使用的协议。遇到画面停滞时请停止输入并断开，避免对旧画面继续操作。要恢复自动选路，请关闭强制中继。要关闭公网模式，Windows 选择「仅 IP 直连」，Android 关闭「使用自定义服务器」并保存。

详情见[公网内测、证书期限和运维步骤](../apps/rtc/README.md)。便携版使用过的目录可能含有设备身份，请勿将整个目录转交他人。

## 可选的账号登录

局域网直连无需注册。账号服务独立管理昵称、登录邮箱和已登录设备。账号登录不能替代远程控制验证。

公网内测使用[千里目账号中心](https://qlm.zoumh.com/account/)，仅开放 QQ 邮箱登录。客户端的账号服务地址填写 `https://qlm.zoumh.com`，无需额外端口或路径。首次用邮箱验证后自动注册，第二次使用同一邮箱即可登录。请勿将官网地址填入信令或中继服务器设置。本机开发账号与公网账号分开保存。

1. Windows 开发机可启动[本机 QQ 邮箱账号中心](../apps/account/windows/README.md)。输入 QQ 号或完整的 `@qq.com` 邮箱申请验证码，首次验证后自动注册。重启后使用相同邮箱登录，账号和设备记录会保留。仅体验界面时可单独打开[本机账号预览](../apps/account/preview/使用说明.md)，使用虚构的 `@qianlimu.test` 邮箱，关闭预览即清空。
2. Windows 在首页打开“账号中心”，确认可信的服务地址后获取设备码。Android 在设置中进入账号中心，需要独立的可信 HTTPS 站点。客户端不会自动寻找公共账号服务器。可选的“检查服务”只在点击后读取站点声明的登录方式。看到“仅测试信箱”时请使用演示邮箱。
3. 申请设备码前可填写本次设备的名称，留空则使用平台名。在同一站点登录浏览器，打开“添加设备”。只确认本人刚刚申请的设备码。核对平台、名称、短码和账号，重新登录还要核对原登记名。
4. 确认后请保持客户端打开。浏览器会先列出“等待客户端领取”的授权，再显示“待客户端确认”。客户端领取后两分钟内需成功读取一次资料，确认后会话从领取时起最多保留七天。
5. 遇到断网或“状态待刷新”时，在“上次核对”旁点“刷新”。网页重读当前资料，不会重发改名、移除、撤销或退出请求。若设备仍未确认且客户端已提示过期，可重新申请设备码。

### 核对设备和身份

- 登记多台设备后，输入名称或平台可搜索，也可以按登录状态筛选。搜索不影响待领取授权。改设备名后，客户端下次读取资料时会更新本机名称。另一页刚刚改名或确认移除期间出现新的登录时，当前页面会停止操作并提示核对。
- “退出登录”会保留设备登记。“移除设备”会一并删除登记和名称，结束该设备的会话，取消对应的待领取授权。发现陌生授权时，请在待领取列表里直接撤销。在“活动记录”按类别检查最近的操作，或打开“登录与安全”查看会话和有效期。
- 先登录已有账号，再从“登录与安全”绑定另一种登录方式。未绑定的邮箱或微信首次登录可能创建另一个账号。更换邮箱需要原邮箱和新邮箱各自的验证码，完成后其他会话退出，原有设备登记保留。可在网页下载脱敏资料或注销账号。

开发时可查阅[账号中心说明](../apps/account/README.md)、[接口约定](../apps/account/API.md)及[私有部署与正式接入](../apps/account/deploy/README.md)。

## Windows 数据位置

| 数据 | 安装版（Release） | 便携版（相对程序目录） |
| --- | --- | --- |
| 应用数据目录 | `%APPDATA%\QianLiMu` | `QianLiMu\data` |
| 首选项 | `%LOCALAPPDATA%\QianLiMu\cache\config.ini` | `QianLiMu\data\config.ini` |
| 日志 | `%LOCALAPPDATA%\QianLiMu\logs` | `QianLiMu\logs` |

千里目使用独立的本地身份、凭据和历史记录。请勿直接复制旧版配置或身份文件。Windows 服务名为 `QianLiMuService`。新旧客户端在同一台电脑同时监听时可能发生端口冲突，可以在其中一端修改直连端口。

## 本地构建

Windows x64 便携版需要 Visual Studio 2022 的 C++ 桌面开发工具、Windows SDK、Clang 和 Xmake。请在项目根目录运行以下 PowerShell 命令。首次构建需要已初始化的 MiniRTC 子模块及对应的依赖。

使用 PowerShell 7 运行 [本地打包脚本](../scripts/build_windows_portable.ps1) 可在同一次构建中完成回归检查。省略 `-Test` 可跳过测试。脚本优先使用当前检出目录内已有的独立工具链，其他机器使用 PATH 中的 Xmake。构建依赖首次安装时可能需要下载，脚本不执行推送或发布。

```powershell
pwsh -NoProfile -File .\scripts\build_windows_portable.ps1 -Test -Jobs 4
```

便携包位于 `build\outputs\QianLiMu-<版本>-windows-x64-portable.zip`。请解压到有写权限的目录，保留同目录的全部文件后运行 `QianLiMu.exe`。如将依赖缓存放在仓库的 `build` 目录下，手动构建时也要设置 Git 搜索边界，避免依赖补丁被跳过。

也可以直接分步构建。

```powershell
$env:GIT_CEILING_DIRECTORIES = Join-Path $PWD 'build'
$version = python scripts/version.py show desktop --field version
xmake f -c -p windows -a x64 -m release --CROSSDESK_VERSION=$version --CROSSDESK_PORTABLE=true --USE_CUDA=false -y
xmake b -vy qianlimu
.\apps\desktop\scripts\windows\pkg.ps1 -Arch x64 -Portable -Version "v$version"
```

主程序位于 `build\windows\x64\release\QianLiMu.exe`，运行需要同目录的动态库和辅助程序。打包脚本在 `apps\desktop\scripts\windows` 生成 `qianlimu-win-x64-portable-v<版本>.zip`。详见[桌面构建说明](BUILD.md)、[Android](../apps/android/README.md)、[iOS](../apps/ios/README.md)和[鸿蒙](../apps/harmony/README.md)的构建说明。

## 本机双端验证

在支持网络命名空间和 veth 的 Linux 或 WSL2 中使用 Xmake 3.1.1 及以上版本。测试只构建 MiniRTC、传输协议和直连模块，无需安装图形桌面。运行阶段需要 `bash`、`unshare`、`ip`、`timeout` 和创建隔离网络的权限。请在项目根目录执行。

```bash
xmake f -p linux -a x86_64 -m release --CROSSDESK_BUILD_DESKTOP=false --QIANLIMU_BUILD_LAN_TEST=true -y
xmake b -j 4 lan_pair_test
bash apps/desktop/tests/run_lan_pair.sh
# 可选，使用 tc 在两端分别模拟 10 毫秒延迟和 2 毫秒抖动。
QIANLIMU_TEST_DELAY=1 bash apps/desktop/tests/run_lan_pair.sh
# 可选，两个端点仅配置 IPv6 文档网段，检查不依赖 IPv4 的直连。
QIANLIMU_TEST_IPV6=1 bash apps/desktop/tests/run_lan_pair.sh
# 可选，模拟双向延迟和丢包，同时传输 60 轮文件、剪贴板及控制消息。
QIANLIMU_TEST_SECONDS=600 QIANLIMU_TEST_ROUNDS=60 QIANLIMU_TEST_FILE_KIB=2048 \
QIANLIMU_TEST_DELAY=1 QIANLIMU_TEST_LOSS=1 bash apps/desktop/tests/run_lan_pair.sh
```

| 参数 | 默认值 | 用途 |
| --- | --- | --- |
| `QIANLIMU_TEST_SECONDS` | 4 | 解码画面的最短观察时长，支持 4 至 600 秒。 |
| `QIANLIMU_TEST_ROUNDS` | 1 | 按时长分散执行 1 至 60 轮，每轮都需收到完整回执。 |
| `QIANLIMU_TEST_FILE_KIB` | 128 | 每轮 128 至 32768 KiB。各轮合计最多 128 MiB，每轮另加 37 字节验证尾块。 |
| `QIANLIMU_TEST_IPV6` | 0 | 设为 1 只配置 IPv6 测试网段，不向虚拟网卡分配 IPv4 地址。 |
| `QIANLIMU_TEST_DELAY` | 0 | 设为 1 可在两端各自的临时网卡模拟延迟和抖动。 |
| `QIANLIMU_TEST_LOSS` | 0 | 设为 1 可在两端各自的临时网卡模拟 0.5% 随机丢包。 |

延迟或丢包需要内核支持 `netem` 并安装 `tc`，缺少支持时脚本会报错。文件通过四个分片大小的发送窗口传输，接收端逐字节校验并核对每个分片的累计回执。只有鼠标、键盘和剪贴板消息也都收到后，接收端才确认本轮结束。

`gap_p95_ms` 和 `gap_max_ms` 分别统计相邻解码帧间隔的第 95 百分位和最大值。`slowest_round_ms` 是最慢一轮从开始发送到收到全部确认的时间，包含文件传输。连续五秒未收到画面或平均解码帧率低于 10 时测试失败。这些指标只描述合成数据在隔离环境下的表现。

[联测脚本](../apps/desktop/tests/run_lan_pair.sh) 为两端各建一个独立网络命名空间，仅用一对虚拟网卡互连，没有通往外部的默认路由。默认测试地址为 `192.0.2.1/30` 和 `192.0.2.2/30`。IPv6 测试使用 `2001:db8:514c:4d::1/64` 和 `2001:db8:514c:4d::2/64`，需内核启用 IPv6。临时目录只允许当前用户访问，结束后删除随机凭据和测试身份。若系统无法建立隔离网络，测试直接退出。

执行 `python3 -B apps/desktop/tests/lan_pair_options_test.py` 可在 Linux 预先验证参数范围和累计传输量限制，不会启动局域网进程。

[联测程序](../apps/desktop/tests/lan_pair_test.cpp) 检查内网地址范围、双端认证、键鼠消息、剪贴板分片与回传、文件分片与回执，以及 H.264 合成画面的解码结果。输出包含 `host PASS` 和 `client PASS` 且脚本返回码为零才算通过。该测试不读取真实屏幕和剪贴板，也不会注入键鼠输入。真实设备的桌面采集、输入权限、显示延迟和文件落盘需另行联测。

## 品牌图标与界面

<img src="../apps/desktop/resources/brand/qianlimu.svg" width="88" height="88" alt="千里目，蓝底的白色 Q 形地平线与薄荷色鼠标指针" />

[矢量源图](../apps/desktop/resources/brand/qianlimu.svg) 将英文名首字母 Q、地平线和鼠标指针组合在一起。Windows 的 ICO 提供 16 至 256 像素的 8 种尺寸。Android 的前景与背景分层，Android 13 及以上提供单色主题图层。macOS 菜单栏使用单色模板。资源路径中保留的 `crossdesk` 文件名用于兼容原有项目和打包规则。

[青绿山水横幅](../apps/desktop/resources/brand/panorama.webp) 用于离线首页、没有历史记录时的直连首页和账号弹窗。桌面端使用同源 PNG，Android 由 Gradle 从公共资源复制。浏览器登录页使用[竖幅插图](../apps/account/src/main/resources/static/landscape.webp)。插图只起装饰作用，标题、状态、设备码和按钮均由界面单独绘制。用户已有的桌面缩略图优先显示。

[生成脚本](../scripts/generate_brand_icons.cjs) 维护 23 份平台图标资源和桌面横幅 PNG。常规编译使用已生成的文件。修改 SVG 或横幅后，在项目根目录执行以下命令。

```powershell
npm install --prefix build/icon-tools --no-package-lock --ignore-scripts --no-fund --no-audit sharp@0.35.4
$env:NODE_PATH = (Resolve-Path 'build/icon-tools/node_modules').Path
node scripts/generate_brand_icons.cjs
node scripts/generate_brand_icons.cjs --check
```

需要检查真实界面时，按[本机预览流程](../apps/account/README.md)重新生成测试画面和压缩包。请只用隔离测试数据更新首页插图。键盘操作界面预览时，方向键切换分类或画面，Home 和 End 跳到首尾。打开大图后可选择实际大小，按 Esc 返回刚才的位置。

## 自建服务就绪以后

- **支持切换网络模式的桌面端**　先保持“仅 IP 直连”，在设置中填写并启用自托管信令服务，保存地址和端口。再次打开设置，选择包含设备 ID 的网络模式并保存。停用时先切回“仅 IP 直连”，再关闭自托管服务。
- **平台限制**　鸿蒙 PC 沿用上游的网络模式切换限制，当前保持 IP 直连。Linux 无界面控制台依赖设备 ID，在默认直连模式下不可用。
- **移动端**　在网络设置中显式配置自建信令服务。清除自建设置后恢复直连模式。中继信息由兼容的信令服务下发。
- **更新服务**　客户端的更新源独立于信令服务。桌面端地址集中在 `apps/desktop/src/version_checker/update_sources.h`，默认不启动检查任务。仅填写信令地址不会启用自动更新。发布流程只有在明确配置仓库变量 `QIANLIMU_VERSION_URL` 和 `QIANLIMU_DOWNLOAD_BASE` 后才会同步到下载服务器。

## 开发约定

应用包名使用 `cn.qianlimu.mobile`，macOS 使用 `cn.qianlimu.app`。保留了 C++ 命名空间、Android Java/JNI 命名空间、Xcode 工程名、部分 Xmake 配置项及原有协议标识，以便兼容上游组件。生成多语言资源时，请修改 `localization/catalog.json` 并运行 `python localization/generate.py`。校验可运行 `python localization/generate.py --check` 和 `python scripts/version.py check`。
