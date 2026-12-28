import Foundation

// 所有请求均由账号页内的用户动作触发，禁止跳转、缓存及复用网页 Cookie。
enum AccountRoute: String {
    case request = "email/request", login = "email/login", me, computers, resolve = "computers/resolve", logout
    case passwordLogin = "password/login", profile, passwordRequest = "password/request", passwordChange = "password/change"
    case recoveryRequest = "password/recovery/request", recoveryReset = "password/recovery/reset"
    case sessions, revokeSession = "sessions/revoke"
}

struct AccountFailure: Error {
    enum MailIssue: String, Decodable {
        case qqOnly = "qq_only"
        case invalidEmail = "invalid_email"
        case deliveryFailed = "mail_failed"
        case incorrect = "invalid_credentials", invalidCode = "invalid_code", invalidPassword = "invalid_password"
        case emailRequired = "email_required", profileChanged = "profile_changed", invalidAvatar = "invalid_avatar"
    }
    private struct ErrorBody: Decodable { let error: MailIssue }
    let mailIssue: MailIssue?
    let status: Int
    let retryAfter: Int
    init(_ status: Int = 0, retryAfter: Int = 0, mailError: Data? = nil) {
        // 只解析允许的错误码，远端错误详情不显示在界面上。
        mailIssue = mailError.flatMap { try? JSONDecoder().decode(ErrorBody.self, from: $0).error }
        self.status = status
        self.retryAfter = min(max(0, retryAfter), 3600)
    }
}

protocol AccountTransport: AnyObject {
    @MainActor func request(_ route: AccountRoute, fields: [String: String]?, token: String?) async throws -> Data
    func stop()
}

private final class NoAccountRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

final class AccountService: AccountTransport {
    static let origin = "https://qlm.zoumh.com"
    private var activeSession: URLSession?
    private var mailSession: URLSession?
    private let lock = NSLock()

    private func openSession(sending: Bool) -> URLSession {
        lock.lock()
        defer { lock.unlock() }
        if let session = sending ? mailSession : activeSession { return session }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        // 只有申请验证码时需要额外等待投递服务确认。
        config.timeoutIntervalForRequest = sending ? 18 : 8
        config.timeoutIntervalForResource = sending ? 23 : 12
        let session = URLSession(configuration: config, delegate: NoAccountRedirects(), delegateQueue: nil)
        if sending { mailSession = session } else { activeSession = session }
        return session
    }

    func stop() {
        lock.lock()
        let previous = activeSession
        let previousMail = mailSession
        activeSession = nil
        mailSession = nil
        lock.unlock()
        previous?.invalidateAndCancel()
        previousMail?.invalidateAndCancel()
    }

    deinit { stop() }

    func request(_ route: AccountRoute, fields: [String: String]?, token: String?) async throws -> Data {
        let anonymous = [AccountRoute.request, .login, .passwordLogin, .recoveryRequest, .recoveryReset].contains(route)
        guard anonymous == (token == nil), [AccountRoute.me, .computers, .sessions].contains(route) == (fields == nil) else {
            throw AccountFailure()
        }
        let url = URL(string: Self.origin + "/api/v1/client/" + route.rawValue)!
        var request = URLRequest(url: url)
        request.setValue("1", forHTTPHeaderField: "X-Qlm-Request")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token {
            guard AccountInput.isToken(token) else { throw AccountFailure() }
            request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        }
        if let fields {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.withoutEscapingSlashes]
            request.httpBody = try encoder.encode(fields)
        }
        try Task.checkCancellation()
        let sending = [AccountRoute.request, .passwordRequest, .recoveryRequest].contains(route)
        let (bytes, response) = try await openSession(sending: sending).bytes(for: request)
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.url == url else { throw AccountFailure() }
        guard http.statusCode == 200 else {
            let wait = Int(http.value(forHTTPHeaderField: "Retry-After") ?? "") ?? 0
            if [400, 409, 503].contains(http.statusCode) &&
                http.mimeType?.lowercased() == "application/json" && http.expectedContentLength <= 2048 {
                var body = Data()
                for try await byte in bytes {
                    guard body.count < 2048 else { throw AccountFailure(http.statusCode) }
                    body.append(byte)
                }
                throw AccountFailure(http.statusCode, retryAfter: wait, mailError: body)
            }
            throw AccountFailure(http.statusCode, retryAfter: wait)
        }
        if route == .logout { return Data() }
        let limit = [AccountRoute.me, .profile, .passwordChange].contains(route) ? 20480 :
            ([AccountRoute.computers, .sessions, .revokeSession].contains(route) ? 16384 : 8192)
        guard http.mimeType?.lowercased() == "application/json", http.expectedContentLength <= limit
        else { throw AccountFailure() }
        var data = Data()
        for try await byte in bytes {
            guard data.count < limit else { throw AccountFailure() }
            data.append(byte)
        }
        return data
    }
}

enum AccountInput {
    static func matches(_ text: String, _ pattern: String) -> Bool {
        text.range(of: #"\A(?:"# + pattern + #")\z"#, options: .regularExpression) != nil
    }

    static func isToken(_ value: String) -> Bool { matches(value, "[A-Za-z0-9_-]{43}") }

    // 只接收全角或半角数字。粘贴长短信、混杂文字时保留原输入，不截取片段。
    static func normalize(_ text: String) -> String {
        String(text.unicodeScalars.map { c in
            if (0xff10...0xff19).contains(c.value) {
                return Character(Unicode.Scalar(c.value - 0xff10 + 48)!)
            }
            return Character(c)
        })
    }

    static func mailbox(_ raw: String) -> String? {
        guard raw.utf8.count <= 1024 else { return nil }
        let ascii = normalize(raw)
        guard ascii.utf8.allSatisfy({ (32...126).contains($0) }) else { return nil }
        var value = ascii.trimmingCharacters(in: .whitespaces).lowercased()
        if matches(value, "[0-9]{5,12}") { value += "@qq.com" }
        guard value.utf8.count <= 254, value.utf8.prefix(while: { $0 != 64 }).count <= 64,
              matches(value, #"[a-z0-9_+%-]+(?:\.[a-z0-9_+%-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}"#),
              !matches(value, #".*\.(?:test|invalid|example|localhost)"#) else { return nil }
        return value
    }

    static func code(_ text: String) -> String? {
        let value = normalize(text.trimmingCharacters(in: .whitespacesAndNewlines))
        if matches(value, "[0-9]{0,6}") { return value }
        if matches(value, "[0-9]{3}[ -][0-9]{3}") { return value.filter { $0.isNumber } }
        return nil
    }

    static func displayable(_ value: String) -> Bool {
        !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        value.unicodeScalars.count <= 24 &&
        value.range(of: #"[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]"#, options: .regularExpression) == nil
    }

    static func validPassword(_ value: String) -> Bool {
        (8...64).contains(value.unicodeScalars.count) &&
        !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        value.range(of: #"\p{Cc}"#, options: .regularExpression) == nil
    }

    static func validAvatar(_ value: String) -> Bool {
        value.isEmpty || matches(value, "avatar-[1-6]") ||
        (value.utf8.count <= 16000 && value.hasPrefix("/9j/") && Data(base64Encoded: value) != nil)
    }
}

struct AccountReceipt: Decodable {
    let agreement: String
    let retryAfter: Int
    let expiresIn: Int

    var valid: Bool {
        AccountInput.matches(agreement, "[A-Za-z0-9._-]{1,24}") &&
        (1...3600).contains(retryAfter) && (1...300).contains(expiresIn)
    }
}

struct RecoveryReceipt: Decodable {
    let challenge: String
    let retryAfter: Int
    let expiresIn: Int

    var valid: Bool {
        AccountInput.isToken(challenge) && (1...3600).contains(retryAfter) && expiresIn == 300
    }
}

struct AccountGrant: Decodable {
    let status: String
    let token: String
    let expiresIn: Int
    let confirmWithin: Int

    var valid: Bool {
        status == "accepted" && AccountInput.isToken(token) &&
        (1...604800).contains(expiresIn) && (1...120).contains(confirmWithin) && confirmWithin <= expiresIn
    }
}

struct AccountProfile: Decodable {
    let userId: String
    let nickname: String
    let deviceLabel: String?
    let avatar: String?
    let avatarRevision: String?
    let passwordSet: Bool?

    private enum CodingKeys: String, CodingKey {
        case userId, nickname, deviceLabel, avatar, avatarRevision, passwordSet
    }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        userId = try fields.decode(String.self, forKey: .userId)
        nickname = try fields.decode(String.self, forKey: .nickname)
        deviceLabel = try fields.decodeIfPresent(String.self, forKey: .deviceLabel)
        avatar = try fields.decodeIfPresent(String.self, forKey: .avatar)
        passwordSet = try fields.decodeIfPresent(Bool.self, forKey: .passwordSet)
        // 旧服务缺少版本字段，显式返回空值则不能降级成无版本写入。
        avatarRevision = fields.contains(.avatarRevision) ? try fields.decode(String.self, forKey: .avatarRevision) : nil
    }

    var valid: Bool {
        AccountInput.matches(userId, "[A-HJ-NP-Z2-9]{10}") && AccountInput.displayable(nickname) &&
        (deviceLabel.map(AccountInput.displayable) ?? true) && (avatar.map(AccountInput.validAvatar) ?? true) &&
        (avatarRevision.map { AccountInput.matches($0, "[0-9a-f]{64}") } ?? true)
    }
}

// 登录会话与可连接电脑分开处理，退出会话无需读取或移除已登记的设备。
struct AccountLoginDevices: Decodable {
    struct Device: Decodable, Identifiable, Equatable {
        let id: String
        let label: String
        let platform: String
        let current: Bool
        let seenAt: Int64

        var system: String {
            switch platform {
            case "windows": return "Windows"
            case "macos": return "macOS"
            case "linux": return "Linux"
            case "ios": return "iOS"
            case "android": return "Android"
            case "harmony": return "HarmonyOS"
            default: return ""
            }
        }
    }

    let serverTime: Int64
    let sessions: [Device]

    static func decode(_ data: Data, currentID: String? = nil) throws -> [Device] {
        let list = try JSONDecoder().decode(Self.self, from: data)
        guard list.serverTime > 0, list.serverTime < 253402300800000, (1...30).contains(list.sessions.count),
              currentID == nil || list.sessions.first?.id == currentID else { throw AccountFailure() }
        var seen = Set<String>()
        for (index, device) in list.sessions.enumerated() {
            guard device.current == (index == 0), seen.insert(device.id).inserted,
                  AccountInput.matches(device.id, "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"),
                  AccountInput.displayable(device.label), !device.system.isEmpty,
                  device.seenAt > 0, device.seenAt <= list.serverTime else { throw AccountFailure() }
        }
        return list.sessions
    }
}

// 账号目录不缓存设备码。只有用户点选仍在线的电脑后，才从账号服务获取本次目标。
struct AccountTarget: Decodable {
    let peer: String
    var valid: Bool { AccountInput.matches(peer, "[1-9][0-9]{8}") }
}

struct AccountDirectory: Decodable {
    struct Computer: Decodable, Identifiable {
        let id: String
        let label: String
        let platform: String
        let state: String
        let validUntil: Int64
        let isSelf: Bool
        enum CodingKeys: String, CodingKey {
            case id, label, platform, state, validUntil
            case isSelf = "self"
        }
    }
    let serverTime: Int64
    let computers: [Computer]

    struct Item: Identifiable, Equatable {
        let id: String
        let label: String
        let platform: String
        let state: String
        let until: ContinuousClock.Instant

        func available(at now: ContinuousClock.Instant) -> Bool {
            state == "online" && now < until
        }

        func status(at now: ContinuousClock.Instant) -> String {
            guard now < until else { return "离线" }
            switch state {
            case "online": return "在线"
            case "paused": return "已暂停协助"
            case "connecting": return "正在连接"
            case "lan": return "未启用设备码"
            case "unverified": return "等待刷新"
            default: return "离线"
            }
        }
    }

    func items(started: ContinuousClock.Instant) throws -> [Item] {
        guard serverTime > 0, serverTime < 253402300800000, computers.count <= 30 else { throw AccountFailure() }
        var seen = Set<String>()
        return try computers.map { row in
            guard UUID(uuidString: row.id)?.uuidString.lowercased() == row.id,
                  seen.insert(row.id).inserted, AccountInput.displayable(row.label),
                  !row.isSelf, ["windows", "macos", "linux"].contains(row.platform),
                  ["online", "offline", "unverified", "connecting", "paused", "lan"].contains(row.state)
            else { throw AccountFailure() }
            let ttl = row.validUntil > serverTime && row.validUntil <= serverTime + 65000
                ? row.validUntil - serverTime : 0
            let system = row.platform == "macos" ? "macOS" : row.platform == "windows" ? "Windows" : "Linux"
            return Item(id: row.id, label: row.label, platform: system, state: row.state,
                        until: started.advanced(by: .milliseconds(ttl)))
        }
    }
}
