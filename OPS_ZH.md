# 千里目运维与发版手册

给接手发版的协作者（Codex / Grok / Muse）看。**本文不含任何密码、密钥、私钥**，凭据只在服务器和负责人手里，不要把凭据写进仓库或聊天。

## 仓库与分支

- GitHub：`zoumh001207/qianlimu`（公开，GPL-3.0，fork 自 CrossDesk，上游 1.7.10）
- MiniRTC fork：`zoumh001207/minirtc`（默认分支 `dev`；注意其 SRTP 提交是混合版本树，不要直接用）
- 分支：`main`（发布）、`muse`（Muse 开发）、`chatgpt`（ChatGPT 开发）。各自只推自己的分支；**合并到 main 必须负责人确认**。
- 客户端版本号在 `scripts/version.py`（当前 1.7.10）；发布版本命名 `v1.7.10-<YYYYMMDD>`（Asia/Shanghai）。
- CI：`.github/workflows/build.yml`，推任意分支和 `v*` 标签触发。Windows x86 构建已移除；HarmonyOS 双架构失败是既有问题、非阻塞。
- SRTP 强制加密修复在 `.github/actions/minirtc-fork/`（构建时对钉住的 MiniRTC `19446f0` 打补丁），不要删。
- `make_profile.py` 必须保持 Python <3.9 兼容且打印纯 ASCII（Windows runner 是 cp1252）。
- Android 正式签名 keystore 不在仓库（负责人本地保管）；CI 出的是未签名/调试包，正式包本地签名后上传。正式签名包不能覆盖旧调试签名包，用户需卸载重装，下载页已注明。

## 服务器

| 机器 | 地址 | 用途 |
| --- | --- | --- |
| 德国法兰克福 | `109.175.211.184` | 生产：官网、账号服务、管理端、下载、RTC 信令、授权服务 |
| 香港 | `189.24.71.159` | 回滚备用，2027-01-02 到期不续费 |
| 杭州 | `47.97.105.43` | 备份机 |

- 德国机 SSH：root 密钥登录（密钥在负责人/Muse 处）。长传输容易断，**大文件用 rsync `--append-verify` 续传**，不要用 scp 传 30MB 的 jar。
- 域名：`qlm.zoumh.com`（官网+账号+管理端，Cloudflare 代理）、`rtc.zoumh.com`（信令，灰云直连德国机，Let's Encrypt 证书到 2027-03-25，每日 04:17 自动续期）、`license/auth.zoumh.com`（授权，灰云）。`wanyusi.com` 是另一个项目，不要动。

## 德国机目录

- 官网：`/opt/qianlimu/account-edge/web/`，`current` 软链指向 `v-<hash>` 版本目录；网关 nginx 配置 `/opt/qianlimu/account-edge/nginx.conf`（容器 `qianlimu-edge-gateway-1`，改完 `nginx -t` 后 reload）。
- 下载包：`/opt/qianlimu/downloads/`（文件权限 644，否则 403），官网 `/dl/<文件名>` 直链。
- 账号服务（正式）：`/opt/qianlimu/account-live/`，Compose 项目 `qianlimu-live`，宿主机回环端口 18582（容器内 18581）；演示环境在 `/opt/qianlimu/`（18581）不要混。
- RTC：`/opt/qianlimu/rtc/`，信令 WSS `rtc.zoumh.com:19099`，coturn 13478。客户端开箱预设在 `preset_signal.h`。

## 官网发版

```sh
cd apps/site
python3 -m unittest test_site        # 13 个测试须全过
python3 build_site.py --manifest     # 输出 build/qianlimu-site/<hash>.sha256
```

部署（打包单文件上传，避免逐文件 SFTP 断连）：

```sh
cd build/qianlimu-site
tar czf /tmp/site-<hash>.tar.gz <hash> <hash>.sha256
scp /tmp/site-<hash>.tar.gz root@109.175.211.184:/tmp/
ssh root@109.175.211.184 '
  cd /opt/qianlimu/account-edge/web
  tar xzf /tmp/site-<hash>.tar.gz
  mv <hash> v-<hash>
  cd v-<hash> && sha256sum -c ../<hash>.sha256   # 须全部 OK
  cd .. && find v-<hash> -type d -exec chmod 0755 {} + \
        && find v-<hash> -type f -exec chmod 0444 {} + \
        && ln -sfn v-<hash> current'
```

验证：`https://qlm.zoumh.com/`、`/download/`、`/guide/` 均 200。
注意：下载按钮直链文件名来自 `apps/site/releases.json`，发新版时同步更新；`SHA256SUMS-<版本>.txt` 必须按文件名排序。

## 账号服务 / 管理端发版

```sh
cd apps/account
mvn -B -ntp package    # JDK 21；国内网络可用阿里云 Maven 镜像 settings
sha256sum target/qianlimu-account.jar
rsync --append-verify target/qianlimu-account.jar \
  root@109.175.211.184:/opt/qianlimu/account-live/stage/qianlimu-account-<日期>.jar
ssh root@109.175.211.184 '
  cd /opt/qianlimu/account-live
  chmod 644 stage/qianlimu-account-<日期>.jar
  python3 -B upgrade.py check qianlimu-account-<日期>.jar --sha256 <上面算的>
  python3 -B upgrade.py apply qianlimu-account-<日期>.jar --sha256 <上面算的>'
```

- `upgrade.py` 会自动加密备份、校验迁移；新增数据库迁移要先把迁移文件哈希登记进 `deploy/upgrade.py` 的 `ADDITIVE` 表（只允许新增字段类迁移）。
- 管理端：`https://qlm.zoumh.com/admin`，管理员 = 账号绑定邮箱在服务器 `.env` 的 `QLM_ADMIN_EMAILS` 白名单内（先在 `/account/` 用该邮箱登录）。功能：用户列表/搜索、详情、停用/启用（停用踢全部会话且禁登录）、踢下线、删除。
- 网关 nginx 只放行 `/admin`、`/admin.css`、`/admin.js` 三个固定路径转发账号服务；改路由要同步改 `apps/account/deploy/edge/nginx.conf` 并部署到服务器后 reload。
- 验证：`https://qlm.zoumh.com/api/v1/health` 返回 UP，`/admin` 200，未登录调 `/api/v1/admin/stats` 返回 401。

## 客户端发版

1. 推分支触发 CI，确认 Windows x64 / Linux 双架构 / macOS 双架构 / Android / iOS 构建绿（macOS runner 偶发失联，重跑即可）。
2. 下载 CI 产物 8 个包：Windows 安装版+便携版、macOS arm64+x64、Linux amd64+arm64、Android APK、源码包。
3. Android 正式签名（负责人本地 keystore，密码不在仓库）。
4. 生成 `SHA256SUMS-<版本>.txt`（按文件名排序），更新 `apps/site/releases.json`。
5. 上传包到德国机 `/opt/qianlimu/downloads/`（rsync，chmod 644），再按官网流程部署站点。
6. 验证下载页 200、`/dl/<包名>` 返回 206（Range）。

## 红线

- 不把任何密码、token、keystore、私钥写进仓库、聊天或日志。
- 合并 main、发版、改 DNS、重启/升级服务器：负责人确认后做。
- 官网不宣传开源（负责人决定），但 `/open-source/` 直达页、GPL 文本、源码包、协议中的 GPL 条款保留，不要删。
- 下载按钮必须直链下载，不要跳转中间页；页面能不显示的从简。
