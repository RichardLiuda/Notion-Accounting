import LedgerKit
import Security
import SwiftUI
import UniformTypeIdentifiers
import UserNotifications

struct Destination: Identifiable, Hashable {
    let id = UUID()
    let route: String
    let title: String
}

struct LedgerArchive: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let data: Data
    init(_ text: String) { data = Data(text.utf8) }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else {
            throw CocoaError(.fileReadCorruptFile)
        }
        self.data = data
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

final class Coordinator: NSObject, ObservableObject, MobileHost, UNUserNotificationCenterDelegate {
    @Published var selection = 0
    @Published var paths = [[Destination]](repeating: [], count: 4)
    @Published var sheet: Destination?
    @Published var appearance: ColorScheme?
    @Published var exportDocument: LedgerArchive?
    @Published var exporting = false
    @Published var importing = false
    private var scheduleID = UUID()
    private let notices = UNUserNotificationCenter.current()
    #if DEBUG
        private let testingDB = ProcessInfo.processInfo.environment["UI_TEST_ACCOUNTING_DB"].flatMap {
            UUID(uuidString: $0)
        }
        private var testing: Bool { testingDB != nil }
    #else
        private let testing = false
    #endif

    lazy var client: AppleClient = {
        let directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        #if DEBUG
            if let id = testingDB {
                let url = FileManager.default.temporaryDirectory.appendingPathComponent(
                    "test-" + id.uuidString + ".db")
                let isolated = AppleClient(host: self, path: url.path)
                if let contents = ProcessInfo.processInfo.environment["UI_TEST_ARCHIVE"] {
                    DispatchQueue.main.async { isolated.backup(contents: contents) }
                }
                return isolated
            }
        #endif
        return AppleClient(host: self, path: directory.appendingPathComponent("ledger-v2.db").path)
    }()

    fileprivate lazy var quickModel = QuickModel(client: client)

    override init() {
        super.init()
        notices.delegate = self
    }

    func open(route: String, title: String, modal: Bool) {
        guard sheet == nil else { return }
        let destination = Destination(route: route, title: title)
        if modal {
            sheet = destination
        } else if paths[selection].last?.route != route {
            paths[selection].append(destination)
        }
    }

    func close() {
        if sheet != nil { sheet = nil } else if !paths[selection].isEmpty { paths[selection].removeLast() }
    }

    func select(tab: Int32) {
        guard paths.indices.contains(Int(tab)) else { return }
        selection = Int(tab)
        paths[selection] = []
    }

    func theme(value: String) {
        appearance = value == "DARK" ? .dark : (value == "LIGHT" ? .light : nil)
    }

    private func query(_ slot: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: "com.richardliu.notionaccounting.notion",
            kSecAttrAccount as String: slot,
        ]
    }

    func openNotionConnections() {
        guard !testing, let portal = URL(string: "https://app.notion.com/developers/connections") else { return }
        UIApplication.shared.open(portal)
    }

    func previousDatabase() -> String? { nil }
    func previousSummary(weekly: Bool) -> Bool { false }
    func finishLegacyMigration(token: String) {}

    func secret(slot: String) -> String? {
        guard !testing else { return nil }
        var request = query(slot)
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var value: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &value) == errSecSuccess,
            let data = value as? Data
        else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func saveSecret(slot: String, value: String) -> Bool {
        guard !testing else { return value.isEmpty }
        let request = query(slot)
        if value.isEmpty {
            let result = SecItemDelete(request as CFDictionary)
            return result == errSecSuccess || result == errSecItemNotFound
        }
        let attributes: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        let result = SecItemUpdate(request as CFDictionary, attributes as CFDictionary)
        if result == errSecItemNotFound {
            return SecItemAdd(request.merging(attributes) { _, new in new } as CFDictionary, nil)
                == errSecSuccess
        }
        return result == errSecSuccess
    }

    func saveBackup(contents: String) {
        exportDocument = LedgerArchive(contents)
        exporting = true
    }

    func chooseBackup() { importing = true }

    func read(_ url: URL) {
        Task {
            let text = await Task.detached(priority: .userInitiated) { () -> String? in
                let access = url.startAccessingSecurityScopedResource()
                defer { if access { url.stopAccessingSecurityScopedResource() } }
                guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize,
                    size <= 64 * 1024 * 1024
                else { return nil }
                return try? String(contentsOf: url, encoding: .utf8)
            }.value
            await MainActor.run {
                if let text {
                    client.backup(contents: text)
                } else {
                    client.feedback(message: "无法读取文件，请检查文件大小与权限")
                }
            }
        }
    }

    func alerts(values: [LedgerKit.Reminder], requestPermission: Bool) {
        guard !testing else { return }
        scheduleID = UUID()
        let current = scheduleID
        notices.removeAllPendingNotificationRequests()
        guard !values.isEmpty else { return }
        Task { @MainActor in
            if requestPermission {
                let allowed = (try? await notices.requestAuthorization(options: [.alert, .sound])) == true
                guard allowed else {
                    client.denied()
                    return
                }
            }
            let settings = await notices.notificationSettings()
            guard [.authorized, .provisional, .ephemeral].contains(settings.authorizationStatus) else {
                return
            }
            for item in values {
                guard current == scheduleID else { return }
                let date = Date(timeIntervalSince1970: TimeInterval(item.epochSeconds))
                guard date > Date() else { continue }
                var utc = Calendar(identifier: .gregorian)
                utc.timeZone = TimeZone(secondsFromGMT: 0)!
                let components = utc.dateComponents(
                    [.year, .month, .day, .hour, .minute, .timeZone], from: date)
                let trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: false)
                let content = UNMutableNotificationContent()
                content.title = "有一笔收入待确认"
                content.body = "轻点核对到账情况"
                content.sound = .default
                content.userInfo = ["due": item.key]
                try? await notices.add(
                    UNNotificationRequest(identifier: item.key, content: content, trigger: trigger))
            }
        }
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completion: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completion([.banner, .sound])
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completion: @escaping () -> Void
    ) {
        let key = response.notification.request.content.userInfo["due"] as? String
        DispatchQueue.main.async {
            if let key { self.client.openReminder(key: key) }
            completion()
        }
    }
}

struct LedgerScreen: UIViewControllerRepresentable {
    let client: AppleClient
    let route: String
    @Environment(\.accessibilityReduceMotion) var reduceMotion
    @Environment(\.accessibilityReduceTransparency) var reduceTransparency

    func makeUIViewController(context: Context) -> UIViewController {
        client.controller(route: route, reduced: reduceMotion || reduceTransparency)
    }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

/// Owns no second draft. SwiftUI writes to the shared capture immediately, while Room saves,
/// recovery, and edits from other tabs arrive on the main queue through the client observer.
private final class QuickModel: ObservableObject {
    private let client: AppleClient
    @Published private(set) var state: AppleQuickState?

    private var observing = false

    init(client: AppleClient) {
        self.client = client
    }

    func resume() {
        guard !observing else { return }
        observing = true
        client.observeQuick { [weak self] in self?.state = $0 }
    }

    func pause() {
        guard observing else { return }
        observing = false
        client.stopObservingQuick()
    }

    deinit { pause() }

    func binding<Value>(
        _ capture: QuickCapture, _ key: ReferenceWritableKeyPath<QuickCapture, Value>
    ) -> Binding<Value> {
        Binding(
            get: { capture[keyPath: key] },
            set: { value in
                guard self.state?.capture === capture, self.state?.saving == false else { return }
                self.objectWillChange.send()
                capture[keyPath: key] = value
            })
    }
}

private struct QuickForm: View {
    @ObservedObject var coordinator: Coordinator
    @ObservedObject var model: QuickModel
    @Environment(\.locale) private var locale
    @ScaledMetric(relativeTo: .largeTitle) private var amountSize: CGFloat = 48.0
    @FocusState private var focus: Field?
    private enum Field { case amount, note }

    var body: some View {
        ZStack {
            if let state = model.state, state.failed {
                VStack(spacing: 12) {
                    Label("无法打开本地账本", systemImage: "folder.badge.questionmark").font(.headline)
                    Text("原文件已保留。请检查存储空间后重试。").foregroundStyle(.secondary)
                    Button("重试") { coordinator.client.retryLoad() }.buttonStyle(.bordered)
                }
                .padding()
            } else if let state = model.state, let capture = state.capture {
                SwiftUI.Form {
                    Section {
                        VStack(spacing: 24) {
                            Picker("收支方向", selection: model.binding(capture, \.expense)) {
                                Text("收入").tag(false)
                                Text("支出").tag(true)
                            }
                            .pickerStyle(.segmented)
                            .labelsHidden()
                            .accessibilityIdentifier("quick-direction")

                            amountField(state, capture)
                        }
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
                    }
                    Section {
                        Picker("分类", selection: model.binding(capture, \.category)) {
                            ForEach(capture.tags, id: \.self) { Text($0).tag($0) }
                        }
                        .pickerStyle(.menu)
                        .accessibilityIdentifier("quick-category")
                        HStack(spacing: 12) {
                            Text("备注").fixedSize()
                            TextField("选填", text: model.binding(capture, \.note))
                                .focused($focus, equals: .note)
                                .multilineTextAlignment(.trailing)
                                .submitLabel(.done)
                                .onSubmit { focus = nil }
                                .accessibilityLabel("备注（可选）")
                                .accessibilityIdentifier("quick-note")
                        }
                        if state.accounts.count > 1 || capture.account.currency != state.base {
                            Picker("账户", selection: accountSelection(capture)) {
                                ForEach(state.accounts, id: \.id) { Text($0.label).tag($0.id) }
                            }
                            .pickerStyle(.menu)
                            .accessibilityIdentifier("quick-account")
                        }
                    }
                    .tint(.secondary)
                    Section {
                        Button {
                            focus = nil
                            model.objectWillChange.send()
                            capture.details()
                        } label: {
                            HStack {
                                Text("详细记账")
                                Spacer()
                                Image(systemName: "chevron.forward")
                                    .font(.footnote.weight(.semibold))
                                    .foregroundStyle(.tertiary)
                            }
                        }
                    }
                    notices(state)
                }
                .disabled(state.saving)
                .scrollDismissesKeyboard(.interactively)
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    VStack(spacing: 8) {
                        if !state.message.isEmpty {
                            Text(state.message)
                                .font(.callout.weight(.medium))
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 16).padding(.vertical, 10)
                                .background(Color(uiColor: .secondarySystemGroupedBackground), in: Capsule())
                        }
                        HStack(spacing: 12) {
                            submit(state, capture)
                            if focus != nil {
                                dismissKeyboard
                            }
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 12)
                }
                .onChange(of: state.message) { message in
                    if !message.isEmpty && coordinator.selection == 0
                        && coordinator.paths[0].isEmpty && coordinator.sheet == nil {
                        UIAccessibility.post(notification: .announcement, argument: message)
                    }
                }
            } else {
                ProgressView("正在打开账本")
            }
        }
        .onAppear { model.resume() }
        .onDisappear {
            focus = nil
            model.pause()
        }
    }

    // Put both actions in the same inset. iOS can float the system keyboard
    // toolbar over a second inset, overlapping the edge of the submit button.
    @ViewBuilder
    private var dismissKeyboard: some View {
        let button = Button {
            focus = nil
        } label: {
            Label("收起键盘", systemImage: "keyboard.chevron.compact.down")
                .labelStyle(.iconOnly)
                .font(.title3)
                .frame(width: 44, height: 44)
        }
        .accessibilityLabel("收起键盘")
        .fixedSize()
        if #available(iOS 26.0, *) {
            button.buttonStyle(.glass).buttonBorderShape(.circle)
        } else {
            button.buttonStyle(.plain)
                .background(Color(uiColor: .secondarySystemGroupedBackground), in: Circle())
        }
    }

    // Decimal pads follow the regional separator. Keep the editable value as text and
    // normalize just that separator for the shared, integer-based money parser.
    private func amountBinding(_ capture: QuickCapture) -> Binding<String> {
        let amount = model.binding(capture, \.amount)
        guard let separator = locale.decimalSeparator, !separator.isEmpty, separator != "." else {
            return amount
        }
        return Binding(
            get: { amount.wrappedValue.replacingOccurrences(of: ".", with: separator) },
            set: { amount.wrappedValue = $0.replacingOccurrences(of: separator, with: ".") })
    }

    private func amountField(_ state: AppleQuickState, _ capture: QuickCapture) -> some View {
        let zero = state.zero.replacingOccurrences(of: ".", with: locale.decimalSeparator ?? ".")
        return VStack(spacing: 6) {
            Text("金额 · " + capture.account.currency)
                .font(.subheadline).foregroundStyle(.secondary)
                .accessibilityHidden(true)
            TextField(zero, text: amountBinding(capture), prompt: Text(zero).foregroundColor(.secondary))
                .keyboardType(.decimalPad)
                .textFieldStyle(.plain)
                .multilineTextAlignment(.center)
                .font(.system(size: min(76, amountSize), weight: .semibold).monospacedDigit())
                .minimumScaleFactor(0.48)
                .lineLimit(1)
                .focused($focus, equals: .amount)
                .accessibilityLabel("金额，" + capture.account.currency)
                .accessibilityIdentifier("quick-amount")
            if !capture.error.isEmpty {
                Text(capture.error).font(.footnote).foregroundStyle(.red)
                    .multilineTextAlignment(.center)
            }
        }
        .frame(maxWidth: .infinity)
        .contentShape(Rectangle())
        .onTapGesture { focus = .amount }
    }

    private func accountSelection(_ capture: QuickCapture) -> Binding<String> {
        let selected = model.binding(capture, \.selectedAccount)
        return Binding(get: { capture.account.id }, set: { selected.wrappedValue = $0 })
    }

    @ViewBuilder
    private func submit(_ state: AppleQuickState, _ capture: QuickCapture) -> some View {
        let button = Button {
            focus = nil
            capture.submit()
        } label: {
            Text(state.saving ? "保存中" : capture.label)
                .font(.headline)
                .frame(maxWidth: .infinity, minHeight: 32)
        }
        .disabled(!capture.ready)
        .controlSize(.large)
        .buttonBorderShape(.capsule)
        .accessibilityIdentifier("quick-submit")
        if #available(iOS 26.0, *) {
            button.buttonStyle(.glassProminent)
        } else {
            button.buttonStyle(.borderedProminent)
        }
    }

    @ViewBuilder
    private func notices(_ state: AppleQuickState) -> some View {
        if state.demo {
            Section {
                HStack {
                    Text("示例账本").foregroundStyle(.orange)
                    Spacer()
                    Button("退出体验") {
                        focus = nil
                        coordinator.client.exitExample()
                    }
                }
            }
        } else if state.reconnect {
            Section {
                Button("恢复旧版 Notion 配置") {
                    focus = nil
                    coordinator.open(route: "connect/legacy", title: "旧库检查", modal: true)
                }
            }
        } else if state.legacyCount > 0 {
            Section {
                Button("旧账待核对 · \(state.legacyCount) 笔") {
                    focus = nil
                    coordinator.open(route: "legacyReview", title: "旧账核对", modal: true)
                }
            }
        }
        if state.due > 0 {
            Section {
                Button("核对到账 · \(state.due) 笔") {
                    focus = nil
                    coordinator.open(route: "plans", title: "计划", modal: false)
                }
            }
        }
    }
}

struct NavigationTab: View {
    @ObservedObject var coordinator: Coordinator
    let index: Int
    let route: String
    let name: String
    private var background: SwiftUI.Color { Color(uiColor: .systemGroupedBackground) }

    @ViewBuilder private var rootScreen: some View {
        if route == "quick" {
            QuickForm(coordinator: coordinator, model: coordinator.quickModel)
        } else {
            // Lists extend underneath the system tab bar and provide their own scroll clearance.
            LedgerScreen(client: coordinator.client, route: route)
                .ignoresSafeArea(.container, edges: .bottom)
                .toolbarBackground(.hidden, for: .navigationBar)
        }
    }

    var body: some View {
        NavigationStack(path: $coordinator.paths[index]) {
            rootScreen
                .background(background.ignoresSafeArea())
                .navigationTitle(name)
                .navigationBarTitleDisplayMode(.large)
                .toolbar {
                    if index == 0 {
                        ToolbarItemGroup(placement: .navigationBarTrailing) {
                            Button {
                                coordinator.open(route: "accounts", title: "账户", modal: false)
                            } label: {
                                Label("账户", systemImage: "wallet.bifold")
                            }
                            .accessibilityIdentifier("open-accounts")
                            Button {
                                coordinator.open(route: "plans", title: "计划", modal: false)
                            } label: {
                                Label("计划", systemImage: "calendar")
                            }
                            .accessibilityIdentifier("open-plans")
                        }
                    } else if index == 1 || index == 2 {
                        ToolbarItem(placement: .navigationBarTrailing) {
                            Button {
                                coordinator.open(route: "add", title: "记一笔", modal: true)
                            } label: {
                                Label("记一笔", systemImage: "plus")
                            }
                            .accessibilityIdentifier("new-entry")
                        }
                    }
                }
                .navigationDestination(for: Destination.self) { destination in
                    LedgerScreen(client: coordinator.client, route: destination.route)
                        .ignoresSafeArea(.container, edges: .bottom)
                        .background(background.ignoresSafeArea())
                        .toolbarBackground(.hidden, for: .navigationBar)
                        .navigationTitle(destination.title)
                        .navigationBarTitleDisplayMode(.inline)
                }
        }
    }
}

@main
struct NotionAccountingApp: App {
    @StateObject private var coordinator = Coordinator()
    @Environment(\.scenePhase) var phase

    var body: some Scene {
        WindowGroup {
            TabView(selection: $coordinator.selection) {
                NavigationTab(coordinator: coordinator, index: 0, route: "quick", name: "添加交易")
                    .tabItem { Label("添加", systemImage: "plus") }.tag(0)
                NavigationTab(coordinator: coordinator, index: 1, route: "report", name: "统计")
                    .tabItem { Label("统计", systemImage: "chart.bar.fill") }.tag(1)
                NavigationTab(coordinator: coordinator, index: 2, route: "book", name: "记录")
                    .tabItem { Label("记录", systemImage: "list.bullet") }.tag(2)
                NavigationTab(coordinator: coordinator, index: 3, route: "settings", name: "设置")
                    .tabItem { Label("设置", systemImage: "gearshape.fill") }.tag(3)
            }
            .tint(.blue)
            .preferredColorScheme(coordinator.appearance)
            .sheet(item: $coordinator.sheet) { item in
                LedgerScreen(client: coordinator.client, route: item.route)
                    .ignoresSafeArea(.keyboard)
                    .presentationDetents([.large])
                    .presentationDragIndicator(.hidden)
                    .preferredColorScheme(coordinator.appearance)
            }
            .fileExporter(
                isPresented: $coordinator.exporting, document: coordinator.exportDocument,
                contentType: .json, defaultFilename: "Notion-Accounting"
            ) { result in
                coordinator.exportDocument = nil
                if case .success = result { coordinator.client.feedback(message: "备份已保存") }
            }
            .fileImporter(isPresented: $coordinator.importing, allowedContentTypes: [.json]) { result in
                if case .success(let url) = result { coordinator.read(url) }
            }
            .onChange(of: phase) { phase in
                if phase == .active { coordinator.client.foreground() }
            }
        }
    }
}
