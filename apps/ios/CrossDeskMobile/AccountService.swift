import Foundation

// 所有请求均由账号页内的用户动作触发，禁止跳转、缓存及复用网页 Cookie。
enum AccountRoute: String {
    case request = "email/request", login = "email/login", me, computers, logout
}

struct AccountFailure: Error {
    let status: Int
    let retryAfter: Int
    init(_ status: Int = 0, retryAfter: Int = 0) {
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
    private let lock = NSLock()

    private func openSession() -> URLSession {
        lock.lock()
        defer { lock.unlock() }
        if let activeSession { return activeSession }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 8
        config.timeoutIntervalForResource = 12
        let session = URLSession(configuration: config, delegate: NoAccountRedirects(), delegateQueue: nil)
        activeSession = session
        return session
    }

    func stop() {
        lock.lock()
        let previous = activeSession
        activeSession = nil
        lock.unlock()
        previous?.invalidateAndCancel()
    }

    deinit { stop() }

    func request(_ route: AccountRoute, fields: [String: String]?, token: String?) async throws -> Data {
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
            request.httpBody = try JSONEncoder().encode(fields)
        }
        try Task.checkCancellation()
        let (bytes, response) = try await openSession().bytes(for: request)
        defer { bytes.task.cancel() }
        guard let http = response as? HTTPURLResponse, http.url == url else { throw AccountFailure() }
        guard http.statusCode == 200 else {
            let wait = Int(http.value(forHTTPHeaderField: "Retry-After") ?? "") ?? 0
            throw AccountFailure(http.statusCode, retryAfter: wait)
        }
        if route == .logout { return Data() }
        let limit = route == .computers ? 16384 : 8192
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
        var value = normalize(raw.trimmingCharacters(in: .whitespacesAndNewlines)).lowercased()
        if matches(value, "[0-9]{5,12}") { value += "@qq.com" }
        return matches(value, #"[a-z0-9][a-z0-9.+_-]{0,63}@qq\.com"#) ? value : nil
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

    var valid: Bool {
        AccountInput.matches(userId, "[A-HJ-NP-Z2-9]{10}") && AccountInput.displayable(nickname) &&
        (deviceLabel.map(AccountInput.displayable) ?? true)
    }
}

// iOS 当前没有和账号目录配对的官方信令配置，目录只展示状态，不向自建服务器发送设备码。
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

    struct Item: Identifiable {
        let id: String
        let label: String
        let platform: String
        let state: String
        let until: ContinuousClock.Instant

        func status(at now: ContinuousClock.Instant) -> String {
            guard now < until else { return "离线" }
            switch state {
            case "online": return "在线"
            case "paused": return "已暂停协助"
            case "connecting": return "正在连接"
            case "lan": return "仅 IP 直连"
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
