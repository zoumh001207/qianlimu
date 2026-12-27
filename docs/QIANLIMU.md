# 千里目远程桌面

[官网](https://qlm.zoumh.com/) · [下载中心](https://qlm.zoumh.com/download/) · [使用教程](https://qlm.zoumh.com/guide/) · [服务支持](https://qlm.zoumh.com/support/) · [用户协议](https://qlm.zoumh.com/terms/) · [隐私政策](https://qlm.zoumh.com/privacy/) · [获取对应版本源码](https://qlm.zoumh.com/open-source/#source)

千里目（QianLiMu）基于 [CrossDesk v1.7.10](https://github.com/kunkundi/crossdesk/tree/v1.7.10) 二次开发。项目标识为 `qianlimu`，Windows 主程序为 `QianLiMu.exe`。原版的许可证、作者版权声明和第三方组件许可随项目保留，详见 [LICENSE](../LICENSE) 及客户端的“关于”页面。

## 用设备码连接电脑

1. 在获准访问的电脑上打开千里目，在「远程控制」页点击「启用设备码」。等到蓝色卡片显示「允许连接」，查看本机设备码和访问密码。
2. 在另一台电脑的「连接远程设备」或手机的「设备 → 快速连接」输入这 **9 位设备码**。可以粘贴带分组空格的号码。双方使用同一连接服务，无需在同一 Wi-Fi 下。
3. 选择「远程控制」或「仅观看」，核对设备码，输入对方提供的访问密码。临时协助优先用有时限的临时密码。请勿向陌生人提供密码。

**先保存，稍后连接。** 在桌面端进入「我的设备 → 添加设备」，输入 9 位设备码。可以填写一个好记的名称，例如“工作室的电脑”。这条记录只保存在当前设备上。添加时不会发起连接，也不会写入连接历史。需要连接时，再选择这台设备并完成验证。要跨设备查看自己加入账号的电脑，请选择「我的电脑」。

**从旧版升级。** 已启用设备码的用户保留原服务设置。原先只使用 IP 的用户需要先启用设备码，再用对方的设备码连接一次。旧地址记录保留在本地，不会显示在设备列表里。手动地址、域名、端口或超长号码均无法用于连接。

**无法联网时。** 先确认电脑在线并允许连接，再确认双方使用同一服务。未内置服务的构建需要先在设置中保存可信的自建服务。账号登录与远程连接各自独立，连接电脑无需邮箱验证码。暂停设备码连接后无法发起或接受新的远程连接。

![千里目设备码首页，使用示例数据](images/qianlimu-workspace-code.png)

图中的设备名称和设备码均为界面测试数据。

### 官网与客户端入口

- [官网交互体验](https://qlm.zoumh.com/#demo)使用虚拟电脑和文件。开发环境可按[本地预览说明](../apps/site/README.md)离线打开官网、PC 客户端、手机 App 或双屏联动。
- 官网按浏览器可用宽度排版。Windows 主窗口按系统缩放后的逻辑屏幕尺寸显示，1440 × 900 时整窗为 1156 × 746，1280 × 720 时为 1152 × 615。Windows 主窗口的标题栏和三个窗口按钮已包含在上述尺寸内。窗口高度下限为 600 逻辑像素，任务栏不再改变首屏或封面高度。远程窗口优先恢复该设备上次保存的尺寸。
- PC 左侧依次为「远程控制」「我的设备」「文件传输」「连接记录」。在「我的设备」可以搜索、切换列表和卡片、查看收藏。「我的电脑」标签只展示已登录账号的同步内容。
- 手机底部为「设备」「传输」「记录」「我的」。可在「设备」页的快速连接区输入对方的 9 位设备码，选择「远程控制」或「仅观看」。最近设备来自当前机器上的连接记录，首次使用会显示空列表。封面是插画或用户允许保存的预览，在线状态以标记为准。
- 在 PC「设置」或手机「我的」中可选择新连接的默认画质和远程声音。「自动」沿用客户端的默认画质策略，已有的设备专属设置仍会优先使用。远程声音只控制本地播放。PC 的最小化暂停视频、本机扬声器等原有选项保留在「高级设置」中。
- 手机「记录」展示当前服务器下每台设备的最近一次成功连接。旧记录或异常中断的会话可能缺少时长。「清空记录」需再次确认，会清除连接时间和时长，保留设备、分组、预览、已保存的密码和会话设置。删除设备请使用设备菜单。
- 传输文件需要先连接目标电脑并完成访问验证。只读连接不提供文件管理。会话内的画笔在当前查看端标注，不会向被控电脑发送绘图操作。

![千里目我的设备，示例数据](images/qianlimu-workspace-devices.png)

在 Windows「连接记录」里，可以按主控和被控分别查看历史。主控记录显示上次连接时间。点击星标收藏设备，用「收藏」筛选常用连接。收藏只保存在本机，和「我的电脑」相互独立。删除这条主控记录也会清除星标。

手机和平板作为控制端使用。桌面端还可以作为被控端。命令行与 MCP 的设备码会话需要显式提供自建服务器地址。

## 跨网络内测

Windows 便携版需完整解压到新的可写目录。内置服务的版本从首页启用设备码即可。开关独立于账号登录和检查更新，停用服务后不会自动改用旧地址连接。

默认自动选择点对点或中继通道。若跨网连接不稳定，可在 Windows 和 Android「设置」中启用「强制中继连接」，再选 UDP / TCP、TCP 或 UDP。Windows 端需要保存。切换传输偏好不会授予联网权限。

详情见[公网内测、证书期限和运维步骤](../apps/rtc/README.md)。便携版使用过的目录可能含有设备身份，请勿将整个目录转交他人。

## 可选的账号登录

使用设备码连接无需注册。账号服务独立管理昵称、登录邮箱和已登录设备。账号登录不能替代远程控制验证。

公网内测使用[千里目账号中心](https://qlm.zoumh.com/account/)，使用邮箱验证码登录，收件范围以登录页为准。新版客户端默认使用 `https://qlm.zoumh.com`，无需额外端口或路径。首次用邮箱验证后自动注册，第二次使用同一邮箱即可登录。请勿将官网地址填入信令或中继服务器设置。本机开发账号与公网账号分开保存。

### 1.7.14 内测版的登录入口

| 平台 | 登录入口 | 登录后可以做什么 |
| --- | --- | --- |
| 官网 | 首页右上角「账号登录」 | 按状态查找电脑，确认新设备，查看活动与账号安全。登录后首页入口显示「账号中心」 |
| Windows | 左下角「登录账号」，也可从「我的设备」进入「我的电脑」 | 可直接启用已配置的千里目设备码，再添加本机、恢复同步或选择在线电脑 |
| Android、iOS、鸿蒙手机和平板 | 设备页的登录入口，或「我的」页顶部账号栏 | 点选在线电脑，核对设备码并输入访问密码。未启用设备码时会先确认。使用自建服务时请手动输入该服务的设备码 |

在官网和新版客户端可填写完整邮箱地址。输入 5 至 12 位 QQ 号可自动补全。已有账号请用原邮箱登录后到「账号安全」换绑，以保留电脑列表。获取验证码后，在发起申请的页面输入邮件中的 **6 位数字**，阅读并同意协议后登录。若更换了邮箱或登录入口，请重新获取验证码。**8 位设备登录码**用于在网页确认客户端登录。连接远程电脑使用的是 **9 位设备码**，还需要另行完成远控验证。

官网的在线体验使用示例设备和模拟文件。即使浏览器已经登录，自己的电脑与文件也不会出现在演示列表。退出账号时，已打开的网页会同步更新入口与访问权限。

### 从自己的电脑列表发起连接

1. 在目标 Windows 电脑和控制端登录同一账号。新版 Windows、Android、iOS 和鸿蒙手机或平板均可从「我的电脑」发起连接。
2. 在目标电脑选择“加入我的电脑”，确认名称。在其他控制端登录时可只看列表，Windows 选择“仅作控制端”。退出账号会停止状态发布，重新登录后可选择“恢复同步”。
3. 在两端启用千里目设备码，在列表中选择已核验的在线电脑，核对设备并完成远控验证。旧版只开启地址连接、未核验、已暂停或离线的电脑不能从列表发起连接。
4. 网页“我的电脑”可以查看、筛选、更名、移除个人电脑。移除电脑仅取消共享，不会移除登录设备。如果客户端被借用或遗失，请同时在“登录设备”中退出或移除它，并结束不再需要的远控会话。

![千里目我的电脑列表，使用示例设备和状态](images/qianlimu-workspace-computers.png)

「上次更新」是电脑最近一次报告状态的时间。只有在线且身份已核验的其他电脑才可从列表发起连接，连接时仍需独立验证。

### 本机环境和设备码登录

在 Windows 源码目录中双击 [启动本机预览](../apps/account/windows/start-preview.cmd)，打开[本机管理平台](http://127.0.0.1:18581/)。使用 `demo@qianlimu.test`，从启动窗口读取验证码。详细步骤见[本机预览说明](../apps/account/preview/使用说明.md)。预览和本机 QQ 服务共用一个端口，请分别启动。

1. Windows 开发机可启动[本机 QQ 邮箱账号中心](../apps/account/windows/README.md)。输入 QQ 号或完整的 `@qq.com` 邮箱申请验证码，首次验证后自动注册。重启后使用相同邮箱登录，账号和设备记录会保留。仅体验界面时可单独打开[本机账号预览](../apps/account/preview/使用说明.md)，使用虚构的 `@qianlimu.test` 邮箱，关闭预览即清空。
2. Windows 从登录界面打开“设备码登录与服务设置”，确认可信的服务地址后获取设备码。Android 从“我的电脑”进入同一设置，需要独立的可信 HTTPS 站点。预设地址不会自动发起登录。可选的“检查服务”只在点击后读取站点声明的登录方式。看到“仅测试信箱”时请使用演示邮箱。
3. 申请设备码前可填写本次设备的名称，留空则使用平台名。在同一站点登录浏览器，打开“登录设备 → 设备码登录”。只确认本人刚刚申请的设备码。核对平台、名称、短码和账号，重新登录还要核对原登记名。
4. 确认后请保持客户端打开。浏览器会先列出“等待客户端领取”的授权，再显示“待客户端确认”。客户端领取后两分钟内需成功读取一次资料，确认后会话从领取时起最多保留七天。
5. 遇到断网或“状态待刷新”时，在“上次核对”旁点“刷新”。网页重读当前资料，不会重发改名、移除、撤销或退出请求。若设备仍未确认且客户端已提示过期，可重新申请设备码。

### 核对设备和身份

- 登记多台设备后，输入名称或平台可搜索，也可以按登录状态筛选。搜索不影响待领取授权。改设备名后，客户端下次读取资料时会更新本机名称。另一页刚刚改名或确认移除期间出现新的登录时，当前页面会停止操作并提示核对。
- “退出登录”会保留设备登记。“移除设备”会一并删除登记、名称和关联电脑，结束该设备的会话，取消对应的待领取授权。发现陌生授权时，请在待领取列表里直接撤销。在“审计日志”按类别检查最近的操作，或打开“账号安全”查看会话和有效期。
- 先登录已有账号，再从“账号安全”绑定另一种登录方式。未绑定的邮箱或微信首次登录可能创建另一个账号。更换邮箱需要原邮箱和新邮箱各自的验证码，完成后其他会话退出，原有设备登记保留。可在网页下载脱敏资料或注销账号。

开发时可查阅[账号中心说明](../apps/account/README.md)、[接口约定](../apps/account/API.md)及[私有部署与正式接入](../apps/account/deploy/README.md)。

## Windows 数据位置

| 数据 | 安装版（Release） | 便携版（相对程序目录） |
| --- | --- | --- |
| 应用数据目录 | `%APPDATA%\QianLiMu` | `QianLiMu\data` |
| 首选项 | `%LOCALAPPDATA%\QianLiMu\cache\config.ini` | `QianLiMu\data\config.ini` |
| 日志 | `%LOCALAPPDATA%\QianLiMu\logs` | `QianLiMu\logs` |

安装版和解压到独立目录的便携版分别保存本地配置。不要直接复制身份文件。Windows 服务名为 `QianLiMuService`。若电脑已配置无人值守服务，请通过与该服务配套的安装版管理本机接入。

## 本地构建

Windows x64 便携版需要 Visual Studio 2022 的 C++ 桌面开发工具、Windows SDK、Clang 和 Xmake。请在项目根目录运行以下 PowerShell 命令。首次构建需要已初始化的 MiniRTC 子模块及对应的依赖。

使用 PowerShell 7 运行 [本地打包脚本](../scripts/build_windows_portable.ps1) 可在同一次构建中完成回归检查。省略 `-Test` 可跳过测试。脚本优先使用当前检出目录内已有的独立工具链，其他机器使用 PATH 中的 Xmake。构建依赖首次安装时可能需要下载，脚本不执行推送或发布。

使用默认服务时，在项目根目录生成服务预设，打包脚本会将预设编入客户端。构建环境准备、完整性检查和其他端的命令见[设备码服务配置](../apps/rtc/README.md)。

```powershell
python.exe -B apps/rtc/make_profile.py --output build/rtc-profile
pwsh.exe -NoProfile -File .\scripts\build_windows_portable.ps1 -Test -Jobs 4 -RtcProfile build/rtc-profile -OutputName QianLiMu-DeviceCode
```

便携包位于 `build\outputs\QianLiMu-DeviceCode\QianLiMu-<版本>-windows-x64-portable.zip`。解压后保留全部文件，运行 `QianLiMu.exe`。省略 `-RtcProfile` 时需自行配置连接服务。

也可以直接分步构建。

```powershell
$env:GIT_CEILING_DIRECTORIES = Join-Path $PWD 'build'
$version = python scripts/version.py show desktop --field version
xmake f -c -p windows -a x64 -m release --CROSSDESK_VERSION=$version --CROSSDESK_PORTABLE=true --USE_CUDA=false -y
xmake b -vy qianlimu
.\apps\desktop\scripts\windows\pkg.ps1 -Arch x64 -Portable -Version "v$version"
```

主程序位于 `build\windows\x64\release\QianLiMu.exe`，运行需要同目录的动态库和辅助程序。打包脚本在 `apps\desktop\scripts\windows` 生成 `qianlimu-win-x64-portable-v<版本>.zip`。详见[桌面构建说明](BUILD.md)、[Android](../apps/android/README.md)、[iOS](../apps/ios/README.md)和[鸿蒙](../apps/harmony/README.md)的构建说明。

## 旧协议的本机回归测试

以下仅供开发者验证历史兼容模块。客户端已停止提供手动地址连接和旧监听入口。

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

电脑和手机使用蓝色连接卡片与简洁的空列表。海岛、雪山和波纹封面放在[公共品牌资源](../apps/desktop/resources/brand)，Android 构建时由 Gradle 复制。开启预览且有可用缩略图时，客户端优先显示缩略图。浏览器登录页继续使用[竖幅插图](../apps/account/src/main/resources/static/landscape.webp)。

[生成脚本](../scripts/generate_brand_icons.cjs) 维护 23 份平台图标资源和桌面横幅 PNG。常规编译使用已生成的文件。修改 SVG 或横幅后，在项目根目录执行以下命令。

```powershell
npm install --prefix build/icon-tools --no-package-lock --ignore-scripts --no-fund --no-audit sharp@0.35.4
$env:NODE_PATH = (Resolve-Path 'build/icon-tools/node_modules').Path
node scripts/generate_brand_icons.cjs
node scripts/generate_brand_icons.cjs --check
```

需要检查真实界面时，按[本机预览流程](../apps/account/README.md)重新生成测试画面和压缩包。请只用隔离测试数据更新首页插图。键盘操作界面预览时，方向键切换分类或画面，Home 和 End 跳到首尾。打开大图后可选择实际大小，按 Esc 返回刚才的位置。

## 自建服务就绪以后

- **桌面端**　在设置中保存自建服务，再启用设备码。切换服务和暂停连接分别保存。停用前先结束远程会话。
- **Linux 无头控制台**　需先在相应配置中启用设备码。处于暂停状态时控制台不会建立连接。
- **移动端**　在网络设置中启用自建服务。停用服务后设备码连接暂停。中继信息由兼容的信令服务下发。
- **更新服务**　客户端的更新源独立于信令服务。桌面端地址集中在 `apps/desktop/src/version_checker/update_sources.h`，默认不启动检查任务。仅填写信令地址不会启用自动更新。发布流程只有在明确配置仓库变量 `QIANLIMU_VERSION_URL` 和 `QIANLIMU_DOWNLOAD_BASE` 后才会同步到下载服务器。

## 开发约定

应用包名使用 `cn.qianlimu.mobile`，macOS 使用 `cn.qianlimu.app`。保留了 C++ 命名空间、Android Java/JNI 命名空间、Xcode 工程名、部分 Xmake 配置项及原有协议标识，以便兼容上游组件。生成多语言资源时，请修改 `localization/catalog.json` 并运行 `python localization/generate.py`。校验可运行 `python localization/generate.py --check` 和 `python scripts/version.py check`。
