# 千里目远程桌面隐私政策 · QianLiMu Privacy Policy

Last updated: December 27, 2026

[中文](#中文) | [English](#english)

## 中文

更新日期：2026 年 12 月 27 日

千里目远程桌面使用设备码连接。连接双方需要联网并单独验证访问权限，无需注册账号。本文介绍客户端和可选账号服务怎样处理信息，以及您可以怎样管理授权和数据。

### 一、适用范围

本政策适用于千里目桌面客户端、iOS、Android 和鸿蒙移动客户端。支持账号中心的客户端会显示单独入口。各平台功能以所用版本为准。

千里目项目组运营的[官网](https://qlm.zoumh.com/)和[公网账号中心](https://qlm.zoumh.com/account/)使用境外基础设施。公网账号使用邮箱验证。申请验证码时，发信服务商和你选择的收件邮箱服务商会处理邮箱地址、邮件内容与投递信息。使用前请查阅[官网隐私政策](https://qlm.zoumh.com/privacy/)，了解访问、邮件、可选连接服务、处理地点及待核实的托管信息。本机预览与自托管环境的处理方式请分别核对。

如果您选择自行部署或使用其他运营者提供的服务器，该服务器所处理的信息、保存期限及安全管理由相应运营者负责。请在使用前了解其隐私政策。本政策中有关客户端本地数据处理的说明仍适用。

### 二、我们处理的信息及用途

**设备连接。** 在您发起或接受连接时，参与连接的设备会处理网络地址、设备身份、指纹和验证信息。使用设备码时，客户端需要向所用信令服务登记设备。使用可选的自建连接服务时，运营者可能为验证权限、查询在线状态和排查故障保存设备标识、身份校验信息、在线时间、平台、版本和相关日志。

**可选公网内测。** 内测版可预设千里目连接服务。启用设备码连接并完成所需的联网授权后，客户端会向相应信令服务登记设备。信令服务处理设备标识、公钥、在线状态、来源地址、连接时间和诊断信息。服务端配置为定期清理超过 14 天的连接日志和连续离线超过 90 天的设备记录。中继服务使用有时限的凭据转发数据。暂停设备码连接或退出客户端可停止登记，已保存的服务端记录不会因此立即删除。无需邮箱或微信账号即可使用内测连接服务。

**故障诊断。** 使用信令服务时，客户端可按服务分别保存随机诊断标识，用于关联登录和连接事件。客户端可能保留最近故障的服务地址、时间、错误码和事件编号，供您主动复制反馈。使用域名连接时，域名会交给系统的名称解析服务。

**必要的网络信息。** 建立连接、网络地址转换穿透及中继转发需要处理 IP 地址、端口等网络信息。这些信息用于通信和网络诊断，不等同于读取设备的定位权限。连接服务、中继服务及网络请求可能产生相应日志。

**远程会话内容。** 您发起或接受远程连接后，软件根据使用的功能在参与会话的设备之间传输画面、音频、键盘和鼠标操作、剪贴板文本及文件。会话内容可能包含个人或工作信息，请仅连接您拥有或已获授权使用的设备，并按需管理共享内容。

只有您主动为某个会话开启麦克风透传时，千里目 才会采集本机麦克风并向该远端设备发送声音，关闭透传或断开会话即停止采集。Android、iOS 和鸿蒙移动端仅在前台控制会话中经您授权使用麦克风，切到后台或仅观看即停止共享。

**更新与联网。** 本版本默认关闭公共版本检查。打开网站、选择账号登录或配置自建服务会向所选服务发起网络请求，相关服务可以看到连接来源地址。

千里目 未集成广告投放、广告追踪或用户行为分析功能。客户端不会主动上传诊断日志、崩溃报告或用户行为分析数据。您主动向我们提交问题或日志时，请先移除与问题无关的个人信息及连接凭据。

### 三、数据传输与相关服务

**可选账号服务。** 仅当您选择使用账号功能时，客户端才会联系您指定的账号服务。账号登录和设备授权用于管理登录设备，不会授予远程控制权限。账号服务不接收访问密码、远程画面、剪贴板和会话文件。

**我的电脑。** 您选择在电脑上加入或恢复同步后，账号服务会验证设备公钥和签名，保存电脑名称、关联设备、公钥摘要、报告时间和状态。启用设备码连接后，服务会用设备码和公钥的组合摘要核对信令在线记录。核对成功后保存当前设备码，仅在同账号客户端选择在线电脑并通过复核时返回。连接仍须另行验证。仅作控制端无需加入。

远程会话内容优先在参与会话的设备间直接传输，必要时通过配置的中继服务器转发。中继服务用于实时转发，不提供会话录像或文件归档。客户端本地保存的画面预览和接收文件，按本政策相关说明处理。

**登录和验证。** 邮箱登录需要提供邮箱地址。启用真实邮件服务后，发信服务商和收件方邮箱会处理地址和验证码邮件。演示信箱只接受以 @qianlimu.test 结尾的虚构地址，测试邮件保存在演示环境内。请勿使用真实个人信息。启用微信登录后，浏览器会打开微信授权页，服务器用临时授权码换取身份标识，保存其带密钥的摘要用于识别账号。服务器不索取邮箱或微信密码。

### 四、信息保存与安全措施

**客户端本地数据。** 软件会在本机保存连接设置、用户偏好、最近连接记录及必要的运行日志，以支持后续使用和故障排查。iOS 中的本机登录凭据及您选择记住的远程连接密码保存在系统钥匙串中，不通过 iCloud 钥匙串同步；旧版偏好中的本机登录凭据在成功迁入钥匙串后删除。

Android 中的设备身份及您选择保存的访问密码使用 Android Keystore 密钥加密后保存在本机，应用本地数据不纳入设备备份。

**远程画面预览。** iOS 与 Android 默认不保存远程画面预览。只有您在“设置 → 隐私”单独开启并确认后，才会从下一次连接起，每次连接保存一张远程画面，用于最近连接预览。预览仅保存在本机，不上传，并设置为不纳入设备备份。您可以单独清除预览；关闭保存或撤回隐私授权也会清除已有预览。旧版本未经此选择保存的预览会在升级后清理。

**接收的文件。** iOS 接收文件保存在本应用的文件目录中，您可通过系统“文件”应用管理或删除。清除画面预览不会删除接收文件或最近连接记录。

**账号数据。** 账号中心保存账号编号、昵称、已绑定的邮箱地址或微信标识摘要、协议版本与时间。您设置账号密码时，服务端保存加盐后的密码摘要。您选择头像并保存时，账号中心保存预设头像编号或缩小后的图片。授权设备时会处理平台、设备名称、随机安装标识的摘要、授权时间和最近使用时间。客户端在本机保存账号服务地址或相应安装标识，登录令牌只保留在进程内存中。网页使用必要的会话 Cookie。您可以在账号中心退出会话、移除设备或注销账号。

**保存期限。** 6 位邮箱验证码与 8 位设备登录码在 5 分钟后失效。验证码仅可使用一次。网页会话最长 12 小时，客户端会话最长 7 天。服务定期清理已过期的临时记录、限流摘要及超过 30 天的安全事件。删除账号会删除该账号的登录方式、设备记录、会话和安全事件。已投递的邮件、独立备份及运营者维护的网络日志按对应服务规则处理。

**电脑状态。** 65 秒内未更新视为离线。退出发布会话时删除关联的实时状态与识别码，保留名称和最近报告时间供下次恢复。移除电脑、移除对应登录设备或注销账号会清理该电脑记录。账号备份不包含登录会话、实时状态或识别码。

iOS 使用系统钥匙串和文件保护机制保护相应本地数据。请核实服务地址，妥善保管设备和连接凭据，不向他人提供访问密码、邮箱验证码或设备码。

**Windows 本机 QQ 邮箱模式。** 启用后，账号及设备记录存放在本机加密数据库中，不会自动同步到其他电脑。当前 Windows 用户的数据保护功能用于保存发信设置和数据库密钥。设置发信邮箱时会向 QQ 邮箱验证授权，申请验证码时会向指定的 QQ 邮箱投递邮件。浏览器会为本机账号中心保存一个随机值，与会话 Cookie 配对使用。清除该站点的浏览器数据后需重新登录。

正式站点与移动客户端的账号请求均使用 HTTPS。iOS 和鸿蒙移动端的账号入口连接千里目官方服务，可查看同账号的电脑状态。安装时不会自动登录。本机 QQ 邮箱服务只允许通过 `http://127.0.0.1:18581` 访问。演示和用户主动建立的回环隧道也可在本机使用 HTTP。

鸿蒙移动端使用系统 Asset Store 加密保存设备身份及您选择保存的访问密码，明确禁止凭据跨设备同步。设置和连接记录按服务器隔离。远程预览默认关闭，单独确认后从下一次连接起保存一张 640×360 预览；预览保存在应用私有缓存中，不上传，可随时清除，也可能被系统回收。关闭预览或撤回联网授权会清除预览。接收文件保存在应用私有目录，您可在会话中通过系统文件选择器导出。

### 五、移动端权限与授权选择

**隐私授权。** iOS、Android 和鸿蒙移动端首次使用或从没有此选项的旧版升级时，需要您阅读、勾选并同意隐私政策后才能使用连接功能。拒绝后仍可查看设置、离线隐私政策和本地连接记录。未授权时，客户端可能在重新打开或返回前台时再次提示。

**撤回同意。** 您可以在“设置 → 隐私 → 隐私与授权”中查看隐私政策、授权状态或撤回授权。撤回后客户端停止远程会话，关闭并清除本地画面预览。Android、iOS 和鸿蒙移动端还会清除本机账号登录状态和安装标识。再次使用连接功能前需重新同意，重新同意不会自动开启画面预览保存。撤回不影响先前处理，也不会注销账号。您可从账号中心的其他已登录浏览器撤销会话。

**系统权限与会话功能。** iOS 客户端作为控制端接收远程电脑的画面与音频，不采集本机屏幕或摄像头。局域网访问权限用于连接本地网络中的设备，您可在系统设置中管理。发送文件通过系统文件选择器选择，不要求开放整个文件库。当前 iOS 界面不读取或发送本机剪贴板文本；远端发送的剪贴板文本可在会话中写入本机剪贴板。

Android 客户端同样作为控制端接收远程画面与音频，不采集本机屏幕或摄像头。发送及保存文件通过系统文件选择器完成，不要求开放整个文件库。剪贴板文本仅在您主动发送或复制远端文本时传输或写入本机，会话结束时清除应用内缓存的远端剪贴板文本。

Android 远程会话优先使用系统画中画在切换应用后继续显示画面。画中画不可用时，通过前台服务和连接通知保持您已建立的远程连接；后台暂停本地画面渲染和音频播放，不申请悬浮窗权限。通知权限用于提供返回及断开入口，CPU 唤醒锁用于会话后台期间维持连接，返回前台或会话结束时释放。您可以在应用或连接通知中断开，移除应用任务也会结束会话及保活服务。

鸿蒙手机和平板只作为控制端，不申请本机录屏、输入注入或摄像头权限；文件选择和剪贴板操作由您主动触发。已建立会话在切入后台时优先使用系统画中画，提供静音控制；画中画不可用时申请数据传输后台任务并显示系统通知。若系统不允许或停止后台任务且画中画不可用，会话会断开。后台切换释放远端按键；空闲后台不维持信令连接。

应用及通信组件使用本地文件元数据、应用偏好和计时接口实现文件传输、设置保存及网络计时，不使用这些信息制作设备指纹或进行广告追踪。

### 六、查询与删除请求

您可以管理本地最近连接记录、保存的画面预览及接收文件。删除某条最近连接记录时，其预览及已保存的远程连接密码也会删除。桌面端的收藏星标随本机主控记录保存和删除，不同步到账号。

进入账号中心的安全设置，您可以管理已绑定的登录方式、退出其他会话或申请注销。注销将使相关登录凭据失效。需要进一步查询或删除服务端数据时，请向所选服务的运营者提供必要的请求范围。请勿发送密码、验证码、设备码、私钥或登录令牌。

删除服务端设备身份后，原身份及对应凭据将失效，再次连接可能登记为新设备。数据库记录的删除不表示日志、备份或其他设备上已接收的内容同时删除。使用自托管服务时，请向相应服务器运营者提出服务端数据请求。

### 七、政策更新与联系方式

本政策可能随功能及服务方式调整而更新，更新后的内容和日期将在隐私政策中公布。您可随时在应用设置中查阅当前随应用提供的政策文本。

千里目项目组的客服与个人信息联系邮箱为 [498735193@qq.com](mailto:498735193@qq.com)。可查阅[账号注销](https://qlm.zoumh.com/support/#close)、[数据删除](https://qlm.zoumh.com/support/#delete)和[投诉举报](https://qlm.zoumh.com/support/#report)说明。邮件中请勿附带密码或验证码。使用其他账号或连接服务时，请联系对应运营者。本地演示请联系部署演示环境的人员。

本项目基于 CrossDesk 二次开发。上游项目的隐私政策作为历史资料保留在源代码仓库中。千里目的自建服务由各自部署者管理。

---

## English

Updated: December 27, 2026

QianLiMu uses device codes for connections. Both devices need network access and separate access verification. No account is required. This notice describes the clients, the optional account service and your choices about consent and stored data.

### 1. Scope

This notice covers QianLiMu for desktop, iOS, Android and HarmonyOS. Clients that support accounts include a separate entry point. Features vary by platform and build.

The QianLiMu project team (千里目项目组) uses infrastructure outside mainland China for its [website](https://qlm.zoumh.com/) and [public account center](https://qlm.zoumh.com/account/). The public account center uses email verification. When you request a code, the sending service and your mailbox provider process your email address, the message content and delivery information. See the [online privacy notice in Chinese](https://qlm.zoumh.com/privacy/) for details on web access, email, optional connectivity, processing locations and hosting information still awaiting verification. Check the operator's notice for local previews and self-hosted services.

If you deploy your own server or choose a server provided by another operator, that operator is responsible for its data processing, retention and security practices. Please review its privacy policy before use. The descriptions of local client data processing in this policy still apply.

### 2. Information processed and its purposes

**Device connections.** Connecting devices process network addresses, device identities, fingerprints and authentication data. Device codes require registration with the selected signaling service. If you configure a separate connection service, its operator may store device identifiers, authentication verifiers, presence, platform, version and logs to check permissions or diagnose issues.

**Optional public beta.** Beta clients may include a QianLiMu service preset. A device registers with the configured signaling service when device codes are enabled and required network permissions are granted. Signaling processes device identifiers, public keys, online status, source addresses, connection times and diagnostics. The service is configured to periodically remove connection logs older than 14 days and device records that have been offline for over 90 days. Relays use time-limited credentials. Pausing device codes or quitting the client stops registration. It does not immediately erase existing server records. Beta connections do not require an email or WeChat account.

**Diagnostics.** Clients using signaling may keep a separate random diagnostic identifier for each service. Clients may retain a recent error, server address, time and event reference for you to share. Entering a host name sends it to the system name resolver.

**Necessary network information.** Connections, network address translation traversal and relay forwarding require IP addresses, ports and other network information. This supports communication and network diagnostics and does not involve reading the device's location permission. Connection services, relay services and network requests may generate related logs.

**Remote-session content.** After you initiate or accept a remote connection, the software transfers content between participating devices according to the features used. This includes screens, audio, keyboard and mouse input, clipboard text and files. Such content may contain personal or work information. Connect only to devices you own or are authorized to access, and manage shared content accordingly.

The controller captures your local microphone and sends audio to the selected remote device only when you turn on microphone forwarding for that session. Capture stops when you turn forwarding off or disconnect. Android, iOS and HarmonyOS mobile controllers request microphone permission when you choose to share. Sharing stops when the app enters the background or you switch to view-only mode.

**Updates and network requests.** Public release checks are off by default in this build. Opening links, signing in or using self-hosted services contacts the corresponding service, which can see the source address.

QianLiMu does not integrate advertising, advertising tracking or behavioral analytics. The clients do not proactively upload diagnostic logs, crash reports or behavioral analytics data. If you choose to submit an issue or logs, remove unrelated personal information and connection credentials first.

### 3. Data transmission and related services

**Optional account service.** The account client contacts the selected service when you choose to use account features. Authorizing a device lets you manage its account session. Remote control still requires separate permission. The account service does not receive remote access passwords, remote screens, clipboard content or transferred files.

**My computers.** When you choose to add a computer or resume syncing, the service verifies its public key and signature and stores the computer name, linked device, key digest, report time and status. With device codes enabled, it checks a digest of the ID and public key against the signaling service's online list. It stores a matching ID and releases it only after another client on the same account selects that online computer and the service checks its status again. Remote access still requires separate verification. A controller does not need to join this list.

Remote-session content is transmitted directly between participating devices where possible, or through the configured relay server when needed. The relay service forwards content in real time and does not provide session recording or file archiving. Locally saved previews and received files are handled as described in this policy.

**Sign-in and verification.** Email sign-in uses your email address. When real delivery is enabled, mail providers handle the address and verification message. The demo accepts fictional addresses ending in @qianlimu.test and keeps test messages inside the demo environment. Use fictional information only. If WeChat is enabled, your browser opens its authorization page. The server exchanges a temporary code for identity information and stores keyed digests of the identifiers. The service never requests your mailbox or WeChat password.

### 4. Storage and security measures

**Local client data.** The software stores connection settings, preferences, recent connections and necessary operational logs on the device for subsequent use and troubleshooting. On iOS, local login credentials and remote connection passwords you choose to remember are stored in the system Keychain without iCloud Keychain synchronization. Legacy local login credentials in preferences are removed after successful migration to the Keychain.

On Android, device identities and access passwords you choose to save are encrypted with Android Keystore keys and stored locally. The app's local data is excluded from device backups.

**Remote desktop previews.** Saving previews is off by default on iOS and Android. Only after you separately enable and confirm it in Settings → Privacy will the app save one remote frame per connection, starting with the next connection, for recent-connection previews. Previews remain local, are not uploaded and are marked as excluded from device backups. You can clear them separately. Disabling saving or withdrawing network consent also clears them. Previews saved by older versions without this choice are cleared on upgrade.

**Received files.** Received files on iOS are stored in the app's file directory and can be managed or deleted through Files. Clearing previews does not delete received files or recent-connection records.

**Account records.** The service stores an account number, nickname, linked email address or WeChat identifier digests, and the date and revision of the accepted agreement. If you set an account password, the service stores a salted password hash. Saving an avatar stores a preset identifier or a reduced-size image. Device authorization uses the platform, device name, a digest of a random installation identifier, authorization time and last use. Clients store the service address or installation identifier locally. Client tokens remain in process memory. The portal uses required session cookies. You can sign out sessions, remove devices and close your account.

**Computer status.** A computer appears offline after 65 seconds without an update. Signing out of the publishing session clears its connection state and ID but keeps the name and last report time. Removing the computer or its linked device, or closing the account, removes the computer record. Account backups exclude sessions, live connection state and remote IDs.

**Retention.** Six-digit email codes and eight-character device sign-in codes expire after five minutes. Email codes are single use. Browser sessions last up to 12 hours and client sessions up to seven days. The service periodically clears expired temporary records and rate-limit digests, and security events older than 30 days. Closing an account removes linked identities, device records, sessions and security events. Delivered messages, independent backups and network logs follow the relevant operator’s rules.

iOS protects local data using the system Keychain and file protection. Verify service addresses and keep access passwords, verification codes and device codes private.

**Local QQ Mail mode on Windows.** Account and device records stay in an encrypted database on this computer and do not automatically sync to other computers. Windows protects the sender settings and database keys for the current user. Setup verifies the sender with QQ Mail. Requesting a code sends an email to the specified QQ mailbox. The browser stores a random value for the local site and uses it together with the session cookie. Clearing site data requires signing in again.

Production sites and mobile clients use HTTPS for account requests. The iOS and HarmonyOS mobile clients connect to the official QianLiMu account service and can show the status of computers linked to your account. Installing the app does not sign you in. Local QQ Mail mode accepts requests only at `http://127.0.0.1:18581`. Local demos and user-established loopback tunnels may also use HTTP on the same computer.

HarmonyOS mobile uses the system Asset Store to encrypt device identities and saved access passwords, with cross-device credential synchronization disabled. Settings and connection records are scoped to the server. Remote previews are off by default. After separate confirmation, one 640×360 preview is saved per connection starting with the next connection. Previews remain in private app cache, are never uploaded, can be cleared and may be reclaimed by the system. Disabling previews or withdrawing network consent clears them. Received files remain in private app storage and can be exported through the system document picker during the session.

### 5. Mobile permissions and consent choices

**Privacy authorization.** On first use or after upgrading from a version without this choice, iOS, Android and HarmonyOS require you to read and accept the notice before connecting. If you decline, settings, the offline policy and local records remain available. The app may ask again upon reopening or returning to the foreground.

**Withdrawal.** In Settings → Privacy → Privacy and Authorization you can review the policy and withdraw consent. The app stops remote sessions, disables preview saving and clears local previews. Android, iOS and HarmonyOS mobile clients also clear the local account session and installation identifier. You must agree again to reconnect. Saving previews remains off. Withdrawal does not undo earlier processing or close your account. You can revoke sessions from another signed-in browser.

**System permissions and session features.** The iOS client receives remote computer screens and audio as a controller; it does not capture the local screen or camera. Local network access supports connections to devices on your network and can be managed in system settings. File sending uses the system document picker without requiring access to the entire file library. The current iOS interface does not read or send local clipboard text. Text sent by the remote device may be written to the local clipboard during a session.

The Android client also receives remote screens and audio as a controller and does not capture the local screen or camera. Sending and saving files uses the system document picker without requiring access to the entire file library. Clipboard text is transmitted or written locally only when you explicitly send text or copy remote text. The app clears cached remote clipboard text when the session ends.

Android remote sessions prefer system picture-in-picture to continue displaying video when you switch apps. If picture-in-picture is unavailable, a foreground service and connection notification maintain the remote connection you have established. Local video rendering and audio playback pause in the background; no overlay permission is requested. Notification permission provides return and disconnect actions. A CPU wake lock helps maintain the connection while the session is backgrounded and is released on foreground return or session end. You can disconnect in the app or its connection notification; removing the app task also ends the session and its foreground service.

HarmonyOS phones and tablets act only as controllers and do not request local screen recording, input injection or camera permissions. File selection and clipboard actions are user initiated. An established session prefers system picture-in-picture with a mute control when backgrounded. If unavailable, the app requests a data-transfer background task with a system notification. The session ends if the system disallows or stops that task while picture-in-picture is unavailable. Backgrounding releases remote keys; idle background sessions do not retain signaling.

The app and its communication components use local file metadata, preferences and timing APIs for file transfer, settings and network timing, not for device fingerprinting or advertising tracking.

### 6. Access and deletion requests

You can manage local recent connections, saved previews and received files. Removing a recent connection also removes its preview and remembered remote connection password. Desktop favorites are stored and removed with their local outgoing history entries. They are never synced to the account.

Use the security settings in the account center to manage linked sign-in methods, sign out other sessions or close the account. Closing invalidates related sessions. Contact your service operator for additional access or deletion requests. Do not send passwords, codes, private keys or session tokens.

Deleting a server-side device identity invalidates that identity and its credentials; reconnecting may register a new device. Deleting database records does not mean that logs, backups or content already received by other devices are also deleted. For a self-hosted service, direct server-side data requests to its operator.

### 7. Policy changes and contact

This policy may be updated as features and services change. Updated text and its date will be published in the privacy policy. You can review the policy bundled with your app in its settings at any time.

For the QianLiMu project team's services, email [498735193@qq.com](mailto:498735193@qq.com). See the instructions in Chinese for [account closure](https://qlm.zoumh.com/support/#close), [data deletion](https://qlm.zoumh.com/support/#delete) and [complaints](https://qlm.zoumh.com/support/#report). Never send passwords or verification codes. For other account or connection services, contact their respective operators. For local demos, contact the person who set up the demo.

QianLiMu is derived from CrossDesk. The original privacy notice remains in the source repository for historical reference. Operators of QianLiMu deployments manage their own services.
