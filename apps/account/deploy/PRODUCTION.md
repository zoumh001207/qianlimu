# 千里目正式账号接入

当前 [千里目账号中心](https://qlm.zoumh.com/account/) 与[官网](https://qlm.zoumh.com/) 共用本项目独立的 HTTPS 入口，使用邮箱验证码登录，收件范围可通过公开配置核对。账号服务来源仍为 `https://qlm.zoumh.com`。维护现有站点请先查看[独立网关和公网核验](edge/README.md)，不要在现有服务器重复初始化或占用共享的 80、443 端口。下文中的域名申请和首次配置供新环境使用。微信登录已暂停，远控的设备 ID、访问密码与站点账号互相独立。

## 需要站点负责人办理的事项

| 材料 | 如何准备 | 可以告诉开发者的信息 |
| --- | --- | --- |
| 域名 | 在注册商搜索喜欢的 .com、.cn 或 .top，比较首年和续费，按注册商要求完成注册和实名认证。可先看 [西部数码查询](https://domain.west.cn/whois?q=qlmdesk.cn)。价格和可注册状态以提交订单时为准。 | 已购买的主域名，以及允许使用的账号和下载子域名。暂时不需要将任何域名解析到现有站点。 |
| 公开资料 | 确定运营主体名称和用于处理隐私、申诉、账号数据请求的联系方式。准备网站简介、使用说明、用户协议和隐私政策。 | 可对外展示的主体名称和联系邮箱等公开资料。 |
| QQ 发信邮箱 | 用千里目专用账号登录 [QQ 邮箱](https://mail.qq.com/)，在设置的账号与安全或客户端服务中找到 IMAP/SMTP，完成验证并生成专用授权码。参见 [腾讯轻联的 QQ 邮箱说明](https://hiflow.tencent.com/document/applications/qq-mail/) 和 [操作图解](https://consumer.huawei.com/cn/support/content/zh-cn16108643/)。 | 发信邮箱地址、是否已启用，以及一个明确授权用于收信测试的邮箱。授权码留在你手里。 |
| 微信登录 | 登录 [微信开放平台](https://open.weixin.qq.com/)，核对开发者资质认证，在管理中心创建 **网站应用**。准备名称、简介、图标、网站地址和申请页面要求的主体资料。提交审核并确认微信登录权限，配置授权回调域名。可参考 [网站应用接入说明](https://docs.authing.cn/v2/guides/wechat-ecosystem/wechat-web-app.html)。实际要求以平台当前控制台为准。 | 审核状态、允许的回调域名、是否已有网站应用 AppID。AppSecret 只在服务器本机输入。 |

新版客户端可用邮箱验证码直接登录。旧版支持 QQ 邮箱，也可在浏览器确认 8 位登录码。这里的邮箱登录使用邮件验证码，不需要申请 QQ 互联应用。微信参数使用网站应用自己的 AppID 与 AppSecret。不要使用公众号、小程序或移动应用的凭据代替。

例如，若账号站点为 `https://id.example.cn`，微信控制台的授权回调域名填 `id.example.cn`，程序使用的回调路径为 `/api/v1/wechat/callback`。示例域名仅说明填写格式。只有在确认站点所有权、DNS、服务器入口与证书方案之后再配置解析。

## 范围和数据隔离

| 环境 | 目录 | Compose 项目 | 回环端口 | 数据卷 |
| --- | --- | --- | --- | --- |
| 演示信箱 | `/opt/qianlimu` | `qianlimu` | 18581 | `qianlimu_account-data` |
| 正式账号 | `/opt/qianlimu/account-live` | `qianlimu-live` | 18582 | `qianlimu-live_account-data` |
| 公网内测连接 | `/opt/qianlimu/rtc` | `qianlimu-rtc` | 独立的信令及中继端口 | 独立设备数据 |

正式目录只接受 `account-live` 这个末级名称。请使用受信任的 Linux 终端、Python 3.11+、cryptography 和 Docker Compose v2。首次配置前准备已验证来源的 mysql:8.4 和 eclipse-temurin:21-jre-jammy 镜像。不要向公网发布 18581、18582 或 MySQL 端口。正式账号的登录记录不提供远控权限。

## 安装和演练

本次服务器已放好正式部署目录，**不要覆盖或重复解包**。更换到一台新机器时才需要从发布端用 `python -B scripts/package_account_live.py` 生成归档，在新机器上核对摘要并解压到空目录。正式目录和 stage 使用 0700，脚本、配置和归档仅允许运维人员访问。JAR 是不含运行凭据的只读构建文件，需允许容器内用户读取。

```sh
cd /opt/qianlimu/account-live
python3 -B production.py rehearse
```

上面的检查不启动服务或联系供应商。首次配置之前还可运行 `python3 -B stage/rehearse_production.py --sha256 <发布方提供的JAR摘要>`。它仅在没有正式环境文件时可用，使用无外网的一次性 MySQL 和应用容器验证迁移、账号功能开关、微信授权链接与取消回调。需要额外的可用内存，不会读取演示库。

## 录入真实配置

仅在域名已确定、公开材料齐全时执行。通过受信任的 SSH 交互终端进入正式目录。新建应用密钥与数据库凭据由工具随机生成。不要把服务器密码、SMTP 授权码、AppSecret、私钥或完整环境文件发到聊天、工单、代码库或命令行。

```sh
cd /opt/qianlimu/account-live
python3 -B production.py init qq
python3 -B production.py check
```

首次开通两种方式用 `init both`，仅使用微信用 `init wechat`。界面会依次提示账号域名、公开运营主体、公开联系方式和最后一跳代理 IP。未核实代理地址可留空，服务将按直连来源进行限流。输入 SMTP 授权码和微信应用密钥时不回显。配置工具拒绝覆盖已有环境。

微信通过审核后用 `python3 -B production.py update wechat` 追加，或用 `update qq` 追加发信邮箱。相同提供方的凭据更换也可使用 update。工具保留原数据库、摘要密钥和已有微信应用标识。修改前应安全保管旧配置，修改后服务不会自动重启。禁止随意再生成摘要密钥、更换微信 AppID 或把演示库导入正式环境。

## 使用 Resend 发送验证码

Resend 负责投递，收件范围单独管理。现有配置升级及轮换密钥均保留原收件范围，新建站点默认仅接收 QQ 邮箱。Windows 本机 QQ 模式不受影响。切换发信服务或调整收件范围不需要迁移数据库，也不需要更换域名。邮件带有「千里目远程桌面」发件名称，同时提供纯文本和 HTML 两种正文。

1. 在 [Resend 域名控制台](https://resend.com/domains) 添加发件地址中 @ 后面的完整域名。本站使用 `qlm.zoumh.com`，从东京发信，只启用发送，关闭打开及点击追踪。按控制台给出的主机名和值添加记录，CNAME 使用仅 DNS。保留官网 A 记录、主域和原有收信 MX。等待发送状态为 Verified。详见 [Cloudflare 配置说明](https://resend.com/docs/guides/dns/cloudflare)。
2. 在 [API Keys](https://resend.com/api-keys) 创建仅限该域名的 Sending access 密钥。仅将它作为服务端 SMTP 密码使用。切换前确认账号服务器能连接 `smtp.resend.com:2587` 并完成 STARTTLS，核对收件方范围、发信额度和官网隐私说明。已有的 `QLM_ADMIN_EMAILS` 管理员名单会原样保留。
3. 新环境首次配置用 `python3 -B production.py init resend`，若同时需要微信则用 `init resend-wechat`。已有环境保留原文件和数据库，在私有目录备份当前配置，核对并同步本版本的 `production.py` 和 `check_config.py`。在已使用独立入口的环境同时核对入口目录中的 `trust_proxy.py`。仅更新 JAR 不会更新这些工具。
4. 在已有正式环境执行以下命令，按提示输入发件地址（本站为 `no-reply@qlm.zoumh.com`）和隐藏输入的密钥。脚本固定用户名为 `resend`，和发件地址分开配置。静态检查不连接 Resend，也不代表实际投递成功。

```sh
cd /opt/qianlimu/account-live
python3 -B production.py update resend
python3 -B production.py check
python3 -B check_config.py --expect resend
```

确认检查结果后执行下文的启动步骤使配置生效。已有微信的环境使用 `--expect resend-wechat`。轮换密钥仍用 `update resend`，保留原发件地址。回退到 QQ 发件服务前请先确认仍处于仅 QQ 收件模式，再使用 `update qq` 输入之前的 QQ 发件账号与专用授权码，重新检查并启动。不要混用两家的凭据。一次仅启用一家发信服务，投递结果不明时避免重复发码。

## 开放通用邮箱

已配置 Resend 的站点无需重新录入密钥。先按[升级说明](README.md)备份当前配置和应用，更新账号服务 JAR、配套管理脚本和官网静态资源。确认运营方已核对发信额度和退信处理，保留原来的登录限制与频率限制。仅改旧版服务配置时，旧客户端接口仍会拒绝其他邮箱。

```sh
cd /opt/qianlimu/account-live
python3 -B production.py check
python3 -B production.py recipients all
python3 -B production.py check
python3 -B check_config.py --expect resend
python3 -B production.py start
python3 -B upgrade.py status
```

`recipients all` 仅修改 `QLM_QQ_ONLY=false`，重复执行不会重写未变的配置。启用微信的环境将检查参数换成 `--expect resend-wechat`。在与官网版本一致的仓库根目录执行以下只读核验，不申请验证码。

```sh
python3 -I -B apps/account/deploy/edge/check_site.py --recipients all
```

确认 `/api/v1/config` 中 `email=true`、`qqOnly=false`、`testMailbox=false`。既有 QQ 账号可继续登录。更换邮箱需要登录原账号并验证原地址和新地址。只有在确认不存在依赖其他邮箱的账号后，才可用 `production.py recipients qq` 恢复仅 QQ 收件，并重新执行启动和核验，核验参数改为 `--recipients qq`。已有非 QQ 用户时收窄范围会影响其登录、换绑和安全验证。

## HTTPS 接入和启动

```sh
cd /opt/qianlimu/account-live
umask 077
python3 -B production.py gateway > stage/account.nginx.conf
python3 -B check_config.py --expect current
```

生成的 Nginx 配置只写到项目目录。请先核对现有入口归属，未经授权不要替换现有网站、占用原有端口或重载共享代理。模板假设已有独立域名并由同一主机的 Nginx 终止 TLS，证书路径为本目录 tls 下的 fullchain.pem、privkey.pem。使用其他代理时按实际网络调整。模板仅接受指定主机名，覆盖来源地址头，保留 Origin 与回调参数，禁用请求日志，不将回调凭据发往第三方分析工具。请检查所有上游代理的日志策略。参考 [Nginx 代理模块](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_set_header)。

在核实正式目录、数据备份和 HTTPS 条件后，以下步骤会**实际创建正式实例或更新正在运行的应用**。在干净的运维终端执行，避免用调用者的环境变量覆盖配置。使用专用启动入口，不要打印完整 Compose 配置。

```sh
cd /opt/qianlimu/account-live
python3 -B production.py start
python3 -B upgrade.py status
```

正式入口只监听回环地址。发布前验证外部证书链、站点 Host、域名来源、浏览器安全 Cookie 和微信授权回调，不应出现演示信箱入口。用获授权的测试邮箱检查单次真实送达，再核对授权扫码、取消、重复提交、续签及撤销设备。确认加密备份可恢复后再公开。不要在正式环境使用演示信箱工具。

## 客户端登录和个人电脑

先用配套的 `backup.py` 做备份和恢复演练。V5 保留电脑备注、设备归属和最近报告时间，另表存放不参与备份的实时状态。V6 为账号增加启用状态，备份与恢复演练同时核对启用和停用账号。V7 增加头像及登录密码摘要，升级工具须包含对应迁移摘要。参见[升级与回退演练](README.md)。账号中心页面、客户端和账号服务需一并更新。同步更新反向代理的账号接口请求上限及内存缓冲区至 20 KiB，以便上传缩略图。服务仅对两个头像接口放宽上限。

正式模板为应用增加 `QLM_RTC_INDEX=/run/qlm-rtc/online` 和只读目录 `./rtc-presence`。首次使用新模板时，`production.py start` 在本项目正式目录创建 `root:10001` 持有的 0750 目录。已有目录的权限有误时会终止。旧配置仍可启动，没有在线摘要时电脑显示未核验，客户端无法领取远控识别码。仅替换旧版 JAR 不会新增目录挂载。

使用已有的正式环境时，先在隔离目录核对模板差异、包摘要和数据库兼容性。保留原有配置、数据卷、目录归属标记和部署密钥。仅在同机的千里目信令环境启用[独立在线摘要服务](../../rtc/README.md#为我的电脑提供在线状态)。升级后核对正常状态、撤销登录、移除电脑和摘要过期四种情况。停用摘要服务时无需停止信令或改动其他站点。

## 运维

`python3 -B backup.py create` 创建加密备份。单独保管备份密钥和正式环境文件。在隔离环境用 `python3 -B backup.py restore-test <备份文件名>` 验收恢复。新版本使用 `upgrade.py check`、`upgrade.py apply`，以部署包随附版本为准。暂停时可在正式目录执行 `docker compose -p qianlimu-live --env-file .env -f compose.yaml stop`，保留数据卷。发现疑似凭据泄露时通过相应提供方撤销并更换凭据。
