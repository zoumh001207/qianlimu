# 千里目官网与客户端发布记录

当前官网下载目录以北京时间 2026 年 12 月 17 日 17:27 至 17:29 更新后的文件为准。校验清单 `SHA256SUMS.txt` 与 `SHA256SUMS-1.7.10-20261217.txt` 内容相同，SHA-256 为 `92c897ccae0f7b671209b0607808eed0178df962cf1fd8f953c0253bb4b1cc60`。仓库内的 [releases.json](../apps/site/releases.json) 已按这组公开文件对齐。同日 01:40 的首发记录保留在下文，其中的安装包和源码包已被后续同名或改名文件替换。

[打开官网](https://qlm.zoumh.com/) · [PC 体验](https://qlm.zoumh.com/#pc) · [手机体验](https://qlm.zoumh.com/#app) · [双屏联动](https://qlm.zoumh.com/#duo) · [下载中心](https://qlm.zoumh.com/download/) · [本批校验清单](https://qlm.zoumh.com/dl/SHA256SUMS-1.7.10-20261217.txt)

## 当前公开下载

| 文件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| [Windows x64 安装版](https://qlm.zoumh.com/dl/qianlimu-win-x64-v1.7.10-20261217.exe) | 29,161,886 | `d78cac30a43ba4f179b1238668f2591b520388f45405f23b86369b2afda511fe` |
| [Windows x64 便携版](https://qlm.zoumh.com/dl/qianlimu-win-x64-portable-v1.7.10-20261217.zip) | 38,805,392 | `8bd42548d1daeb509c6250a88a26bda8d85b2434365b8593a7fe87923963bdd2` |
| [Android ARM64 APK](https://qlm.zoumh.com/dl/qianlimu-android-arm64-v1.7.10-20261217-preview.apk) | 33,068,877 | `91f63bb2f5899ef03893b650ec2e5d41920425870fb8886dcaefc9a5e5955e7a` |
| [macOS Apple 芯片](https://qlm.zoumh.com/dl/qianlimu-macos-arm64-v1.7.10-20261217.pkg) | 34,181,909 | `f96b4ca7c9bfadb0d692b412fe2d065c2aa5e21342e10ac63b3a6a33519891d6` |
| [macOS Intel](https://qlm.zoumh.com/dl/qianlimu-macos-x64-v1.7.10-20261217.pkg) | 37,195,293 | `df6f5ea70dfce3e1a50a5fb4cca6ab31b3c32c9b12ccd6a657cffe7d25cbaa36` |
| [Linux x86_64 DEB](https://qlm.zoumh.com/dl/qianlimu-linux-amd64-v1.7.10-20261217.deb) | 30,916,200 | `1c4b501e21380353270c5bb73e1644f5ebdf9abea0a4d0a9e4ba1d7187d06683` |
| [Linux ARM64 DEB](https://qlm.zoumh.com/dl/qianlimu-linux-arm64-v1.7.10-20261217.deb) | 28,913,772 | `b4276410442ad2b9bc3df5177b6c051c9c09718ae5108924a2fd4e08998b8d10` |
| [本期对应源码](https://qlm.zoumh.com/dl/qianlimu-source-v1.7.10-20261217.tar.gz) | 38,917,009 | `01930182b469680b494c83065ab82123dfcce25bf9566b38e10bcc104585c9b6` |

历史版本仍保留 12 月 15 日的 Windows、Android 和对应源码。更早的 `qianlimu-source-v1.7.10-20261217.zip` 仍可下载，但它不是当前校验清单中的对应源码，也不包含账号服务和官网源码。Windows、macOS 和 Linux 安装包未做代码签名或公证，Android 版使用测试签名。iOS、鸿蒙没有发布安装包。

已提交的 `chatgpt` 提交 `eb4c53a2` 早于这次公开源码包。源码包中的桌面界面、本地化文本和内嵌 Noto Sans CJK SC 字体与该提交不同。工作区已按公开源码包收回这些差异，便于仓库继续作为产品记录。本次没有改 GitHub 默认分支，也没有重新发布官网。

## 2026 年 12 月 17 日 01:40 首发

北京时间 2026 年 12 月 17 日 01:40:03，千里目官网已切换到 `v-8a37e78e8a79defc`。官网、PC、手机和双屏交互演示共用正式域名。保留原名称、标志、账号入口、协议版本和服务地址。

## 首发下载

| 文件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| [Windows x64 安装版](https://qlm.zoumh.com/dl/qianlimu-win-x64-v1.7.10-20261217.exe) | 26,050,759 | `1a46e89497e6cbce36ef0e1d6996164d5ffc5be86274f9686d406571f4d3ed9f` |
| [Windows x64 便携版](https://qlm.zoumh.com/dl/qianlimu-win-x64-portable-v1.7.10-20261217.zip) | 34,118,935 | `2f78cb060f1c4c3989ac7d57ca555aa0bd52c1695bfa5ed2db8a89b84a5b9537` |
| [Android ARM64 APK](https://qlm.zoumh.com/dl/qianlimu-android-arm64-v1.7.10-20261217-preview.apk) | 32,224,682 | `d2f203d6f498bbb137309422763d8ef8daa243cf7f94e322d248dce65df22f81` |
| [Windows 和 Android 对应源码](https://qlm.zoumh.com/dl/qianlimu-source-v1.7.10-20261217.zip) | 10,929,636 | `935d72756dc430790a0b80cb7876344baedcef3adcc34c7df28faae086a2ce62` |

上表只记录 01:40 当时发布的文件。同名的 Windows 和 Android 下载地址后来已被下午批次覆盖，现在打开这些链接会得到当前公开下载中的新文件。旧 ZIP 源码地址仍返回上表中的文件。

本次仅通过官网分发内测版，未启用自动更新或应用商店发布。macOS 保留 12 月 15 日版本和对应源码。iOS、鸿蒙没有发布安装包。Windows 安装版和便携版均未进行代码签名。便携版请解压到新的可写目录，保留旧版的配置和身份文件。安装版与便携版初次使用均默认仅 IP 直连。公网使用方法见[连接教程](https://qlm.zoumh.com/guide/#remote)。

Android 版本名为 `1.7.10`，构建号 10，包名 `cn.qianlimu.mobile`。使用本机 Android 测试签名，应用调试已关闭。证书 SHA-256 为 `1e8259f57f3e625eaa89075279a39fe9de5c4573d65e1ef47db1d7ebc1309d67`。12 月 15 日构建的官网 APK 使用临时 CI 调试证书，不能直接被本批次覆盖。请保留原应用和数据，在另一台测试设备安装。旧版的下载地址和已修复的 APK 保持不变。

## 生产变更与验证

- 本地 `chatgpt` 工作区基线为 `aa4568b116e015d1c30eede08db559d2a4ece163`，含未提交修改。MiniRTC 基线为 `19446f00578167c5ca64c88d5d0b66790d732dae`。通过独立下载目录直接发布，无 Git 推送。构建细节和源码级摘要分别见源码包里的 `CLIENT-BUILD.md` 和 `SOURCE-SHA256SUMS.txt`。
- 更新前按旧版清单核对全部 29 份网站资源和 7 个下载文件。先发布带构建日期的文件和对应源码，再核对下载与分段请求。原有客户端下载链接不变。官网主清单和同目录的 `web/current` 链接分别采用原子替换。
- 仅扩展千里目独立网关的静态资源路径，保留原代理、授权策略及下载路由。固定镜像隔离检查及运行中网关的 `nginx -t` 均通过，原地写入挂载文件并平滑重载。未重建入口、账号、数据库、信令或中继容器。账号页面、脚本、样式、协议和隐私政策正文与上线前一致。
- 本机和服务器通过正式 HTTPS 域名分别核对 57 份文件。公网流式读取 11 个新旧下载文件和两份校验清单，SHA-256 全部一致。4 个新文件的首尾分段请求均与原文件一致。验证 HTTP 跳转、压缩响应、匿名登录配置、服务健康、未登录资料及电脑接口拒绝访问。无真实账号登录，未提交表单或发送验证码。
- 浏览器核对 15 个界面、4 档桌面初始尺寸、6 档下载页视口、下载清单、激活链接及协议弹窗。Windows 的两种构建均通过 16 项测试。核对了 NSIS 安装包、服务、插件和驱动的解包内容，未在这台开发机上安装服务及驱动。
- 从本批源码包重新构建 Android。验签和 16 KB 对齐通过。Android 15 独立模拟器验证冷启动、同签名重装、从本机体验版覆盖安装，以及官网旧签名覆盖失败。常规仪器测试中 107 项通过，3 项需单独配置，其中设备 ID 验证已在 4 项公网配置测试中完成。未执行真实邮箱登录、合成远程会话或真实双机控制。实际内测信令证书已对照公开叶证书核实。

## 复核和回退

当前公开下载以文首清单为准。下面的摘要表只描述 01:40 那次切换，其中下载清单哈希 `0517de88…` 已被当前的 `92c897cc…` 替换。

在与当前 `releases.json` 一致的项目根目录中运行下列命令。完整下载检查会从公开域名读取现有和历史文件，逐个验证内容，不保存到本地。

```powershell
python.exe -I -B -X utf8 apps/account/deploy/edge/check_site.py
python.exe -I -B -X utf8 apps/site/verify_downloads.py --full
```

| 内容 | 切换前 | 切换后 |
| --- | --- | --- |
| 静态清单 | `8738fe01cba53bfc6992f267bbd12bc0b5ac72b130fac74e635e27b0eacbce59` | `8a37e78e8a79defcb2cfd26b7dcbd56c011266a0d758b743cde0e09c815f37ec` |
| 网关配置 | `5a805d563f199142bab4d30aa592c9fecc881fd8f9179a8f78f5d7c7fabf5f56` | `0b0c6240de382ef8cc58e262bcc006bbf2ce08ce940df0f443155a96550fbbc1` |
| 下载清单 | `cbdbb98fec3c069e32cb194784c17d02b5ad57db848dc1b8fafc53c880df5410` | `0517de8800d386d9bb2cbbda213a64d8dba2248f963de8824dcfccdd158c8c95` |

生产入口位于 `/opt/qianlimu/account-edge`。私有发布目录 `stage-www-20261217-935d72756dc4` 下的 `backup` 保留旧配置、版本标记、网站及下载清单。`validation` 保存本次验收结果。原静态版本 `web/v-8738fe01cba53bfc` 仍在。已核验两套目录和旧清单。

1. 先核对当前链接和三份摘要。若线上已有更新，使用对应的新记录，避免覆盖他人的版本。
2. 仅回退网页时，按[独立入口说明](../apps/account/deploy/edge/README.md)将 `web/current` 原子指回旧目录，再用旧清单核对公开网页。新版静态路由兼容旧页面。
3. 若同时撤回主下载清单，核对旧文件后在同一文件系统原子替换 `/opt/qianlimu/downloads/SHA256SUMS.txt`。保留带日期的文件、独立清单和源码入口，避免破坏已分享的链接。不要恢复 12 月 16 日修复前的无签名 APK。
4. 确有必要时再单独将网关配置写回原 inode，按入口说明验证语法并平滑重载。核验首页、账号、协议、旧下载和 API 健康。本次网页切换没有数据库迁移，不需要还原账号数据。
