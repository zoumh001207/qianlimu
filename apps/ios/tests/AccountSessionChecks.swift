import Foundation

// 本地传输桩不访问网络。每个返回值都走正式客户端的解码和校验逻辑。
private final class LocalAccount: AccountTransport {
    var actions: [AccountRoute] = []
    var user = "AV23456789"
    var limited = false
    var stale = false
    var delayed: CheckedContinuation<Void, Never>?
    var stopped = false
    var peer = "123456789"
    var delaySelection = false
    var delayProfile = false
    var mailError: AccountFailure?
    var profileError: AccountFailure?
    var profileRequests: [[String: String]] = []
    var sessionsPayload = Data()
    var exitPayload = Data()
    var sessionsError: AccountFailure?
    var exitError: AccountFailure?
    var exitFields: [String: String]?
    var delayExit = false
    var challenge = String(repeating: "Az_", count: 14) + "0"
    var resetError: AccountFailure?
    var resetFields: [String: String]?
    var resetReply = Data(#"{"reset":true}"#.utf8)
    var delayReset = false
    var nickname = "测试用户"
    var deviceLabel = "iOS"
    var avatar = ""
    var avatarRevision: String?
    var passwordSet = false

    @MainActor
    func request(_ route: AccountRoute, fields: [String: String]?, token: String?) async throws -> Data {
        actions.append(route)
        let issued = String(repeating: "m", count: 43)
        switch route {
        case .request:
            precondition(token == nil && fields?["platform"] == "ios" && fields?["code"] == nil)
            precondition(UUID(uuidString: fields?["installation"] ?? "") != nil)
            if let mailError { throw mailError }
            if limited { throw AccountFailure(429, retryAfter: 17) }
            return Data(#"{"agreement":"rev-2","expiresIn":300,"retryAfter":60}"#.utf8)
        case .recoveryRequest:
            precondition(token == nil && fields?.count == 1 && fields?["email"] != nil)
            if let mailError { throw mailError }
            return try JSONSerialization.data(withJSONObject: ["challenge": challenge, "expiresIn": 300, "retryAfter": 60])
        case .recoveryReset:
            precondition(token == nil && fields?.count == 4)
            resetFields = fields
            if delayReset { await withCheckedContinuation { delayed = $0 } }
            if let resetError { throw resetError }
            return resetReply
        case .login, .passwordLogin:
            if route == .login {
                precondition(fields?["agreement"] == "rev-2" && fields?["code"] == "012345" && fields?["label"] == "iOS")
                if stale { await withCheckedContinuation { delayed = $0 } }
            } else {
                precondition(token == nil && fields?["code"] == nil && fields?["agreement"] == nil)
                precondition(fields?["email"] == "100001@qq.com" && fields?["password"] == "testPass1")
                precondition(fields?["platform"] == "ios" && fields?["label"] == "iOS")
            }
            return Data("""
                {"status":"accepted","token":"\(issued)","expiresIn":300,"confirmWithin":30}
                """.utf8)
        case .passwordRequest:
            precondition(token == issued && fields?.isEmpty == true)
            return Data(#"{"retryAfter":45,"expiresIn":300}"#.utf8)
        case .me, .profile, .passwordChange:
            precondition(token == issued)
            if route == .me && delayProfile { await withCheckedContinuation { delayed = $0 } }
            if route == .profile {
                precondition(fields?["expectedNickname"] == nickname && fields?["expectedDeviceLabel"] == deviceLabel)
                profileRequests.append(fields!)
                if let profileError { throw profileError }
                nickname = fields!["nickname"]!
                deviceLabel = fields!["deviceLabel"]!
                avatar = fields?["avatar"] ?? avatar
            } else if route == .passwordChange {
                precondition(fields?["newPassword"] == "newPass2")
                precondition(fields?["code"] == (passwordSet ? "" : "012345"))
                precondition(fields?["currentPassword"] == (passwordSet ? "testPass1" : ""))
                passwordSet = true
            }
            var result: [String: Any] = ["userId": user, "nickname": nickname,
                "deviceLabel": deviceLabel, "avatar": avatar, "passwordSet": passwordSet]
            if let avatarRevision { result["avatarRevision"] = avatarRevision }
            return try JSONSerialization.data(withJSONObject: result)
        case .sessions:
            precondition(token == issued && fields == nil)
            if let sessionsError { throw sessionsError }
            return sessionsPayload
        case .revokeSession:
            precondition(token == issued)
            exitFields = fields
            if delayExit { await withCheckedContinuation { delayed = $0 } }
            if let exitError { throw exitError }
            return exitPayload
        case .computers:
            precondition(token == issued && fields == nil)
            return Data(#"{"serverTime":100,"computers":[{"id":"11111111-2222-3333-4444-555555555555","label":"工作室","platform":"macos","state":"online","validUntil":60100,"self":false}]}"#.utf8)
        case .resolve:
            precondition(token == issued && fields == ["id": "11111111-2222-3333-4444-555555555555"])
            if delaySelection { await withCheckedContinuation { delayed = $0 } }
            return try JSONSerialization.data(withJSONObject: ["peer": peer])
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
    static func checkPasswordRecovery() async throws {
        let suite = "qlm.recovery.tests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let server = LocalAccount()
        let account = AccountSession(service: server, defaults: defaults)
        let address = "100001@qq.com"
        let password = "newPass2"
        let proof = server.challenge
        precondition(!RecoveryReceipt(challenge: proof, retryAfter: 0, expiresIn: 300).valid)
        precondition(!RecoveryReceipt(challenge: proof, retryAfter: 60, expiresIn: 301).valid)
        precondition(!RecoveryReceipt(challenge: String(repeating: "/", count: 43), retryAfter: 60, expiresIn: 300).valid)
        account.open()
        account.setEnvironment(consent: true, active: true)
        account.editAddress("１００００１")
        account.useCode(true, recover: true)
        account.sendCode()
        account.sendCode()
        try await until { !account.busy }
        precondition(server.actions == [.recoveryRequest] && account.hasCode && account.retry > 0)
        account.editCode("012345")
        account.signIn()
        account.signIn(password: password)
        account.editAddress("100002")
        precondition(!account.hasCode && account.retry == 0 && account.code.isEmpty)
        account.editCode("012345")
        account.resetPassword(new: password, confirm: password)
        account.editAddress(address)
        account.useCode(true)
        precondition(!account.hasCode && account.retry > 0)
        account.sendCode()
        account.agree(true)
        account.editCode("012345")
        account.signIn()
        account.useCode(true, recover: true)
        precondition(account.hasCode && account.code.isEmpty)
        account.editCode("０１２-３４５")
        account.resetPassword(new: password, confirm: "newPass3")
        precondition(server.actions == [.recoveryRequest] && account.message == "两次输入的密码不一致")
        server.resetError = AccountFailure(400, mailError: Data(#"{"error":"invalid_code"}"#.utf8))
        account.resetPassword(new: password, confirm: password)
        try await until { !account.busy }
        precondition(account.recovering && account.hasCode && account.code.isEmpty)
        server.resetError = nil
        account.editCode("012345")
        account.resetPassword(new: password, confirm: password)
        account.resetPassword(new: password, confirm: password)
        try await until { !account.busy }
        precondition(server.actions == [.recoveryRequest, .recoveryReset, .recoveryReset])
        precondition(server.resetFields == ["email": address, "challenge": proof, "code": "012345", "newPassword": password])
        precondition(account.message == "密码已重置，请使用新密码登录。")
        precondition(!account.recovering && !account.usingCode && account.profile == nil && account.email == address)
        precondition(account.code.isEmpty && !account.hasCode && account.retry > 0 && !account.agreed)
        precondition(defaults.persistentDomain(forName: suite)?.isEmpty ?? true)

        // 登录邮件的发信倒计时也适用于重置，但没有重置凭据不能提交。
        account.editAddress("100002")
        account.useCode(true)
        account.sendCode()
        try await until { !account.busy }
        account.useCode(true, recover: true)
        account.editCode("012345")
        account.resetPassword(new: password, confirm: password)
        precondition(!account.busy && !account.hasCode && account.retry > 0 && server.actions.last == .request)
        account.editAddress("100003")
        server.mailError = AccountFailure(404)
        account.sendCode()
        try await until { !account.busy }
        precondition(account.message == "当前服务暂不支持此操作。" && server.actions.last == .recoveryRequest)
        server.mailError = nil
        server.challenge = "invalid"
        account.sendCode()
        try await until { !account.busy }
        precondition(!account.hasCode)
        server.challenge = proof
        account.sendCode()
        try await until { !account.busy }
        account.editCode("012345")
        server.resetReply = Data(#"{"reset":false}"#.utf8)
        let before = server.actions.count
        account.resetPassword(new: password, confirm: password)
        try await until { !account.busy }
        account.resetPassword(new: password, confirm: password)
        precondition(!account.busy && !account.recovering && server.actions.count == before + 1)
        precondition(account.message == "未能确认重置结果，请先尝试用新密码登录。" && account.code.isEmpty)

        // 关闭后重新进入，先前的重置回执不能覆盖当前邮箱和表单。
        account.editAddress("100004")
        account.useCode(true, recover: true)
        account.sendCode()
        try await until { !account.busy }
        account.editCode("012345")
        server.resetReply = Data(#"{"reset":true}"#.utf8)
        server.delayReset = true
        account.resetPassword(new: password, confirm: password)
        try await until { server.delayed != nil }
        account.close()
        account.open()
        account.editAddress("100005")
        server.delayed?.resume()
        server.delayed = nil
        await Task.yield()
        precondition(account.email == "100005" && account.message.isEmpty && !account.hasCode)

        // 重置限流不延长发信间隔，来回切换表单也不能在限流期间重新提交。
        server.delayReset = false
        server.resetError = AccountFailure(429, retryAfter: 120)
        account.useCode(true, recover: true)
        account.sendCode()
        try await until { !account.busy }
        account.editCode("012345")
        account.resetPassword(new: password, confirm: password)
        try await until { !account.busy }
        precondition(account.resetRetry > 100 && (1...60).contains(account.retry) && !account.limited)
        let denied = server.actions.count
        account.resetPassword(new: password, confirm: password)
        account.useCode(false)
        account.useCode(true, recover: true)
        account.editCode("012345")
        account.resetPassword(new: password, confirm: password)
        precondition(!account.busy && server.actions.count == denied && account.hasCode)
    }

    @MainActor
    static func checkLoginDevices() async throws {
        let suite = "qlm.sessions.tests." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let server = LocalAccount()
        let account = AccountSession(service: server, defaults: defaults)
        let localID = "11111111-2222-4333-8444-555555555555"
        let targetID = "11111111-2222-4333-9444-555555555555"
        let local: [String: Any] = ["id": localID, "label": "本机", "platform": "ios", "current": true, "seenAt": 8000]
        let target: [String: Any] = ["id": targetID, "label": "书房电脑", "platform": "windows", "current": false, "seenAt": 7000]
        func listing(_ rows: [[String: Any]]) throws -> Data {
            try JSONSerialization.data(withJSONObject: ["serverTime": 8000, "sessions": rows])
        }
        let both = try listing([local, target])
        let onlyLocal = try listing([local])
        let invalidRows: [[String: Any]] = [["id": localID], ["id": "x"], ["platform": "web"],
            ["seenAt": 0], ["seenAt": 8001], ["current": true], ["label": "测试\u{202e}名称"]]
        for changes in invalidRows {
            let data = try listing([local, target.merging(changes) { _, value in value }])
            precondition((try? AccountLoginDevices.decode(data)) == nil)
        }
        let invalidLists: [[[String: Any]]] = [[], [target], [target, local]]
        for rows in invalidLists {
            let data = try listing(rows)
            precondition((try? AccountLoginDevices.decode(data)) == nil)
        }
        precondition((try? AccountLoginDevices.decode(both, currentID: targetID)) == nil)
        account.open()
        account.setEnvironment(consent: true, active: true)
        account.editAddress("100001")
        account.signIn(password: "testPass1")
        try await until { !account.busy && account.computers != nil }
        server.sessionsError = AccountFailure(404)
        account.edit(.sessions)
        try await until { !account.busy }
        precondition(account.activeAccount == server.user && account.message == "当前服务暂不支持此操作。")
        server.sessionsError = nil
        server.sessionsPayload = both
        account.refreshSessions()
        try await until { !account.busy }
        precondition(account.loginDevices.count == 2 && account.loginDevices.first?.current == true)
        let old = account.loginDevices[1]
        let before = server.actions.count
        account.revokeSession(account.loginDevices[0])
        precondition(!account.busy && server.actions.count == before)
        // 过期的名称只允许触发一次重读，不能根据同一设备名自动重发退出。
        server.exitError = AccountFailure(409)
        let renamed = target.merging(["label": "客厅电脑"]) { _, value in value }
        server.sessionsPayload = try listing([local, renamed])
        account.revokeSession(old)
        account.revokeSession(old)
        try await until { !account.busy }
        precondition(Array(server.actions.dropFirst(before)) == [.revokeSession, .sessions])
        precondition(server.exitFields == ["id": targetID, "expectedLabel": "书房电脑"])
        precondition(account.message == "设备状态已变化，请核对最新列表。")
        account.revokeSession(old)
        precondition(!account.busy)
        let updated = account.loginDevices[1]
        precondition(updated.label == "客厅电脑")
        for status in [503, 0, 200] {
            let count = server.actions.count
            server.exitError = status == 200 ? nil : AccountFailure(status)
            server.exitPayload = server.sessionsPayload
            account.revokeSession(updated)
            try await until { !account.busy }
            precondition(Array(server.actions.dropFirst(count)) == [.revokeSession, .sessions])
            precondition(account.message == "未能确认退出结果，请核对设备列表。")
        }
        server.exitPayload = onlyLocal
        account.revokeSession(updated)
        try await until { !account.busy }
        precondition(server.exitFields == ["id": targetID, "expectedLabel": "客厅电脑"])
        precondition(account.message == "已退出该设备上的账号。" && account.computers?.count == 1)
        precondition(account.loginDevices.count == 1 && account.loginDevices.first?.current == true)
        account.setEnvironment(consent: true, active: false)
        precondition(account.loginDevices.isEmpty)
        account.setEnvironment(consent: true, active: true)
        try await until { !account.busy }
        precondition(account.loginDevices.count == 2)

        // 即使传输桩重用令牌，旧账号的迟到回执也不能刷新或清空新账号的设备。
        server.delayExit = true
        server.exitError = AccountFailure(409)
        account.revokeSession(updated)
        try await until { server.delayed != nil }
        account.signOut()
        try await until { server.actions.last == .logout }
        server.user = "QQ22222222"
        server.sessionsPayload = onlyLocal
        account.editAddress("100001")
        account.signIn(password: "testPass1")
        try await until { !account.busy && account.computers != nil }
        account.edit(.sessions)
        try await until { !account.busy }
        let afterLogin = server.actions.count
        server.delayed?.resume()
        server.delayed = nil
        await Task.yield()
        precondition(server.actions.count == afterLogin && account.loginDevices.count == 1)
        precondition(account.activeAccount == server.user)
        server.sessionsError = AccountFailure(401)
        account.refreshSessions()
        try await until { !account.busy }
        precondition(account.profile == nil && account.editor == nil && account.loginDevices.isEmpty)
    }

    @MainActor
    static func main() async throws {
        try await checkPasswordRecovery()
        try await checkLoginDevices()
        precondition(AccountInput.mailbox(" ００１２３４５ ") == "0012345@qq.com")
        precondition(AccountInput.mailbox("abc@qq.com.example") == nil)
        precondition(AccountInput.mailbox(" Studio+１@Sub.Example.ORG ") == "studio+1@sub.example.org")
        precondition(AccountInput.mailbox("user@163.com") == "user@163.com")
        for address in ["a..b@host.org", "a@host-.org", "a@host", "a@host.invalid", "a@host.org\r\n",
                        String(repeating: "a", count: 65) + "@host.org"] {
            precondition(AccountInput.mailbox(address) == nil)
        }
        precondition(AccountInput.mailbox("abcd") == nil)
        precondition(AccountInput.code("０１２ ３４５") == "012345")
        precondition(AccountInput.code("请填012345") == nil)
        precondition(AccountInput.code("0123456") == nil)
        precondition(!AccountInput.displayable("测试\u{202e}.txt"))
        precondition(!AccountInput.validPassword("        "))
        precondition(!AccountInput.validPassword("abcd1234\n"))
        let legacy = try JSONDecoder().decode(AccountProfile.self, from:
            Data(#"{"userId":"AV23456789","nickname":"旧账号"}"#.utf8))
        precondition(legacy.valid && legacy.passwordSet == nil && legacy.avatar == nil && legacy.deviceLabel == nil)
        precondition(legacy.avatarRevision == nil)
        let malformed: [Any] = [NSNull(), 123, "", String(repeating: "a", count: 63),
                                String(repeating: "A", count: 64), String(repeating: "b", count: 65)]
        for revision in malformed {
            let data = try JSONSerialization.data(withJSONObject:
                ["userId": "AV23456789", "nickname": "测试用户", "avatarRevision": revision])
            let invalid = try? JSONDecoder().decode(AccountProfile.self, from: data)
            precondition(invalid?.valid != true)
        }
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
        precondition(!row.available(at: row.until))
        var selected: [String] = []
        let initial = server.actions.count
        account.resolve(row, allowed: { false }) { selected.append($0) }
        let other = AccountDirectory.Item(id: row.id, label: row.label, platform: row.platform,
                                          state: "offline", until: row.until)
        account.resolve(other, allowed: { true }) { selected.append($0) }
        precondition(!account.busy && server.actions.count == initial)
        account.resolve(row, allowed: { true }) { selected.append($0) }
        account.resolve(row, allowed: { true }) { selected.append($0) }
        try await until { !account.busy }
        precondition(selected == ["123456789"] && server.actions.count == initial + 1)
        for invalid in ["000000000", "127.0.0.1", "1234567890", "123456789\n"] {
            server.peer = invalid
            account.resolve(row, allowed: { true }) { selected.append($0) }
            try await until { !account.busy }
            precondition(!account.message.isEmpty && selected.count == 1)
        }
        server.peer = "987654321"
        server.delaySelection = true
        var official = true
        account.resolve(row, allowed: { official }) { selected.append($0) }
        try await until { server.delayed != nil }
        official = false
        server.delayed?.resume()
        server.delayed = nil
        try await until { !account.busy }
        precondition(selected.count == 1)
        account.resolve(row, allowed: { true }) { selected.append($0) }
        try await until { server.delayed != nil }
        precondition(defaults.persistentDomain(forName: suite)?.count == 1)
        account.close()
        server.delayed?.resume()
        server.delayed = nil
        await Task.yield()
        precondition(selected.count == 1 && !account.busy)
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
        server.avatarRevision = String(repeating: "a", count: 64)
        account.editAddress("100001")
        account.signIn(password: "testPass1")
        try await until { !account.busy && account.computers != nil }
        account.edit(.profile)
        account.saveProfile(nickname: "新昵称", device: "手机", avatar: "avatar-9")
        precondition(!account.busy && !account.message.isEmpty)
        server.profileError = AccountFailure(404)
        account.saveProfile(nickname: "新昵称", device: "手机", avatar: "avatar-2")
        try await until { !account.busy }
        precondition(account.message == "当前服务暂不支持此操作。" && account.activeAccount == server.user)
        server.profileError = AccountFailure(409, mailError: Data(#"{"error":"profile_changed"}"#.utf8))
        account.saveProfile(nickname: "新昵称", device: "手机", avatar: "avatar-2")
        try await until { !account.busy }
        precondition(account.editor == .profile && account.profile?.nickname == "测试用户")
        precondition(account.profileConflict && server.profileRequests.last?["expectedAvatarRevision"] == server.avatarRevision)
        let beforeReload = server.actions.count
        account.saveProfile(nickname: "新昵称", device: "手机", avatar: "avatar-2")
        precondition(!account.busy && server.actions.count == beforeReload)
        server.profileError = nil
        server.avatar = "avatar-3"
        server.avatarRevision = String(repeating: "A", count: 64)
        account.reloadProfile(nickname: "新昵称", device: "手机", avatar: "avatar-2") { _, _, _ in
            preconditionFailure("无效的头像版本不能覆盖草稿")
        }
        try await until { !account.busy }
        precondition(account.profileConflict && account.profile?.avatar == "")
        server.avatarRevision = String(repeating: "b", count: 64)
        var reviewed = false
        account.reloadProfile(nickname: "新昵称", device: "手机", avatar: "avatar-2") { name, label, image in
            precondition(name == "新昵称" && label == "手机" && image == "avatar-3")
            reviewed = true
        }
        try await until { !account.busy }
        precondition(reviewed && !account.profileConflict && account.editor == .profile)
        precondition(Array(server.actions.dropFirst(beforeReload)) == [.me, .me])
        account.saveProfile(nickname: " 新昵称 ", device: "手机", avatar: "avatar-2")
        try await until { !account.busy }
        precondition(server.profileRequests.last?["expectedAvatarRevision"] == String(repeating: "b", count: 64))
        precondition(account.profile?.nickname == "新昵称" && account.profile?.avatar == "avatar-2")
        precondition(account.editor == nil && account.saved == .profile && account.profile?.deviceLabel == "手机")
        // 仅改设备名不重复写入头像，旧服务没有版本时仍可正常更换头像。
        account.edit(.profile)
        server.avatarRevision = nil
        account.saveProfile(nickname: "新昵称", device: "手机二", avatar: "avatar-2")
        try await until { !account.busy }
        precondition(server.profileRequests.last?["avatar"] == nil && server.profileRequests.last?["expectedAvatarRevision"] == nil)
        account.edit(.profile)
        account.saveProfile(nickname: "新昵称", device: "手机二", avatar: "avatar-4")
        try await until { !account.busy }
        precondition(server.profileRequests.last?["avatar"] == "avatar-4" && server.profileRequests.last?["expectedAvatarRevision"] == nil)
        account.edit(.password)
        account.requestPasswordCode()
        try await until { !account.busy }
        precondition(account.passwordRetry > 0 && account.passwordRemaining > 0)
        account.requestPasswordCode()
        account.changePassword(current: "", new: "newPass2", confirm: "newPass3", verification: "012345")
        precondition(!account.busy && !account.message.isEmpty)
        account.changePassword(current: "", new: "newPass2", confirm: "newPass2", verification: "012345")
        try await until { !account.busy }
        precondition(account.profile?.passwordSet == true && account.saved == .password && account.passwordRemaining == 0)
        account.edit(.password)
        account.changePassword(current: "testPass1", new: "newPass2", confirm: "newPass2", verification: "")
        try await until { !account.busy }
        precondition(account.editor == nil && server.actions.filter { $0 == .passwordChange }.count == 2)
        precondition(defaults.persistentDomain(forName: suite)?.count == 1)
        // 退出编辑页后才返回的资料不得恢复草稿或改写当前账号。
        account.edit(.profile)
        server.profileError = AccountFailure(409)
        account.saveProfile(nickname: "草稿昵称", device: "手机二", avatar: "avatar-4")
        try await until { !account.busy }
        precondition(account.profileConflict)
        server.delayed = nil
        server.delayProfile = true
        account.reloadProfile(nickname: "草稿昵称", device: "手机二", avatar: "avatar-4") { _, _, _ in
            preconditionFailure("离开编辑页后不能再回填草稿")
        }
        try await until { server.delayed != nil }
        account.close()
        server.delayProfile = false
        server.profileError = nil
        server.nickname = "迟到的资料"
        server.delayed?.resume()
        server.delayed = nil
        await Task.yield()
        precondition(account.profile?.nickname == "新昵称" && account.editor == nil && !account.profileConflict)
        account.signOut()
        try await until { server.actions.last == .logout }
        account.open()
        // 账号登录和已登录改密继续共用发信间隔，且登录邮件不能用于改密。
        server.stale = false
        account.useCode(true)
        account.editAddress("100001")
        account.sendCode()
        try await until { !account.busy }
        account.editCode("012345")
        account.agree(true)
        account.signIn()
        try await until { !account.busy && account.profile != nil }
        account.edit(.password)
        account.useCode(true)
        precondition(account.editor == .password && account.usingCode && !account.recovering)
        precondition(account.waitingForLoginCode && account.passwordRetry > 0 && account.passwordRemaining == 0)
        precondition(account.code.isEmpty && account.email.isEmpty && !account.agreed)
        let countBeforeRetry = server.actions.count
        account.requestPasswordCode()
        precondition(!account.busy && server.actions.count == countBeforeRetry)
        account.changePassword(current: "", new: "newPass2", confirm: "newPass2", verification: "")
        precondition(account.message == "请输入 6 位验证码")
        account.useCode(false)
        account.changePassword(current: "", new: "newPass2", confirm: "newPass2", verification: "")
        precondition(account.message == "当前密码不正确。")
        account.signOut()
        try await until { server.actions.last == .logout }
        precondition(account.passwordRetry == 0 && !account.usingCode && !account.recovering)
        account.editAddress("one+old@example.org")
        server.mailError = AccountFailure(503, retryAfter: 43, mailError: Data(#"{"error":"mail_failed"}"#.utf8))
        account.sendCode()
        try await until { !account.busy }
        precondition(!account.hasCode && account.retry > 0 && account.message == "验证码邮件投递失败，请稍后重新获取。")
        account.editAddress("other@example.org")
        precondition(account.retry == 0 && !account.limited)
        server.mailError = AccountFailure(400, mailError: Data(#"{"error":"qq_only"}"#.utf8))
        account.sendCode()
        try await until { !account.busy }
        precondition(account.message == "此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。")
        account.editAddress("test@example.org")
        server.mailError = AccountFailure(504)
        account.sendCode()
        try await until { !account.busy }
        precondition(account.message == "无法确认验证码是否发出，请稍后重试。" && !account.hasCode)
        server.mailError = nil
        account.editAddress("100003")
        server.limited = true
        account.sendCode()
        try await until { !account.busy }
        account.editAddress("100004")
        precondition(account.limited && account.retry > 0)
        account.setEnvironment(consent: false, active: false)
        precondition(server.stopped && account.email.isEmpty && account.profile == nil)
        precondition(defaults.persistentDomain(forName: suite)?.isEmpty ?? true)
        print("通过 iOS 邮箱验证、独立找回密码、登录设备管理、资料冲突、限流、身份校验、点选电脑、过期状态、退出与迟到回执检查")
    }
}
