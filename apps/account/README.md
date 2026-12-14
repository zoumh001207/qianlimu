# 千里目账号中心

账号中心负责注册、登录、身份绑定和管理登录设备。千里目远程桌面的局域网 IP 直连可独立使用。账号登录不会开放屏幕访问，不会写入远控密码，也不会自动启用信令、穿透、中继或更新服务。

申请 QQ 发信和微信网站应用时，可以先看[登录申请资料](APPLICATION_ZH.md)。在仓库根目录执行 `python -B scripts/package_account_application.py` 可离线整理填表文案与现有品牌图标。生成的 `build/outputs/operations/QianLiMu-login-application.zip` 只供负责人准备材料，不能代替平台审核。

需要核对 QQ 邮箱出口、单封投递或验证码登录流程时，请查看[QQ 邮箱发信核验](SMTP_ZH.md)。默认检查不登录、不发邮件。日常回归可以只用本机模拟邮箱和临时证书。

## 第一次体验

### 公网 QQ 邮箱登录

访问[千里目账号中心](https://qlm.zoumh.com/account/)，填写本人 QQ 号或 QQ 邮箱并申请验证码。首次验证后自动注册。Windows 和 Android 客户端仍填写 `https://qlm.zoumh.com` 并检查服务，不加网页路径。旧客户端打开官网时可点右上角的“账号中心”，设备确认链接会自动进入授权页。请只在本人发起登录的页面输入验证码。运维复查见[独立 HTTPS 入口](deploy/edge/README.md)。

官网提供[用户协议](https://qlm.zoumh.com/terms/)、[隐私政策](https://qlm.zoumh.com/privacy/)、[账号注销](https://qlm.zoumh.com/support/#close)、[其他数据删除](https://qlm.zoumh.com/support/#delete)及[投诉渠道](https://qlm.zoumh.com/support/#report)。本机预览和自托管环境继续使用本地账号页。官网构建及联动检查见[站点维护说明](../site/README.md)。

### Windows 本机 QQ 邮箱登录

本机调试可以用[源码启动说明](windows/README.md)配置本机账号中心。已经配置好的电脑直接运行 [start-qq.cmd](windows/start-qq.cmd)。它从当前源码启动，固定使用 `http://127.0.0.1:18581/`，只开放 QQ 邮箱验证码登录。首次验证自动注册，重启后保留账号与设备记录。账号库和发信设置留在当前 Windows 用户的独立目录，不同步到公网账号中心。

### 在本机预览

需要 Java 21。使用预览压缩包时，完整解压后双击 `start-preview.cmd`，具体流程见[本机预览说明](preview/使用说明.md)。从源码构建时，请在仓库根目录打开交互式终端。

```sh
mvn -B -ntp -f apps/account/pom.xml package
java -jar apps/account/target/qianlimu-account.jar --local-preview
```

打开 [本机账号中心](http://127.0.0.1:18581/)。用 `demo@qianlimu.test` 等虚构邮箱获取验证码。六位验证码只显示在本次启动的终端。关闭终端或按 Ctrl+C，内存数据库和登录状态随进程结束而清除。下载过的账号资料由使用者自行保管。为避免将验证码写入日志，启动命令不接受输出重定向和其他命令行选项。

### 连接客户端

1. 在 Windows 便携版的首页选择“账号中心”。预览模式保留 `http://127.0.0.1:18581`，正式使用时输入运营方指定的可信 HTTPS 站点。Android 从设置页打开账号中心，只允许可信 HTTPS 站点。手机上的回环地址指向手机自身。可先点“检查服务”查看站点当前是否只提供测试信箱、开放 QQ 邮箱或微信登录。检查本身不会发邮件、申请设备码或生成安装标识。
2. 获取设备码前可手动填写设备名称，留空时使用平台名。名称用于在网页确认本次申请，新设备首次登录后会用它登记。客户端不会自动采集主机名，编辑服务地址后清空原名称。客户端获取一组形如 `ABCD-2345` 的设备码。使用浏览器在同一站点登录，进入“添加设备”。浏览器入口也可以使用 `/#activate`。先核对平台、名称、设备码和将要登录的昵称、账号 ID，再确认登录。过期或已取消的设备码会从确认页移除。仅确认本人在自己设备上发起的请求。不要按其他人的要求代输设备码。
3. 发起申请的客户端使用私有随机票据领取登录凭据。浏览器里的设备码本身无法领取令牌。客户端只可用令牌读取本人的基本资料或退出。领取后，客户端会自动用这份凭据读取自己的资料，完成登录确认。若回复丢失或客户端在两分钟内没有确认，凭据到期，需要重新申请。已登记名称会保留，未确认的会话也可从网页退出。
4. “我的设备”展示设备名称、平台、上次访问和添加时间。“等待客户端领取”里的授权可以逐条撤销。每个账号可保留 30 台设备，已批准的不同安装实例会预占名额。网页同时显示登记总数、占用名额及待领取的占用。同一安装实例的多条授权仅预留一个名额，已登记的设备重登不额外占用。待领取授权分别可撤销，只剩一条时撤销或到期才释放相应名额。原设备可在名额已满时重新登录。已退出的设备仍可保留名称。同一安装实例再次申请时，网页把新填写的名称和本账号已登记名称分开展示，重新登录保留原登记名称。要修改登记名称，请在“我的设备”使用“重命名”。在设备卡片上选择“退出登录”，可以结束核对过的那次会话并保留名称和登记记录。如果同一台设备已经重新登录，页面会提示核对新会话。“移除设备”删除关联并撤销该安装实例已经获批的待领取请求。“退出其他会话”保留当前浏览器，撤销其他会话和已批准的待领取请求。账号登录状态不表示网络在线或可远程控制。
5. “登录与安全”显示每条登录会话的到期时间，以及当前浏览器最近一次身份验证的有效期限。登录超过 10 分钟后，添加设备、改变登录身份、导出资料和注销需要再次验证。可使用当前账号已绑定的邮箱或微信。成功后当前浏览器的凭据会轮换。验证不会自动执行注销和解绑操作。解除绑定还必须先验证将保留的登录方式。

### 账号与个人资料

- 网页根据站点开通的方式显示入口。只开通微信时直接展示协议和扫码登录，全部停用时显示局域网说明及重新检查入口。从设备确认入口扫码后，如果微信返回但没有提供授权码，可以再次扫码，也可以改用本站支持的邮箱登录。登录后仍需核对设备码。中断绑定或重新验证时回到“登录与安全”，重新操作前先核对当前账号。浏览器禁用会话存储时仍可完成微信登录，需要时可从“我的设备”手动添加设备。
- 按当前站点规则，第一次邮箱验证成功或第一次微信授权成功会自动创建账号。已登录后应从“登录与安全”主动绑定另一种方式。单独使用尚未绑定的身份登录可能产生独立账号。服务不自动合并账号。
- 仅允许 QQ 邮箱时，输入 5 至 12 位 QQ 号可自动补全 `@qq.com`。邮箱别名可手动选择后缀，也可以直接输入完整邮箱。只有点击获取验证码才会请求发信。邮箱验证码和设备码分别用于证明邮箱归属和核对设备，均在 5 分钟后失效。邮箱验证码最多尝试 5 次，同一收件地址至少间隔 60 秒才可再次发送，每小时最多 6 次。重新发码后先前的验证码失效。
- 网页会在发码后提示本次验证码剩余时间。登录、重新验证、换绑和注销共用同一邮箱的发送间隔。跳转页面或打开新标签页后，已登录的浏览器根据服务端记录提示等待时间。验证码只能用于申请时选择的操作。
- 更换登录邮箱请从“登录与安全”进入“更换邮箱”，分别核验原地址和新地址。成功后账号 ID、昵称、微信绑定及设备记录保留，旧登录会话和待领取的设备授权失效。原邮箱再次独立登录可能新建账号。服务不允许换到已绑定的地址。设计参考 [OWASP 注册邮箱变更建议](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html#changing-a-users-registered-email-address)和[会话管理建议](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html#renew-the-session-id-after-any-privilege-level-change)，本项目采用无密码登录和双邮箱验证码。
- 浏览器会话最长 12 小时，客户端确认后的总有效期从领取时起算，最长 7 天。重复刷新或并发确认不会延期。网页到期后清除当前页面的账号资料和未提交的弹窗内容。Windows 和 Android 客户端按服务端下发的有效期清理登录资料，离线和反复刷新不延长会话。关闭客户端进程后，内存中的登录令牌不会保留。曾经签发过、尚未退出的会话可在网页撤销。
- 网页支持按平台、名称和登录状态筛选已登记设备。搜索不向服务端发起请求，待领取授权始终单独展示。确认移除时，会核对原设备名和会话。如果编辑期间有人改名，或移除前设备重新登录，页面会提示复核，不覆盖新资料。
- 修改昵称、管理设备或退出会话后若回包丢失，先看上次成功核对资料的时间。页面只会重新读取资料，不会重放改名、移除、撤销或退出请求。原设备重新登记且名称相同时，以设备编号区分。收到残缺的资料时，保留上次成功读取的结果并提示刷新。若邮箱验证码已经到达、发送接口尚未回复，刚输入的新验证码会保留。
- 可在“活动记录”逐页查看近 30 天的账号操作。筛选“登录验证”可查看邮箱、微信、客户端登录和身份复核。“设备管理”列出设备授权、撤销与改名等操作。“账号变更”包含绑定、换绑与资料下载。筛选适用于整个时间范围。“下载账号资料”需要确认，生成 JSON 文件，包含昵称、公开 ID、脱敏邮箱、微信绑定状态、已同意的协议版本、登录设备和最新 1000 条活动。时间以 UTC 保存。下载不包含会话令牌、验证码、安装标识、微信身份原文或数据库内部编号。
- 注销需要完整输入“注销账号”。已绑定邮箱的账号另需专用验证码，仅微信账号需要最近完成微信验证。删除后当前服务中的账号资料、绑定、设备、会话和活动记录一并清理。运营方应为加密备份制定保留期限和恢复后的删除校对流程。

## 服务组成

| 位置 | 职责 |
| --- | --- |
| [src/main/java/cn/qianlimu/account](src/main/java/cn/qianlimu/account) | Java 21、Spring Boot、JDBC 事务、邮件、微信回调、设备登录 |
| [src/main/resources/static](src/main/resources/static) | 与接口同源的浏览器页面，使用打包在项目内的脚本和图片 |
| [src/main/resources/db/migration](src/main/resources/db/migration) | Flyway 迁移。已有版本保持不变，结构调整追加新版本 |
| [deploy](deploy) | Compose、初始配置、回环演示信箱、加密备份与应用更新 |
| [tests](tests) | 浏览器、模拟微信、离线预览、部署工具及 MySQL 联测 |
| [桌面账号模块](../desktop/src/account) | Windows 账号服务地址、设备码和令牌生命周期 |
| [Android 客户端](../android/app/src/main/java/cn/crossdesk/mobile/MobileAccountClient.java) | HTTPS 请求和响应检查，配合账号页管理前后台状态 |

开发时先读[接口约定](API.md)。部署时参考[私有部署与正式接入](deploy/README.md)。准备真实登录前可用[只读配置检查](deploy/check_config.py)分别核对 QQ 邮箱与微信所需的站点设置。原始授权条款见仓库 [LICENSE](../../LICENSE)，隐私说明见 [PRIVACY.md](../../PRIVACY.md)。

## 开发测试

下面命令均从仓库根目录运行。准备 JDK 21、Maven 和 Python 3.11 或更新版本。浏览器用例需要 Python Playwright 和本机 Chrome。可通过环境变量 `QLM_TEST_BROWSER=chromium` 使用已安装的 Playwright Chromium。浏览器测试使用本机临时端口、模拟身份和临时测试证书，测试进程退出时释放。无需填写微信或 SMTP 凭据。

```sh
mvn -B -ntp -f apps/account/pom.xml test
mvn -B -ntp -f apps/account/pom.xml -Dqlm.browser=true -Dqlm.mobile=true package
python3 -B -m unittest discover -s apps/account/tests -p 'test_*.py'
```

- 本机 QQ 邮箱的完整联测见 [Windows 源码启动说明](windows/README.md#离线联测)，该联测只用本机模拟邮箱，临时账号库与个人账号库分开。
- 第一条命令运行基础用例和本地 SMTP 传输测试。第二条增加浏览器、模拟微信和 Android Java HTTPS 客户端联测。Windows PowerShell 中可将 Maven 参数写成 `'-Dqlm.browser=true'`。使用其他 Python 命令时设置 `-Dqlm.python=python3`。测试结果在 `apps/account/target/surefire-reports`，浏览器截图在 `apps/account/target/browser`。
- 要加入桌面三方联测，先构建 Release 的 `account_client_test`，再设置环境变量 `QLM_TEST_NATIVE=1`。联测程序只连接临时账号站点，不启动桌面采集和远控。配合 `-Dqlm.mobile=true` 还会验证桌面端在 HTTPS 下拒绝不受信任的证书与主机名不符的证书，并通过临时回环证书完成登录和移除。同一测试账号还会同时登录桌面和 Android 网络模块，确认单台设备移除、其他设备更新资料及批量退出相互独立。证书只在测试进程中使用。
- 第三条命令使用 Linux、Python 3.11+ 和 `cryptography`，用临时目录和替身验证备份完整性、文件权限、静态配置、打包范围、更新和应用回退，不调用真实 Docker。
- 微信登录的浏览器联测拦截授权页面，兑换阶段使用仅在测试中启动的回环 HTTPS 服务，临时证书只由测试进程信任。校验了合成请求、分块返回、跳转拒绝、限流、服务忙、过大内容和响应体超时。未使用真实微信凭据，也未向微信或真实邮箱发出请求。
- 模拟微信和 SMTP 的浏览器联测覆盖两个顺序。先用 QQ 邮箱注册，再绑定微信并通过微信登录，或先用微信注册、绑定 QQ 邮箱后通过邮箱登录。两种顺序都校验公开 ID 一致。另行覆盖更换邮箱、并发提交、旧会话销毁、验证码用途隔离，以及已消费的登录验证码无法替代注销专用验证码。
- Android 实际界面联测另需专用 AVD `Qlm35`、独立 ADB 服务和已安装的调试包及测试包。设置 `QLM_EMULATOR=1`、`QLM_ADB`、`QLM_AVD_PORT` 和 `QLM_AVD_SERIAL`，运行第二条命令。测试会先核对虚拟设备名，然后为测试创建一次性回环映射，结束后移除。详见 [Android 测试入口](src/test/java/cn/qianlimu/account/AndroidEmulatorFlow.java)。请勿使用日常手机执行这些用例。成功后在同一环境从仓库根目录运行 `python -B apps/account/tests/collect_android.py`，脚本只提取测试包生成的 5 张截图。

## 本地预览交付

如需复核已启动的本机预览或私有预览隧道，请先构建 `account_client_test`，使用安装了 Playwright 和 Chrome 的终端从仓库根目录执行以下命令。

```sh
python -B apps/account/tests/loopback_preview.py
```

该测试只连接 `127.0.0.1:18581`。它校验演示信箱开关及六份静态文件与本次构建的 JAR 一致，随机生成 `@qianlimu.test` 地址。按提示核对该地址，从预览终端分别输入登录和注销两次测试验证码，过程中会等待发信间隔。登录后，独立的 C++ 账号模块通过浏览器核对设备，读取资料并退出。脚本在注销前重新核对本次账号和当前会话。若途中终止，请检查测试账号是否仍需清理。请勿输入真实邮箱验证码、服务器口令或其他凭据。

Windows x64 预览版使用独立输出目录。先完成 Android 调试包、浏览器联测和专用 AVD 账号界面测试。校验脚本需要 Python、`playwright`、Chromium 和 `pefile`。Windows 界面渲染脚本使用 PowerShell 7、Node.js 和 `sharp`，在独立的 Slint 测试程序中渲染样例，不读取系统桌面。

```powershell
$version = python scripts/version.py show desktop --field version
$folder = "QianLiMu-$version-account-preview"
pwsh -File .\scripts\build_windows_portable.ps1 -Test -OutputName $folder
pwsh -File .\scripts\capture_account_preview.ps1 -AllLanguages
python -B apps/account/tests/test_preview_build.py
python -B scripts/package_account_preview.py
python -B apps/account/tests/preview.py "build/outputs/$folder"
python -B apps/account/tests/release.py "build/outputs/$folder"
```

验收时可以直接解压 `build/outputs/QianLiMu-<版本>-account-preview.zip`，然后打开包内的 `index.html`。预览按账号登录、Windows、Android、设备与安全分成四类，共 35 组、39 张画面。点击任意一张可在本页查看大图。双图并排时可单独放大每一张，按左右方向键切换，Esc 返回原位置。接入清单和验收页支持打印，验收页目录还可以在关闭脚本的情况下使用。

压缩包旁的 `.zip.sha256` 可供核对整包。该文件由脚本从本轮暂存内容单独生成。不要把使用过的本机目录直接压缩发给他人，该目录可能包含曾经登录的配置和本机专用连接文件。

预览只读取预定的截图、安装包、许可证、隐私说明和账号服务文件，生成 `index.html`、`verification.html` 与 `SHA256SUMS.txt`。整包、浏览器预览测试和发布检查使用同一份预定文件名单。在读取程序或文档前，先按字节检查校验清单的长度、顺序、文件名和摘要格式。首页“下载中心”下可选择本版原名的 ZIP 和 APK，在本机逐个核对大小与 SHA-256。未选择的文件不会被读取，结果不会持久保存。请从可信来源单独核对整包的摘要，文件一致性不能证明发布者身份。首次打包提供通用核对说明，脚本会显示当前构建对应的 `build/qianlimu-checks/verified/<摘要>.md`。完成验收后在该位置写入不含隐私的记录并重新打包。支持一级标题、二级标题、段落、短列表、两列结果表格、行内代码和本地交付链接。更换任一交付包、截图、预览页、接入清单或验收页模板都会生成新的记录路径。重复收集截图时，时间等文字变化也会触发重新核对。本机专用的隧道配置、私有环境文件、运行目录和账号数据不属于公开压缩包。发布前另行确认代码签名、服务地址、正式运营信息和真实第三方投递。
