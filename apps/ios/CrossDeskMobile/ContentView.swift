import SwiftUI
import UIKit

extension View {
    // Keep change callbacks available on iOS 16 without using the deprecated
    // overload on newer systems. Neither branch fires on initial appearance.
    @ViewBuilder
    func onValueChange<Value: Equatable>(of value: Value,
                                         perform action: @escaping (Value) -> Void) -> some View {
        if #available(iOS 17.0, *) {
            onChange(of: value) { _, newValue in action(newValue) }
        } else {
            onChange(of: value, perform: action)
        }
    }

    func readableContentWidth() -> some View {
        frame(maxWidth: MobileLayout.readableMaximumWidth)
            .frame(maxWidth: .infinity)
    }
}

enum HomeDestination: Hashable {
    case settings
    case connectionSettings
    case announcements
    case announcement(AnnouncementSelection)
}

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var account = AccountSession()
    @ObservedObject var session: RemoteSessionModel

    var body: some View {
        Group {
            if session.sessionVisible {
                RemoteSessionView(session: session)
                    .transition(.opacity)
            } else {
                NavigationStack {
                    ConnectionHomeView(session: session)
                        .navigationTitle("")
                        .navigationBarTitleDisplayMode(.inline)
                        // Keep inbox and detail in the same value-based stack.
                        // Mixing an isPresented inbox with a value-based detail
                        // can reinsert the inbox above the detail on updates.
                        .navigationDestination(for: HomeDestination.self) { destination in
                            switch destination {
                            case .settings:
                                ServerSettingsView(session: session)
                            case .connectionSettings:
                                ServerSettingsView(session: session, showConnection: true)
                            case .announcements:
                                AnnouncementInboxView(session: session, inbox: session.announcements)
                            case .announcement(let selection):
                                AnnouncementDetailView(inbox: session.announcements, selection: selection)
                            }
                        }
                }
                .toolbarBackground(Color(.systemGroupedBackground), for: .navigationBar)
                .toolbarBackground(.visible, for: .navigationBar)
                .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: session.sessionVisible)
        .environmentObject(session.appUpdates)
        .environmentObject(account)
        .onAppear { account.setEnvironment(consent: session.hasNetworkConsent, active: scenePhase == .active) }
        .onValueChange(of: session.hasNetworkConsent) { value in
            account.setEnvironment(consent: value, active: scenePhase == .active)
        }
        .preferredColorScheme(session.sessionVisible ? .dark : .light)
        .sheet(isPresented: Binding(
            get: { session.privacyNoticeVisible },
            set: { if !$0 { session.dismissPrivacyNotice() } }
        )) {
            PrivacyConsentView(session: session)
                .presentationDetents([.large])
                .presentationDragIndicator(.hidden)
                .interactiveDismissDisabled()
        }
        .alert(NSLocalizedString("连接提示", comment: ""), isPresented: Binding(
            get: { session.connectionFailureMessage != nil },
            set: { if !$0 { session.dismissConnectionFailure() } }
        )) {
            Button(NSLocalizedString("复制最近故障信息", comment: "")) { session.copyDiagnostics(lastFailure: true) }
            if let retry = session.rejectedPasswordPrompt {
                Button(NSLocalizedString("重试", comment: "")) { session.requestedPasswordPrompt = retry }
            }
            Button(NSLocalizedString("确定", comment: ""), role: .cancel) { session.dismissConnectionFailure() }
        } message: {
            Text(session.connectionFailureMessage ?? "")
        }
        .onAppear {
            if !session.sessionVisible {
                AppOrientation.endSession()
            }
            if scenePhase == .active {
                session.applicationDidBecomeActive()
            }
        }
        .onValueChange(of: scenePhase) { phase in
            account.setEnvironment(consent: session.hasNetworkConsent, active: phase == .active)
            if phase == .active {
                session.applicationDidBecomeActive()
            } else if phase == .background {
                session.applicationDidEnterBackground()
            }
        }
    }
}

private struct KeyboardDismissTapView: UIViewRepresentable {
    let onDismiss: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onDismiss: onDismiss)
    }

    func makeUIView(context: Context) -> UIView {
        let view = UIView(frame: .zero)
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        installRecognizer(for: view, coordinator: context.coordinator)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.onDismiss = onDismiss
        installRecognizer(for: view, coordinator: context.coordinator)
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.uninstall()
    }

    private func installRecognizer(for view: UIView, coordinator: Coordinator) {
        DispatchQueue.main.async { [weak view, weak coordinator] in
            guard let window = view?.window else { return }
            coordinator?.install(in: window)
        }
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var onDismiss: () -> Void
        private weak var window: UIWindow?
        private var recognizer: UITapGestureRecognizer?

        init(onDismiss: @escaping () -> Void) {
            self.onDismiss = onDismiss
        }

        func install(in window: UIWindow) {
            guard self.window !== window || recognizer == nil else { return }
            uninstall()

            let recognizer = UITapGestureRecognizer(target: self,
                                                    action: #selector(didTapOutsideInput))
            recognizer.cancelsTouchesInView = false
            recognizer.delegate = self
            window.addGestureRecognizer(recognizer)
            self.window = window
            self.recognizer = recognizer
        }

        func uninstall() {
            if let recognizer {
                window?.removeGestureRecognizer(recognizer)
            }
            recognizer = nil
            window = nil
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldReceive touch: UITouch) -> Bool {
            var touchedView = touch.view
            while let view = touchedView {
                if view is UITextField || view is UITextView {
                    return false
                }
                touchedView = view.superview
            }
            return true
        }

        @objc private func didTapOutsideInput() {
            onDismiss()
            window?.endEditing(true)
        }
    }
}

private struct HomeScrollBounds: UIViewRepresentable {
    final class Marker: UIView {
        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard window != nil else { return }
            // Only the enclosing home scroll view should stop at its bounds.
            var ancestor = superview
            while let view = ancestor {
                if let scrollView = view as? UIScrollView {
                    scrollView.bounces = false
                    return
                }
                ancestor = view.superview
            }
        }
    }

    func makeUIView(context: Context) -> Marker { Marker() }
    func updateUIView(_ view: Marker, context: Context) {}
}

private enum WorkspaceSection: Int, CaseIterable, Identifiable {
    case devices, transfers, history, profile
    var id: Int { rawValue }

    var title: String {
        switch self {
        case .devices: return NSLocalizedString("我的设备", comment: "")
        case .transfers: return NSLocalizedString("文件传输", comment: "")
        case .history: return NSLocalizedString("连接记录", comment: "")
        case .profile: return NSLocalizedString("我的", comment: "")
        }
    }

    var caption: String {
        switch self {
        case .devices: return NSLocalizedString("设备", comment: "")
        case .transfers: return NSLocalizedString("传输", comment: "")
        case .history: return NSLocalizedString("记录", comment: "")
        case .profile: return NSLocalizedString("我的", comment: "")
        }
    }

    var symbol: String {
        switch self {
        case .devices: return "display"
        case .transfers: return "arrow.left.arrow.right"
        case .history: return "clock.arrow.circlepath"
        case .profile: return "person"
        }
    }
}

enum WorkspaceStyle {
    static let ink = Color(red: 0.075, green: 0.14, blue: 0.243)
    static let blue = Color(red: 0.121, green: 0.341, blue: 0.88)
    static let secondary = Color(red: 0.29, green: 0.37, blue: 0.49)
    static let separator = Color(red: 0.84, green: 0.88, blue: 0.94)
    static let surface = Color(red: 0.957, green: 0.968, blue: 0.986)
}

private struct ConnectionHomeView: View {
    @EnvironmentObject private var account: AccountSession
    @State private var accountPresented = false
    @State private var accountTarget: (owner: String, peer: String, until: ContinuousClock.Instant)?
    @State private var entryHint = false
    @State private var guideVisible = false

    private func openAccount() {
        remoteIDFocused = false
        guard session.hasNetworkConsent else { session.showPrivacyNotice(); return }
        accountPresented = true
    }

    private func finishAccountSelection() {
        defer { accountTarget = nil }
        guard let target = accountTarget, account.activeAccount == target.owner, target.until > .now,
              session.usesOfficialService, session.canStartConnection else { return }
        section = .devices
        connectOrPromptForPassword(for: target.peer, viewOnly: session.connectViewOnly, forcePrompt: true)
    }
    @EnvironmentObject private var appUpdates: AppUpdateChecker
    @ObservedObject var session: RemoteSessionModel
    @FocusState private var remoteIDFocused: Bool
    @State private var passwordPromptVisible = false
    @State private var promptRemoteID = ""
    @State private var promptViewOnly = false
    @State private var showCodeActivation = false
    @State private var codeAfterActivation = ""
    @State private var activationViewOnly = false
    @State private var promptPassword = ""
    @State private var promptRememberPassword = false
    @State private var groupFilter: String?
    @State private var groupDevice: RecentConnection?
    @State private var groupToDelete: (name: String, history: ConnectionHistory)?

    @State private var section: WorkspaceSection = .devices
    @State private var query = ""
    @State private var searching = false
    @FocusState private var searchFocused: Bool
    @State private var onlineOnly = false
    @State private var transferTab = 0
    @State private var historyTab = 0
    @State private var historyToClear: ConnectionHistory?
    @State private var showingWorkspaceHelp = false
    @State private var optionsVisible = false
    @State private var adding = false
    @State private var submitted = false
    @State private var targetDraft = ""
    @State private var draftViewOnly = false

    private var trimmedRemoteID: String {
        DeviceCode.compact(session.remoteID)
    }

    private var groupedRemoteID: Binding<String> {
        Binding(
            get: { DeviceCode.formatted(session.remoteID) },
            set: { session.remoteID = DeviceCode.compact($0) }
        )
    }

    private var signalIsConnected: Bool { session.signalConnected }
    private var signalHasError: Bool { session.signalHasError }

    private var signalTint: Color {
        if signalIsConnected { return .green }
        if signalHasError { return .red }
        return .orange
    }

    private var signalSymbol: String {
        if signalIsConnected { return "checkmark.circle.fill" }
        if signalHasError { return "exclamationmark.triangle.fill" }
        return "arrow.triangle.2.circlepath"
    }

    private var recentGroups: [String] {
        Set(session.recentConnections.flatMap(\.groups)).sorted()
    }

    private var orderedRecentConnections: [RecentConnection] {
        session.recentConnections.enumerated()
            .sorted { lhs, rhs in
                let lhsOnline = session.isRecentConnectionOnline(lhs.element)
                let rhsOnline = session.isRecentConnectionOnline(rhs.element)
                if lhsOnline != rhsOnline { return lhsOnline }
                return lhs.offset < rhs.offset
            }
            .map(\.element)
    }

    var body: some View {
        ZStack {
            WorkspaceStyle.surface.ignoresSafeArea()
            GeometryReader { proxy in
                let width = min(proxy.size.width, MobileLayout.homeMaximumWidth)
                let inset = MobileLayout.inset
                VStack(spacing: 0) {
                    workspaceHeader.padding(.leading, inset).padding(.trailing, max(4, inset - 9))
                    ScrollView(.vertical) {
                        workspaceContent(width: width)
                            .padding(.horizontal, inset)
                            .padding(.bottom, 22)
                            .background { HomeScrollBounds().allowsHitTesting(false) }
                    }
                    .id(section)
                    .scrollDismissesKeyboard(.interactively)
                    workspaceNavigation
                }
                .frame(width: width)
                .frame(maxWidth: .infinity)
                .tint(WorkspaceStyle.blue)
                .foregroundStyle(WorkspaceStyle.ink)
                .allowsHitTesting(!session.isConnecting)
            }
            if session.isConnecting { connectionProgressOverlay }
        }
        .toolbar(.hidden, for: .navigationBar)
        .alert(NSLocalizedString("删除分组", comment: ""),
               isPresented: Binding(get: { groupToDelete != nil },
                                    set: { if !$0 { groupToDelete = nil } }),
               presenting: groupToDelete) { group in
            Button(NSLocalizedString("删除", comment: ""), role: .destructive) {
                session.deleteGroup(group.name, in: group.history)
            }
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
        } message: { group in
            Text(verbatim: group.name + "\n" + NSLocalizedString("组内设备和连接记录将保留。", comment: ""))
        }
        .sheet(isPresented: $accountPresented, onDismiss: finishAccountSelection) {
            AccountCenter(session: session) { peer, item in
                guard accountPresented, let owner = account.activeAccount, session.usesOfficialService else { return }
                accountTarget = (owner, peer, item.until)
                accountPresented = false
            }
            .presentationDragIndicator(.visible)
        }
        .onValueChange(of: session.hasNetworkConsent) { allowed in
            if !allowed {
                accountTarget = nil
                accountPresented = false
                showCodeActivation = false
                codeAfterActivation = ""
            }
        }
        .alert(NSLocalizedString("启用设备码", comment: ""), isPresented: $showCodeActivation) {
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) { codeAfterActivation = "" }
            Button(NSLocalizedString("启用设备码", comment: "")) {
                guard session.customServer == nil, session.hasNetworkConsent else { codeAfterActivation = ""; return }
                session.enableDeviceCode()
            }
        } message: {
            Text(NSLocalizedString("启用后将连接千里目服务。连接电脑仍需对方的访问密码。", comment: ""))
        }
        .onValueChange(of: session.remoteID) { _ in entryHint = false }
        .alert(NSLocalizedString("体验指南", comment: ""), isPresented: $guideVisible) {
            Button(NSLocalizedString("确定", comment: "")) {}
        } message: {
            Text(NSLocalizedString("在电脑上打开千里目，然后在这里输入电脑的 9 位设备码和访问密码。", comment: ""))
        }
        .sheet(isPresented: $optionsVisible, onDismiss: finishOptions) {
            connectionOptions
        }
        .background {
            KeyboardDismissTapView {
                remoteIDFocused = false
                searchFocused = false
            }
            .allowsHitTesting(false)
        }
        .sheet(isPresented: $passwordPromptVisible, onDismiss: { promptPassword = "" }) {
            PasswordPromptView(remoteID: promptRemoteID,
                               password: $promptPassword,
                               rememberPassword: $promptRememberPassword) {
                guard passwordPromptVisible, session.canStartConnection else { return }
                passwordPromptVisible = false
                session.remoteID = promptRemoteID
                session.connect(password: promptPassword,
                                rememberPassword: promptRememberPassword, viewOnly: promptViewOnly)
            }
            .presentationDetents([.height(340)])
            .presentationDragIndicator(.visible)
        }
        .onValueChange(of: session.requestedPasswordPrompt) { prompt in
            guard let prompt else { return }
            session.requestedPasswordPrompt = nil
            connectOrPromptForPassword(for: prompt.target, viewOnly: session.viewOnly, forcePrompt: true)
        }
        .sheet(item: $groupDevice) { device in
            RecentGroupEditor(device: device, groups: recentGroups) { groups in
                session.editRecentConnection(device.id, groups: groups)
            }
            .presentationDetents([.medium, .large])
        }
        .onValueChange(of: session.history) { _ in
            passwordPromptVisible = false
            promptRemoteID = ""
            promptPassword = ""
            promptRememberPassword = false
            groupFilter = nil
            groupDevice = nil
            groupToDelete = nil
            optionsVisible = false
            submitted = false
            query = ""
            historyToClear = nil
            historyTab = 0
            searching = false
            searchFocused = false
            onlineOnly = false
            // 切换到已确认的预设后再打开密码输入，绝不沿用其他服务的密码。
            let target = codeAfterActivation
            codeAfterActivation = ""
            if DeviceCode.valid(target), let server = session.customServer, server == SignalServerConfiguration.preset {
                connectOrPromptForPassword(for: target, viewOnly: activationViewOnly, forcePrompt: true)
            }
        }
        .onValueChange(of: recentGroups) { groups in
            if let groupFilter, !groupFilter.isEmpty, !groups.contains(groupFilter) {
                self.groupFilter = nil
            }
        }
        .alert(NSLocalizedString("设备离线", comment: ""), isPresented: Binding(
            get: { session.deviceOfflineAlertVisible },
            set: { visible in
                if !visible { session.dismissDeviceOfflineAlert() }
            }
        )) {
            Button(NSLocalizedString("确定", comment: "")) {
                session.dismissDeviceOfflineAlert()
            }
        }
        .onDisappear { remoteIDFocused = false; searchFocused = false }
    }

    private func changeSection(_ next: WorkspaceSection) {
        remoteIDFocused = false
        searchFocused = false
        searching = false
        query = ""
        groupFilter = nil
        historyTab = 0
        historyToClear = nil
        transferTab = 0
        section = next
    }

    private var workspaceNavigation: some View {
        HStack(spacing: 0) {
            ForEach(WorkspaceSection.allCases) { item in
                Button { changeSection(item) } label: {
                    VStack(spacing: 5) {
                        Image(systemName: item.symbol)
                            .font(.system(size: 20))
                            .frame(height: 22)
                            .overlay(alignment: .topTrailing) {
                                if item == .profile && (appUpdates.updateAvailable || session.announcements.state.unread > 0) {
                                    Circle().fill(.red).frame(width: 7, height: 7).offset(x: 6, y: -1)
                                }
                            }
                        Text(item.caption).font(.system(size: 11, weight: section == item ? .semibold : .regular))
                            .lineLimit(1).minimumScaleFactor(0.7)
                    }
                    .foregroundStyle(section == item ? WorkspaceStyle.blue : WorkspaceStyle.secondary)
                    .frame(maxWidth: .infinity, minHeight: 64)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(section == item ? .isSelected : [])
            }
        }
        .padding(.horizontal, 8)
        .overlay(alignment: .top) { WorkspaceStyle.separator.frame(height: 0.5) }
        .background(Color.white.ignoresSafeArea(edges: .bottom))
    }

    private func beginSearch() {
        historyToClear = nil
        remoteIDFocused = false
        searching = true
        searchFocused = true
    }

    private var workspaceHeader: some View {
        HStack(spacing: 0) {
            if searching {
                HStack(spacing: 9) {
                    Image(systemName: "magnifyingglass").foregroundStyle(WorkspaceStyle.secondary)
                    TextField(NSLocalizedString("搜索设备", comment: ""), text: $query)
                        .focused($searchFocused).autocorrectionDisabled()
                        .textInputAutocapitalization(.never).submitLabel(.search)
                    if !query.isEmpty {
                        Button { query = "" } label: {
                            Image(systemName: "xmark.circle.fill").frame(width: 34, height: 44)
                        }.accessibilityLabel(NSLocalizedString("清空输入", comment: ""))
                    }
                }
                .padding(.horizontal, 12)
                .frame(height: 48)
                .background(.white, in: RoundedRectangle(cornerRadius: 14))
                Button(NSLocalizedString("取消", comment: "")) {
                    if section == .history {
                        searchFocused = false
                        searching = false
                        query = ""
                    } else {
                        changeSection(.devices)
                    }
                }
                .font(.subheadline).padding(.horizontal, 12)
            } else {
                Text(section.title)
                    .font(.system(size: 25, weight: .bold))
                    .lineLimit(1).minimumScaleFactor(0.68).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 6)
                switch section {
                case .devices:
                    Button(action: openAccount) {
                        Group {
                            if let profile = account.profile {
                                AccountAvatar(value: profile.avatar ?? "", size: 34).privacySensitive()
                            } else {
                                ViewThatFits(in: .horizontal) {
                                    Text(NSLocalizedString("登录账号", comment: ""))
                                        .font(.subheadline.bold()).fixedSize().padding(.horizontal, 6)
                                    Image(systemName: "person").font(.system(size: 21))
                                }
                            }
                        }
                        .frame(minWidth: 44, maxWidth: 86, minHeight: 48)
                        .foregroundStyle(WorkspaceStyle.blue)
                    }
                    .accessibilityLabel(NSLocalizedString(account.profile == nil ? "登录账号" : "账号中心", comment: ""))
                    Button(action: beginSearch) {
                        Image(systemName: "magnifyingglass").font(.system(size: 20)).frame(width: 46, height: 48)
                    }.accessibilityLabel(NSLocalizedString("搜索设备", comment: ""))
                    Button { showOptions(add: true) } label: {
                        Image(systemName: "plus").font(.system(size: 22)).frame(width: 46, height: 48)
                    }.accessibilityLabel(NSLocalizedString("添加设备", comment: ""))
                case .history:
                    Button(action: beginSearch) {
                        Image(systemName: "magnifyingglass").font(.system(size: 20)).frame(width: 44, height: 48)
                    }.accessibilityLabel(NSLocalizedString("搜索设备", comment: ""))
                    recentGroupPicker.padding(.trailing, 4)
                        .alert(NSLocalizedString("连接记录", comment: ""), isPresented: $showingWorkspaceHelp) {
                            Button(NSLocalizedString("确定", comment: "")) {}
                        } message: {
                            Text(NSLocalizedString("成功连接后，这里会显示最近的远程设备。", comment: ""))
                        }
                case .profile, .transfers:
                    Button { showingWorkspaceHelp = true } label: {
                        Image(systemName: "questionmark.circle").font(.system(size: 20)).frame(width: 46, height: 48)
                    }
                    .accessibilityLabel(NSLocalizedString("使用帮助", comment: ""))
                    .alert(NSLocalizedString("使用帮助", comment: ""), isPresented: $showingWorkspaceHelp) {
                        Button(NSLocalizedString("确定", comment: "")) {}
                    } message: {
                        Text(NSLocalizedString("在电脑上打开千里目，然后在这里输入电脑的 9 位设备码和访问密码。", comment: ""))
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .frame(minHeight: 72)
    }

    @ViewBuilder
    private func workspaceContent(width: CGFloat) -> some View {
        switch section {
        case .devices:
            let wide = width >= MobileLayout.twoColumnBreakpoint && !searching
            let layout = wide ? AnyLayout(HStackLayout(alignment: .top, spacing: 24)) :
                AnyLayout(VStackLayout(spacing: 0))
            layout {
                if !searching { quickConnection().frame(width: wide ? 330 : nil) }
                deviceList(width: width, history: false).id(session.history.key)
            }
        case .history:
            deviceList(width: width, history: true).id(session.history.key)
        case .transfers:
            workspaceTransferPage
        case .profile:
            profileContent
        }
    }

    private var profileContent: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button(action: openAccount) {
                HStack(spacing: 14) {
                    AccountAvatar(value: account.profile?.avatar ?? "", size: 54).privacySensitive()
                    VStack(alignment: .leading, spacing: 5) {
                        Text(verbatim: account.profile?.nickname ?? NSLocalizedString("登录账号", comment: ""))
                            .font(.headline).lineLimit(2).privacySensitive()
                        Text(verbatim: account.profile?.deviceLabel ?? NSLocalizedString(
                            account.profile == nil ? "登录后查看我的电脑" : "个人中心", comment: ""))
                            .font(.subheadline).lineLimit(1).foregroundStyle(WorkspaceStyle.secondary).privacySensitive()
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
                }
                .padding(.horizontal, 16).frame(minHeight: 92)
                .background(.white, in: RoundedRectangle(cornerRadius: 15))
                .contentShape(Rectangle())
            }

            profileGroupTitle(NSLocalizedString("常用设置", comment: ""))
            VStack(spacing: 0) {
                HStack {
                    Label(NSLocalizedString("默认画质", comment: ""), systemImage: "display")
                    Spacer(minLength: 8)
                    profileQualityMenu
                }.frame(minHeight: 54)
                Divider()
                Toggle(isOn: $session.playRemoteAudioByDefault) {
                    Label(NSLocalizedString("远程声音", comment: ""), systemImage: "speaker.wave.2")
                }.tint(WorkspaceStyle.blue).frame(minHeight: 54)
                Divider()
                NavigationLink(value: HomeDestination.settings) {
                    HStack {
                        Label(NSLocalizedString("设置", comment: ""), systemImage: "gearshape")
                        Spacer()
                        if appUpdates.updateAvailable { Circle().fill(.red).frame(width: 9, height: 9) }
                        Image(systemName: "chevron.right").font(.caption)
                    }.frame(minHeight: 54).contentShape(Rectangle())
                }
            }
            .font(.body)
            .padding(.horizontal, 14)
            .background(.white, in: RoundedRectangle(cornerRadius: 14))

            profileGroupTitle(NSLocalizedString("帮助与通知", comment: ""))
            VStack(spacing: 0) {
                Button { guideVisible = true } label: {
                    HStack {
                        Image(systemName: "questionmark.circle").frame(width: 40, height: 40)
                        Text(NSLocalizedString("体验指南", comment: ""))
                        Spacer()
                        Image(systemName: "chevron.right").font(.caption)
                    }.frame(minHeight: 54).contentShape(Rectangle())
                }
                Divider()
                NavigationLink(value: HomeDestination.announcements) {
                    HStack {
                        AnnouncementBadge(inbox: session.announcements)
                        Text(NSLocalizedString("通知公告", comment: ""))
                        Spacer()
                        Image(systemName: "chevron.right").font(.caption)
                    }.frame(minHeight: 54).contentShape(Rectangle())
                }
            }
            .font(.body)
            .padding(.horizontal, 14)
            .background(.white, in: RoundedRectangle(cornerRadius: 14))
            HStack {
                if session.hasNetworkConsent && session.customServer == nil && SignalServerConfiguration.preset != nil {
                    activationButton
                } else if session.hasNetworkConsent {
                    signalStatusBadge
                } else {
                    Button { session.showPrivacyNotice() } label: { signalStatusBadge }
                        .accessibilityHint(NSLocalizedString("打开隐私政策", comment: ""))
                }
            }.frame(maxWidth: .infinity, minHeight: 54)
        }
        .foregroundStyle(WorkspaceStyle.ink)
        .buttonStyle(.plain)
    }

    private func profileGroupTitle(_ title: String) -> some View {
        Text(title).font(.system(size: 14, weight: .semibold))
            .foregroundStyle(WorkspaceStyle.secondary).padding(.top, 8)
            .frame(minHeight: 49).accessibilityAddTraits(.isHeader)
    }

    private var profileQualityMenu: some View {
        let choices = [NSLocalizedString("自动", comment: ""), NSLocalizedString("流畅", comment: ""),
                       NSLocalizedString("高清", comment: ""), NSLocalizedString("超清", comment: "")]
        let selected = MobileSessionPreferences.global.savedVideoQuality
        let index = (0...2).contains(selected) ? selected + 1 : 0
        return Menu {
            ForEach(choices.indices, id: \.self) { position in
                Button {
                    var defaults = MobileSessionPreferences.global
                    defaults.savedVideoQuality = position - 1
                    session.savePreferences(defaults, for: nil)
                } label: {
                    if index == position { Label(choices[position], systemImage: "checkmark") }
                    else { Text(choices[position]) }
                }
            }
        } label: {
            HStack(spacing: 5) {
                Text(choices[index])
                Image(systemName: "chevron.down").font(.system(size: 11))
            }
            .font(.system(size: 13, weight: .semibold)).foregroundStyle(WorkspaceStyle.blue)
            .padding(.horizontal, 9).frame(minWidth: 64, minHeight: 38)
            .background(WorkspaceStyle.blue.opacity(0.06), in: RoundedRectangle(cornerRadius: 8))
        }
        .accessibilityLabel(NSLocalizedString("默认画质", comment: ""))
        .accessibilityValue(choices[index])
    }

    private var activationButton: some View {
        Button {
            let code = trimmedRemoteID
            codeAfterActivation = DeviceCode.valid(code) && section == .devices ? code : ""
            activationViewOnly = session.connectViewOnly
            remoteIDFocused = false
            showCodeActivation = true
        } label: {
            Label(NSLocalizedString("启用设备码", comment: ""), systemImage: "network")
                .font(.subheadline.weight(.semibold))
                .frame(minHeight: 44).contentShape(Rectangle())
        }
        .disabled(!session.canStartConnection)
    }

    private var signalStatusBadge: some View {
        HStack(spacing: 6) {
            if session.hasNetworkConsent {
                Image(systemName: signalSymbol)
                    .font(.caption.weight(.bold))
            }
            Text(session.signalStatus)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
        }
        .foregroundStyle(signalTint)
        .padding(.horizontal, 11)
        .frame(maxWidth: 160, minHeight: 34, maxHeight: 34, alignment: .leading)
        .background(signalTint.opacity(0.11), in: Capsule())
        .overlay {
            Capsule()
                .stroke(signalTint.opacity(0.22), lineWidth: 1)
        }
        .contentShape(Capsule())
    }

    private func showOptions(add: Bool, forTransfer: Bool = false) {
        remoteIDFocused = false
        submitted = false
        adding = add
        draftViewOnly = forTransfer ? false : session.connectViewOnly
        targetDraft = add ? "" : groupedRemoteID.wrappedValue
        optionsVisible = true
    }

    private func finishOptions() {
        guard submitted else { return }
        submitted = false
        session.connectViewOnly = draftViewOnly
        groupedRemoteID.wrappedValue = targetDraft
        connectOrPromptForPassword(for: trimmedRemoteID, viewOnly: session.connectViewOnly)
    }

    private var targetHint: String {
        NSLocalizedString("输入对方的 9 位设备码", comment: "")
    }

    private var connectionOptions: some View {
        VStack(spacing: 20) {
            HStack {
                Text(adding ? NSLocalizedString("添加设备", comment: "") : NSLocalizedString("快速连接", comment: ""))
                    .font(.title2.bold())
                Spacer()
                Button { optionsVisible = false } label: {
                    Image(systemName: "xmark").frame(width: 44, height: 44)
                }.accessibilityLabel(NSLocalizedString("取消", comment: ""))
            }
            TextField(targetHint, text: Binding(
                get: { DeviceCode.formatted(targetDraft) },
                set: { targetDraft = DeviceCode.compact($0) }))
                .keyboardType(.numberPad)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .padding(.horizontal, 15).frame(height: 52)
                .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 13))
                .overlay { RoundedRectangle(cornerRadius: 13).stroke(WorkspaceStyle.blue, lineWidth: 1.5) }
            Picker(NSLocalizedString("远程控制", comment: ""), selection: $draftViewOnly) {
                Text(NSLocalizedString("远程控制", comment: "")).tag(false)
                Text(NSLocalizedString("仅观看", comment: "")).tag(true)
            }.pickerStyle(.segmented)
            Button {
                submitted = true
                optionsVisible = false
            } label: {
                Text(NSLocalizedString("发起连接", comment: "")).font(.headline)
                    .frame(maxWidth: .infinity, minHeight: 50)
            }
            .buttonStyle(.borderedProminent)
            .disabled(targetDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || session.isConnecting)
        }
        .padding(22)
        .presentationDetents([.height(330), .large])
        .presentationDragIndicator(.visible)
        .tint(WorkspaceStyle.blue)
    }

    private var quickTitle: some View {
        Button { showOptions(add: false) } label: {
            HStack(spacing: 5) {
                Text(NSLocalizedString("快速连接", comment: "")).font(.headline)
                Image(systemName: "chevron.right").font(.caption.bold())
            }
            .foregroundStyle(.white).frame(minHeight: 48)
            .contentShape(Rectangle())
        }
    }

    private var quickModes: some View {
        HStack(spacing: 4) {
            ForEach([false, true], id: \.self) { watching in
                let selected = session.connectViewOnly == watching
                Button { session.connectViewOnly = watching } label: {
                    Text(NSLocalizedString(watching ? "仅观看" : "远程控制", comment: ""))
                        .font(.footnote.bold()).lineLimit(2).minimumScaleFactor(0.83)
                        .foregroundStyle(selected ? WorkspaceStyle.ink : .white)
                        .padding(.horizontal, 6).frame(maxWidth: .infinity, minHeight: 44)
                        .background(selected ? Color.white : Color.clear, in: RoundedRectangle(cornerRadius: 8))
                }
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(3)
        .background(Color.black.opacity(0.15), in: RoundedRectangle(cornerRadius: 11))
    }

    private func quickConnection() -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) {
                    quickTitle.fixedSize(horizontal: true, vertical: false)
                    Spacer(minLength: 0)
                    quickModes.frame(minWidth: 158, maxWidth: 245)
                }
                VStack(alignment: .leading, spacing: 4) {
                    quickTitle
                    quickModes
                }
            }
            HStack(spacing: 0) {
                TextField(targetHint, text: groupedRemoteID)
                    .keyboardType(.numberPad)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .font(.body.weight(.medium)).monospacedDigit()
                    .focused($remoteIDFocused)
                    .padding(.leading, 14)
                    .submitLabel(.go)
                    .onSubmit { startConnection() }
                if !trimmedRemoteID.isEmpty {
                    Button { session.remoteID = ""; remoteIDFocused = true } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                            .frame(width: 44, height: 48)
                    }.accessibilityLabel(NSLocalizedString("清空输入", comment: ""))
                }
                Button(action: startConnection) {
                    Text(NSLocalizedString("连接", comment: "")).font(.callout.bold())
                        .lineLimit(1).minimumScaleFactor(0.75)
                        .padding(.horizontal, 10)
                        .frame(minWidth: 62, maxWidth: 92, minHeight: 46)
                        .foregroundStyle(.white).background(WorkspaceStyle.blue, in: RoundedRectangle(cornerRadius: 9))
                }.padding(3)
            }
            .background(.white, in: RoundedRectangle(cornerRadius: 12))
            .overlay {
                RoundedRectangle(cornerRadius: 12)
                    .stroke(remoteIDFocused ? Color(red: 0.63, green: 0.81, blue: 1) : .clear, lineWidth: 2)
                    .allowsHitTesting(false)
            }
            if entryHint { Text(targetHint).font(.footnote).foregroundStyle(.white) }
            if session.customServer == nil && session.hasNetworkConsent {
                if SignalServerConfiguration.preset != nil {
                    activationButton.foregroundStyle(.white)
                } else {
                    NavigationLink(value: HomeDestination.connectionSettings) {
                        Label(NSLocalizedString("设置连接服务", comment: ""), systemImage: "gearshape")
                            .font(.subheadline.weight(.semibold)).foregroundStyle(.white).frame(minHeight: 44)
                    }
                }
            } else if session.hasNetworkConsent && !session.signalConnected {
                Text(session.signalStatus).font(.footnote).foregroundStyle(.white)
            }
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 15).padding(.top, 8).padding(.bottom, 16)
        .background(Color(red: 0.1, green: 0.29, blue: 0.73))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    private func startConnection() {
        if trimmedRemoteID.isEmpty {
            entryHint = true
            remoteIDFocused = true
        } else {
            connectOrPromptForPassword(for: trimmedRemoteID, viewOnly: session.connectViewOnly)
        }
    }

    private func placeholder(title: String, description: String, width: CGFloat) -> some View {
        VStack(spacing: 10) {
            Image(systemName: searching ? "magnifyingglass" : "desktopcomputer")
                .font(.title2).foregroundStyle(WorkspaceStyle.blue)
                .frame(width: 48, height: 48)
                .background(WorkspaceStyle.blue.opacity(0.08), in: RoundedRectangle(cornerRadius: 14))
                .accessibilityHidden(true)
            Text(title).font(.headline)
            Text(description).font(.subheadline).foregroundStyle(WorkspaceStyle.secondary).lineSpacing(3)
        }
        .multilineTextAlignment(.center).padding(.horizontal, 20).padding(.vertical, 24)
        .frame(maxWidth: .infinity).background(.white, in: RoundedRectangle(cornerRadius: 15))
    }

    private var recentGroupPicker: some View {
        let all = NSLocalizedString("全部设备", comment: "")
        let ungrouped = NSLocalizedString("未分组", comment: "")
        let selected = groupFilter.map { $0.isEmpty ? ungrouped : $0 } ?? all
        return Menu {
            if section == .history {
                Button(NSLocalizedString("使用帮助", comment: "")) { showingWorkspaceHelp = true }
            }
            Picker(NSLocalizedString("分组", comment: ""), selection: $groupFilter) {
                Text(all).tag(nil as String?)
                Text(ungrouped).tag(Optional(""))
                ForEach(recentGroups, id: \.self) { group in
                    Text(verbatim: group).tag(Optional(group))
                }
            }
            .pickerStyle(.inline)
            if !recentGroups.isEmpty {
                Divider()
                Menu {
                    ForEach(recentGroups, id: \.self) { name in
                        Button { groupToDelete = (name, session.history) } label: { Text(verbatim: name) }
                    }
                } label: {
                    Label(NSLocalizedString("删除分组", comment: ""), systemImage: "trash")
                }
            }
        } label: {
            HStack(spacing: 4) {
                if section == .history && groupFilter == nil {
                    Image(systemName: "line.3.horizontal.decrease.circle").font(.system(size: 20)).frame(width: 44, height: 48)
                        .foregroundStyle(WorkspaceStyle.ink)
                } else {
                    Text(verbatim: selected).lineLimit(1)
                    Image(systemName: "chevron.up.chevron.down").font(.caption2.weight(.semibold))
                }
            }
            .font(.subheadline)
            .foregroundStyle(.tint)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityLabel(NSLocalizedString("分组", comment: ""))
        .accessibilityValue(Text(verbatim: selected))
    }

    private func workspaceTabs(_ labels: [String], value: Binding<Int>) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 15) {
                ForEach(labels.indices, id: \.self) { index in
                    Button {
                        value.wrappedValue = index
                    } label: {
                        Text(labels[index])
                            .font(.system(size: 13, weight: value.wrappedValue == index ? .bold : .medium))
                            .foregroundStyle(value.wrappedValue == index ? WorkspaceStyle.blue : WorkspaceStyle.secondary)
                            .frame(minHeight: 44)
                            .overlay(alignment: .bottom) {
                                if value.wrappedValue == index {
                                    Capsule().fill(WorkspaceStyle.blue).frame(width: 22, height: 3)
                                }
                            }
                    }
                    .accessibilityAddTraits(value.wrappedValue == index ? .isSelected : [])
                }
            }
        }
        .frame(height: 48)
    }

    private func startFileTransfer() {
        changeSection(.devices)
        showOptions(add: false, forTransfer: true)
    }

    // 读取会话已有的传输状态，切换页签不会触发连接或保存文件。
    private var workspaceTransferPage: some View {
        let finished = session.transferProgress >= 1
        let active = session.isConnected && !session.transferFailed && !finished
        let visible = !session.transferStatus.isEmpty && (transferTab == 0 || (transferTab == 1 ? active : finished))
        let heading = transferTab == 1 ? NSLocalizedString("目前没有传输任务", comment: "") :
            transferTab == 2 ? NSLocalizedString("还没有已完成的文件", comment: "") :
            NSLocalizedString("还没有传输记录", comment: "")
        return VStack(spacing: 0) {
            HStack(spacing: 10) {
                workspaceTabs([NSLocalizedString("全部", comment: ""), NSLocalizedString("传输中", comment: ""),
                               NSLocalizedString("已完成", comment: "")], value: $transferTab)
                if visible {
                    Button(action: startFileTransfer) {
                        HStack(spacing: 7) {
                            Image(systemName: "plus")
                            Text(NSLocalizedString("新建传输", comment: "")).lineLimit(1)
                        }
                        .font(.system(size: 13, weight: .semibold)).foregroundStyle(.white)
                        .padding(.horizontal, 13).frame(minHeight: 42)
                        .background(WorkspaceStyle.blue, in: RoundedRectangle(cornerRadius: 9))
                    }
                }
            }
            if visible {
                HStack(spacing: 12) {
                    Image("TransferFolder").resizable().frame(width: 42, height: 42).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 7) {
                        Text(session.transferStatus).font(.system(size: 14, weight: .semibold)).lineLimit(2)
                        if active { ProgressView(value: min(1, max(0, session.transferProgress))) }
                    }
                    Spacer(minLength: 0)
                }
                .padding(15).background(.white, in: RoundedRectangle(cornerRadius: 18)).padding(.top, 16)
            } else {
                Image("TransferFolder").resizable().frame(width: 99, height: 99)
                    .accessibilityHidden(true).padding(.top, 78)
                Text(heading).font(.system(size: 17, weight: .semibold)).padding(.top, 14)
                Text(NSLocalizedString("在本机与远程电脑之间收发文件", comment: ""))
                    .font(.system(size: 13)).foregroundStyle(WorkspaceStyle.secondary)
                    .multilineTextAlignment(.center).padding(.top, 9)
                Button(action: startFileTransfer) {
                    HStack(spacing: 7) {
                        Image(systemName: "arrow.left.arrow.right")
                        Text(NSLocalizedString("选择设备传文件", comment: ""))
                    }
                    .padding(.horizontal, 19).frame(minHeight: 46)
                    .font(.system(size: 15, weight: .semibold)).foregroundStyle(.white)
                    .background(WorkspaceStyle.blue, in: RoundedRectangle(cornerRadius: 12))
                }
                .padding(.top, 22)
            }
        }
        .frame(maxWidth: .infinity)
        .foregroundStyle(WorkspaceStyle.ink)
        .buttonStyle(.plain)
    }

    private func matchingDevices(excluding featured: RecentConnection?, history: Bool) -> [RecentConnection] {
        let search = WorkspaceDeviceSearch(query)
        let source = searching && !history ? orderedRecentConnections : session.recentConnections
        return source.filter { entry in
            if let featured, entry.id == featured.id { return false }
            if history && entry.historyCleared { return false }
            if history && historyTab != 0 {
                switch entry.platform {
                case .macos, .windows, .linux:
                    if historyTab != 1 { return false }
                case .android, .harmonyos:
                    if historyTab != 2 { return false }
                default:
                    if entry.platform.displayName != "iOS" || historyTab != 2 { return false }
                }
            }
            if let groupFilter {
                let matches = groupFilter.isEmpty ? entry.groups.isEmpty : entry.groups.contains(groupFilter)
                if !matches { return false }
            }
            if !history && onlineOnly && !session.isRecentConnectionOnline(entry) { return false }
            return search.matches(id: entry.remoteID, name: entry.hostName, alias: entry.alias,
                                  platform: entry.platform.rawValue, groups: entry.groups)
        }
    }

    private var filteredHistory: Bool {
        !query.isEmpty || groupFilter != nil || historyTab != 0
    }

    private var canClearHistory: Bool {
        section == .history && !searching && !filteredHistory
    }

    private func historyActionLabel(_ title: String, icon: String, color: Color) -> some View {
        ViewThatFits(in: .horizontal) {
            Label(title, systemImage: icon).fixedSize()
            Image(systemName: icon).frame(width: 44)
        }
        .font(.system(size: 13, weight: .medium))
        .foregroundStyle(color)
        .frame(minHeight: 44)
        .accessibilityLabel(Text(title))
    }

    @ViewBuilder private var historyAction: some View {
        if filteredHistory {
            Button {
                query = ""
                historyTab = 0
                groupFilter = nil
            } label: {
                historyActionLabel(NSLocalizedString("清除筛选", comment: ""), icon: "arrow.uturn.backward",
                                   color: WorkspaceStyle.blue)
            }
        } else if canClearHistory {
            Button {
                historyToClear = session.history
            } label: {
                historyActionLabel(NSLocalizedString("清空记录", comment: ""), icon: "trash",
                                   color: WorkspaceStyle.secondary)
            }
            .disabled(session.recentConnections.allSatisfy { $0.historyCleared })
            .alert(NSLocalizedString("清空记录", comment: ""), isPresented: Binding(
                get: { historyToClear != nil }, set: { if !$0 { historyToClear = nil } }
            ), presenting: historyToClear) { scope in
                Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
                Button(NSLocalizedString("清空记录", comment: ""), role: .destructive) {
                    // 弹出确认后仍可能切换账号服务或搜索条件，提交时再校验一次。
                    guard scope == session.history, canClearHistory else { return }
                    session.clearConnectionHistory()
                }
            } message: { _ in
                Text(NSLocalizedString("清空此服务器的连接记录？设备、分组和已保存的设置会保留。", comment: ""))
            }
        }
    }

    private func deviceList(width: CGFloat, history: Bool) -> some View {
        let first: RecentConnection? = history || searching ? nil : session.recentConnections.first
        let records = matchingDevices(excluding: first, history: history)
        return VStack(spacing: 0) {
            if !searching && !history {
                HStack {
                    Text(NSLocalizedString("最近连接", comment: "")).font(.system(size: 17, weight: .bold))
                    Spacer()
                    Button {
                        if first == nil { guideVisible = true } else { beginSearch() }
                    } label: {
                        HStack(spacing: 4) {
                            Text(NSLocalizedString(first == nil ? "体验指南" : "全部设备", comment: ""))
                            Image(systemName: "chevron.right")
                        }
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(WorkspaceStyle.secondary)
                    }
                }.frame(minHeight: 59)
                if let first {
                    recentCard(first, featured: true, width: width, history: false)
                } else {
                    placeholder(title: NSLocalizedString("还没有连接记录", comment: ""),
                        description: NSLocalizedString("在电脑上打开千里目，然后在这里输入电脑的 9 位设备码和访问密码。", comment: ""), width: width)
                }
            }
            if searching || history || session.recentConnections.count > 1 {
                if history {
                    HStack(spacing: 8) {
                        workspaceTabs([NSLocalizedString("全部", comment: ""), NSLocalizedString("电脑端", comment: ""),
                                       NSLocalizedString("手机端", comment: "")], value: $historyTab)
                        historyAction
                    }.padding(.bottom, 11)
                } else {
                    HStack {
                        if searching { recentGroupPicker }
                        else {
                            Text(NSLocalizedString("其他设备", comment: "") + "  \(records.count)")
                                .font(.system(size: 17, weight: .bold))
                        }
                        Spacer(minLength: 4)
                        Button { onlineOnly.toggle() } label: {
                            Label(NSLocalizedString("只看在线", comment: ""),
                                  systemImage: onlineOnly ? "checkmark.square.fill" : "square")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(onlineOnly ? WorkspaceStyle.blue : WorkspaceStyle.secondary)
                                .frame(minHeight: 44)
                        }
                        .accessibilityAddTraits(onlineOnly ? .isSelected : [])
                    }.frame(minHeight: 53)
                }
                if records.isEmpty {
                    if history && session.recentConnections.allSatisfy({ $0.historyCleared }) {
                        placeholder(title: NSLocalizedString("还没有连接记录", comment: ""),
                                    description: NSLocalizedString("成功连接后，这里会显示最近的远程设备。", comment: ""), width: width)
                    } else {
                        VStack(spacing: 5) {
                            Text(emptyMessage(history: history))
                                .font(.subheadline).foregroundStyle(WorkspaceStyle.secondary)
                            if !history && (!query.isEmpty || groupFilter != nil || onlineOnly) {
                                Button {
                                    query = ""
                                    groupFilter = nil
                                    onlineOnly = false
                                } label: {
                                    Text(NSLocalizedString("清除筛选", comment: ""))
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(WorkspaceStyle.blue).frame(minHeight: 44)
                                }
                            }
                        }
                        .padding(.vertical, 16)
                        .frame(maxWidth: .infinity, minHeight: 84)
                        .background(.white, in: RoundedRectangle(cornerRadius: 18))
                    }
                } else {
                    LazyVStack(spacing: 0) {
                        ForEach(records) { entry in
                            if records.first?.id != entry.id { Divider().padding(.leading, 16) }
                            recentCard(entry, featured: false, width: width, history: history)
                        }
                    }
                    .background(.white).clipShape(RoundedRectangle(cornerRadius: 18))
                }
            }
        }
    }

    private func emptyMessage(history: Bool) -> String {
        if (searching && !query.isEmpty) || (history && historyTab != 0) {
            return NSLocalizedString("没有匹配的设备", comment: "")
        }
        if !history && onlineOnly { return NSLocalizedString("没有在线设备", comment: "") }
        if groupFilter != nil { return NSLocalizedString("该分组暂无近期连接", comment: "") }
        return NSLocalizedString("还没有设备", comment: "")
    }

    private func recentCard(_ entry: RecentConnection, featured: Bool, width: CGFloat, history: Bool) -> some View {
        RecentConnectionCard(
            connection: entry, thumbnail: session.thumbnailImage(for: entry),
            online: session.isRecentConnectionOnline(entry), featured: featured,
            height: MobileLayout.coverHeight(width), history: history,
            connect: { connectOrPromptForPassword(for: entry.remoteID, viewOnly: session.connectViewOnly) },
            watch: { connectOrPromptForPassword(for: entry.remoteID, viewOnly: true) },
            rename: { session.editRecentConnection(entry.id, alias: $0) },
            editGroups: { groupDevice = entry }, delete: { session.removeRecentConnection(entry) }
        )
    }

    private var connectionProgressOverlay: some View {
        ZStack {
            Color.clear
                .ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture { }

            VStack(spacing: 0) {
                VStack(spacing: 14) {
                    ProgressView()
                        .controlSize(.large)
                        .tint(WorkspaceStyle.blue)

                    VStack(spacing: 6) {
                        Text(NSLocalizedString("正在连接", comment: ""))
                            .font(.title3.weight(.semibold))
                            .foregroundStyle(.primary)
                        Text(session.connectionStatus)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .frame(minHeight: 36)
                    }
                }
                .padding(.horizontal, 26)
                .padding(.top, 24)
                .padding(.bottom, 20)

                Divider()

                Button(role: .cancel, action: session.disconnect) {
                    Text(NSLocalizedString("取消连接", comment: ""))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Color.red)
                        .frame(maxWidth: .infinity)
                        .frame(height: 46)
                }
                .buttonStyle(.plain)
            }
            .frame(width: 292)
            .background(Color.white,
                        in: RoundedRectangle(cornerRadius: 24,
                                             style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .stroke(Color(.separator).opacity(0.24), lineWidth: 0.8)
            }
            .shadow(color: .black.opacity(0.22), radius: 28, y: 10)
        }
        .transition(.opacity.combined(with: .scale(scale: 0.96)))
    }

    private func connectOrPromptForPassword(for identifier: String, viewOnly: Bool, forcePrompt: Bool = false) {
        guard !passwordPromptVisible, session.canStartConnection else { return }
        let trimmed = DeviceCode.compact(identifier)
        guard !trimmed.isEmpty else {
            remoteIDFocused = true
            return
        }
        remoteIDFocused = false
        guard DeviceCode.valid(trimmed) else {
            _ = session.connectionTarget(trimmed)
            return
        }
        guard session.hasNetworkConsent else {
            session.showPrivacyNotice()
            return
        }
        if session.customServer == nil && SignalServerConfiguration.preset != nil {
            codeAfterActivation = trimmed
            activationViewOnly = viewOnly
            showCodeActivation = true
            return
        }
        guard let target = session.connectionTarget(trimmed) else { return }
        session.remoteID = target
        if !forcePrompt, let saved = session.savedCredential(for: target) {
            session.connect(password: saved, rememberPassword: true, viewOnly: viewOnly, saved: true)
            return
        }
        promptViewOnly = viewOnly
        promptRemoteID = target
        promptPassword = ""
        promptRememberPassword = session.remembersPassword(for: target)
        passwordPromptVisible = true
    }
}

private struct RecentConnectionCard: View {
    let connection: RecentConnection
    let thumbnail: UIImage?
    let online: Bool
    let featured: Bool
    let height: CGFloat
    let history: Bool
    let connect: () -> Void
    let watch: () -> Void
    let rename: (String) -> Void
    let editGroups: () -> Void
    let delete: () -> Void
    @State private var renaming = false
    @State private var nameDraft = ""

    // 只有授权保存过的缩略图才能作为桌面画面展示。
    @ViewBuilder
    private func cover(_ size: CGFloat) -> some View {
        if let thumbnail {
            Image(uiImage: thumbnail).resizable().scaledToFill()
        } else {
            Color(red: 243 / 255, green: 247 / 255, blue: 254 / 255)
                .overlay {
                    Image(systemName: "display")
                        .font(.system(size: size, weight: .medium))
                        .foregroundStyle(WorkspaceStyle.secondary)
                }
                .accessibilityHidden(true)
        }
    }

    private var status: String {
        return online ? NSLocalizedString("在线", comment: "") : NSLocalizedString("离线", comment: "")
    }

    private var symbol: String {
        switch connection.platform {
        case .macos, .ios: return "apple.logo"
        case .windows: return "square.grid.2x2.fill"
        case .linux: return "terminal.fill"
        case .android, .harmonyos: return "iphone"
        case .unknown: return "display"
        }
    }

    private var presence: some View {
        HStack(spacing: 6) {
            Circle().fill(online ? Color.mint : Color.gray.opacity(0.7)).frame(width: 6, height: 6)
            Text(status).font(.system(size: 12, weight: .semibold))
        }
    }

    var body: some View {
        Button(action: connect) {
            VStack(alignment: .leading, spacing: 0) {
                if featured {
                    Color.clear.frame(height: height)
                        .overlay { cover(38) }.clipped()
                        .overlay(alignment: .topLeading) {
                            presence.foregroundStyle(.white)
                                .padding(.vertical, 6).padding(.horizontal, 10)
                                .background(Color(red: 8 / 255, green: 34 / 255, blue: 66 / 255).opacity(0.6), in: Capsule())
                                .padding(.leading, 13).padding(.top, 11)
                        }
                }
                if history {
                    historyDetails
                } else {
                    deviceDetails
                }
            }
            .foregroundStyle(WorkspaceStyle.ink)
            .background(.white)
            .clipShape(RoundedRectangle(cornerRadius: featured ? 18 : 0))
        }
        .buttonStyle(.plain)
        .contextMenu { actions }
        .overlay(alignment: .bottomTrailing) {
            if !history { moreActions }
        }
        .alert(NSLocalizedString("修改名称", comment: ""), isPresented: $renaming) {
            TextField(connection.hostName, text: $nameDraft)
            Button(NSLocalizedString("取消", comment: ""), role: .cancel) {}
            Button(NSLocalizedString("保存", comment: "")) { rename(nameDraft) }
        } message: {
            Text(DeviceCode.formatted(connection.remoteID))
        }
    }

    private var historyDetails: some View {
        HStack(spacing: 12) {
            cover(18).frame(width: 42, height: 32)
                .clipShape(RoundedRectangle(cornerRadius: 5))
            VStack(alignment: .leading, spacing: 4) {
                Text(connection.displayName).font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(WorkspaceStyle.ink)
                if Calendar.current.isDateInToday(connection.lastConnectedAt) {
                    Text(NSLocalizedString("今天", comment: "") + " " + connection.lastConnectedAt.formatted(date: .omitted, time: .shortened))
                } else {
                    Text(connection.lastConnectedAt, format: .dateTime.month().day().hour().minute())
                }
                if let duration = connection.connectedSeconds {
                    HStack(spacing: 5) {
                        Image(systemName: "clock")
                        Text(verbatim: String(format: "%02d:%02d:%02d", duration / 3600, duration / 60 % 60, duration % 60))
                            .monospacedDigit()
                    }
                } else {
                    Text(verbatim: connection.remoteID)
                }
            }
            .font(.system(size: 12)).foregroundStyle(WorkspaceStyle.secondary).lineLimit(1)
            Spacer(minLength: 0)
            Text(NSLocalizedString("重新连接", comment: ""))
                .font(.system(size: 12, weight: .semibold)).foregroundStyle(WorkspaceStyle.blue)
                .padding(.horizontal, 12).frame(minWidth: 76, minHeight: 36)
                .background(WorkspaceStyle.blue.opacity(0.07), in: RoundedRectangle(cornerRadius: 9))
        }
        .padding(.horizontal, 15).frame(minHeight: 90).contentShape(Rectangle())
    }

    private var deviceDetails: some View {
        HStack(spacing: featured ? 11 : 14) {
            if featured {
                Image(systemName: symbol).font(.system(size: 20)).frame(width: 22, height: 22)
            } else {
                cover(19).frame(width: 46, height: 33)
                    .clipShape(RoundedRectangle(cornerRadius: 5))
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(connection.displayName).font(.system(size: 15, weight: .semibold)).lineLimit(1)
                if !featured {
                    HStack(spacing: 9) {
                        presence
                        Text(connection.platform.displayName)
                    }.font(.caption).lineLimit(1).foregroundStyle(WorkspaceStyle.secondary)
                }
            }
            Spacer(minLength: 0)
            if connection.remembersPassword {
                Image(systemName: "key.fill").font(.caption)
                    .accessibilityLabel(NSLocalizedString("已保存密码", comment: ""))
            }
        }
        .padding(.leading, featured ? 17 : 15).padding(.trailing, 56)
        .frame(minHeight: featured ? 59 : 70)
        .contentShape(Rectangle())
    }

    private var moreActions: some View {
        Menu { actions } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(WorkspaceStyle.secondary)
                .frame(width: 48, height: featured ? 59 : 70)
                .contentShape(Rectangle())
        }
        .padding(.trailing, 7)
        .accessibilityLabel(NSLocalizedString("更多操作", comment: ""))
    }

    @ViewBuilder private var actions: some View {
        Button(action: watch) { Label(NSLocalizedString("仅观看", comment: ""), systemImage: "play.fill") }
        Button {
            nameDraft = connection.displayName
            renaming = true
        } label: { Label(NSLocalizedString("修改名称", comment: ""), systemImage: "pencil") }
        Button(action: editGroups) { Label(NSLocalizedString("修改分组", comment: ""), systemImage: "folder") }
        Button(role: .destructive, action: delete) {
            Label(NSLocalizedString("删除记录", comment: ""), systemImage: "trash")
        }
    }
}

private struct RecentGroupEditor: View {
    let device: RecentConnection
    let groups: [String]
    let save: ([String]) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<String>
    @State private var newGroup = ""

    init(device: RecentConnection, groups: [String], save: @escaping ([String]) -> Void) {
        self.device = device
        self.groups = groups
        self.save = save
        _selected = State(initialValue: Set(device.groups))
    }

    private var trimmedGroup: String { newGroup.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach([""] + groups, id: \.self) { group in
                        let checked = group.isEmpty ? selected.isEmpty && trimmedGroup.isEmpty : selected.contains(group)
                        Button {
                            if group.isEmpty { selected.removeAll(); newGroup = "" }
                            else if selected.contains(group) { selected.remove(group) }
                            else { selected.insert(group) }
                        } label: {
                            HStack {
                                Text(group.isEmpty ? NSLocalizedString("未分组", comment: "") : group)
                                    .foregroundStyle(.primary)
                                Spacer()
                                if checked { Image(systemName: "checkmark") }
                            }
                        }
                        .accessibilityAddTraits(checked ? .isSelected : [])
                    }
                    TextField(NSLocalizedString("新建分组（可选）", comment: ""), text: $newGroup)
                } header: {
                    Text("\(device.displayName) · ID \(device.id)").textCase(nil)
                }
            }
            .navigationTitle(NSLocalizedString("修改分组", comment: ""))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(NSLocalizedString("取消", comment: "")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(NSLocalizedString("保存", comment: "")) {
                        if !trimmedGroup.isEmpty { selected.insert(trimmedGroup) }
                        save(Array(selected))
                        dismiss()
                    }
                }
            }
        }
    }
}

private struct PasswordPromptView: View {
    let remoteID: String
    @Binding var password: String
    @Binding var rememberPassword: Bool
    let connect: () -> Void

    @Environment(\.dismiss) private var dismiss
    @FocusState private var passwordFocused: Bool
    @State private var passwordVisible = false

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(NSLocalizedString("连接远程桌面", comment: ""))
                        .font(.title2.bold())
                    Text(NSLocalizedString("设备码", comment: "") + "  " + DeviceCode.formatted(remoteID))
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.title2)
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                }
                .accessibilityLabel(NSLocalizedString("关闭", comment: ""))
            }

            HStack(spacing: 10) {
                Group {
                    if passwordVisible {
                        TextField(NSLocalizedString("访问密码", comment: ""), text: $password)
                    } else {
                        SecureField(NSLocalizedString("访问密码", comment: ""), text: $password)
                    }
                }
                .keyboardType(.asciiCapable)
                .textContentType(.password)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .focused($passwordFocused)

                Button {
                    passwordVisible.toggle()
                } label: {
                    Image(systemName: passwordVisible ? "eye.slash" : "eye")
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                }
                .accessibilityLabel(passwordVisible ? NSLocalizedString("隐藏密码", comment: "") : NSLocalizedString("显示密码", comment: ""))
            }
            .padding(.horizontal, 13)
            .frame(height: 50)
            .background(Color(.secondarySystemGroupedBackground),
                        in: RoundedRectangle(cornerRadius: 10,
                                             style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .stroke(Color(.separator).opacity(0.5), lineWidth: 1)
            }

            Toggle(isOn: $rememberPassword) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(NSLocalizedString("保存密码", comment: ""))
                        .font(.subheadline.weight(.semibold))
                    Text(NSLocalizedString("密码将安全保存在本机 Keychain 中", comment: ""))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            Button(action: connect) {
                Text(NSLocalizedString("连接", comment: ""))
                    .font(.headline)
                    .frame(maxWidth: .infinity)
                    .frame(height: 48)
            }
            .disabled(password.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.utf8.count > 128 || password.contains("@") || password.utf8.contains(0))
            .buttonStyle(.borderedProminent)
            .buttonBorderShape(.roundedRectangle(radius: 10))
        }
        .padding(22)
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) {
                passwordFocused = true
            }
        }
    }
}

private struct DevicePairingView: View {
    let deviceID: String
    @State private var info: [String: String]?
    @State private var copied = false

    var body: some View {
        Form {
            Section {
                Text(NSLocalizedString("将配对信息添加到被控端的可信设备列表，并核对指纹。", comment: ""))
                if let info, let fingerprint = info["fingerprint"], let pairing = info["pairing"] {
                    Text(fingerprint.enumerated().map { index, character in
                        (index > 0 && index % 4 == 0 ? " " : "") + String(character)
                    }.joined()).font(.footnote.monospaced()).textSelection(.enabled)
                    Button(NSLocalizedString("复制配对信息", comment: "")) {
                        UIPasteboard.general.setItems([["public.utf8-plain-text": pairing]], options: [.localOnly: true])
                        copied = true
                    }
                    if copied { Text(NSLocalizedString("配对信息已复制。", comment: "")).foregroundStyle(.secondary) }
                } else {
                    Text(NSLocalizedString("安全存储不可用，请解锁设备后重试", comment: "")).foregroundStyle(.orange)
                    Button(NSLocalizedString("重试", comment: "")) { load() }
                }
            }
        }
        .navigationTitle(NSLocalizedString("本机配对信息", comment: ""))
        .navigationBarTitleDisplayMode(.inline)
        .task { load() }
    }
    private func load() { info = CrossDeskRTCBridge.deviceTrustInfo(forDeviceID: deviceID); copied = false }
}

struct VideoSettingSegments: UIViewRepresentable {
    let labels: [String]
    let selectedIndex: Int?
    let select: (Int) -> Void

    func makeUIView(context: Context) -> Control { Control() }

    func updateUIView(_ control: Control, context: Context) {
        control.select = select
        control.setLabels(labels)
        let index = selectedIndex ?? UISegmentedControl.noSegment
        if control.selectedSegmentIndex != index { control.selectedSegmentIndex = index }
        control.isEnabled = context.environment.isEnabled
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: Control, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite else { return nil }
        return CGSize(width: width, height: uiView.intrinsicContentSize.height)
    }

    final class Control: UISegmentedControl {
        private var labels: [String] = []
        private var minimumWidthForEqualSegments: CGFloat = 0
        var select: ((Int) -> Void)?

        func setLabels(_ titles: [String]) {
            guard labels != titles else { return }
            labels = titles
            removeAllSegments()
            for (index, title) in titles.enumerated() {
                let action = UIAction(title: title) { [weak self] _ in self?.select?(index) }
                insertSegment(action: action, at: index, animated: false)
            }
            apportionsSegmentWidthsByContent = false
            minimumWidthForEqualSegments = intrinsicContentSize.width
            setNeedsLayout()
        }

        override func layoutSubviews() {
            // Keep equal segments unless a localized title needs more room.
            let fitTitles = bounds.width < minimumWidthForEqualSegments
            if apportionsSegmentWidthsByContent != fitTitles { apportionsSegmentWidthsByContent = fitTitles }
            super.layoutSubviews()
        }
    }
}

private struct ServerSettingsView: View {
    @EnvironmentObject private var appUpdates: AppUpdateChecker
    @ObservedObject var session: RemoteSessionModel
    @ObservedObject private var pictureInPicture: RemotePictureInPicture
    @State private var profileDeviceID = ""
    @State private var showingApplication = false
    @State private var serverConfigurationExpanded = false
    @State private var codeEnabled: Bool
    @State private var usesCustomServer: Bool
    @State private var customServerHost: String
    @State private var proxyRemoteSession: Bool
    @State private var proxyAddress: String
    @State private var customServerPort: String
    @State private var serverConfigurationError: String?
    @FocusState private var focusedServerField: ServerField?

    @State private var toggleHelp: String?
    private let qualityTitles = [NSLocalizedString("低", comment: ""), NSLocalizedString("中", comment: ""),
                                 NSLocalizedString("高", comment: "")]

    private func settingsToggle(_ title: String, isOn: Binding<Bool>, help: String) -> some View {
        HStack {
            Text(title)
            Spacer()
            Toggle(title, isOn: isOn).labelsHidden().allowsHitTesting(false)
        }
        .contentShape(Rectangle())
        .gesture(LongPressGesture().exclusively(before: TapGesture()).onEnded { gesture in
            switch gesture {
            case .first: toggleHelp = help
            case .second: isOn.wrappedValue.toggle()
            }
        })
        .accessibilityRepresentation { Toggle(title, isOn: isOn).accessibilityHint(Text(help)) }
    }

    private enum ServerField: Hashable {
        case host, port, proxy
    }

    init(session: RemoteSessionModel, showConnection: Bool = false) {
        self.session = session
        self.pictureInPicture = session.pictureInPicture
        _showingApplication = State(initialValue: showConnection)
        _serverConfigurationExpanded = State(initialValue: showConnection)
        _proxyRemoteSession = State(initialValue: session.proxyRemoteSession)
        _proxyAddress = State(initialValue: session.signalingProxy)
        let server = session.customServer
        let needsCustom = SignalServerConfiguration.preset == nil || (server != nil && server != SignalServerConfiguration.preset)
        _codeEnabled = State(initialValue: server != nil)
        _usesCustomServer = State(initialValue: needsCustom)
        _customServerHost = State(initialValue: needsCustom ? (server?.host ?? "") : "")
        _customServerPort = State(initialValue: needsCustom ? (server.map { String($0.signalPort) } ?? "9099") : "9099")
    }

    private var profileKey: String? { session.profileKey(for: profileDeviceID) }
    private var profile: Binding<MobileSessionPreferences> {
        Binding(get: { session.devicePreferences(for: profileKey) ?? .global },
                set: { session.savePreferences($0, for: profileKey) })
    }

    @ViewBuilder private var sessionSettings: some View {
        Section(NSLocalizedString("鼠标控制", comment: "")) {
            Toggle(NSLocalizedString("游戏模式", comment: ""), isOn: profile.gameMode)
            Toggle(NSLocalizedString("原生触控", comment: ""), isOn: profile.nativeTouch)
            VStack(alignment: .leading) {
                Text(NSLocalizedString("控制模式", comment: "")).font(.subheadline)
                Picker(NSLocalizedString("控制模式", comment: ""), selection: profile.mouseControlMode) {
                    ForEach(MouseControlMode.allCases) { mode in
                        Text(mode.title).tag(mode)
                    }
                }
                .pickerStyle(.segmented)
                Text(NSLocalizedString("单指轻点左击，滑动移动光标，长按后拖动。双指轻点右击，滑动滚动，捏合缩放。放大后三指平移画面。", comment: "")).font(.footnote).foregroundStyle(.secondary)
            }
            VStack(alignment: .leading) {
                Text(NSLocalizedString("虚拟鼠标", comment: "")).font(.subheadline)
                Picker(NSLocalizedString("虚拟鼠标", comment: ""), selection: profile.virtualMouseVisible) {
                    Text(NSLocalizedString("显示", comment: "")).tag(true)
                    Text(NSLocalizedString("隐藏", comment: "")).tag(false)
                }
                .pickerStyle(.segmented)
            }
            Toggle(NSLocalizedString("固定虚拟鼠标指针", comment: ""), isOn: profile.fixedMousePointer)
        }
        let panTitle = NSLocalizedString("光标贴边时画面行为", comment: "")
        let panHelp = NSLocalizedString("双指滚动远程页面。放大后可用三指拖动画面。", comment: "")
        Section {
            Picker(panTitle, selection: profile.fixedPicture) {
                Text(NSLocalizedString("自动平移", comment: "")).tag(false)
                Text(NSLocalizedString("保持原位", comment: "")).tag(true)
            }
            .pickerStyle(.segmented)
            .accessibilityHint(Text(panHelp))
        } header: {
            Text(panTitle).onLongPressGesture { toggleHelp = panHelp }
        }
        Section(NSLocalizedString("画面偏好", comment: "")) {
            VStack(alignment: .leading) {
                Text(NSLocalizedString("偏好模式", comment: "")).font(.subheadline)
                Picker(NSLocalizedString("偏好模式", comment: ""), selection: profile.videoAdaptationPolicy) {
                    ForEach(VideoAdaptationPolicy.allCases) { policy in
                        Text(policy.title).tag(policy)
                    }
                }
                .pickerStyle(.segmented)
            }
            VStack(alignment: .leading) {
                Text(NSLocalizedString("画面质量", comment: "")).font(.subheadline)
                let recommended = session.recommendedVideoQuality
                let labels = qualityTitles.enumerated().map { index, title in
                    index == recommended ? String(format: NSLocalizedString("%1$@（推荐）", comment: ""), title) : title
                }
                VideoSettingSegments(labels: labels,
                    selectedIndex: RemoteVideoSettings.quality(saved: profile.wrappedValue.savedVideoQuality, recommended: recommended)
                ) { profile.wrappedValue.savedVideoQuality = $0 }
            }
            VStack(alignment: .leading) {
                Text(NSLocalizedString("画面采集帧率", comment: "")).font(.subheadline)
                Picker(NSLocalizedString("画面采集帧率", comment: ""), selection: profile.savedVideoRate) {
                    ForEach(RemoteVideoSettings.frameRates, id: \.self) { rate in
                        Text("\(rate) fps").tag(rate)
                    }
                }
                .pickerStyle(.segmented)
            }
        }
        Section(NSLocalizedString("屏幕方向", comment: "")) {
            settingsToggle(NSLocalizedString("自动旋转屏幕", comment: ""), isOn: profile.autoRotate,
                           help: NSLocalizedString("手机全屏会话中，开启后跟随手机方向，关闭后保持横屏。", comment: ""))
        }
    }

    @ViewBuilder private var applicationSettings: some View {
        Section(NSLocalizedString("画面设置", comment: "")) {
            Toggle(NSLocalizedString("切换应用时进入画中画", comment: ""), isOn: $pictureInPicture.automaticStartEnabled)
        }
        Section {
            Toggle(NSLocalizedString("强制中继连接", comment: ""), isOn: $session.forceRelay)
                .disabled(session.isConnecting || session.isConnected)
            DisclosureGroup(isExpanded: $serverConfigurationExpanded) {
                Toggle(NSLocalizedString("启用设备码", comment: ""), isOn: $codeEnabled)
                if codeEnabled && SignalServerConfiguration.preset != nil {
                    Toggle(NSLocalizedString("使用自定义服务器", comment: ""), isOn: $usesCustomServer)
                }
                if codeEnabled && usesCustomServer {
                    LabeledContent(NSLocalizedString("地址", comment: "")) {
                        TextField(NSLocalizedString("填写服务器地址", comment: ""), text: $customServerHost)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                            .multilineTextAlignment(.trailing)
                            .focused($focusedServerField, equals: .host)
                            .submitLabel(.next)
                            .onSubmit { focusedServerField = .port }
                            .accessibilityLabel(NSLocalizedString("服务器地址", comment: ""))
                    }
                    LabeledContent(NSLocalizedString("端口", comment: "")) {
                        TextField(NSLocalizedString("填写端口", comment: ""), text: $customServerPort)
                            .keyboardType(.numberPad)
                            .multilineTextAlignment(.trailing)
                            .focused($focusedServerField, equals: .port)
                            .accessibilityLabel(NSLocalizedString("服务器端口", comment: ""))
                    }
                }
                VStack(alignment: .leading, spacing: 6) {
                    Toggle(NSLocalizedString("远控数据也使用代理", comment: ""), isOn: $proxyRemoteSession)
                    Text(NSLocalizedString("网络代理", comment: ""))
                    TextField(NSLocalizedString("proxy:8080（留空直连）", comment: ""), text: $proxyAddress)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .focused($focusedServerField, equals: .proxy)
                        .submitLabel(.done)
                        .onSubmit { focusedServerField = nil }
                        .accessibilityLabel(NSLocalizedString("HTTP 代理", comment: ""))
                }
            } label: {
                HStack {
                    Text(NSLocalizedString("设置连接服务", comment: ""))
                    Spacer()
                    Text(!codeEnabled ? NSLocalizedString("未启用设备码", comment: "") :
                            usesCustomServer ? NSLocalizedString("自定义", comment: "") : NSLocalizedString("千里目", comment: ""))
                        .foregroundStyle(.secondary)
                }
            }
        } header: {
            Text(NSLocalizedString("设置连接服务", comment: ""))
        } footer: {
            if let serverConfigurationError {
                Text(serverConfigurationError)
                    .foregroundStyle(.red)
            }
            if let warning = session.identityStorageWarning {
                Text(warning)
                    .foregroundStyle(.orange)
            }
            VStack(spacing: 4) {
                Text(identitySummary)
                    .monospacedDigit()
                    .textSelection(.enabled)
                Text(NSLocalizedString("本设备仅作为控制端使用，无访问密码", comment: ""))
            }
            .font(.caption2)
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.top, 16)
        }
        PrivacySettingsSection(session: session)
        Section {
            NavigationLink(NSLocalizedString("本机配对信息", comment: "")) {
                DevicePairingView(deviceID: session.localIdentity)
            }
        }
        Section {
            NavigationLink {
                ThirdPartyLicensesView(session: session)
            } label: {
                HStack {
                    Text(NSLocalizedString("关于", comment: ""))
                    Spacer()
                    if appUpdates.updateAvailable {
                        Text(NSLocalizedString("新版本", comment: "")).foregroundStyle(.secondary)
                        UpdateDot()
                    }
                }
            }
            .accessibilityLabel(appUpdates.updateAvailable ? NSLocalizedString("关于，有新版本", comment: "") : NSLocalizedString("关于", comment: ""))
        }
    }

    var body: some View {
        Form {
            Picker(NSLocalizedString("设置", comment: ""), selection: $showingApplication) {
                Text(NSLocalizedString("会话设置", comment: "")).tag(false)
                Text(NSLocalizedString("应用设置", comment: "")).tag(true)
            }
            .pickerStyle(.segmented)
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
            if showingApplication {
                applicationSettings
            } else {
                if !session.recentConnections.isEmpty {
                    Section {
                        Picker(NSLocalizedString("会话设置", comment: ""), selection: $profileDeviceID) {
                            Text(NSLocalizedString("全局默认设置", comment: "")).tag("")
                            ForEach(session.recentConnections) { device in
                                Text(device.displayName == device.id ? device.id : "\(device.displayName) · \(device.id)")
                                    .tag(device.id)
                            }
                        }
                        if let key = profileKey {
                            Toggle(NSLocalizedString("使用设备专属设置", comment: ""), isOn: Binding(
                                get: { session.devicePreferences(for: key) != nil },
                                set: { enabled in
                                    if enabled { session.savePreferences(.global, for: key) }
                                    else { session.removeDevicePreferences(for: key) }
                                }))
                        }
                    }
                }
                if profileKey == nil || session.devicePreferences(for: profileKey) != nil { sessionSettings }
            }
        }
        .onValueChange(of: showingApplication) { application in
            if !application {
                focusedServerField = nil
                serverConfigurationExpanded = false
            }
        }
        .alert(NSLocalizedString("设置", comment: ""), isPresented: Binding(
            get: { toggleHelp != nil }, set: { if !$0 { toggleHelp = nil } })) {
            Button(NSLocalizedString("知道了", comment: "")) { toggleHelp = nil }
        } message: { Text(toggleHelp ?? "") }
        .readableContentWidth()
        .background(Color(.systemGroupedBackground).ignoresSafeArea())
        .navigationTitle(NSLocalizedString("设置", comment: ""))
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .background {
            KeyboardDismissTapView {
                focusedServerField = nil
            }
            .allowsHitTesting(false)
        }
        .onValueChange(of: serverConfigurationExpanded) { expanded in
            if !expanded {
                focusedServerField = nil
                validateAndApplyServerConfiguration()
            }
        }
        .onValueChange(of: codeEnabled) { enabled in
            if !enabled || !usesCustomServer { validateAndApplyServerConfiguration() }
        }
        .onValueChange(of: usesCustomServer) { custom in
            if !custom { validateAndApplyServerConfiguration() }
        }
        .onValueChange(of: focusedServerField) { field in
            if field == nil { validateAndApplyServerConfiguration() }
        }
        .onDisappear {
            // Native back navigation can remove the view before focus updates.
            focusedServerField = nil
            validateAndApplyServerConfiguration()
        }
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button(NSLocalizedString("完成", comment: "")) {
                    focusedServerField = nil
                }
            }
        }
    }

    private var identitySummary: String {
        if !session.hasNetworkConsent { return NSLocalizedString("完成隐私授权后登记本机身份", comment: "") }
        if session.customServer == nil { return NSLocalizedString("未启用设备码", comment: "") }
        if session.localIdentity.isEmpty {
            return session.signalHasError ? session.signalStatus : NSLocalizedString("正在获取设备码…", comment: "")
        }
        return NSLocalizedString("本机设备码", comment: "") + "  " + DeviceCode.formatted(session.localIdentity)
    }

    private func validateAndApplyServerConfiguration() {
        guard let proxy = CrossDeskRTCBridge.normalizedProxy(proxyAddress, full: proxyRemoteSession) else {
            serverConfigurationError = NSLocalizedString("请检查代理地址和账号设置。", comment: "")
            return
        }
        guard codeEnabled else {
            serverConfigurationError = nil
            session.setNetworkSettings(server: nil, proxy: proxy, full: proxyRemoteSession)
            return
        }
        if !usesCustomServer, let preset = SignalServerConfiguration.preset {
            serverConfigurationError = nil
            session.setNetworkSettings(server: preset, proxy: proxy, full: proxyRemoteSession)
            return
        }
        let host = customServerHost.trimmingCharacters(in: .whitespacesAndNewlines)
        let port = customServerPort.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty, host.utf8.count <= 253, !host.contains(where: { $0.isWhitespace || "/@?#".contains($0) }),
              !host.utf8.contains(0) else {
            serverConfigurationError = NSLocalizedString("请输入有效的服务器地址和端口", comment: "")
            return
        }
        guard let portNumber = Int(port), (1...65535).contains(portNumber) else {
            serverConfigurationError = NSLocalizedString("请输入有效的服务器地址和端口", comment: "")
            return
        }
        serverConfigurationError = nil
        customServerHost = host
        customServerPort = String(portNumber)
        session.setNetworkSettings(server: SignalServerConfiguration(host: host, signalPort: portNumber), proxy: proxy, full: proxyRemoteSession)
    }
}
