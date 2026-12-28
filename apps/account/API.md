# 千里目账号服务接口

本文对应 `apps/account` 的 `/api/v1`。示例只使用虚构值。客户端通过独立的账号站点登录，远程连接与访问密码保持独立。

## 请求约定

- 正式站点使用 HTTPS。回环演示与独立的本机 QQ 邮箱入口可使用 HTTP。主机和可选端口应与服务配置完全一致。
- 所有 POST 请求带 `X-Qlm-Request: 1`、`Content-Type: application/json` 和实际的 Content-Length，一般 JSON 正文最多 4096 字节，含头像的 `/client/profile` 与 `/me/avatar` 两个接口最多 20480 字节。空参数发送 `{}`。字段名和类型按接口约定，验证码即使以 0 开头也按字符串传输。带正文模型的接口拒绝重复字段、未知属性和尾随内容。
- 浏览器与账号服务同源。浏览器 POST 携带同源 Origin。常规浏览器会话使用 HttpOnly、SameSite=Lax 的 Cookie，HTTPS 时使用带 Secure 属性的 `__Host-qlm`。微信流程另用短期 Cookie。页面已取得资料后，写操作带 `X-Qlm-Session`，值为 `sessions` 中 `current=true` 的会话编号。登录页在申请登录验证码、提交验证码、提交账号密码或发起微信登录时使用 `X-Qlm-Session: anonymous`。服务用这些标记识别标签页间的账号切换，标记本身不具备授权能力。旧标签页应在 `session_changed` 后丢弃操作表单并重新取得账号资料。
- Windows 本机 QQ 邮箱入口固定为 `http://127.0.0.1:18581`，仅该模式的 `/config` 额外返回 `localQq=true`。浏览器写操作必须带匹配的 Origin 和 `X-Qlm-Local-Browser`。该请求头为当前浏览器在此来源生成的 32 字节随机值，以 64 位小写十六进制表示。读取资料、恢复会话和退出时也必须携带同一值。服务使用 `qlm_qq_local`、HttpOnly、SameSite=Strict 的 Cookie，校验 Cookie 与浏览器随机值的配对关系。仅有 Cookie 或随机值均不能恢复会话。禁止持久化验证码和会话令牌到网页存储。
- `/client/*` 不带浏览器 Cookie，需要登录的客户端接口使用 `Authorization: Bearer <客户端令牌>`。账号登录不返回局域网连接密码。网页不能使用客户端令牌管理账号。
- 成功一般返回 HTTP 200、JSON 对象或空正文。微信回调使用 303。时间点为 UTC Unix 毫秒，时长和重试间隔以秒计。服务端响应禁止缓存。请勿将邮箱、头像、密码、验证码、票据、请求正文、微信回调参数或登录凭据写入日志和埋点。

## 注册和重新验证

| 方法与相对路径 | 输入 | 结果 |
| --- | --- | --- |
| GET `/health` | 无 | 服务名与 `status=UP`，会检查数据库 |
| GET `/config` | 无 | 是否存在会话 Cookie、邮箱、密码与微信开关、测试信箱状态、当前协议版本、运营主体和联系方式。`signedIn` 仅用于决定是否尝试获取资料 |
| POST `/email/request` | `purpose` 与按用途提供的 `email` | 成功返回 `expiresIn=300` 和实际等待秒数 `retryAfter`，同一收件地址每小时最多六封 |
| POST `/email/login` | `email`、`code`、`agreement` | 核验并登录，首次成功时注册，写入浏览器 Cookie |
| POST `/email/bind` | `email`、`code` | 为当前账号绑定未被占用的邮箱，需要最近验证 |
| POST `/email/change` | `email`、`oldCode`、`newCode` | 双向核对原邮箱与新邮箱，需最近验证。成功后为当前浏览器设置新的 Cookie，撤销所有旧会话和待领取授权 |
| POST `/email/verify-session` | `code` | 核对当前账号已有邮箱，成功后轮换浏览器会话 |
| POST `/wechat/start` | `purpose`，首次登录或注册另传 `agreement` | 返回 `url`，浏览器前往指定微信授权页，同时设置短期 Cookie |
| GET `/wechat/callback` | 微信返回的 `state` 和 `code` | 仅服务端兑换。跳转到 `/#wechat-ok`、`/#wechat-bound`、`/#wechat-verified` 或 `/#wechat-error` |
| POST `/identities/unlink` | `provider` 取 `email` 或 `wechat` | 先以要保留的身份完成验证，解绑成功后其他登录会话和待领取授权失效 |

首次登录前获取 `/config` 并展示当前协议和隐私政策。用户明确同意后，传回返回值中的 `agreement`。邮箱请求有六种用途。

| purpose | 是否发送 email | 约束 |
| --- | --- | --- |
| `login` | 是 | 首次验证自动创建账号 |
| `bind` | 是 | 浏览器已登录且当前没有邮箱，验证码绑定到当前会话 |
| `verify` | 否 | 仅发送到已有的可用邮箱，验证码绑定到当前会话 |
| `close` | 否 | 仅发送到当前账号已绑定邮箱，需要最近验证 |
| `change_old` | 是，填新地址 | 验证码实际发送到当前绑定的原邮箱，原地址来自会话所属账号 |
| `change_new` | 是，填新地址 | 验证码发送到新邮箱 |

更换邮箱时，用户先输入新地址，再分别向 `/email/request` 申请 `change_old` 和 `change_new`。两次请求都使用同一个新地址。两端验证码均绑定到申请会话、原地址和目标地址，5 分钟内完成。地址按去除首尾空白、转为小写后的结果比较。原新地址不能相同。换绑发信每账号每小时最多 12 次，同时适用收件地址和来源限额。

提交 `/email/change` 时，`email` 为新地址，`oldCode` 和 `newCode` 是保留前导零的 6 位字符串。任一项不正确时，统一返回 `invalid_code` 并扣减错误项可用次数。两项都正确后一起消费。目标地址已经绑定时返回 `already_linked`，原账号、设备及会话不变，不合并账号。换绑成功后用新 Cookie 重读 `/me`。提交时断网请先核对结果，不要自动重试。

微信的 `purpose` 只支持 `login`、`bind` 和 `verify`。授权状态绑定至发起浏览器，绑定及复核还会校验原会话。一个状态只能消费一次。使用已经绑定的微信进行复核时，不会因为扫描了其他账号而注册、合并或切换用户。

## 客户端邮箱登录

客户端请求遵循上文的 `/client/*` 约定。验证码仅可用于申请它的安装实例、平台和操作。网页与各客户端共用同一校验规则。正式邮箱模式下，`qqOnly=true` 仅接受 `@qq.com`，`qqOnly=false` 接受常用个人和企业邮箱。演示信箱始终只接受 `@qianlimu.test`。

请提交完整邮箱地址。客户端会把单独输入的 5 至 12 位 QQ 号补全为邮箱，把全角数字转为半角。服务端统一去除两侧空格并转为小写，不合并别名。地址最多 254 个字符，@ 前最多 64 个字符，支持英文字母、数字、下划线、加号、百分号、中划线和分隔各段的点。域名需包含至少两个标签，末级为 2 至 63 位字母。正式环境拒绝测试保留后缀、控制字符和格式错误的输入。地址格式错误或不符合站点收件范围时返回 400，不投递邮件。

| 路径 | 请求字段 | 成功结果 |
| --- | --- | --- |
| POST `/client/email/request` | `email`、`platform`、`installation` | `expiresIn`、`retryAfter`、`agreement` |
| POST `/client/email/login` | 相同三项、六位字符串 `code`、设备名称 `label`、本人同意的 `agreement` 版本 | `status=accepted`、`token`、`confirmWithin=120`、`expiresIn=604800`，无网页 Cookie |

首次登录时建立账号，使用已经注册的邮箱会回到原账号。客户端在两分钟内用返回的令牌读取 `/client/me` 确认，随后才能使用电脑列表。确认规则、安装标识格式和名额与设备码登录一致。更换邮箱或更换服务后须重新申请，网络超时不重放验证码。登录本身不会自动发布这台电脑。

## 账号密码与个人中心

密码登录只验证已注册并设置密码的邮箱，不能自动注册。网页和原生客户端使用同一份账号密码，各自持有独立会话。新服务在 `GET /config` 返回布尔字段 `password`，登录邮箱范围与该服务的验证码登录保持一致。

| 路径 | 请求字段 | 成功结果 |
| --- | --- | --- |
| POST `/client/password/login` | `email`、`password`、`platform`、`installation`、`label` | 与 `/client/email/login` 相同，须在 120 秒内读取 `/client/me`，不代为签署新版协议 |
| GET `/client/me` | 客户端令牌 | `userId`、`nickname`、`deviceLabel`、`createdAt`、`expiresAt`、`avatar`、`avatarRevision`、`passwordSet`，不返回邮箱与密码摘要 |
| POST `/client/profile` | `nickname`、`deviceLabel`、`expectedNickname`、`expectedDeviceLabel`，更换头像时另传 `avatar` 和可选的 `expectedAvatarRevision` | 返回新的 `/client/me`。只修改本人资料及当前会话对应的设备名，电脑备注保持不变 |
| POST `/client/password/request` | `{}` | 发送至本账号已绑定邮箱，返回 `expiresIn=300` 和 `retryAfter` |
| POST `/client/password/change` | `newPassword`，另传 `currentPassword` 或 `code` 其中之一 | 返回新的 `/client/me`，保留当前会话，撤销其他会话和待领取授权 |
| POST `/password/login` | `email`、`password`、本人同意的 `agreement` | 写入浏览器 Cookie，`loginMethod=password`。密码会话没有最近验证资格，敏感操作和管理端仍需邮箱或微信验证 |
| POST `/password/request` 、`/password/change` | 对应客户端接口的相同字段，须使用浏览器会话 | 发码成功返回剩余时间，改密成功返回空正文。刷新 `/me` 获取新状态 |
| POST `/me/avatar` | `avatar` 和可选的 `expectedAvatarRevision`，须使用浏览器会话 | 空正文。刷新 `/me` 获取最新头像与版本 |

写客户端资料、申请密码验证码和修改密码都需要已确认的客户端令牌。名称按 1 至 24 个可显示字符校验，提交时同时核对原昵称和原设备名。任一不匹配返回 409 和 `profile_changed`，全部改动回滚。省略头像时保留现有头像。旧服务未返回 `avatar`、`passwordSet` 时可继续使用验证码登录与原有电脑目录。

`avatar` 为空字符串时使用默认头像。内置头像依次是 `avatar-1` 至 `avatar-6`，对应山峰、松树、太阳、月亮、海浪和花朵。自选图片在客户端居中裁成 96 × 96 JPEG，使用不带前缀的标准 Base64，最多 16000 个字符。服务校验图片类型和尺寸，重新编码去除元数据。请使用响应中的缩略图替换本地预览，不要用请求字节判断是否保存成功。

网页 `/me` 和客户端资料中的 `avatarRevision` 是当前账号头像内容的版本标记，格式为 64 位小写十六进制字符串，使用默认头像时也会返回。更换或清空头像时，将开始编辑时的标记原样填入 `expectedAvatarRevision`，不重复上传旧图。只修改名称时省略 `avatar` 和 `expectedAvatarRevision`。旧服务未返回版本标记时省略 `expectedAvatarRevision`，新服务仍接受旧请求。

若头像版本已改变，服务返回 409 和 `profile_changed`，同一次提交的昵称、设备名及头像都不会写入。此时只读取最新资料，提醒用户核对后再决定是否保存。不能用后台刷新得到的新版本自动重试旧草稿。

账号密码为 8 至 64 个 Unicode 码点，保留首尾空格，禁止全空白、控制字符和未配对代理项。登录后首次设置密码必须使用本次会话申请的专用六位验证码。之后可凭当前密码修改，或凭专用验证码重置。未选择的验证字段可以省略或传空字符串。登录验证码、改密验证码、找回验证码及设备码不可混用。验证码沿用同一邮箱的 60 秒发送间隔和每小时六封限制。邮箱解绑会删除该邮箱的密码摘要，双向邮箱换绑则保留原密码。

邮箱未注册、密码未设置和密码不匹配均返回 400 和 `invalid_credentials`。密码登录每个邮箱每 10 分钟最多 10 次，每个来源每 10 分钟最多 40 次。改密提交每账号每 10 分钟最多 10 次。密码不符合要求、无可用绑定邮箱、验证码错误和头像不符合格式时分别返回 `invalid_password`、`email_required`、`invalid_code` 和 `invalid_avatar`。会话失效后请重新登录。请求中断后不自动重发写操作，先重新读取本人资料。

兼容旧网页未带 `X-Qlm-Session` 的登录请求时，密码和验证码登录均只在成功后替换该浏览器原来的会话，并取消它已批准但尚未领取的登录授权。新登录页应继续发送 `X-Qlm-Session: anonymous`，若其他标签页已登录则返回 409 和 `session_changed`。

## 未登录时找回账号密码

适用于已绑定邮箱的可用账号，包括尚未设置过密码的账号。无需先申请登录验证码，也不需要设备信息。两个步骤都拒绝 `Authorization`，不会签发登录凭据、替用户接受协议、创建账号或登记设备。网页还需同源 `Origin`、`X-Qlm-Session: anonymous`，其他标签页已建立登录时返回 409 和 `session_changed`。

| 路径 | 请求字段 | 成功结果 |
| --- | --- | --- |
| POST `/client/password/recovery/request` 或网页 `/password/recovery/request` | `email` | HTTP 200，返回 `expiresIn=300`、正整数秒 `retryAfter` 和 `challenge` |
| POST `/client/password/recovery/reset` 或网页 `/password/recovery/reset` | 原 `email`、原 `challenge`、邮件中的六位字符串 `code` 和 `newPassword` | HTTP 200，仅返回 `{"reset":true}` |

`challenge` 是一次申请对应的 43 位 Base64URL 随机串。只保存在本次找回操作的内存中，不进入网址、日志或本地存储。重发后只使用最新回执。5 分钟内使用专用验证码，错误核对 5 次后失效。登录、改密、找回等各用途共用邮箱限额，发送新验证码会替换该邮箱的旧码。没有完整回执时请等待后重新申请，不能单凭邮件中的数字重置密码。

为避免通过响应或投递过程判断账号状态，符合站点收件范围的邮箱走相同投递流程，回执和邮件均不说明是否注册。只有发信当时已绑定的可用账号能通过核对。邮箱、绑定账号、绑定时间或密码凭据变化后，旧申请不能继续。无效、过期、已消费的凭证和不适用的账号统一返回 400 和 `invalid_code`。格式错误、QQ 邮箱限制、密码不合规分别返回 `invalid_email`、`qq_only` 和 `invalid_password`。限流和投递失败沿用 429、503 及对应的 `Retry-After`。申请发信与重置提交需要分别计时。正常收信后可以立即重置，若重置接口返回 429，在等待结束前不得重新提交。

成功提交时，服务在同一事务内消费验证码、更新密码并撤销该账号的全部旧登录和待领取授权。保留账号资料、设备登记及电脑记录，远控访问密码不变。回到密码登录页由用户重新登录。若提交结果不确定，不能自动重放，先用新密码核对。新服务在 `GET /config` 中声明 `passwordRecovery`。旧服务缺少该字段或新接口返回 404、405 时，可提示先用邮箱验证码登录，再到「账号安全」设置密码。

## 原生客户端的登录设备

这两个接口都需要已完成首次 `/client/me` 确认的客户端令牌。只列出本人账号中尚未过期的已确认原生登录，不包含浏览器、待领取的授权、待确认的登录或已退出的设备。

| 方法与相对路径 | 输入 | 成功结果 |
| --- | --- | --- |
| GET `/client/sessions` | 仅携带客户端令牌 | 当前登录设备列表 |
| POST `/client/sessions/revoke` | `id` 和 `expectedLabel`，分别取自用户确认的那条记录的 `id` 和 `label` | 退出该次登录，返回更新后的列表 |

两者成功时都返回 `serverTime` 和 `sessions`。时间单位为 Unix 毫秒。列表最多 30 项，首项为本次登录，其余按最近访问时间降序排列。每项只含以下字段。

| 字段 | 含义 |
| --- | --- |
| `id` | 36 位小写 UUID v4 会话编号。同一设备重新登录后改变。不能用于身份验证 |
| `label` | 设备当前登记名称。提交前不要按设备名称合并列表或修改大小写 |
| `platform` | `windows`、`macos`、`linux`、`android`、`ios`、`harmony` 之一 |
| `current` | 布尔值，只有首项为 `true` |
| `seenAt` | 最近一次记录的账号访问时间，满足 `0 < seenAt <= serverTime`。约每分钟更新，不能据此推断远控在线状态 |

只可退出另一台原生设备的单次登录。退出后，该会话的账号同步停止，设备登记、名称及电脑备注保留。已建立的远控连接和远控密码不受影响。退出本机请使用 `/client/logout`。移除设备登记、管理网页会话及撤销待领取的授权请使用网页账号中心。

提交本机编号、`others` 或缺少必要字段时返回 400。目标会话已失效、名称已变或不在可操作范围内时统一返回 409 和 `profile_changed`。仅刷新列表，提示用户重新核对，禁止自动改用新编号重发。未登录或令牌失效返回 401，未完成首次确认或使用网页会话返回 403。旧服务不支持入口时通常返回 404，客户端可保留当前登录并提示使用网页管理。

每个会话每分钟最多读取 60 次，每个账号每 10 分钟最多提交 30 次指定退出操作。遇到 429 时请按 `Retry-After` 等待。若退出请求的回包丢失，请只读核对最新列表。

## 设备码登录

新版客户端直接使用已配置的账号服务，登录窗口不再提供地址编辑和服务检查。桌面端可通过进程环境变量 `QIANLIMU_ACCOUNT_ORIGIN` 指定本机预览或自建服务，优先于历史地址和默认官网地址。Android 须先确认联网授权。旧客户端仍可 GET `/config` 读取站点声明的方式。

四个字段 `email`、`qqOnly`、`wechat`、`testMailbox` 必须是布尔值。测试信箱要求开启邮箱且关闭微信，此时只展示测试提示。否则按邮箱、微信开关展示单独、同时或全部停用，`qqOnly` 仅在开启邮箱时区分普通邮箱和 QQ 邮箱。客户端使用本地译文展示结果。缺少字段、类型不符或测试开关冲突时不展示登录方式。切换来源时丢弃旧结果。

1. 客户端 POST `/client/start`。`installation` 使用本应用安装时随机生成的 20 至 80 位标识，仅含大小写字母、数字、下划线和连字符。请勿发送 MAC 地址、硬件序号或直连密码。`platform` 可选 `windows`、`macos`、`linux`、`android`、`ios` 或 `harmony`。`label` 为 1 至 24 个可显示字符。未填写名称时使用平台名，不采集系统主机名。
2. 响应返回 `code`、`ticket`、`expiresIn=300`、`interval=4`。仅向用户展示短码。客户端可靠保管长票据，按指定间隔轮询。`interval` 单位为秒，取值 1 至 60，服务端未返回时兼容默认值 4。收到 HTTP 429 时，保留待领取的设备码，遵守 `Retry-After` 秒数并继续计算过期时间。浏览器打开同一站点 `/#activate`，不要将设备码或长票据写入 URL。
3. 浏览器 POST `/devices/review`，提交 `{"code":"ABCD-2345"}`，显示返回的 `label` 和 `platform`。同一安装实例在本账号已有记录时额外返回 `registeredLabel`，表示本账号保存的名称。分开显示它和本次填写的名称。重新登录会替换该设备的旧会话，不覆盖已保存名称。单独核对设备码与当前账号公开 ID，使用 `expiresAt - serverTime` 估算剩余毫秒数。客户端和浏览器不需要与服务端使用同一时区。服务器只接受 8 个不含 I、O、0、1 的 ASCII 字母数字字符，允许中间一条短横线。核对是本人发起的请求后，明确点击确认，再 POST `/devices/approve` 提交同一设备码。两个操作均需要最近验证。
4. 客户端 POST `/client/poll`，提交 `{"ticket":"<本次私有票据>"}`。`status=waiting` 表示继续等待。`status=accepted` 时响应另含一次性领取的 `token` 和 `expiresIn`。后者为 1 至 604800 的整数秒数，客户端从发出该轮询请求开始计时。新的响应另有 `confirmWithin=120`，为首次读取资料的期限，合法范围为 1 至 120 的整数秒数且不超过 `expiresIn`。旧服务未提供此字段时沿用原有效期。缺失或不合法的有效期不能用于登录。若已收到格式正确的令牌，客户端会在原联网许可仍有效时尝试向原站点撤销。取消时 POST `/client/cancel` 并传同一票据。超时、取消、领取后重试或批准者已退出时，请重新申请。
5. 以客户端令牌 GET `/client/me` 获取公开 ID、昵称、头像、密码设置标志、创建时间、到期时间和本机登记名称 `deviceLabel`。该名称只来自令牌对应的设备，不能通过提交设备编号查询其他设备。首次有效读取即确认客户端已拿到凭据。服务端确认前只保留短期会话，确认后截止时间为首次签发时间加 `expiresIn`。服务端允许并发首读，只有一次登录事件。网络中断、取消、撤销与过期均不会延长确认期限。网页改名后客户端在下次资料刷新时看到新名称。对接旧服务时允许省略这个字段，存在时仍须符合 1 至 24 个可显示字符的名称规则。POST `/client/logout` 退出。读取资料或离线重试均不延长有效期。客户端到期后清除本地登录状态，迟到的资料响应不能恢复会话。相同账号的同一平台和安装实例再次登录会轮换设备会话，保留用户设定的设备名称。一个账号最多保留 30 台设备。不同安装实例被批准后即占用名额。原设备重新登录不会额外占位。名额满时，新设备申请的复核、批准或领取可收到 HTTP 409 和 `limit`。请在账号中心移除闲置设备或撤销未领取的授权。

## 我的电脑

客户端请求须使用已确认的设备令牌，服务只返回本账号的记录。`id` 是账号服务生成的电脑 UUID，与登录设备编号和远控识别码分开。

| 路径 | 参数或行为 |
| --- | --- |
| GET `/client/computers` | 返回 `computers`、`serverTime` 和私有签名上下文 `context` |
| POST `/client/computers/join` | 用户主动加入或恢复同步。首次传空字符串 `id` 和 `label`，恢复时传现有电脑编号，保留网页备注。使用下述签名 |
| POST `/client/computers/heartbeat` | 仅当前发布会话可提交，沿用电脑编号，不传名称。此项与加入均返回最新目录 |
| POST `/client/computers/leave` | `id` 和 `expectedLabel`，仅允许移除当前安装实例自己的电脑 |
| POST `/client/computers/resolve` | `id`，用户选择时重新核验同账号、非本机、发布会话、心跳和信令在线摘要。成功只返回九位字符串 `peer`，仍需独立远控验证 |

目录项包含 `id`、`label`、`platform`、`state`、`reportedAt`、`validUntil`、`self` 和 `publishing`。`online` 才可请求连接，另外五种状态为 `lan`、`connecting`、`paused`、`unverified`、`offline`。列表不含识别码、IP、密码、密钥或签名。按服务时间和已耗时计算剩余时长，不得延长 65 秒心跳期限。状态源不可用或过期时不返回识别码。退出登录清理连接信息，保留备注。移除电脑后旧的签名上下文失效，重新加入须重新获取目录。

Windows 客户端使用现有设备身份进行 Ed25519 签名。签名内容为下列字段的 ASCII 文本，按顺序以单个 LF 分隔，最后无换行。`key` 是 64 位小写十六进制公钥，`signature` 是 128 位小写十六进制签名。`context` 来自最新目录，提交时不单独发送。仅当状态为 `online` 时提供九位 `peer`，其他情况传空字符串。首行是固定用途，第三行按请求分别使用 `join` 或 `beat`。

```text
qianlimu.computer.v1
<context>
<join 或 beat>
<id>
<state>
<peer>
<key>
```

## 浏览器账号管理

| 方法与相对路径 | 输入 | 结果 |
| --- | --- | --- |
| GET `/me` | 无 | 基本资料、脱敏邮箱、微信绑定状态、可复核的身份、当前验证时限、登录设备、我的电脑（不含识别码与签名上下文）、待领取的授权、有效会话和首批活动 |
| POST `/computers/rename` | `id`、`expectedLabel`、`label` | 修改电脑备注，不更改登录设备名称 |
| POST `/computers/remove` | `id`、`expectedLabel` | 删除对应电脑及状态，不撤销登录设备 |
| POST `/me/rename` | `nickname` 和可选的 `expectedNickname` | 修改昵称，1 至 24 个可显示字符 |
| POST `/devices/rename` | `id`、`label` 和可选的 `expectedLabel` | 修改当前账号的设备名称 |
| POST `/devices/cancel-approval` | `id` | 使用 `approvals[].id` 单独撤销待领取的授权。若对方已领取，刷新后从设备列表移除对应设备 |
| POST `/devices/remove` | `id`，可附带 `expectedLabel` 与 `expectedSessionId` | 解除设备关联并失效对应的会话和已批准的待领取请求 |
| POST `/sessions/revoke` | `id` | 传会话编号或 `others`，后者只保留当前浏览器 |
| POST `/account/activity` | `category` 和可选 `cursor` | 返回所选分类的 `items` 和下一页 `cursor`，每页最多 12 条 |
| POST `/account/export` | `{"confirmed":true}` | 需要最近验证，每 10 分钟最多 3 次。返回脱敏资料与近 30 天最多 1000 条活动，`eventsTruncated` 表示还有更早记录 |
| POST `/account/close` | `confirmation` 和必要的 `code` | `confirmation` 需完整等于“注销账号”。有邮箱时使用专用注销验证码。删除后清除 Cookie |
| POST `/logout` | `{}` | 当前浏览器退出，重复调用可安全结束 |

`/me` 的 `approvals` 仅列出本人已批准且仍有效的待领取请求，包含独立的撤销编号 `id`、`platform`、`label`、`approvedAt` 和 `expiresAt`。撤销编号不能用于领取令牌或推断原来的设备码。客户端领取成功后请求即从此列表消失。

同源网页可以通过 `BroadcastChannel` 告知其他标签页需要重新加载登录状态。通知只包含 `changed`，不传递邮箱、账号编号或凭据。没有广播支持时，页面在重新获得焦点时复核当前会话，写操作仍由服务端检查。

`/me` 返回 `serverTime` 和 `freshUntil`，前端据此提示复核，实际检查由服务端执行。已登录的浏览器可读取 `emailRetryAfter`。它是当前可用的绑定邮箱在一分钟与一小时发送窗口中仍需等待的最大秒数，范围为 0 至 3600。无可用邮箱或两个窗口均开放时为 0。查询不会创建或延长限流。其他来源和操作上限仍可能返回 429。配置接口及客户端资料不包含这一字段。`devices[].seenAt` 是账号服务最近一次记录访问的时间。首次活动游标为 `eventCursor`。游标为空时已没有后续数据，刷新会回到最新记录。

### 防止旧页面覆盖新资料

为兼容旧调用方，省略全部预期值时保留原调用方式。新页面在打开确认窗口时保存原值，提交新昵称或设备名时分别传回 `expectedNickname` 或 `expectedLabel`，按大小写和实际字符精确比较。移除设备时需一并传回 `expectedLabel` 与 `expectedSessionId`。后者取自该设备在 `sessions` 中对应的 `id`，无有效会话时传空字符串。两个预期字段仅提交一个会返回 400。会话编号不能用于登录。

服务端在同一事务中核对当前账号和设备。若原名称或移除时的会话已变化，返回 409 和 `profile_changed`，本次操作不会生效。页面应重新读取 `/me`，请用户核对后再提交。若写入后网络中断，也只读取最新资料，不根据名称猜测设备身份，不自动重发原操作。设备列表搜索完全在当前页面完成。

### 设备名额与确认

- `maxDevices` 对应已登记设备和有待领取授权的新安装实例总上限。`reservedUntil` 是按安装实例去重后的名额截止时间数组。每台未登记设备只占一个名额，以该实例最后到期的授权为准。已登记设备不会重复占用。名额使用量为 `devices.length` 加上 `reservedUntil` 中仍有效的项数。回复中不包含安装标识或其摘要。
- `sessions[].pendingReceipt` 为真表示已经签发短期客户端凭据，`expiresAt` 是确认期限。未按时确认时，凭据失效，设备登记保留。成功确认后此字段变为假，`expiresAt` 切换到完整的截止时间。退出、撤销、重登或移除后，迟到的请求不能恢复原会话。
- 如果网页无法确认状态，恢复网络后只重读 `GET /me`。客户端在确认时限内按 5、10、20、30 秒的间隔重试读取资料，达到 30 秒后保持该间隔。遵守服务端 `Retry-After` 约束。客户端首次读取超时且无法确认是否已激活时，可在原联网授权内向原服务主动退出，不能重放领取请求或刷新授权时限。

### 筛选活动记录

选择 `category` 时可以省略 `cursor` 从第一页开始，后续请求携带相同的分类和上一页返回的游标。切换筛选项时请丢弃旧游标。只传 `cursor` 的旧请求仍按全部活动处理。服务器先按账号、最近 30 天和分类筛选，再按发生时间和记录编号倒序取一页。无匹配时返回空数组，非法分类返回 400，指定账号和分类内没有对应的游标记录时返回 404。

| 分类 | 包含范围 |
| --- | --- |
| `all` | 全部活动，包含新增的事件类型 |
| `login` | 注册、邮箱验证码或密码登录、微信登录、客户端登录、身份复核、退出和会话撤销 |
| `devices` | 设备登录授权、撤销待领取的授权、设备改名和移除、电脑加入、改名与移除 |
| `account` | 昵称、头像、密码设置或修改、邮箱和微信绑定或解绑、更换邮箱、下载资料 |

浏览器中筛选活动不改变资料导出范围。活动读取有每个账号每分钟 60 次的限制。

## 失败处理

一般返回 `{"error":"…","message":"…","retryAfter":0}`。请求格式或来源在过滤器阶段被拒绝时可能没有 `retryAfter`。请优先检查 HTTP 状态和 `error`，不要依赖提示原文。

| 状态 | 客户端处理 |
| --- | --- |
| 400 / 413 / 415 | 检查参数、类型、来源、正文长度和 Content-Type。`invalid_code` 表示验证码不匹配或已失效 |
| 401 | 清除当前登录态，提示用户主动重新登录 |
| 403 | `reauth` 时复核当前账号，其他情形检查来源和授权范围 |
| 404 | 记录不存在或已经失效，清除失效的设备票据或重新加载活动 |
| 409 | 账号身份冲突、保留登录方式不足、设备上限、资料或标签页会话已变化。`session_changed` 时先刷新，不自动重放写入 |
| 429 | 遵守 `Retry-After`，等待后由用户决定是否再次操作 |
| 5xx | 登录方式未开放、投递失败或服务暂不可用。停止高频重试，设备码连接独立可用 |
