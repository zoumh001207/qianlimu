import Combine
import Foundation

@MainActor
final class AccountSession: ObservableObject {
    enum Operation { case sending, verifying, refreshing }
    typealias Moment = ContinuousClock.Instant
    private struct Sent {
        let agreement: String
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
    @Published private(set) var operation: Operation?
    @Published private(set) var message = ""
    @Published private(set) var email = ""
    @Published private(set) var code = ""
    @Published private(set) var agreed = false
    @Published private(set) var focusCode = 0

    init(service: AccountTransport = AccountService(), defaults: UserDefaults = .standard) {
        self.service = service
        self.defaults = defaults
        let saved = defaults.string(forKey: installationKey) ?? ""
        installation = UUID(uuidString: saved) == nil ? UUID().uuidString : saved
    }

    private var canRequest: Bool { consent && foreground && visible && operation == nil }
    private var receipt: Sent? { receipts[AccountInput.mailbox(email) ?? ""] }
    var busy: Bool { operation != nil }
    var hasCode: Bool { remaining > 0 }
    var limited: Bool { seconds(to: limitedUntil) > 0 }
    var retry: Int { max(seconds(to: receipt?.resendAt), seconds(to: limitedUntil)) }
    var remaining: Int { seconds(to: receipt?.expiresAt) }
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
    }

    func setEnvironment(consent accepted: Bool, active: Bool) {
        let returned = !foreground && active
        foreground = active
        if consent && !accepted {
            consentVersion += 1
            invalidate()
            limitedUntil = nil
            installation = UUID().uuidString
            defaults.removeObject(forKey: installationKey)
            service.stop()
        }
        consent = accepted
        if returned { refreshAt = nil }
        tick()
    }

    func open() {
        visible = true
        refreshAt = nil
        tick()
    }

    func close() {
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
        if let limitedUntil, limitedUntil <= now {
            self.limitedUntil = nil
            if message == "请求过于频繁，请稍后再试。" { message = "" }
        }
        if let sent = receipt, sent.expiresAt <= now && sent.agreement != "" && !busy {
            code = ""
            message = "请为这个邮箱重新获取验证码"
            if let address = AccountInput.mailbox(email) {
                receipts[address] = Sent(agreement: "", resendAt: sent.resendAt, expiresAt: sent.expiresAt)
            }
        }
        receipts = receipts.filter { $0.value.expiresAt > now || $0.value.resendAt > now }
        if profile != nil && canRequest && !limited && (refreshAt ?? now) <= now {
            refresh()
        }
    }

    func editAddress(_ value: String) {
        guard !busy, value != email, value.utf8.count <= 128 else { return }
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
            message = "请输入 QQ 号或 QQ 邮箱"
            return
        }
        email = address
        receipts[address] = nil
        code = ""
        let attempt = start(.sending)
        let fields = ["email": address, "platform": "ios", "installation": installation]
        let started = now
        request = Task {
            defer { if generation == attempt { operation = nil } }
            do {
                guard generation == attempt, consent, foreground else { return }
                let data = try await service.request(.request, fields: fields, token: nil)
                guard generation == attempt else { return }
                let receipt = try JSONDecoder().decode(AccountReceipt.self, from: data)
                guard receipt.valid else { throw AccountFailure() }
                now = .now
                receipts[address] = Sent(agreement: receipt.agreement,
                    resendAt: now.advanced(by: .seconds(receipt.retryAfter)),
                    expiresAt: started.advanced(by: .seconds(receipt.expiresIn)))
                agreed = false
                focusCode += 1
            } catch { fail(error, attempt: attempt) }
        }
    }

    func signIn() {
        tick()
        guard canRequest, !limited, profile == nil else { return }
        guard let address = AccountInput.mailbox(email) else { message = "请输入 QQ 号或 QQ 邮箱"; return }
        guard let sent = receipt, !sent.agreement.isEmpty, sent.expiresAt > now else {
            message = "请为这个邮箱重新获取验证码"
            return
        }
        guard code.count == 6 else { message = "请输入 6 位验证码"; focusCode += 1; return }
        guard agreed else { message = "请先阅读并同意协议"; return }
        let fields = ["email": address, "platform": "ios", "installation": installation, "label": "iOS",
                      "agreement": sent.agreement, "code": code]
        let started = now
        let attempt = start(.verifying)
        let revision = consentVersion
        request = Task { [self] in
            var cleanup: String?
            defer {
                if let cleanup, consentVersion == revision { revoke(cleanup) }
                if generation == attempt { operation = nil }
            }
            do {
                guard generation == attempt, consent, foreground else { return }
                let data = try await service.request(.login, fields: fields, token: nil)
                let decoder = JSONDecoder()
                let grant = try decoder.decode(AccountGrant.self, from: data)
                if AccountInput.isToken(grant.token) { cleanup = grant.token }
                guard generation == attempt, consent else { return }
                code = ""
                receipts[address] = Sent(agreement: "", resendAt: sent.resendAt, expiresAt: .now)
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

    private func identity(_ value: String) async throws -> AccountProfile {
        let data = try await service.request(.me, fields: nil, token: value)
        let user = try JSONDecoder().decode(AccountProfile.self, from: data)
        guard user.valid else { throw AccountFailure() }
        return user
    }

    func refresh() {
        guard canRequest, !limited, let token, let profile, let expires, expires > .now else { return }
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

    private func fail(_ error: Error, attempt: Int) {
        guard generation == attempt else { return }
        let failure = error as? AccountFailure ?? AccountFailure()
        if operation == .refreshing { computers = nil }
        if failure.retryAfter > 0 || failure.status == 429 {
            limitedUntil = ContinuousClock.now.advanced(by: .seconds(failure.retryAfter > 0 ? failure.retryAfter : 60))
        }
        switch failure.status {
        case 400: message = "请核对邮箱和验证码，过期后请重新获取。"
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
