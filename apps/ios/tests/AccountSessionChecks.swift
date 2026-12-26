import Foundation

// 本地传输桩不访问网络。每个返回值都走正式客户端的解码和校验逻辑。
private final class LocalAccount: AccountTransport {
    var actions: [AccountRoute] = []
    var user = "AV23456789"
    var limited = false
    var stale = false
    var delayed: CheckedContinuation<Void, Never>?
    var stopped = false

    @MainActor
    func request(_ route: AccountRoute, fields: [String: String]?, token: String?) async throws -> Data {
        actions.append(route)
        let issued = String(repeating: "m", count: 43)
        switch route {
        case .request:
            precondition(token == nil && fields?["platform"] == "ios" && fields?["code"] == nil)
            precondition(UUID(uuidString: fields?["installation"] ?? "") != nil)
            if limited { throw AccountFailure(429, retryAfter: 17) }
            return Data(#"{"agreement":"rev-2","expiresIn":300,"retryAfter":60}"#.utf8)
        case .login:
            precondition(fields?["agreement"] == "rev-2" && fields?["code"] == "012345" && fields?["label"] == "iOS")
            if stale { await withCheckedContinuation { delayed = $0 } }
            return Data("""
                {"status":"accepted","token":"\(issued)","expiresIn":300,"confirmWithin":30}
                """.utf8)
        case .me:
            precondition(token == issued)
            return Data("""
                {"userId":"\(user)","nickname":"测试用户","deviceLabel":"iOS"}
                """.utf8)
        case .computers:
            precondition(token == issued && fields == nil)
            return Data(#"{"serverTime":100,"computers":[{"id":"11111111-2222-3333-4444-555555555555","label":"工作室","platform":"macos","state":"online","validUntil":200,"self":false}]}"#.utf8)
        case .logout:
            precondition(token == issued && fields?.isEmpty == true)
            return Data()
        }
    }
    func stop() { stopped = true }
}

@main
struct AccountSessionChecks {
    @MainActor
    static func until(_ condition: () -> Bool) async throws {
        for _ in 0..<300 {
            if condition() { return }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        fatalError("账号操作未按期完成")
    }

    @MainActor
    static func main() async throws {
        precondition(AccountInput.mailbox(" ００１２３４５ ") == "0012345@qq.com")
        precondition(AccountInput.mailbox("abc@qq.com.example") == nil)
        precondition(AccountInput.mailbox("abcd") == nil)
        precondition(AccountInput.code("０１２ ３４５") == "012345")
        precondition(AccountInput.code("请填012345") == nil)
        precondition(AccountInput.code("0123456") == nil)
        precondition(!AccountInput.displayable("测试\u{202e}.txt"))
        precondition(!AccountReceipt(agreement: "2", retryAfter: 0, expiresIn: 300).valid)
        precondition(!AccountGrant(status: "accepted", token: String(repeating: "a", count: 43),
                                   expiresIn: 50, confirmWithin: 51).valid)
        let suite = "qlm.account.tests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let server = LocalAccount()
        let account = AccountSession(service: server, defaults: defaults)
        account.open()
        account.editAddress("100001")
        account.sendCode()
        precondition(!account.busy && server.actions.isEmpty)
        account.setEnvironment(consent: true, active: true)
        account.signIn()
        precondition(!account.busy && server.actions.isEmpty)
        account.sendCode()
        account.sendCode()
        try await until { !account.busy }
        precondition(server.actions == [.request] && account.hasCode && account.retry > 0)
        account.editCode("012-345")
        account.signIn()
        precondition(!account.busy && server.actions == [.request])
        account.agree(true)
        account.editAddress("100002")
        precondition(!account.agreed && account.code.isEmpty && !account.hasCode && account.retry == 0)
        account.editAddress("100001@qq.com")
        precondition(account.retry > 0 && account.hasCode)
        account.editCode("012-345")
        account.agree(true)
        account.signIn()
        try await until { !account.busy && account.computers != nil }
        precondition(account.profile?.nickname == "测试用户" && account.code.isEmpty && account.email.isEmpty)
        let row = account.computers![0]
        precondition(row.status(at: row.until) == "离线")
        precondition(row.status(at: row.until.advanced(by: .milliseconds(-1))) == "在线")
        precondition(defaults.persistentDomain(forName: suite)?.count == 1)
        account.close()
        let before = server.actions.count
        account.setEnvironment(consent: true, active: false)
        account.setEnvironment(consent: true, active: true)
        precondition(account.profile != nil && server.actions.count == before)
        account.open()
        try await until { !account.busy }
        account.signOut()
        try await until { server.actions.last == .logout }
        precondition(account.profile == nil && account.computers == nil)
        account.editAddress("100002")
        account.sendCode()
        try await until { !account.busy }
        account.editCode("012345")
        account.agree(true)
        server.stale = true
        account.signIn()
        try await until { server.delayed != nil }
        account.close()
        server.delayed?.resume()
        try await until { server.actions.filter { $0 == .logout }.count == 2 }
        precondition(account.profile == nil)
        account.open()
        account.editAddress("100003")
        server.limited = true
        account.sendCode()
        try await until { !account.busy }
        account.editAddress("100004")
        precondition(account.limited && account.retry > 0)
        account.setEnvironment(consent: false, active: false)
        precondition(server.stopped && account.email.isEmpty && account.profile == nil)
        precondition(defaults.persistentDomain(forName: suite)?.isEmpty ?? true)
        print("通过 iOS 邮箱验证、限流、身份校验、过期状态、退出与迟到回执检查")
    }
}
