# 千里目公网内测

电脑端在首页点「启用设备码」，等「本机信息」显示 9 位设备码。控制端在「快速连接」输入该设备码，确认启用连接服务，再验证被控电脑上的访问密码。双方使用同一服务，无需填写目标主机的地址和端口。若要停止接受新连接，请暂停设备码连接。

本目录包含内测构建、验证和服务器运维工具。普通构建不嵌入公网信令预设。账号、配对访问密码和设备身份互相独立。账号中心的部署和申请材料见[正式账号接入](../account/deploy/PRODUCTION.md)。

### 网络不稳定时

两端先保留自动选路。若出现画面停滞，请停止输入并断开，确认网络后再重新验证连接。在受控测试中，可在 Windows 和 Android 的「设置」开启「强制中继连接」，再选择「中继传输」。Windows 还需保存。切换后对新会话生效，建立连接之前请核对目标和授权。

| 选项 | 适用情况 |
| --- | --- |
| UDP / TCP | 默认中继候选，允许两种传输。 |
| TCP | 适合单独检查 UDP 不稳定时的表现。丢包、重传或拥塞仍可能导致画面停滞。 |
| UDP | 适合单独检查 UDP 链路。若 UDP 不可达，可能无法建立连接。 |

关闭「强制中继连接」恢复自动选路。协议选择只影响 ID 会话中本端到中继的传输，不会代替对端的设置。排查时可让两端选同一档并核对连接统计。Windows 暂停设备码连接时或由代理接管媒体时不显示这项选择。Android 的偏好只影响后续 ID 连接。无论选哪一档，单独更改传输协议都不会打开公网连接或授权访问。持续卡顿时请断开连接，检查两端的网络质量后再试。

## 当前内测边界

| 项目 | 当前约定 |
| --- | --- |
| 网络入口 | 仅内测客户端使用 `wss://rtc.zoumh.com:19099/`。不是网页或账号中心。 |
| 中继 | 13478 的 TCP 和 UDP 接受 TURN/STUN，28100 到 28163 的 UDP 用于中继分配。TCP 指客户端到 TURN 的传输。 |
| 校验 | 信令使用正规 CA 签发的域名证书，客户端按系统信任链校验并强制核对主机名 `rtc.zoumh.com`。没有向操作系统安装根证书，也不再 pin 叶证书。 |
| 开放范围 | 任何可达的测试客户端都可以登记自己的设备、取得临时中继凭据。访问远端仍须通过连接授权。未设置 IP 白名单。 |
| 账号与管理 | 账号预览只监听本机，正式账号须单独启用。管理端口不对外发布。公开统计接口有版本和在线计数。 |
| 资源 | 每个身份至多 6 个中继分配，总计 10 个。单分配 600,000 B/s，所有分配的带宽预留合计 6,000,000 B/s。输入和输出分别计量。连接可能同时申请多个分配。 |
| 隐私与费用 | 信令配置保留 14 天日志，过期离线设备保留期设为 90 天。流量由服务器承担。限额不能代替月度流量和账单监控。 |
| 分发 | 内测 Windows 尚无正式代码签名。内测 APK 为调试签名。没有启用在线更新，未公开发布安装包或真实账号入口。 |

信令使用固定摘要的 [CrossDesk Server v1.1.52](https://github.com/kunkundi/crossdesk-server/releases/tag/v1.1.52)。中继使用固定摘要的 [Coturn 4.17.2](https://github.com/coturn/coturn/blob/4.17.2/examples/etc/turnserver.conf)。带宽预留按每个分配计算，详见[分配逻辑](https://github.com/coturn/coturn/blob/4.17.2/src/server/ns_turn_server.c#L1313-L1328)。部署只管理本项目目录和两个容器。信令与中继均为单机服务，目前没有第二地域或自动故障转移。

## 核对和撤回

以下命令在已准备好的 Ubuntu 服务器上运行。以项目所有者身份进入专用目录，从已验证的私有通道核对证书摘要。不要导出整个 Compose 配置或复制私钥给客户端。

```bash
cd /opt/qianlimu/rtc
python3 -B manage.py check
```

| 目的 | 命令与影响 |
| --- | --- |
| 收回公网 | `python3 -B manage.py private` 先停本项目再改为回环监听。若本地端口被占用或证书无效，服务保持停止。 |
| 紧急停机 | `python3 -B manage.py stop` 核对项目标签和工作目录，只停止两个所属容器，保留配置、密钥和设备库。 |
| 恢复上一次的回环配置 | `python3 -B manage.py resume`，仅用于已停止的回环部署。 |
| 恢复上一次的公网配置 | `python3 -B manage.py resume --ip 189.24.71.159`，当前配置和主机地址必须一致，且所属容器须全部停止。 |
| 从回环切换到公网 | 在 `check` 通过后执行 `python3 -B manage.py public --ip 189.24.71.159`。失败会尝试回退本机，回退失败则停机。 |
| 更新中继模板 | 在维护窗口内保存上一版模板，再执行 `python3 -B manage.py refresh-relay --ip 189.24.71.159`。仅重建中继，会中断正在使用中继的连接。失败会尝试恢复原运行配置，需同时恢复上一版模板并重新检查。 |

用 `python3 -B status.py` 查看单次脱敏状态，或用 `python3 -B status.py --json` 输出固定字段。它只读取项目容器状态、已核对的信令统计和当前中继进程拥有的 UDP 套接字，不记录用户地址、设备号、口令或套接字编号。端口占用是采样值，不能用来推算每日流量。状态工具不会启动、停止、重建服务或自动发布告警。新实例请将 `deploy/status.py` 与 `manage.py` 一同部署为仅根用户可读写的文件。

- 返回 0 表示本次状态核对成功。公网和回环都会显示当前模式，请另外核对是否符合预期。
- 返回 1 表示无法核实，可能为停机、健康状态异常、证书失效或取样时实例切换。请执行 `python3 -B manage.py check`。
- 返回 2 表示中继端口占用达到分配上限的 80%、证书不足 30 整天，或当前容器有重启或内存终止记录。请按提示复查。

停机前应从 `/api/stats` 核对活动连接和正在恢复的连接。容器健康或 STUN 可用只能证明监听正常。实际可用性还需从外部运行下面的双向验证。出现 486 时先核对带宽预留、未回收的分配和同一身份占用量。不要把配额改成无限或放开私网中继。

### 在新的独立主机预演

只面向新目录。已有实例不要再运行初始化。使用 Linux、Docker Compose v2、OpenSSL 和 Python 3.11 以上版本。目标须有直接配置在网卡上的独立公网 IPv4。先确认专用目录和端口未被占用，不复用其他项目的容器或代理。

1. 在根用户管理的 `/opt/qianlimu` 内新建权限为 0700 的 `rtc`，按 0600 复制 `deploy/compose.yaml`、`deploy/turnserver.conf.in` 和 `deploy/manage.py`。以 0600 创建内容为 `qianlimu-rtc-v1` 的 `.owner`。
2. 核对并按 `compose.yaml` 里两个完整镜像引用逐个 `docker pull`，包括各自的 SHA-256。管理命令不自动拉取镜像。不要执行会影响整机的清理命令。
3. 在专用目录执行 `python3 -B manage.py init --ip <主机公网IPv4>`。它只生成回环配置和独立密钥。随后把 `rtc.zoumh.com` 的正规 CA 证书对放入 `private/certs/`（bundle 为完整链），执行 `python3 -B manage.py stage`，再执行 `python3 -B manage.py check`。
4. 证书文件名来自上游镜像约定。客户端只内置域名预设，不需要取回任何证书。不要拷贝配套的 key 文件、signal.env、nonce、设备库或日志。
5. 确定上线窗口、运营成本及流量上限后再执行 `public --ip`，从外部进行签名登记、分配和双向收发。若失败先撤回公网。不要覆盖原站点、重置账号数据或修改无关端口。

### 证书续期

信令证书为 Let's Encrypt 签发的 `rtc.zoumh.com` 域名证书，客户端走系统信任链，不 pin 叶证书。续期只需在服务器替换 `private/certs/` 下的证书对（bundle 放完整链、key 放私钥，文件名保持上游约定）并重启信令容器，旧客户端无需更新。续期后执行 `python3 -B manage.py check` 核对域名与链校验。旧香港机 IP 预设（189.24.71.159）已随域名化退役，新版客户端会自动把已保存的旧地址迁移到域名。

### 设备库备份与恢复演练

`snapshot.py` 仅管理信令的 SQLite 设备库。服务器使用 Python 3.11 以上版本，需要支持 SQLite 序列化的标准库和 cryptography。在新实例上将 `deploy/snapshot.py` 和 `manage.py` 一起部署为根用户私有的 0600 文件。

- 在线演练用 `python3 -B snapshot.py rehearse`。通过 [SQLite 在线备份接口](https://sqlite.org/backup.html)读取已提交的 WAL 数据。在内存中加密并按 [SQLite 反序列化约定](https://www.sqlite.org/c3ref/deserialize.html)校验结构、完整性和外键。演练不保存密钥或业务数据。
- 持久备份用 `python3 -B snapshot.py save`。初次保存会生成 `private/device-backup.key`。备份保存在专用 `backups`，使用随机 nonce 和 [AES-256-GCM](https://cryptography.io/en/latest/hazmat/primitives/aead/#cryptography.hazmat.primitives.ciphers.aead.AESGCM) 认证加密。保存后会回读核验。发现密钥丢失且已有备份时会拒绝重建密钥。
- 校验已有备份用 `python3 -B snapshot.py verify --file <文件名>`。参数只接受文件名。真正需要取出离线副本时可用 `export-staging --file <文件名>`，这会在新的私有目录生成明文副本，不会覆盖在线数据。
- 请将密钥和备份分开保管，限制人员访问。恢复前先确认版本和设备授权状态，处理已撤销凭据与过期会话，避免覆盖新数据。恢复副本和备份含有敏感信息，应按已公布的保留期限清理，不能通过公开下载页分发。
- 本工具只适用于不超过 64 MiB 的设备库。未启用定时备份、异地复制或自动恢复。备份不含信令证书、服务私钥、TURN 密钥、账号数据库和日志。服务器整体恢复仍需分别安全保管这些配置。账号备份使用[独立的部署工具](../account/deploy/README.md)。

### 为我的电脑提供在线状态

首次启动须明确启用设备码。Windows 用户主动把电脑加入账号后，另一台客户端只有在发布会话有效、心跳未过期、信令设备码与公钥匹配时才能从列表连接它。账号服务不会读取信令数据库。使用自建信令且未接入账号服务时，请在同一服务内输入设备码。

1. 首先完成同一主机上[正式账号服务](../account/deploy/PRODUCTION.md)的只读目录准备。需验证 `/opt/qianlimu/rtc`、`/opt/qianlimu/account-live` 各自的归属标记。勿将信令私钥、数据库、日志或备份目录挂载到账号容器。
2. 在信令专属目录核对 `manage.py`、`snapshot.py` 和 `presence.py`，均由 root 持有、权限 0600，使用与备份脚本相同的 Python 依赖。部署人员可在此目录运行 `python3 -I -B presence.py --once` 验证一次生成。核对退出码、文件时间和权限，无需将内容打印到日志。
3. 确认无误后可按本项目的独立服务模板 [qianlimu-presence.service](deploy/qianlimu-presence.service) 配置 systemd。单元文件应为 root 持有的 0644 文件。进程不依赖外网，只能写本项目的 `rtc-presence` 目录和隔离临时目录。每 5 秒原子替换 `online`，文件为 `root:10001` 持有、权限 0640。首行为毫秒时间戳，其余行为在线设备识别码与登录公钥的组合摘要。
4. 信令运行心跳已过期、设备库无效或超限时，发布器停止更新，避免用部分或过期结果刷新在线时间。账号服务拒绝超过 20 秒的摘要。移除电脑或结束发布会话也会阻止后续查询。已建立的远程会话仍应由双方单独断开。

## 构建与验收

Python 需 3.11 以上，依赖在 `tests/requirements.txt`。命令从仓库根目录运行。先按[本地构建](../../docs/BUILD.md)准备 Windows 工具链，按 [Android 构建说明](../android/README.md)准备移动端工具链。仅使用自建服务的构建不设置 `QIANLIMU_RTC_PROFILE`。信令预设域名固定为 `rtc.zoumh.com`，生成配置不需要任何证书文件。

本地编译前请检查 MiniRTC 子模块是否已包含 `require_full_srtp`。如果使用仓库固定版本的干净子模块，请在仓库根目录运行 `git -C deps/submodules/minirtc apply ../../../.github/actions/minirtc-fork/srtp.patch`，与持续集成的媒体加密要求保持一致。已经应用过的补丁无需重做。

```powershell
python.exe -B apps/rtc/make_profile.py
pwsh.exe -File scripts/build_windows_portable.ps1 -Test -Jobs 4 -RtcProfile build/rtc-profile -OutputName QianLiMu-DeviceCode
python.exe -B -m unittest discover -s apps/rtc/tests -p test_profile.py
```

`make_profile.py` 会核对上游信令文件摘要，生成固定域名预设的编译文件。它不改动 MiniRTC 子模块。源码快照包含主项目本地修改、固定版本的 MiniRTC、许可、构建配方、测试和三份原有回环 TLS 测试夹具，后者仅用于 Android 测试。快照没有 Git 历史、个人配置、线上密钥、账号库或编译缓存。Android 开发构建会使用快照基线生成许可信息，并标识为本地修改。

在 Linux 或 WSL 下构建 Android 时要将下面的变量指向**同一份**预设配置目录。Gradle 的原生任务会继承此变量。使用 Linux 本地文件系统上的工作副本可减少跨文件系统开销。

```bash
export QIANLIMU_RTC_PROFILE="$PWD/build/rtc-profile"
cd apps/android
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

回到项目根目录，先验证 APK 签名、架构与 16 KB 对齐，再执行组合打包。Windows 当前的 `build/windows/x64/release` 仍需是本次构建。组合包的 `QianLiMu/data/config.ini` 只预填服务并选择设备码模式，首次联网由用户确认。旧键 `ip_direct_only=true` 表示暂停设备码服务，`enable_ip_direct=false` 表示关闭旧监听。切回无预设构建后，再打预设包前须重新构建相应客户端。

```powershell
python.exe -B apps/rtc/package_beta.py --windows build/outputs/QianLiMu-DeviceCode/QianLiMu-1.7.12-windows-x64-portable.zip --android apps/android/app/build/outputs/apk/debug/app-debug.apk
python.exe -B scripts/package_qianlimu_source.py
```

### 区分可达、持续传输与视频可用性

下列操作限已确认归属的内测实例。默认用一次性检测，连续测试只在有足够空闲配额、流量和授权的时间段运行。控制台时间均为 UTC。单项通过无法证明另一项通过。

```powershell
python.exe -B -m unittest discover -s apps/rtc/tests -p test_observe.py
python.exe -B apps/rtc/tests/observe_public.py --samples 1
python.exe -B apps/rtc/tests/observe_public.py --samples 11 --json
python.exe -B apps/rtc/tests/hold_relay.py --seconds 1020
```

- `observe_public.py` 每 12 秒发起一次新的 HTTPS、UDP STUN 和 TCP STUN 事务。指定 91 次可观察约 18 分钟。任意一次失败便返回非零，UDP 单个请求没有重发。响应须核对事务号、长度及 [IPv4 映射属性](https://www.rfc-editor.org/rfc/rfc8489.html#section-14.2)。只在内存中比较每种传输的最近两次有效出口地址，输出首次、相同、变化或未知，不输出地址和端口。出口相同仍可能发生端口重映射、拥塞或现有连接中断。超时率不能直接当成视频丢包率。
- 可用 `--json` 仅输出匿名汇总。HTTPS 要求域名证书通过系统信任链校验，且返回的信令统计包含有效的在线、活动与恢复计数。`failures` 统计至少一项失败的采样轮数，每项另列成功数、失败数、最长连续失败次数和延迟。P50、P95 是成功请求耗时的最近秩分位数，无成功时为空，样本很少时请直接参考最大值。检测耗时包含建连和响应时间，不代表视频时延。完整通过返回 0，存在失败样本返回 1，检测无法完成返回 2。
- `hold_relay.py` 登记两个临时测试身份，分别通过 UDP 和 TCP 建立一个 TURN 分配，按五秒一个周期互发本次专用的随机数据，每轮最多四次尝试。分配每次请求 120 秒，通道刷新间隔 180 秒。1020 秒覆盖一次 900 秒凭据有效期。只核验已有分配持续传输，不用过期凭据申请新分配。最大成功间隔超过 15 秒、最终双向回执缺失、提前结束、已关闭或捕获异步异常均无法通过。日志区分 `relay` 和 `wss`。
- `--on-server` 供运维人员在服务器的千里目部署目录内作独立对照，不接受外部地址、认证参数或指定设备。只在受信任环境使用已审核的脚本和依赖。此模式从专用配置在内存签发测试凭据，跳过 WSS。不要将服务端配置或脚本运行环境复制给客户端。
- 帧测试使用下文的原生双端程序。每一端都可能申请一个以上的中继分配。开始前核对用量，避免并发测试占用全部额度。自动模式可能选中本机直连，需按实际输出的 `path` 解释。若画面停滞，先停止输入、断开并重新验证后连接。排查时分别核对客户端时钟、信令状态、分配余量和中继持续性，保留脱敏统计。请保留证书校验和系统防火墙，不要将含有设备身份的便携目录交给他人。

### 验收分层

- **离线**。在 Linux 上运行 `python3 -B -m unittest discover -s apps/rtc/tests -p test_deploy.py` 测故障回退和所有权校验。将测试模式改为 `test_snapshot.py` 可验证设备库备份。Xmake 读取内测配置后可构建并运行 `qianlimu_rtc_pin_test`，检查证书、时间、地址、隔离的信任库及内容变化。
- **真实公网**。运行 `python.exe -B apps/rtc/tests/check_public.py --cert $cert --sha256 $pin`，登记两个临时签名身份，对 UDP 和 TCP 分别建立两个中继分配并校验随机数据，测试结束释放。此项会访问部署实例并消耗少量流量。
- **原生双端**。在设置了内测配置的开发构建中构建 `qianlimu_rtc_pair_test`。运行 `python3 -B apps/rtc/tests/run_native_pair.py <测试程序路径> --mode udp --seconds 10`。还可选 `auto`、`tcp` 或 1020 秒的持续连接，后者会产生持续流量。两端只使用合成画面和随机数据。记录的耗时是整个测试耗时，不能当成单帧延迟。
- **移动端**。仅在空白、隔离的 ARM64 兼容模拟器 `QlmRtc35` 上安装应用和测试 APK，使用专用 adb 服务器端口 15146 和 `emulator-5584`，运行 `python3 -B apps/rtc/tests/run_android_pair.py <测试程序路径> --mode tcp`。测试不会接收外部设备号或访问密码。手机端通过应用的 NativeSession 验证至少 100 帧、明暗变化、SRTP 和可靠数据往返，无需真实屏幕、键盘、文件或系统剪贴板。
- **实际设备**。在获得设备所有者明确同意后，仍需在不同运营商和网络间测试 Windows 真实桌面捕获、方向切换、休眠唤醒、断线重连、输入与音频、文件传输及撤销授权。测试过程中先使用只读观看和不含个人信息的桌面。

安装资料见本地内测包的 `index.html`。客户端签名见 [Android 说明](../android/SIGNING_ZH.md)和 [Windows 说明](../../docs/WINDOWS_RELEASE_ZH.md)。源码快照和安装包校验文件分别保存，请通过可信渠道一起交付。
