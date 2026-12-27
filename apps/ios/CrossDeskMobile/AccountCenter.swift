import SwiftUI

struct AccountCenter: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var account: AccountSession
    @Environment(\.scenePhase) private var phase
    @ObservedObject var session: RemoteSessionModel
    let onResolved: (String, AccountDirectory.Item) -> Void
    @State private var pendingComputer: AccountDirectory.Item?
    @FocusState private var focus: Field?
    private enum Field { case address, code }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    if let profile = account.profile {
                        details(profile)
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
            .navigationTitle(NSLocalizedString("账号中心", comment: ""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(NSLocalizedString("关闭", comment: "")) { dismiss() }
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
        .onDisappear { account.close() }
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
        .onValueChange(of: phase) { next in if next != .active { pendingComputer = nil } }
        .onValueChange(of: account.focusCode) { _ in focus = .code }
        .onValueChange(of: account.profile?.userId) { _ in focus = nil; pendingComputer = nil }
        .task(id: phase) {
            guard phase == .active else { return }
            while !Task.isCancelled {
                account.tick()
                do { try await Task.sleep(nanoseconds: 1_000_000_000) } catch { return }
            }
        }
    }

    private var address: Binding<String> { Binding(get: { account.email }, set: account.editAddress) }
    private var code: Binding<String> { Binding(get: { account.code }, set: account.editCode) }

    private var form: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack(spacing: 12) {
                Image("WorkspaceLogo").resizable().frame(width: 40, height: 40)
                    .clipShape(RoundedRectangle(cornerRadius: 10)).accessibilityHidden(true)
                Text(NSLocalizedString("邮箱登录", comment: ""))
                    .font(.title2.bold()).accessibilityAddTraits(.isHeader)
            }
            Text(NSLocalizedString("首次登录自动注册。登录后可以查看我的电脑，使用设备码连接无需登录。", comment: ""))
                .font(.subheadline).foregroundStyle(WorkspaceStyle.secondary).lineSpacing(4)
            VStack(alignment: .leading, spacing: 8) {
                Text(NSLocalizedString("邮箱地址", comment: "")).font(.subheadline.bold())
                TextField(NSLocalizedString("邮箱地址或 QQ 号", comment: ""), text: address)
                    .textContentType(.emailAddress).keyboardType(.emailAddress)
                    .autocorrectionDisabled().textInputAutocapitalization(.never)
                    .submitLabel(.next).focused($focus, equals: .address)
                    .onSubmit { focus = .code }
                    .modifier(AccountField(focused: focus == .address))
            }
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
            if !account.message.isEmpty { errorMessage }
            VStack(alignment: .leading, spacing: 8) {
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
                Button {
                    focus = nil
                    account.signIn()
                } label: {
                    HStack(spacing: 10) {
                        if account.operation == .verifying { ProgressView().tint(.white) }
                        Text(NSLocalizedString(account.operation == .verifying ? "正在确认登录…" : "登录 / 注册",
                                               comment: "")).font(.headline)
                    }
                    .frame(maxWidth: .infinity, minHeight: 52)
                    .foregroundStyle(.white)
                    .background(WorkspaceStyle.blue, in: RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain).disabled(account.limited)
                .opacity(account.limited ? 0.62 : 1)
            }
        }
        .disabled(account.busy)
    }

    private var codeField: some View {
        SecureField(NSLocalizedString("6 位验证码", comment: ""), text: code)
            .textContentType(.oneTimeCode).keyboardType(.numberPad)
            .focused($focus, equals: .code).submitLabel(.go)
            .onSubmit { account.signIn() }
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

    @ViewBuilder
    private func details(_ profile: AccountProfile) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: "person.fill").font(.title2).foregroundStyle(WorkspaceStyle.blue)
                .frame(width: 48, height: 48).background(WorkspaceStyle.blue.opacity(0.1), in: Circle())
            VStack(alignment: .leading, spacing: 5) {
                Text(verbatim: profile.nickname).font(.title3.bold()).accessibilityAddTraits(.isHeader)
                Text(verbatim: "ID  " + profile.userId).font(.subheadline.monospacedDigit())
                    .foregroundStyle(WorkspaceStyle.secondary)
                if let valid = account.validUntil {
                    Text(NSLocalizedString("登录有效至", comment: "") + " " +
                         valid.formatted(date: .abbreviated, time: .shortened))
                        .font(.footnote).foregroundStyle(WorkspaceStyle.secondary)
                }
            }
        }
        Text(NSLocalizedString("已登录千里目。账号登录不会授予远程控制权限。", comment: ""))
            .font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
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
        Link(destination: URL(string: AccountService.origin + "/account/#devices")!) {
            Label(NSLocalizedString("在网页管理账号", comment: ""), systemImage: "arrow.up.right.square")
                .frame(maxWidth: .infinity, minHeight: 48)
        }
        .foregroundStyle(WorkspaceStyle.blue)
        Button(role: .destructive) { account.signOut() } label: {
            Text(NSLocalizedString("退出登录", comment: "")).frame(maxWidth: .infinity, minHeight: 48)
                .foregroundStyle(.red).background(.white, in: RoundedRectangle(cornerRadius: 12))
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
