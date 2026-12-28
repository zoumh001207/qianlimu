# 千里目账号中心的私有部署与正式接入

本目录只部署千里目账号服务及其专用 MySQL。账号站点与信令、中继、远程控制服务相互独立。示例始终将账号端口限制在宿主机回环地址。安装和调试请在自己的独立目录中操作。

## 首次在 Linux 上部署测试信箱

准备 Docker Engine、Compose v2、Python 3.11+ 和 Python `cryptography`。项目使用 `mysql:8.4` 与 `eclipse-temurin:21-jre-jammy`。请先核对镜像来源和本机资源。应用容器内存上限 512 MiB，数据库容器上限 700 MiB，执行临时恢复演练时还需要额外可用内存。

在构建机以 JDK 21 运行 `mvn -B -ntp -f apps/account/pom.xml package`。在服务器新建独立的私有目录，例如 `/opt/qianlimu`，将本目录的 `compose.yaml`、`initialize.py`、`preview_mailbox.py`、`backup.py`、`upgrade.py`、`check_config.py`、`verify_preview.py` 与构建的 `qianlimu-account.jar` 放在一起，核对 JAR 的 SHA-256。以下操作均在该目录执行。若已存在同名项目、数据库卷或配置，请先核对归属，已有部署直接进入升级步骤。

```sh
umask 077
mkdir -m 700 stage
chmod 700 .
chmod 644 qianlimu-account.jar
python3 -B initialize.py --test-mailbox
python3 -B check_config.py --expect preview
docker compose -p qianlimu up -d --wait
python3 -B upgrade.py status
python3 -B preview_mailbox.py --check
```

初始化只会新建 `.env`，不会覆盖已有文件。不要将环境文件、备份、私钥和运行数据放进版本库或压缩包。项目名为 `qianlimu`，数据库及普通数据库用户名均为 `qianlimu`，数据库卷为 `qianlimu_account-data`。宿主机只映射 `127.0.0.1:18581`。数据库不映射宿主机端口。应用容器使用只读文件系统和单独的运行用户。请不要把 `docker compose config` 的展开结果贴到日志、工单或聊天中。

### 从有授权的工作站访问

使用自己的 SSH 客户端先核对服务器指纹，再建立仅绑定到工作站回环地址的转发。将下方示例账号、主机和目录替换为实际部署信息。无需改变系统防火墙或开放公网账号端口。

```sh
ssh -tt -o ExitOnForwardFailure=yes -L 127.0.0.1:18581:127.0.0.1:18581 operator@example.invalid "cd /opt/qianlimu && python3 -u -B preview_mailbox.py"
```

等终端显示演示信箱就绪，再从浏览器打开 [本机账号中心](http://127.0.0.1:18581/)。服务只接受 `@qianlimu.test` 测试邮箱。交互窗口只显示打开之后产生的演示邮件，15 分钟后自动结束。演示信箱面向单人隔离验收，隧道内的操作员可以看到演示邮件，不应多用户共用。结束时按 Ctrl+C。测试信箱的临时邮件位于容器内存文件系统中，账号和设备关联保存在私有 MySQL。需要删除测试账号时在网页主动注销。

不要同时启动占用相同端口的本机预览。切换本机预览和隧道预览时请先退出前一个账号，关闭旧窗口，再用新的隐私浏览窗口。两个站点在浏览器中共用同一回环来源，后端数据库与凭据各自独立。

## 升级已有项目

在构建机运行完整测试并计算 JAR 的 SHA-256。将新包复制到服务器项目目录的 `stage` 子目录，使用独立文件名。不要直接覆盖容器正在读取的文件。核对本地部署脚本的版本与权限。更新工具只支持 Linux 本机 Docker 套接字和本项目的默认两服务 Compose 布局。

```sh
python3 -B upgrade.py status
python3 -B upgrade.py check next.jar --sha256 "$NEW_SHA256" --current "$CURRENT_SHA256"
python3 -B upgrade.py apply next.jar --sha256 "$NEW_SHA256" --current "$CURRENT_SHA256"
python3 -B upgrade.py status
```

- `CURRENT_SHA256` 是状态命令报告的在用包完整校验值。`NEW_SHA256` 取自可信构建机。`check` 不会替换应用。相同版本跳过重启。
- 更新前校验项目归属、容器健康、回环端口、应用挂载、当前 JAR 与迁移清单。`apply` 会先创建加密备份、保留 `stage/rollback-<旧校验值>.jar`，然后原子切换 JAR，只重建 `account` 服务。此时账号服务短暂中断，设备码连接不依赖该进程。
- 新版若未通过健康检查，工具尝试还原旧 JAR 并复核健康状态。自动回退不会清空、导入或逆向更改数据库。只有经过核对且保持旧应用兼容的新增迁移才允许自动更新。新版引入其他迁移时，先在独立副本完成验证，明确旧版兼容性和数据恢复步骤。
- 应用启动采用 Flyway。V1 建立账号和授权表，V2 记录身份环境，V3 增加微信会话复核标记，V4 记录客户端是否仍待确认。V4 对已有会话和旧应用写入的数据默认按已确认处理，保留原截止时间。回退后再升级也不会主动延长旧会话。V5 增加设备加入版本、个人电脑和临时状态两张表。登录设备可继续按旧字段清单写入。V6 为账号增加启用状态，历史账号默认启用。V7 给用户和邮箱身份分别新增可空的头像与密码摘要字段。既有账号沿用默认头像，用验证码或微信登录后可自行设置密码。请将升级脚本、备份工具和新迁移作为同一版本核对。禁止修改已经执行的迁移文件。更新账号应用时不要重建数据库容器、删除卷或运行全局清理命令。

### 演练 V3 至 V7 基线升级至 V7 和应用回退

将 `tests/rehearse_upgrade.py` 放入部署目录的 `stage`，新旧包都使用从构建机核对过的摘要。容器镜像 `mysql:8.4` 和 `eclipse-temurin:21-jre-jammy` 须已在本机。演练不替换正在运行的应用。

```sh
python3 -B stage/rehearse_upgrade.py next.jar --current "$CURRENT_SHA256" --sha256 "$NEW_SHA256"
```

脚本核对旧包的迁移连续且内容不变，候选包应包含完整的 V1 至 V7 迁移。即使两个服务包的数据库版本相同，也可在不联网的临时数据库中依次启动旧包、新包、旧包、新包。每次只额外启动一个应用，与临时库共享回环地址，使用临时密钥、独立账号和内存测试信箱。它检查旧会话到期时间、确认期限、应用回退后的读写、重新升级后的登录状态和迁移次数。演练期间持有千里目升级锁。结束时只释放本次创建的临时容器和文件。演练通过后再按升级步骤检查与发布。

已经升级时也能用保留的旧版 JAR 复测。将 `OLD_SHA256` 设为之前独立核对的旧包摘要。工具只接受完整的十六进制摘要，并且只读取 `stage/rollback-<摘要>.jar`。正在使用的包依旧要匹配 `CURRENT_SHA256`。如果复测的目标就是当前版本，`next.jar` 应是该包在 `stage` 内的副本，`NEW_SHA256` 与 `CURRENT_SHA256` 相同。

```sh
python3 -B stage/rehearse_upgrade.py next.jar --current "$CURRENT_SHA256" --sha256 "$NEW_SHA256" --from-rollback "$OLD_SHA256" --check-expiry
```

`--check-expiry` 会在演练库中额外领取一份凭据并让客户端暂时不确认。应用回退和再次升级时核对原有截止时间，然后等满真实的两分钟确认期，验证首次读取返回 401、没有增加登录事件且其余登录依然有效。该选项会增加演练用时，不会修改服务器时钟或在用数据库。期间请等演练结束后再运行升级或恢复命令。

### 核对私有预览的实际页面

首次启动或更新后，在部署目录运行 `python3 -B verify_preview.py --sha256 "$NEW_SHA256"`。使用可信构建机上记录的发布包校验值。检查工具只访问本机 `127.0.0.1:18581`，不经过系统代理，不跟随重定向，不传递登录凭据，不读取测试信箱或创建用户。

工具检查 Compose 服务归属、端口和容器挂载，再用九次匿名 GET 核对健康接口、登录方式、首页和六份静态资源。它会拒绝异常响应头、资源与 JAR 不一致、真实登录开关、额外配置字段或检查期间容器更换。仅适用于测试信箱，正式站点需另按下文验收。

## 加密备份与恢复演练

```sh
python3 -B backup.py create
python3 -B backup.py verify "$BACKUP_NAME"
python3 -B backup.py restore-test "$BACKUP_NAME"
```

`BACKUP_NAME` 仅填创建命令返回的文件名。工具面向小型数据库，限制未压缩备份为 64 MiB。导出表结构和长期业务表，保留电脑名称、关联记录和最近报告时间。排除电脑实时状态、识别码、会话、邮箱验证码、限流记录、微信授权状态及设备票据。首次备份生成私有 `.backup-key`，备份位于 `backups` 目录。请单独保管恢复密钥、部署密钥与加密备份。只有原机副本不能抵御主机丢失。保管时明确谁可以解密、保存多久以及注销后如何处理历史副本。

`restore-test` 只向新建的无网络临时 MySQL 容器恢复。它核对表结构、迁移状态、长期记录的账号归属、账号的登录身份与协议记录，并确认临时表为空，随后仅清理本次演练创建的容器。不会将数据导入运行中的业务库。若需要真实恢复，先停写并保存原库，在独立新库恢复经过验证的备份，逐一核对账号、身份绑定、删除记录与同一份 `QLM_SECRET`。`export` 仅支持将解密数据通过管道交给受保护的恢复程序，禁止直接向终端或普通日志输出。核对完成后另行安排切换。

### 使用合成数据验证备份工具

对备份工具进行二次开发时，可将 `tests/backup_roundtrip.py`、`backup.py`、`upgrade.py` 和本次验证的 `qianlimu-account.jar` 放在独立的私有测试目录中，使用 `python3 -B backup_roundtrip.py --sha256 "$JAR_SHA256"`。需要本机已有 `mysql:8.4` 镜像。无需复制生产数据、环境文件或恢复密钥。

也可追加 `--candidate next.jar` 从 `stage` 加载待发布包，所传摘要应对应这个候选文件。脚本先建立 V3 表结构、写入旧会话并依次执行 V4 至 V7，核对旧会话的默认值和到期时间，以及已有账号的默认启用状态。随后将虚构的账号、协议、身份、登录设备、个人电脑、活动和临时记录写到第一个断网临时容器，加密备份后释放该容器。随后在第二个断网临时容器中恢复，逐表比对长期记录的摘要，检查启用和停用状态均已保留，并确认所有临时表为空。只使用本次创建的临时密钥。常规升级和备份请使用与部署脚本同目录下的 `upgrade.py` 及本机默认 Docker 套接字，脚本会忽略外部传入的 Compose 项目和 Docker 目标覆盖。

## 上线前的只读配置检查

在千里目专用 Linux 目录中使用和本次部署匹配的 `check_config.py`、`upgrade.py`、`compose.yaml` 及私有配置。脚本复用升级工具的目录权限、端口和应用挂载检查，只在进程内读取 Compose 配置，不输出配置值，也不会重启服务或向外发信。检查前请确认该目录和 Compose 文件来自可信构建。

```sh
python3 -B check_config.py --expect preview
python3 -B check_config.py --expect both
```

| 模式 | 适用情况 |
| --- | --- |
| `current` | 按当前已配置的登录方式检查，也是缺省值 |
| `preview` | 只启用回环测试信箱，不保留正式发信或微信凭据 |
| `disabled` | 关闭全部登录方式 |
| `smtp` | 启用真实发信，可以接收通用邮箱地址 |
| `qq` | 启用真实发信并限定 `@qq.com` 收件地址 |
| `resend` | 检查 Resend SMTP 发信及收件策略，允许仅 QQ 或通用邮箱 |
| `resend-wechat` | 同时检查 Resend 发信、收件策略和微信登录 |
| `wechat` | 配置微信网站应用 |
| `both` | 同时检查限定 QQ 邮箱的发信与微信登录 |

返回值 0 表示本机静态配置检查通过，2 表示预期模式仍有待核对项，1 表示目录范围、权限或配置读取异常。演示站点运行 `--expect both` 应返回 2，可以据此列出待准备的正式资料。不要把正式凭据补到演示站点。检查不探测 DNS、证书、真实投递、微信应用权限、控制台中的授权域名或数据库已有的身份记录。

同一台主机保留演示站点时，请使用[独立正式包和申请步骤](PRODUCTION.md)。正式包使用 `account-live` 目录、`qianlimu-live` 项目、独立数据卷与回环端口 18582。不要把本目录的演示模板复制到另一个文件夹直接启动。检查配置后仍需单独核对正式服务的域名、代理、真实收件、扫码回调和备份恢复结果。

## 正式接入所需配置

使用 Resend 时请按[正式发信配置](PRODUCTION.md#使用-resend-发送验证码)操作。已有 QQ 发信服务可以切换到 Resend，继续使用原有登录邮箱。 已经使用 Resend 时，可按[开放通用邮箱](PRODUCTION.md#开放通用邮箱)调整收件策略。

准备独立的正式目录、数据库、密钥、可访问的 HTTPS 站点和正式运营资料。使用独立正式包时运行 `python3 -B production.py init qq` 或 `init both`。如果在没有预览项目的另一台隔离主机手动使用基础模板，才使用 `python3 -B initialize.py`，不带 `--test-mailbox`，按下表补齐私有配置。演示库与正式库必须分开。首次启用登录时服务会记录环境、摘要密钥校验值以及首次启用的微信应用标识校验值，避免误接另一套身份数据。

| 配置项 | 本项目用途 |
| --- | --- |
| `QLM_ORIGIN` | 正式账号站点，例如 `https://account.example.com`。主机名小写，不带路径、尾斜杠、用户名或查询参数。默认 HTTPS 端口省略 |
| `QLM_AUTHORITY` | 与站点一致的主机和非默认端口，用于容器健康检查的 Host 头 |
| `QLM_SECRET` | 每个环境独立生成，初始化工具使用 48 个随机字节。以 Base64 形式保管，数据库恢复必须匹配，切勿随意重置 |
| `QLM_DB_PASSWORD`、`QLM_DB_ROOT` | 由初始化工具分别生成，应用只接收普通数据库用户密码。运行中的数据库密码应按数据库管理流程变更 |
| `QLM_OPERATOR`、`QLM_CONTACT` | 站点运营主体和公开用户联系方式，任何真实登录方式启用前必须配置 |
| `QLM_DELIVERY` | `disabled` 关闭邮箱登录，`outbox` 只允许回环测试，`smtp` 使用加密发信 |
| `QLM_QQ_ONLY` | 默认 `true`，仅接受 `@qq.com`。Resend 正式环境可用 `production.py recipients all` 切换为 `false`。收窄前核实所有存量用户仍能完成验证 |
| `QLM_SMTP_HOST`、`QLM_SMTP_PORT` | 发信服务地址和端口。项目对 465 使用直接 TLS，其他端口要求 STARTTLS，验证服务器证书与主机名 |
| `QLM_SMTP_USER`、`QLM_SMTP_PASSWORD`、`QLM_SMTP_FROM` | 发送账号、发信专用凭据和发件地址。由站点运营者提供和保管，注册用户只输入收信邮箱及验证码 |
| `QLM_WECHAT_ID`、`QLM_WECHAT_SECRET` | 已启用网站登录的网站应用凭据，成对配置。两项留空时微信入口关闭 |
| `QLM_TRUSTED_PROXY` | 可选。仅填写应用实际看到的最后一跳可信代理 IP，允许一个 IPv4 或 IPv6 字面地址。空值时按直接连接来源限流 |

### 站点、邮件与微信验收

1. 在专属域名提供 TLS，代理到回环服务，保留请求原来的 Host 与 Origin。仅在代理能覆盖外部传入的 `X-Real-IP` 且上游入口已经隔离时启用 `QLM_TRUSTED_PROXY`。代理应将客户端地址写为单一 IP，例如按 [Nginx 代理模块说明](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_set_header) 覆盖 `X-Real-IP`。服务不采用客户端提供的 `X-Forwarded-For` 地址列表。不要把外部访问的协议或域名从任意转发头拼接出来。
2. 对微信回调路径和账号接口禁用包含查询字符串、请求体及凭据的访问日志。授权码与状态不能进入分析工具、错误上报或第三方脚本。核验 `/api/v1/config` 中邮箱、微信、运营信息与预期一致。
   项目入口模板已透传原生客户端的登录设备接口。若自建网关按路径放行，请同时允许 `GET /api/v1/client/sessions` 和 `POST /api/v1/client/sessions/revoke`，透传 `Authorization` 和 `X-Qlm-Request`，禁用缓存与写请求重试。此功能复用现有会话及设备表，无须新增迁移。

   未登录找回密码还需放行四个 POST 路径，分别是 `/api/v1/password/recovery/request`、`/api/v1/password/recovery/reset` 及中间带 `client/` 的 `/api/v1/client/password/recovery/request`、`/api/v1/client/password/recovery/reset`。保留原始同源标记，禁止缓存、重放和记录请求或响应正文。先更新账号服务，再更新网页资源。新页面通过 `/api/v1/config` 的 `passwordRecovery` 识别支持情况。此功能复用现有验证码、账号和会话表。
3. 选择可用的发信服务并准备可用的发件地址和 SMTP 凭据。只向明确授权的验收邮箱发送一次性测试邮件，检查送达、发件人、超时和退信。QQ 邮箱验证码注册与 QQ 互联授权登录是两种不同业务，本项目实现前者。
4. 在[微信开放平台](https://open.weixin.qq.com/)核对网站应用和已配置的授权回调域名。服务发起 `snsapi_login`，完整回调地址为 `QLM_ORIGIN` 加 `/api/v1/wechat/callback`。网站应用的回调由浏览器完成，Windows 与 Android 通过设备码关联同一账号。不要把应用密钥放入网页或客户端。真实应用上线前需用授权测试用户核验同意、取消、重复回调、绑定、跨方式登录和解绑。
5. 运营主体、隐私政策、协议版本、数据留存、备份恢复、外部访问策略、邮件投递和真实扫码均应单独验收。模拟提供方的联测不能证明真实第三方服务已开通。修改账号配置不会开启远程控制网络服务。

## 运维联测

[compose_check.py](../tests/compose_check.py) 只在专用测试信箱部署中使用。把它放在部署目录的 `stage` 下，从部署目录执行 `python3 -B stage/compose_check.py`。它检查测试模式，在回环服务创建随机测试身份，用公开接口验证单次消费、并发撤销和注销，遵守验证码发送间隔。测试不需要任何真实邮箱或微信凭据。生产站点请勿启用测试信箱，也不要使用该联测脚本。
