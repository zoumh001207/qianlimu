import Combine
import Foundation

@MainActor
final class AccountSession: ObservableObject {
    enum Operation {
        case sending, verifying, passwordLogin, refreshing, resolving, savingProfile, reloadingProfile
        case sendingPasswordCode, changingPassword, resettingPassword, loadingSessions, revokingSession
    }
    enum Editor { case profile, password, sessions }
    typealias Moment = ContinuousClock.Instant
    private struct Sent {
        let agreement: String
        let challenge: String?
        let resendAt: Moment
        let expiresAt: Moment
    }

    private let service: AccountTransport
    private let defaults: UserDefaults
    private let installationKey = "qianlimu.mobile.account.installation.v1"
    private var installation: String
    private var receipts: [String: Sent] = [:]
    private var token: String?
    private var expires: Moment?
    private var refreshAt: Moment?
    private var limitedUntil: Moment?
    private var resetRetryAt: Moment?
    private var loginResendAt: Moment?
    private var passwordResendAt: Moment?
    private var passwordCodeUntil: Moment?
    private var visible = false
    private var consent = false
    private var foreground = false
    private var generation = 0
    private var consentVersion = 0
    private var expiration: Task<Void, Never>?
    private var request: Task<Void, Never>?
    @Published private(set) var now: Moment = .now
    @Published private(set) var profile: AccountProfile?
    @Published private(set) var computers: [AccountDirectory.Item]?
    @Published private(set) var loginDevices: [AccountLoginDevices.Device] = []
    @Published private(set) var operation: Operation?
    @Published private(set) var message = ""
    @Published private(set) var email = ""
    @Published private(set) var code = ""
    @Published private(set) var agreed = false
    @Published private(set) var focusCode = 0
    @Published private(set) var editor: Editor?
    @Published private(set) var profileConflict = false
    @Published private(set) var saved: Editor?
    @Published private(set) var usingCode = false
    @Published private(set) var recovering = false

    init(service: AccountTransport = AccountService(), defaults: UserDefaults = .standard) {
        self.service = service
        self.defaults = defaults
        let saved = defaults.string(forKey: installationKey) ?? ""
        installation = UUID(uuidString: saved) == nil ? UUID().uuidString : saved
    }

    private var canRequest: Bool { consent && foreground && visible && operation == nil }
    private var receipt: Sent? { receipts[AccountInput.mailbox(email) ?? ""] }
    var busy: Bool { operation != nil }
    var activeAccount: String? {
        guard consent, foreground, token != nil, let expires, expires > .now else { return nil }
        return profile?.userId
    }
    var hasCode: Bool { remaining > 0 }
    var limited: Bool { seconds(to: limitedUntil) > 0 }
    var resetRetry: Int { seconds(to: resetRetryAt) }
    var retry: Int { max(seconds(to: receipt?.resendAt), seconds(to: limitedUntil)) }
    var waitingForLoginCode: Bool { seconds(to: loginResendAt) > 0 }
    var passwordRetry: Int { max(seconds(to: loginResendAt), seconds(to: passwordResendAt), seconds(to: limitedUntil)) }
    var passwordRemaining: Int { seconds(to: passwordCodeUntil) }
    var remaining: Int {
        guard let receipt, recovering ? receipt.challenge != nil : !receipt.agreement.isEmpty else { return 0 }
        return seconds(to: receipt.expiresAt)
    }
    var validUntil: Date? {
        guard let expires else { return nil }
        return Date().addingTimeInterval(TimeInterval(seconds(to: expires)))
    }

    private func seconds(to target: Moment?) -> Int {
        guard let target, target > now else { return 0 }
        let parts = now.duration(to: target).components
        return Int(parts.seconds) + (parts.attoseconds > 0 ? 1 : 0)
    }

    // 只把安装标识保存在本机。离开表单即丢弃验证码，账号令牌不写入偏好设置。
    private func clearForm() {
        receipts.removeAll()
        email = ""
        code = ""
        agreed = false
        editor = nil
        loginDevices = []
        profileConflict = false
        saved = nil
        usingCode = false
        recovering = false
    }

    func setEnvironment(consent accepted: Bool, active: Bool) {
        let returned = !foreground && active
        foreground = active
        if !active {
            cancelPendingSelection()
            loginDevices = []
        }
        if consent && !accepted {
            consentVersion += 1
            invalidate()
            limitedUntil = nil
            resetRetryAt = nil
            installation = UUID().uuidString
            defaults.removeObject(forKey: installationKey)
            service.stop()
        }
        consent = accepted
        if returned { refreshAt = nil }
        tick()
        if returned && editor == .sessions { refreshSessions() }
    }

    func open() {
        visible = true
        refreshAt = nil
        tick()
    }

    func close() {
        cancelPendingSelection()
        visible = false
        generation += 1
        operation = nil
        computers = nil
        clearForm()
        message = ""
    }

    func tick() {
        now = .now
        if let expires, expires <= now {
            invalidate("登录状态已失效，请重新连接。")
            return
        }
        guard visible else { return }
        if let limitedUntil, limitedUntil <= now { self.limitedUntil = nil }
        if let resetRetryAt, resetRetryAt <= now { self.resetRetryAt = nil }
        if !limited && (!recovering || resetRetry == 0) && message == "请求过于频繁，请稍后再试。" { message = "" }
        // 同一地址共用发送间隔，登录协议和重置凭据只在各自的表单中有效。
        for (address, sent) in receipts where sent.expiresAt <= now {
            if !busy && usingCode && address == AccountInput.mailbox(email) &&
                (recovering ? sent.challenge != nil : !sent.agreement.isEmpty) {
                code = ""
                message = "请为这个邮箱重新获取验证码"
            }
            if sent.resendAt <= now {
                receipts[address] = nil
            } else if sent.challenge != nil || !sent.agreement.isEmpty {
                receipts[address] = Sent(agreement: "", challenge: nil, resendAt: sent.resendAt, expiresAt: sent.expiresAt)
            }
        }
        if profile != nil && editor == nil && canRequest && !limited && (refreshAt ?? now) <= now {
            refresh()
        }
    }

    func useCode(_ value: Bool, recover: Bool = false) {
        guard !busy else { return }
        usingCode = value
        recovering = value && recover && profile == nil
        message = ""
        code = ""
        agreed = false
    }

    func editAddress(_ value: String) {
        guard !busy, value != email else { return }
        email = AccountInput.normalize(value)
        code = ""
        agreed = false
        message = ""
        tick()
    }

    func editCode(_ value: String) {
        guard !busy else { return }
        guard let digits = AccountInput.code(value) else {
            message = "请输入 6 位验证码"
            return
        }
        code = digits
        if message == "请输入 6 位验证码" { message = "" }
    }

    func agree(_ value: Bool) {
        guard !busy else { return }
        agreed = value
        if value && message == "请先阅读并同意协议" { message = "" }
    }

    private func start(_ operation: Operation) -> Int {
        generation += 1
        self.operation = operation
        message = ""
        return generation
    }

    func sendCode() {
        tick()
        guard canRequest, retry == 0, profile == nil else { return }
        guard let address = AccountInput.mailbox(email) else {
            message = "请输入有效的邮箱地址或 QQ 号。"
            return
        }
        email = address
        receipts[address] = nil
        code = ""
        agreed = false
        let attempt = start(.sending)
        let recovery = recovering
        let fields = recovery ? ["email": address] : ["email": address, "platform": "ios", "installation": installation]
        let started = now
        request = Task {
            defer { if generation == attempt { operation = nil } }
            do {
                guard generation == attempt, consent, foreground else { return }
                let data = try await service.request(recovery ? .recoveryRequest : .request, fields: fields, token: nil)
                guard generation == attempt else { return }
                now = .now
                if recovery {
                    let receipt = try JSONDecoder().decode(RecoveryReceipt.self, from: data)
                    guard receipt.valid else { throw AccountFailure() }
                    receipts[address] = Sent(agreement: "", challenge: receipt.challenge,
                        resendAt: now.advanced(by: .seconds(receipt.retryAfter)),
                        expiresAt: started.advanced(by: .seconds(receipt.expiresIn)))
                } else {
                    let receipt = try JSONDecoder().decode(AccountReceipt.self, from: data)
                    guard receipt.valid else { throw AccountFailure() }
                    receipts[address] = Sent(agreement: receipt.agreement, challenge: nil,
                        resendAt: now.advanced(by: .seconds(receipt.retryAfter)),
                        expiresAt: started.advanced(by: .seconds(receipt.expiresIn)))
                }
                focusCode += 1
            } catch { fail(error, attempt: attempt) }
        }
    }

    func signIn(password: String? = nil) {
        tick()
        guard canRequest, !limited, profile == nil, !recovering else { return }
        guard let address = AccountInput.mailbox(email) else { message = "请输入有效的邮箱地址或 QQ 号。"; return }
        var fields = ["email": address, "platform": "ios", "installation": installation, "label": "iOS"]
        if let password {
            guard AccountInput.validPassword(password) else { message = "密码需为 8 至 64 个字符。"; return }
            fields["password"] = password
        } else {
            guard let sent = receipt, !sent.agreement.isEmpty, sent.expiresAt > now else {
                message = "请为这个邮箱重新获取验证码"
                return
            }
            guard code.count == 6 else { message = "请输入 6 位验证码"; focusCode += 1; return }
            guard agreed else { message = "请先阅读并同意协议"; return }
            fields["agreement"] = sent.agreement
            fields["code"] = code
        }
        let route: AccountRoute = password == nil ? .login : .passwordLogin
        let resendAt = receipt?.resendAt
        let started = now
        let attempt = start(password == nil ? .verifying : .passwordLogin)
        let revision = consentVersion
        request = Task { [self] in
            var cleanup: String?
            defer {
                if let cleanup, consentVersion == revision { revoke(cleanup) }
                if generation == attempt { operation = nil }
            }
            do {
                guard generation == attempt, consent, foreground else { return }
                let data = try await service.request(route, fields: fields, token: nil)
                let decoder = JSONDecoder()
                let grant = try decoder.decode(AccountGrant.self, from: data)
                if AccountInput.isToken(grant.token) { cleanup = grant.token }
                guard generation == attempt, consent else { return }
                code = ""
                if let sent = receipt {
                    receipts[address] = Sent(agreement: "", challenge: nil, resendAt: sent.resendAt, expiresAt: .now)
                }
                guard grant.valid else { throw AccountFailure() }
                let confirmation = started.advanced(by: .seconds(grant.confirmWithin))
                guard foreground, .now < confirmation else { throw AccountFailure(401) }
                let user = try await identity(grant.token)
                guard generation == attempt, consent else { return }
                guard .now < confirmation else { throw AccountFailure(401) }
                cleanup = nil
                token = grant.token
                profile = user
                defaults.set(installation, forKey: installationKey)
                clearForm()
                // 两种验证码共用邮箱发送间隔，登录码本身不可用于修改密码。
                loginResendAt = resendAt
                refreshAt = nil
                let end = started.advanced(by: .seconds(grant.expiresIn))
                expires = end
                expiration = Task { [weak self] in
                    do { try await ContinuousClock().sleep(until: end) } catch { return }
                    self?.tick()
                }
                operation = nil
                tick()
            } catch {
                if generation == attempt { code = "" }
                fail(error, attempt: attempt)
            }
        }
    }

    // 重置不产生登录会话。回执不明时也不重放写操作，回到密码登录供用户核对。
    private func finishRecovery(_ notice: String) {
        for (address, sent) in receipts where sent.challenge != nil {
            receipts[address] = Sent(agreement: "", challenge: nil, resendAt: sent.resendAt, expiresAt: .now)
        }
        code = ""
        agreed = false
        recovering = false
        usingCode = false
        message = notice
    }

    func resetPassword(new: String, confirm: String) {
        tick()
        guard canRequest, recovering, resetRetry == 0, profile == nil, token == nil else { return }
        guard let address = AccountInput.mailbox(email) else { message = "请输入有效的邮箱地址或 QQ 号。"; return }
        guard let sent = receipt, let challenge = sent.challenge, sent.expiresAt > now else {
            message = "请为这个邮箱重新获取验证码"
            return
        }
        guard code.count == 6 else { message = "请输入 6 位验证码"; focusCode += 1; return }
        guard AccountInput.validPassword(new) else { message = "密码需为 8 至 64 个字符。"; return }
        guard new.utf8.elementsEqual(confirm.utf8) else { message = "两次输入的密码不一致"; return }
        email = address
        let fields = ["email": address, "challenge": challenge, "code": code, "newPassword": new]
        let attempt = start(.resettingPassword)
        request = Task {
            defer { if generation == attempt { operation = nil } }
            do {
                guard generation == attempt, consent, foreground else { return }
                let data = try await service.request(.recoveryReset, fields: fields, token: nil)
                guard generation == attempt else { return }
                struct Result: Decodable { let reset: Bool }
                guard try JSONDecoder().decode(Result.self, from: data).reset else { throw AccountFailure() }
                finishRecovery("密码已重置，请使用新密码登录。")
            } catch { fail(error, attempt: attempt) }
        }
    }

    private func identity(_ value: String) async throws -> AccountProfile {
        let data = try await service.request(.me, fields: nil, token: value)
        let user = try JSONDecoder().decode(AccountProfile.self, from: data)
        guard user.valid else { throw AccountFailure() }
        return user
    }

    func edit(_ next: Editor?) {
        if next == nil && operation == .loadingSessions { cancelPendingSelection() }
        guard !busy, activeAccount != nil else { return }
        editor = next
        loginDevices = []
        profileConflict = false
        usingCode = next == .password && profile?.passwordSet != true
        saved = nil
        message = ""
        if next == .sessions { refreshSessions() }
    }

    func saveProfile(nickname: String, device: String, avatar: String) {
        guard editor == .profile, !profileConflict, let profile else { return }
        let name = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        let label = device.trimmingCharacters(in: .whitespacesAndNewlines)
        guard AccountInput.displayable(name), AccountInput.displayable(label) else {
            message = "昵称和设备名称需为 1 至 24 个字符。"
            return
        }
        guard AccountInput.validAvatar(avatar) else { message = "无法读取图片，请重新选择。"; return }
        var fields = ["nickname": name, "deviceLabel": label,
                      "expectedNickname": profile.nickname, "expectedDeviceLabel": profile.deviceLabel ?? "iOS"]
        if avatar != (profile.avatar ?? "") {
            fields["avatar"] = avatar
            fields["expectedAvatarRevision"] = profile.avatarRevision
        }
        update(.profile, operation: .savingProfile, fields: fields)
    }

    // 冲突后仅读取账号资料。保留服务端未改动的字段草稿，交给用户核对后再保存。
    func reloadProfile(nickname: String, device: String, avatar: String,
                       review: @escaping @MainActor (String, String, String) -> Void) {
        guard editor == .profile, profileConflict, canRequest, !limited, let token,
              let previous = profile, activeAccount == previous.userId else { return }
        let step = start(.reloadingProfile)
        request = Task {
            defer { if generation == step { operation = nil } }
            do {
                guard generation == step, activeAccount == previous.userId else { return }
                let current = try await identity(token)
                guard generation == step, activeAccount == previous.userId else { return }
                guard current.userId == previous.userId else { throw AccountFailure(401) }
                let label = current.deviceLabel ?? "iOS"
                let image = current.avatar ?? ""
                let avatarChanged = image != (previous.avatar ?? "") || previous.avatarRevision != current.avatarRevision
                profile = current
                profileConflict = false
                review(current.nickname == previous.nickname ? nickname : current.nickname,
                       label == (previous.deviceLabel ?? "iOS") ? device : label, avatarChanged ? image : avatar)
                message = "其他设备已更新资料，请核对后再保存。"
            } catch { fail(error, attempt: step) }
        }
    }

    func requestPasswordCode() {
        guard editor == .password, usingCode, passwordRetry == 0, canRequest else { return }
        passwordCodeUntil = nil
        update(.passwordRequest, operation: .sendingPasswordCode, fields: [:])
    }

    func changePassword(current: String, new: String, confirm: String, verification: String) {
        guard editor == .password else { return }
        guard AccountInput.validPassword(new) else { message = "密码需为 8 至 64 个字符。"; return }
        guard new.utf8.elementsEqual(confirm.utf8) else { message = "两次输入的密码不一致"; return }
        let digits = AccountInput.code(verification) ?? ""
        if usingCode || profile?.passwordSet != true {
            guard digits.count == 6 && current.isEmpty else { message = "请输入 6 位验证码"; return }
        } else if !verification.isEmpty || !AccountInput.validPassword(current) {
            message = "当前密码不正确。"
            return
        }
        update(.passwordChange, operation: .changingPassword,
               fields: ["currentPassword": current, "newPassword": new, "code": digits])
    }

    // 编辑期间暂停目录轮询以保留打开表单时的原值。失败后不自动重放写操作。
    private func update(_ route: AccountRoute, operation: Operation, fields: [String: String]) {
        guard canRequest, !limited, let token, let owner = activeAccount else { return }
        let step = start(operation)
        let started = ContinuousClock.now
        request = Task {
            defer { if generation == step { self.operation = nil } }
            do {
                guard generation == step, activeAccount == owner else { return }
                let data = try await service.request(route, fields: fields, token: token)
                guard generation == step, activeAccount == owner else { return }
                if route == .passwordRequest {
                    struct Retry: Decodable { let retryAfter: Int; let expiresIn: Int? }
                    let receipt = try JSONDecoder().decode(Retry.self, from: data)
                    guard (1...3600).contains(receipt.retryAfter) else { throw AccountFailure() }
                    now = .now
                    passwordResendAt = now.advanced(by: .seconds(receipt.retryAfter))
                    if let seconds = receipt.expiresIn, (1...300).contains(seconds) {
                        passwordCodeUntil = started.advanced(by: .seconds(seconds))
                    }
                    focusCode += 1
                    return
                }
                let user = try JSONDecoder().decode(AccountProfile.self, from: data)
                guard user.valid, user.userId == owner else { throw AccountFailure(401) }
                profile = user
                if route == .passwordChange { passwordCodeUntil = nil }
                saved = editor
                editor = nil
                usingCode = false
                refreshAt = computers == nil ? nil : ContinuousClock.now.advanced(by: .seconds(15))
            } catch { fail(error, attempt: step) }
        }
    }

    func refresh() {
        guard editor == nil, canRequest, !limited, let token, let profile, let expires, expires > .now else { return }
        let attempt = start(.refreshing)
        refreshAt = ContinuousClock.now.advanced(by: .seconds(20))
        request = Task {
            defer { if generation == attempt { operation = nil } }
            do {
                guard generation == attempt, consent, foreground else { return }
                let user = try await identity(token)
                guard generation == attempt, consent, foreground, expires > .now else { return }
                guard user.userId == profile.userId else { throw AccountFailure(401) }
                self.profile = user
                let started = ContinuousClock.now
                let body = try await service.request(.computers, fields: nil, token: token)
                guard generation == attempt, consent, foreground, expires > .now else { return }
                let rows = try JSONDecoder().decode(AccountDirectory.self, from: body)
                computers = try rows.items(started: started)
            } catch { fail(error, attempt: attempt) }
        }
    }

    func refreshSessions() {
        if editor == .sessions && limited { message = "请求过于频繁，请稍后再试。"; return }
        requestSessions(nil)
    }

    func revokeSession(_ item: AccountLoginDevices.Device) {
        guard !item.current, loginDevices.contains(item) else { return }
        requestSessions(item)
    }

    private func sessionsRejected(_ error: Error, step: Int) -> Bool {
        guard let failure = error as? AccountFailure, [401, 403, 404, 405, 429].contains(failure.status)
        else { return false }
        loginDevices = []
        fail(failure, attempt: step)
        return true
    }

    // 退出只提交一次。发生冲突或未收到可验证的回执时，仅补读列表供用户核对。
    private func requestSessions(_ target: AccountLoginDevices.Device?) {
        guard editor == .sessions, canRequest, !limited, let token, let owner = activeAccount else { return }
        let currentID = loginDevices.first?.id
        let step = start(target == nil ? .loadingSessions : .revokingSession)
        request = Task {
            defer { if generation == step { operation = nil } }
            guard generation == step, activeAccount == owner else { return }
            var notice = ""
            if let target {
                do {
                    let data = try await service.request(.revokeSession,
                        fields: ["id": target.id, "expectedLabel": target.label], token: token)
                    guard generation == step, activeAccount == owner else { return }
                    let list = try AccountLoginDevices.decode(data, currentID: currentID)
                    guard !list.contains(where: { $0.id == target.id }) else { throw AccountFailure() }
                    loginDevices = list
                    message = "已退出该设备上的账号。"
                    return
                } catch {
                    guard generation == step, activeAccount == owner, !sessionsRejected(error, step: step) else { return }
                    notice = (error as? AccountFailure)?.status == 409
                        ? "设备状态已变化，请核对最新列表。" : "未能确认退出结果，请核对设备列表。"
                    operation = .loadingSessions
                }
            }
            do {
                let data = try await service.request(.sessions, fields: nil, token: token)
                guard generation == step, activeAccount == owner else { return }
                loginDevices = try AccountLoginDevices.decode(data, currentID: currentID)
                message = notice
            } catch {
                guard generation == step, activeAccount == owner, !sessionsRejected(error, step: step) else { return }
                loginDevices = []
                message = "无法获取登录设备，请刷新重试。"
            }
        }
    }

    private func cancelPendingSelection() {
        guard operation == .resolving || operation == .loadingSessions || operation == .revokingSession else { return }
        generation += 1
        request?.cancel()
        request = nil
        operation = nil
    }

    // 点击和收到响应时都要检查当前目录、登录会话及连接服务，避免把账号设备交给自建服务。
    func resolve(_ item: AccountDirectory.Item, allowed: @escaping @MainActor () -> Bool,
                 selected: @escaping @MainActor (String) -> Void) {
        guard canRequest, !limited, let token, let owner = activeAccount,
              computers?.contains(item) == true, allowed() else { return }
        guard item.available(at: .now) else {
            message = "无法确认电脑在线，请刷新后重试。"
            return
        }
        let attempt = start(.resolving)
        request = Task {
            defer { if generation == attempt { operation = nil } }
            do {
                guard generation == attempt, activeAccount == owner, allowed() else { return }
                guard item.available(at: .now) else { throw AccountFailure(409) }
                let body = try await service.request(.resolve, fields: ["id": item.id], token: token)
                guard generation == attempt, activeAccount == owner, allowed(),
                      computers?.contains(item) == true else { return }
                let target = try JSONDecoder().decode(AccountTarget.self, from: body)
                guard item.available(at: .now), target.valid else { throw AccountFailure(409) }
                selected(target.peer)
            } catch { fail(error, attempt: attempt) }
        }
    }

    private func fail(_ error: Error, attempt: Int) {
        guard generation == attempt else { return }
        let failure = error as? AccountFailure ?? AccountFailure()
        if operation == .resolving && [400, 403, 404, 409].contains(failure.status) {
            message = "无法确认电脑在线，请刷新后重试。"
            return
        }
        if operation == .refreshing { computers = nil }
        if operation == .sending || operation == .sendingPasswordCode {
            if failure.status == 400 && failure.mailIssue == .qqOnly {
                message = "此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。"
                return
            }
            if failure.status == 503 && failure.mailIssue == .deliveryFailed {
                if operation == .sendingPasswordCode {
                    passwordResendAt = ContinuousClock.now.advanced(by: .seconds(failure.retryAfter))
                }
                if let address = AccountInput.mailbox(email), failure.retryAfter > 0 {
                    now = .now
                    receipts[address] = Sent(agreement: "", challenge: nil, resendAt: now.advanced(by: .seconds(failure.retryAfter)),
                                             expiresAt: now)
                }
                message = "验证码邮件投递失败，请稍后重新获取。"
                return
            }
            if [408, 502, 504, 524].contains(failure.status) || (error as? URLError)?.code == .timedOut {
                message = "无法确认验证码是否发出，请稍后重试。"
                return
            }
        }
        // 重置请求被限流时禁止重复提交，不占用登录或邮件发送的倒计时。
        if operation == .resettingPassword {
            if failure.status == 429 {
                now = .now
                resetRetryAt = now.advanced(by: .seconds(failure.retryAfter > 0 ? failure.retryAfter : 60))
            }
        } else if failure.retryAfter > 0 || failure.status == 429 {
            limitedUntil = ContinuousClock.now.advanced(by: .seconds(failure.retryAfter > 0 ? failure.retryAfter : 60))
        }
        if (operation == .passwordLogin || editor != nil || recovering) && [404, 405].contains(failure.status) {
            message = "当前服务暂不支持此操作。"
            return
        }
        if recovering && failure.status != 429 {
            if failure.status == 400 {
                switch failure.mailIssue {
                case .qqOnly: message = "此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。"
                case .invalidEmail: message = "请输入有效的邮箱地址或 QQ 号。"
                case .invalidPassword: message = "密码需为 8 至 64 个字符。"
                default:
                    if operation == .resettingPassword {
                        code = ""
                        focusCode += 1
                        message = "请核对邮箱和验证码，过期后请重新获取。"
                    } else { message = "请核对邮箱地址和当前服务支持的邮箱类型。" }
                }
            } else if operation == .resettingPassword {
                finishRecovery("未能确认重置结果，请先尝试用新密码登录。")
            } else { message = "无法确认验证码是否发出，请稍后重试。" }
            return
        }
        if failure.status == 400 && operation == .passwordLogin {
            message = "账号或密码错误"
            return
        }
        if editor != nil && ![401, 403, 429].contains(failure.status) {
            if editor == .profile && (failure.status == 409 || failure.mailIssue == .profileChanged || profileConflict) {
                profileConflict = true
                message = "资料已变化，请刷新后重试。"
                refreshAt = nil
                return
            }
            switch failure.mailIssue {
            case .invalidAvatar: message = "无法读取图片，请重新选择。"
            case .incorrect: message = "当前密码不正确。"
            case .invalidCode: message = "请核对邮箱和验证码，过期后请重新获取。"
            case .invalidPassword: message = "密码需为 8 至 64 个字符。"
            case .emailRequired: message = "请先在网页绑定邮箱。"
            case .profileChanged:
                message = "资料已变化，请返回并刷新。"
                refreshAt = nil
            default: message = "保存失败，请重试"
            }
            return
        }
        switch failure.status {
        case 400: message = operation == .sending ? "请核对邮箱地址和当前服务支持的邮箱类型。"
            : "请核对邮箱和验证码，过期后请重新获取。"
        case 401, 403: invalidate("登录状态已失效，请重新连接。")
        case 409: message = "设备数量已达上限。请先在账号中心移除不用的设备。"
        case 429: message = "请求过于频繁，请稍后再试。"
        default:
            message = profile == nil ? "无法连接账号服务，请检查网络后重试。" : "未能同步电脑，稍后将自动重试。"
        }
    }

    private func invalidate(_ reason: String = "") {
        generation += 1
        request?.cancel()
        expiration?.cancel()
        request = nil
        expiration = nil
        token = nil
        loginResendAt = nil
        passwordResendAt = nil
        passwordCodeUntil = nil
        expires = nil
        profile = nil
        computers = nil
        operation = nil
        clearForm()
        message = visible ? reason : ""
    }

    private func revoke(_ previous: String) {
        guard consent else { return }
        let step = generation
        let revision = consentVersion
        Task {
            guard consent, revision == consentVersion else { return }
            do { _ = try await service.request(.logout, fields: [:], token: previous) }
            catch {
                if generation == step && visible && profile == nil && message.isEmpty {
                    message = "本机已退出。请在账号中心检查并撤销剩余会话。"
                }
            }
        }
    }

    func signOut() {
        let previous = token
        invalidate()
        if let previous { revoke(previous) }
    }
}
