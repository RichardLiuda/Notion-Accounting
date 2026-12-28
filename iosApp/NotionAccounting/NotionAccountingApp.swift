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

struct NavigationTab: View {
    @ObservedObject var coordinator: Coordinator
    let index: Int
    let route: String
    let name: String
    @Environment(\.colorScheme) var scheme

    private var background: SwiftUI.Color {
        scheme == .dark
            ? SwiftUI.Color(red: 12 / 255, green: 13 / 255, blue: 16 / 255)
            : SwiftUI.Color(red: 243 / 255, green: 244 / 255, blue: 248 / 255)
    }

    var body: some View {
        NavigationStack(path: $coordinator.paths[index]) {
            LedgerScreen(client: coordinator.client, route: route)
                // The fast entry button sits just above the native tab bar. Scrolling lists
                // extend beneath it so the system material responds to the moving content.
                .ignoresSafeArea(.container, edges: route == "quick" ? [] : .bottom)
                .ignoresSafeArea(.keyboard, edges: route == "quick" ? .bottom : [])
                .background(background.ignoresSafeArea())
                .toolbarBackground(.hidden, for: .navigationBar)
                .navigationTitle(name)
                .navigationBarTitleDisplayMode(.large)
                .toolbar {
                    if index == 0 {
                        ToolbarItem(placement: .navigationBarLeading) {
                            Button {
                                coordinator.open(route: "accounts", title: "账户", modal: false)
                            } label: {
                                Label("账户", systemImage: "wallet.bifold")
                            }
                            .accessibilityIdentifier("open-accounts")
                        }
                        ToolbarItem(placement: .navigationBarTrailing) {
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
                    .presentationDragIndicator(.visible)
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
