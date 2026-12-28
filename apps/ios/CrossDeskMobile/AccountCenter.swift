import SwiftUI
import UIKit
import PhotosUI
import ImageIO

struct AccountCenter: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var account: AccountSession
    @Environment(\.scenePhase) private var phase
    @ObservedObject var session: RemoteSessionModel
    let onResolved: (String, AccountDirectory.Item) -> Void
    @State private var pendingComputer: AccountDirectory.Item?
    @State private var pendingSession: AccountLoginDevices.Device?
    @State private var confirmSignOut = false
    @FocusState private var focus: Field?
    private enum Field { case address, code, password, current, new, confirmation, name, device, verification }
    @State private var password = ""
    @State private var current = ""
    @State private var newPassword = ""
    @State private var confirmation = ""
    @State private var verification = ""
    @State private var revealed: Field?
    @State private var nickname = ""
    @State private var device = ""
    @State private var avatar = ""
    @State private var selectedPhoto: PhotosPickerItem?
    @State private var photoError = false

    private func resetInputs() {
        focus = nil
        revealed = nil
        password = ""
        current = ""
        newPassword = ""
        confirmation = ""
        verification = ""
        selectedPhoto = nil
        pendingSession = nil
        photoError = false
        avatar = ""
        device = ""
        nickname = ""
    }

    private var title: String {
        if account.recovering { return "找回密码" }
        if account.editor == .sessions { return "登录设备" }
        if account.editor == .profile { return "编辑资料" }
        if account.editor == .password { return account.profile?.passwordSet == true ? "修改密码" : "设置密码" }
        return account.profile == nil ? "登录账号" : "个人中心"
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if let profile = account.profile {
                        if account.editor == .sessions { loginDevices }
                        else if account.editor == .profile { profileForm }
                        else if account.editor == .password { passwordForm }
                        else { details(profile) }
                    } else {
                        form
                    }
                }
                .padding(.horizontal, 22).padding(.vertical, 24)
                .frame(maxWidth: 540, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .background(WorkspaceStyle.surface.ignoresSafeArea())
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(NSLocalizedString(title, comment: ""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if account.recovering {
                        Button(NSLocalizedString("返回", comment: "")) { useCode(false) }.disabled(account.busy)
                    } else if account.editor == .sessions {
                        Button(NSLocalizedString("返回", comment: "")) { account.edit(nil) }
                            .disabled(account.operation == .revokingSession)
                    } else if account.editor != nil {
                        Button(NSLocalizedString("取消", comment: "")) { account.edit(nil) }.disabled(account.busy)
                    } else {
                        Button(NSLocalizedString("关闭", comment: "")) { dismiss() }
                    }
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button(NSLocalizedString("完成", comment: "")) { focus = nil }
                }
            }
            .privacySensitive()
            .overlay {
                if phase != .active {
                    WorkspaceStyle.surface.ignoresSafeArea().overlay {
                        Image("WorkspaceLogo").resizable().frame(width: 54, height: 54)
                            .clipShape(RoundedRectangle(cornerRadius: 13))
                    }
                }
            }
        }
        .tint(WorkspaceStyle.blue)
        .foregroundStyle(WorkspaceStyle.ink)
        .onAppear { account.open() }
        .onDisappear { resetInputs(); account.close() }
        .interactiveDismissDisabled((account.editor != nil || account.recovering) && account.busy)
        .onValueChange(of: account.recovering) { active in
            if !active { resetInputs() }
        }
        .onValueChange(of: account.editor) { editor in
            if editor == nil { resetInputs() }
        }
        .alert(NSLocalizedString("启用设备码", comment: ""), isPresented: Binding(
            get: { pendingComputer != nil },
            set: { if !$0 { pendingComputer = nil } }
        ), presenting: pendingComputer) { item in
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) { pendingComputer = nil }
            Button(NSLocalizedString("启用设备码", comment: "")) {
                pendingComputer = nil
                guard phase == .active, session.customServer == nil, account.activeAccount != nil,
                      account.computers?.contains(item) == true, item.available(at: .now) else { return }
                session.enableDeviceCode()
                resolve(item)
            }
        } message: { _ in
            Text(NSLocalizedString("启用后将连接千里目服务。连接电脑仍需对方的访问密码。", comment: ""))
        }
        .onValueChange(of: phase) { next in
            if next != .active { pendingComputer = nil; pendingSession = nil; revealed = nil; confirmSignOut = false }
        }
        .onValueChange(of: account.focusCode) { _ in
            if phase == .active { focus = account.editor == .password ? .verification : .code }
        }
        .onValueChange(of: account.profile?.userId) { _ in resetInputs(); pendingComputer = nil; confirmSignOut = false }
        .task(id: phase) {
            guard phase == .active else { return }
            while !Task.isCancelled {
                account.tick()
                do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { return }
            }
        }
    }

    private var address: Binding<String> {
        Binding(get: { account.email }, set: { value in
            if account.recovering && AccountInput.mailbox(value) != AccountInput.mailbox(account.email) {
                newPassword = ""
                confirmation = ""
                revealed = nil
            }
            account.editAddress(value)
        })
    }
    private var code: Binding<String> { Binding(get: { account.code }, set: account.editCode) }

    private func login() {
        revealed = nil
        focus = AccountInput.mailbox(account.email) == nil ? .address : nil
        account.signIn(password: account.usingCode ? nil : password)
    }

    private func useCode(_ enabled: Bool, recover: Bool = false) {
        password = ""
        newPassword = ""
        confirmation = ""
        revealed = nil
        account.useCode(enabled, recover: recover)
        focus = AccountInput.mailbox(account.email) == nil ? .address : nil
    }

    private func credential(_ title: String, text: Binding<String>, field: Field, next: Field? = nil) -> some View {
        let visible = revealed == field
        let isNew = field == .new || field == .confirmation
        return HStack(spacing: 6) {
            Group {
                if visible {
                    TextField(NSLocalizedString(title, comment: ""), text: text)
                } else {
                    SecureField(NSLocalizedString(title, comment: ""), text: text)
                }
            }
            .textContentType(isNew ? .newPassword : .password)
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .focused($focus, equals: field)
            .accessibilityLabel(NSLocalizedString(title, comment: ""))
            .submitLabel(next == nil ? (field == .password ? .go : .done) : .next)
            .onSubmit {
                if let next { focus = next }
                else if field == .password { login() }
                else { savePassword() }
            }
            Button {
                let editing = focus == field
                revealed = visible ? nil : field
                // 切换输入框类型后恢复正在编辑的字段，避免键盘被收起。
                if editing {
                    DispatchQueue.main.async {
                        if phase == .active && !account.busy { focus = field }
                    }
                }
            } label: {
                Image(systemName: visible ? "eye.slash" : "eye")
                    .frame(width: 44, height: 44).foregroundStyle(WorkspaceStyle.secondary)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(NSLocalizedString(visible ? "隐藏密码" : "显示密码", comment: ""))
        }
        .modifier(AccountField(focused: focus == field))
    }

    private var form: some View {
        VStack(alignment: .leading, spacing: 18) {
            if account.recovering {
                Text(NSLocalizedString("使用已绑定邮箱的验证码重置密码，所有设备和网页将退出登录。", comment: ""))
                    .font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
            } else {
                Picker(NSLocalizedString("登录账号", comment: ""), selection: Binding(
                    get: { account.usingCode }, set: { useCode($0) }
                )) {
                    Text(NSLocalizedString("密码登录", comment: "")).tag(false)
                    Text(NSLocalizedString("验证码登录", comment: "")).tag(true)
                }.pickerStyle(.segmented)
            }
            VStack(alignment: .leading, spacing: 8) {
                Text(NSLocalizedString("邮箱地址", comment: "")).font(.subheadline.bold())
                TextField(NSLocalizedString("邮箱地址或 QQ 号", comment: ""), text: address)
                    .textContentType(.username).keyboardType(.emailAddress)
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                    .submitLabel(.next).focused($focus, equals: .address)
                    .onSubmit { focus = account.usingCode ? .code : .password }
                    .modifier(AccountField(focused: focus == .address))
            }
            if account.usingCode {
                mailFields
                if account.recovering { newPasswordFields }
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    Text(NSLocalizedString("账号密码", comment: "")).font(.subheadline.bold())
                    credential("账号密码", text: $password, field: .password)
                }
            }
            if account.message == "密码已重置，请使用新密码登录。" {
                Label(NSLocalizedString(account.message, comment: ""), systemImage: "checkmark.circle")
                    .font(.subheadline).foregroundStyle(Color(red: 0.03, green: 0.42, blue: 0.32))
            } else if !account.message.isEmpty { errorMessage }
            if account.recovering {
                primaryButton("重置密码", action: savePassword)
            } else {
                primaryButton(account.usingCode ? "登录 / 注册" : "登录", action: login)
            }
            if !account.usingCode {
                HStack(alignment: .top, spacing: 12) {
                    Button(NSLocalizedString("验证码注册", comment: "")) { useCode(true) }
                        .frame(minHeight: 44)
                    Spacer(minLength: 0)
                    Button(NSLocalizedString("忘记密码？", comment: "")) { useCode(true, recover: true) }
                        .frame(minHeight: 44)
                }.font(.subheadline).foregroundStyle(WorkspaceStyle.blue)
            }
        }
        .disabled(account.busy)
    }

    @ViewBuilder
    private var mailFields: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(NSLocalizedString("邮箱验证码", comment: "")).font(.subheadline.bold())
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) {
                    codeField.frame(minWidth: 130)
                    sendButton.fixedSize(horizontal: true, vertical: false)
                }
                VStack(spacing: 8) {
                    codeField
                    sendButton
                }
            }
            if account.hasCode && account.message.isEmpty {
                Text(NSLocalizedString("有效时间", comment: "") + "  " +
                     String(format: "%02d:%02d", account.remaining / 60, account.remaining % 60))
                    .font(.footnote.monospacedDigit()).foregroundStyle(WorkspaceStyle.secondary)
            }
        }
        if account.recovering {
            if account.hasCode && account.message.isEmpty {
                Text(NSLocalizedString("如果邮箱已绑定账号，请在 5 分钟内输入重置验证码。", comment: ""))
                    .font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
            }
        } else {
            Text(NSLocalizedString("首次登录自动注册。", comment: ""))
                .font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    agreementToggle.fixedSize(horizontal: true, vertical: false)
                    legalLinks.fixedSize(horizontal: true, vertical: false)
                }
                VStack(alignment: .leading, spacing: 0) {
                    agreementToggle
                    legalLinks
                }
            }
        }
    }

    private func primaryButton(_ title: String, action: @escaping () -> Void) -> some View {
        let limited = account.recovering ? account.resetRetry > 0 : account.limited
        let wait = account.recovering && limited ? " · \(account.resetRetry) s" : ""
        return Button(action: action) {
            HStack(spacing: 10) {
                if account.busy && account.operation != .sending && account.operation != .sendingPasswordCode {
                    ProgressView().tint(.white)
                }
                Text(NSLocalizedString(title, comment: "") + wait).font(.headline)
            }
            .frame(maxWidth: .infinity, minHeight: 52)
            .foregroundStyle(.white)
            .background(WorkspaceStyle.blue, in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain).disabled(limited || account.busy)
        .opacity(limited ? 0.62 : 1)
    }

    private var codeField: some View {
        SecureField(NSLocalizedString("6 位验证码", comment: ""), text: code)
            .textContentType(.oneTimeCode).keyboardType(.numberPad)
            .focused($focus, equals: .code).submitLabel(account.recovering ? .next : .go)
            .onValueChange(of: account.code) { digits in
                if account.recovering && focus == .code && digits.count == 6 { focus = .new }
            }
            .onSubmit { if account.recovering { focus = .new } else { account.signIn() } }
            .modifier(AccountField(focused: focus == .code))
    }

    private var sendButton: some View {
        Button {
            if AccountInput.mailbox(account.email) == nil { focus = .address }
            else { focus = nil }
            account.sendCode()
        } label: {
            Group {
                if account.operation == .sending {
                    ProgressView()
                } else if account.retry > 0 {
                    Text("\(account.retry) s").monospacedDigit()
                } else {
                    Text(NSLocalizedString(account.hasCode ? "重新发送" : "获取验证码", comment: ""))
                }
            }
            .font(.subheadline.bold())
            .foregroundStyle(account.retry > 0 ? WorkspaceStyle.secondary : WorkspaceStyle.blue)
            .padding(.horizontal, 12).frame(minWidth: 108, minHeight: 52)
            .background(WorkspaceStyle.blue.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .disabled(account.retry > 0)
    }

    private var agreementToggle: some View {
        Button { account.agree(!account.agreed) } label: {
            HStack(spacing: 7) {
                Image(systemName: account.agreed ? "checkmark.square.fill" : "square").font(.title3)
                    .foregroundStyle(account.agreed ? WorkspaceStyle.blue : WorkspaceStyle.secondary)
                Text(NSLocalizedString("我已阅读并同意", comment: "")).font(.footnote)
            }.frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(account.agreed ? .isSelected : [])
    }

    private var legalLinks: some View {
        HStack(spacing: 12) {
            Link(NSLocalizedString("用户协议", comment: ""), destination: URL(string: AccountService.origin + "/terms/")!)
                .frame(minHeight: 44)
            Link(NSLocalizedString("隐私政策", comment: ""), destination: URL(string: AccountService.origin + "/privacy/")!)
                .frame(minHeight: 44)
        }.font(.footnote).foregroundStyle(WorkspaceStyle.blue)
    }

    private var profileForm: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 18) {
                AccountAvatar(value: avatar, size: 72)
                PhotosPicker(selection: $selectedPhoto, matching: .images) {
                    Label(NSLocalizedString("选择图片", comment: ""), systemImage: "photo")
                        .frame(minHeight: 44).foregroundStyle(WorkspaceStyle.blue)
                }
                if selectedPhoto != nil { ProgressView() }
            }.disabled(account.profileConflict)
            .task(id: selectedPhoto) {
                guard let selectedPhoto else { return }
                let data = try? await selectedPhoto.loadTransferable(type: Data.self)
                guard !Task.isCancelled, account.editor == .profile else { return }
                if let data, let result = AccountAvatar.makeThumbnail(data) {
                    avatar = result
                    photoError = false
                } else { photoError = true }
                self.selectedPhoto = nil
            }
            if photoError {
                Text(NSLocalizedString("无法读取图片，请重新选择。", comment: "")).font(.footnote)
                    .foregroundStyle(.red)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 6)]) {
                ForEach(1...6, id: \.self) { index in
                    let value = "avatar-\(index)"
                    Button { avatar = value; photoError = false } label: {
                        AccountAvatar(value: value, size: 38)
                            .frame(width: 44, height: 44)
                            .overlay { Circle().stroke(avatar == value ? WorkspaceStyle.blue : .clear, lineWidth: 2) }
                    }
                    .accessibilityLabel(NSLocalizedString("更换头像", comment: "") + " \(index)")
                    .accessibilityAddTraits(avatar == value ? .isSelected : [])
                }
            }.disabled(account.profileConflict || selectedPhoto != nil)
            profileName("昵称", text: $nickname, field: .name).disabled(account.profileConflict)
            profileName("设备名称", text: $device, field: .device).disabled(account.profileConflict)
            if !account.message.isEmpty { errorMessage }
            if account.profileConflict {
                primaryButton("刷新") {
                    focus = nil
                    account.reloadProfile(nickname: nickname, device: device, avatar: avatar) { name, label, image in
                        nickname = name
                        device = label
                        avatar = image
                        photoError = false
                    }
                }.disabled(selectedPhoto != nil)
            } else {
                primaryButton("保存", action: saveProfile)
                    .disabled(!profileChanged || selectedPhoto != nil)
                    .opacity(profileChanged && selectedPhoto == nil ? 1 : 0.5)
            }
        }.disabled(account.busy)
    }

    private var profileChanged: Bool {
        guard let profile = account.profile else { return false }
        return nickname.trimmingCharacters(in: .whitespacesAndNewlines) != profile.nickname ||
            device.trimmingCharacters(in: .whitespacesAndNewlines) != (profile.deviceLabel ?? "iOS") ||
            avatar != (profile.avatar ?? "")
    }

    private func saveProfile() {
        focus = nil
        guard !account.profileConflict, profileChanged, selectedPhoto == nil else { return }
        account.saveProfile(nickname: nickname, device: device, avatar: avatar)
    }

    private func profileName(_ title: String, text: Binding<String>, field: Field) -> some View {
        let count = text.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars.count
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(NSLocalizedString(title, comment: "")).font(.subheadline.bold())
                Spacer()
                Text(verbatim: "\(count) / 24").font(.footnote.monospacedDigit())
                    .foregroundStyle(count > 24 ? Color.red : WorkspaceStyle.secondary)
            }
            TextField(NSLocalizedString(title, comment: ""), text: text)
                .autocorrectionDisabled().focused($focus, equals: field)
                .submitLabel(field == .name ? .next : .done)
                .onSubmit { if field == .name { focus = .device } else { saveProfile() } }
                .modifier(AccountField(focused: focus == field))
        }
    }

    private func savePassword() {
        focus = nil
        revealed = nil
        if account.recovering {
            account.resetPassword(new: newPassword, confirm: confirmation)
            return
        }
        guard !account.usingCode || !account.waitingForLoginCode else { return }
        account.changePassword(current: account.usingCode ? "" : current, new: newPassword,
                               confirm: confirmation, verification: account.usingCode ? verification : "")
    }

    private var passwordForm: some View {
        VStack(alignment: .leading, spacing: 16) {
            if account.profile?.passwordSet == true {
                Picker(NSLocalizedString("修改密码", comment: ""), selection: Binding(
                    get: { account.usingCode }, set: { enabled in
                        current = ""
                        verification = ""
                        revealed = nil
                        focus = nil
                        account.useCode(enabled)
                    }
                )) {
                    Text(NSLocalizedString("当前密码", comment: "")).tag(false)
                    Text(NSLocalizedString("邮箱验证码", comment: "")).tag(true)
                }.pickerStyle(.segmented)
            }
            if account.usingCode {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) {
                        passwordCode.frame(minWidth: 130)
                        sendPasswordCode.fixedSize(horizontal: true, vertical: false)
                    }
                    VStack(spacing: 8) {
                        passwordCode
                        sendPasswordCode
                    }
                }
                if account.waitingForLoginCode {
                    Text(NSLocalizedString("请等倒计时结束后获取新验证码，登录验证码不能用于改密。", comment: ""))
                        .font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
                } else if account.passwordRemaining > 0 {
                    Text(NSLocalizedString("有效时间", comment: "") + "  " +
                         String(format: "%02d:%02d", account.passwordRemaining / 60, account.passwordRemaining % 60))
                        .font(.footnote.monospacedDigit()).foregroundStyle(WorkspaceStyle.secondary)
                }
            } else {
                credential("当前密码", text: $current, field: .current, next: .new)
            }
            newPasswordFields
            if !account.message.isEmpty { errorMessage }
            primaryButton("保存", action: savePassword)
                .disabled(account.usingCode && account.waitingForLoginCode)
                .opacity(account.usingCode && account.waitingForLoginCode ? 0.5 : 1)
        }.disabled(account.busy)
    }

    @ViewBuilder
    private var newPasswordFields: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(NSLocalizedString("新密码", comment: "")).font(.subheadline.bold())
            credential("新密码", text: $newPassword, field: .new, next: .confirmation)
        }
        VStack(alignment: .leading, spacing: 8) {
            Text(NSLocalizedString("确认新密码", comment: "")).font(.subheadline.bold())
            credential("确认新密码", text: $confirmation, field: .confirmation)
        }
        Text(NSLocalizedString("密码需为 8 至 64 个字符。", comment: "") +
             (account.recovering ? "" : " " + NSLocalizedString("保存后其他设备将退出登录。", comment: "")))
            .font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
    }

    private var passwordCode: some View {
        SecureField(NSLocalizedString("6 位验证码", comment: ""), text: $verification)
            .textContentType(.oneTimeCode).keyboardType(.numberPad)
            .focused($focus, equals: .verification)
            .disabled(account.waitingForLoginCode)
            .onValueChange(of: verification) { value in
                if focus == .verification && AccountInput.code(value)?.count == 6 { focus = .new }
            }
            .modifier(AccountField(focused: focus == .verification))
    }

    private var sendPasswordCode: some View {
        Button {
            verification = ""
            focus = nil
            account.requestPasswordCode()
        } label: {
            Group {
                if account.operation == .sendingPasswordCode { ProgressView() }
                else if account.passwordRetry > 0 { Text("\(account.passwordRetry) s").monospacedDigit() }
                else { Text(NSLocalizedString(account.passwordRemaining > 0 ? "重新发送" : "获取验证码", comment: "")) }
            }
            .font(.subheadline.bold())
            .foregroundStyle(account.passwordRetry > 0 ? WorkspaceStyle.secondary : WorkspaceStyle.blue)
            .padding(.horizontal, 12).frame(minWidth: 108, minHeight: 52)
            .background(WorkspaceStyle.blue.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
        }.disabled(account.passwordRetry > 0)
    }

    private var canEnable: Bool { session.customServer == nil && SignalServerConfiguration.preset != nil }

    private func resolve(_ item: AccountDirectory.Item) {
        account.resolve(item, allowed: {
            session.usesOfficialService && session.canStartConnection
        }) { peer in
            onResolved(peer, item)
        }
    }

    private var errorMessage: some View {
        Text(NSLocalizedString(account.message, comment: ""))
            .font(.subheadline).foregroundStyle(Color(red: 0.68, green: 0.16, blue: 0.11))
            .accessibilityAddTraits(.isStaticText)
    }

    private func sessionActivity(_ item: AccountLoginDevices.Device) -> String {
        let date = Date(timeIntervalSince1970: Double(item.seenAt) / 1000)
        return NSLocalizedString("最近活动", comment: "") + "  " + date.formatted(date: .abbreviated, time: .shortened)
    }

    private var loginDevices: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                if account.busy {
                    ProgressView()
                    Text(NSLocalizedString("正在加载…", comment: "")).font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
                }
                Spacer()
                Button(NSLocalizedString("刷新", comment: "")) { account.refreshSessions() }
                    .foregroundStyle(WorkspaceStyle.blue).frame(minWidth: 48, minHeight: 44)
                    .disabled(account.busy || account.limited)
            }
            if account.message == "已退出该设备上的账号。" {
                Label(NSLocalizedString(account.message, comment: ""), systemImage: "checkmark.circle")
                    .font(.subheadline).foregroundStyle(Color(red: 0.03, green: 0.42, blue: 0.32))
            } else if !account.message.isEmpty { errorMessage }
            ForEach(account.loginDevices) { item in
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(verbatim: item.label).font(.body.weight(.semibold))
                            Text(verbatim: item.system).font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
                        }
                        Spacer(minLength: 0)
                        if item.current {
                            Text(NSLocalizedString("当前设备", comment: "")).font(.caption.bold())
                                .foregroundStyle(WorkspaceStyle.blue).padding(.horizontal, 10).padding(.vertical, 6)
                                .background(WorkspaceStyle.blue.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
                        } else {
                            Button(role: .destructive) { pendingSession = item } label: {
                                Text(NSLocalizedString("退出登录", comment: "")).font(.subheadline)
                                    .frame(minWidth: 48, minHeight: 44)
                            }
                            .accessibilityHint(Text(verbatim: item.label))
                            .disabled(account.busy || account.limited || phase != .active)
                        }
                    }
                    Text(verbatim: sessionActivity(item)).font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
                }
                .padding(16).frame(maxWidth: .infinity, alignment: .leading)
                .background(.white, in: RoundedRectangle(cornerRadius: 14))
            }
        }
        .alert(NSLocalizedString("确认退出登录？", comment: ""), isPresented: Binding(
            get: { pendingSession != nil },
            set: { if !$0 { pendingSession = nil } }
        ), presenting: pendingSession) { item in
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) { pendingSession = nil }
            Button(NSLocalizedString("退出登录", comment: ""), role: .destructive) {
                pendingSession = nil
                if phase == .active { account.revokeSession(item) }
            }
        } message: { item in
            Text(verbatim: item.label + " · " + item.system + "\n" + sessionActivity(item) + "\n\n" +
                 NSLocalizedString("仅退出这台设备的账号，保留设备登记和正在进行的远控。", comment: ""))
        }
    }

    @ViewBuilder
    private func details(_ profile: AccountProfile) -> some View {
        VStack(spacing: 0) {
            Button {
                nickname = profile.nickname
                device = profile.deviceLabel ?? "iOS"
                avatar = profile.avatar ?? ""
                account.edit(.profile)
            } label: {
                HStack(spacing: 14) {
                    AccountAvatar(value: profile.avatar ?? "")
                    VStack(alignment: .leading, spacing: 5) {
                        Text(verbatim: profile.nickname).font(.title3.bold()).lineLimit(2)
                        Text(verbatim: "ID  " + profile.userId).font(.subheadline.monospacedDigit())
                            .foregroundStyle(WorkspaceStyle.secondary)
                        Text(verbatim: profile.deviceLabel ?? "iOS").font(.footnote)
                            .foregroundStyle(WorkspaceStyle.secondary)
                    }
                    Spacer(minLength: 4)
                    ViewThatFits(in: .horizontal) {
                        Text(NSLocalizedString("编辑资料", comment: "")).font(.subheadline.bold()).fixedSize()
                        Image(systemName: "pencil")
                    }.foregroundStyle(WorkspaceStyle.blue)
                }.padding(.vertical, 16).contentShape(Rectangle())
            }.accessibilityHint(NSLocalizedString("编辑资料", comment: ""))
            Divider()
            Button {
                account.edit(.password)
            } label: {
                HStack {
                    Label(NSLocalizedString(profile.passwordSet == true ? "修改密码" : "设置密码", comment: ""),
                          systemImage: "lock")
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption).foregroundStyle(WorkspaceStyle.secondary)
                }.frame(minHeight: 52).contentShape(Rectangle())
            }
            Divider()
            Button { account.edit(.sessions) } label: {
                HStack {
                    Label(NSLocalizedString("登录设备", comment: ""), systemImage: "laptopcomputer.and.iphone")
                    Spacer()
                    Image(systemName: "chevron.right").font(.caption).foregroundStyle(WorkspaceStyle.secondary)
                }.frame(minHeight: 52).contentShape(Rectangle())
            }
        }
        .buttonStyle(.plain).disabled(account.busy)
        .padding(.horizontal, 16).background(.white, in: RoundedRectangle(cornerRadius: 14))
        if let saved = account.saved {
            Label(NSLocalizedString(saved == .password ? "密码已更新" : "资料已保存", comment: ""), systemImage: "checkmark.circle")
                .font(.subheadline).foregroundStyle(WorkspaceStyle.blue)
        }
        if !account.message.isEmpty { errorMessage }
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(NSLocalizedString("我的电脑", comment: "")).font(.headline)
                Spacer()
                if account.busy { ProgressView() }
                Button(NSLocalizedString("刷新", comment: "")) { account.refresh() }
                    .foregroundStyle(WorkspaceStyle.blue).frame(minWidth: 48, minHeight: 44)
                    .disabled(account.busy || account.limited)
            }
            if let computers = account.computers {
                if computers.isEmpty {
                    Text(NSLocalizedString("在目标电脑上用同一账号登录，选择「加入我的电脑」。", comment: ""))
                        .font(.subheadline).foregroundStyle(WorkspaceStyle.secondary).padding(.vertical, 14)
                } else if !session.usesOfficialService && !canEnable {
                    Text(NSLocalizedString("账号设备仅支持千里目连接服务。请在设置中切换服务后重试。", comment: ""))
                        .font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
                }
                ForEach(computers) { item in
                    let state = item.status(at: account.now)
                    HStack(spacing: 12) {
                        Image(systemName: "desktopcomputer").foregroundStyle(WorkspaceStyle.blue)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(verbatim: item.label).font(.body.weight(.medium))
                            HStack(spacing: 6) {
                                Text(verbatim: item.platform).foregroundStyle(WorkspaceStyle.secondary)
                                Text(NSLocalizedString(state, comment: "")).bold()
                                    .foregroundStyle(item.available(at: account.now) ?
                                        Color(red: 0.03, green: 0.42, blue: 0.32) : WorkspaceStyle.secondary)
                            }
                            .font(.caption)
                        }
                        Spacer()
                        if item.available(at: account.now) && (session.usesOfficialService || canEnable) {
                            Button {
                                if canEnable { pendingComputer = item } else { resolve(item) }
                            } label: {
                                Text(NSLocalizedString("连接", comment: "")).font(.subheadline.bold())
                                    .frame(minWidth: 56, minHeight: 44).padding(.horizontal, 8)
                                    .foregroundStyle(WorkspaceStyle.blue)
                                    .background(WorkspaceStyle.blue.opacity(0.09), in: RoundedRectangle(cornerRadius: 10))
                            }
                            .accessibilityHint(Text(verbatim: item.label))
                            .disabled(account.busy || account.limited || !session.canStartConnection || phase != .active)
                        }
                    }
                    .padding(.horizontal, 14).frame(minHeight: 66)
                    .background(.white, in: RoundedRectangle(cornerRadius: 12))
                }
            }
        }
        if let valid = account.validUntil {
            Text(NSLocalizedString("登录有效至", comment: "") + " " +
                 valid.formatted(date: .abbreviated, time: .shortened))
                .font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
        }
        Link(destination: URL(string: AccountService.origin + "/account/#devices")!) {
            Label(NSLocalizedString("在网页管理账号", comment: ""), systemImage: "arrow.up.right.square")
                .frame(maxWidth: .infinity, minHeight: 48)
        }
        .foregroundStyle(WorkspaceStyle.blue)
        Button(role: .destructive) { confirmSignOut = true } label: {
            Text(NSLocalizedString("退出登录", comment: "")).frame(maxWidth: .infinity, minHeight: 48)
                .foregroundStyle(.red).background(.white, in: RoundedRectangle(cornerRadius: 12))
        }
        .confirmationDialog(NSLocalizedString("确认退出登录？", comment: ""),
                            isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button(NSLocalizedString("退出登录", comment: ""), role: .destructive) {
                if account.activeAccount == profile.userId { account.signOut() }
            }
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
        }
    }
}

private struct AccountField: ViewModifier {
    let focused: Bool
    func body(content: Content) -> some View {
        content.padding(.horizontal, 14).frame(maxWidth: .infinity, minHeight: 52)
            .background(.white, in: RoundedRectangle(cornerRadius: 10))
            .overlay {
                RoundedRectangle(cornerRadius: 10)
                    .stroke(focused ? WorkspaceStyle.blue : WorkspaceStyle.separator, lineWidth: focused ? 1.6 : 1)
            }
    }
}

struct AccountAvatar: View {
    let value: String
    var size: CGFloat = 48
    private static let icons = ["person.fill", "mountain.2.fill", "tree.fill", "sun.max.fill",
                                "moon.fill", "water.waves", "camera.macro"]
    private static let colors: [Color] = [WorkspaceStyle.blue, .blue, .green, .orange, .purple, .teal, .pink]

    var body: some View {
        Group {
            if value.hasPrefix("/9j/"), let data = Data(base64Encoded: value),
               let image = Self.preview(data, limit: 96) {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                let parsed = Int(value.dropFirst(7)) ?? 0
                let index = (1...6).contains(parsed) ? parsed : 0
                Image(systemName: Self.icons[index]).font(.system(size: size * 0.5))
                    .foregroundStyle(Self.colors[index]).frame(width: size, height: size)
                    .background(Self.colors[index].opacity(0.12))
            }
        }.frame(width: size, height: size).clipShape(Circle()).accessibilityHidden(true)
    }

    // 限制解码尺寸，再从中心裁剪、重新编码，上传内容不含相册原图和位置数据。
    private static func preview(_ data: Data, limit: Int) -> UIImage? {
        guard data.count <= 32 * 1024 * 1024, let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                        kCGImageSourceCreateThumbnailWithTransform: true,
                                        kCGImageSourceThumbnailMaxPixelSize: limit]
        guard let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: thumbnail)
    }

    static func makeThumbnail(_ data: Data) -> String? {
        guard let photo = preview(data, limit: 768) else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let ratio = 96 / min(photo.size.width, photo.size.height)
        let w = photo.size.width * ratio, h = photo.size.height * ratio
        let image = UIGraphicsImageRenderer(size: CGSize(width: 96, height: 96), format: format).image { renderer in
            UIColor.white.setFill()
            renderer.fill(CGRect(x: 0, y: 0, width: 96, height: 96))
            photo.draw(in: CGRect(x: (96 - w) / 2, y: (96 - h) / 2, width: w, height: h))
        }
        guard let encoded = image.jpegData(compressionQuality: 0.8)?.base64EncodedString(),
              AccountInput.validAvatar(encoded) else { return nil }
        return encoded
    }
}
