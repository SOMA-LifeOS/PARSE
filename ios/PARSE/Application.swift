import SwiftUI
import Security
import UIKit

private enum DeviceKeys {
    private static func query(_ name: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "com.pricetrace.receiptocr.soma.v1",
         kSecAttrAccount as String: name,
         kSecAttrSynchronizable as String: false]
    }

    private static let unavailable = Notice("이 기기의 보호된 저장 공간을 열 수 없습니다. 잠금을 해제한 뒤 다시 시도하세요.")

    static func read(_ name: String) throws -> Data? {
        var input = query(name)
        input[kSecReturnData as String] = true
        input[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(input as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = item as? Data else { throw unavailable }
        return data
    }

    static func write(_ name: String, _ data: Data) throws {
        let fields = [kSecValueData as String: data as Any,
                      kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly as Any]
        let lookup = query(name)
        let result = SecItemUpdate(lookup as CFDictionary, fields as CFDictionary)
        if result == errSecItemNotFound {
            let entry = lookup.merging(fields) { _, new in new }
            guard SecItemAdd(entry as CFDictionary, nil) == errSecSuccess else { throw unavailable }
        } else if result != errSecSuccess { throw unavailable }
    }

    static func removeSession() throws {
        let status = SecItemDelete(query("active-session") as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw unavailable }
    }

    static func service() throws -> SOMA {
        if let stored = try read("installation") {
            return SOMA(installation: try JSONDecoder().decode(UUID.self, from: stored))
        }
        let id = UUID()
        try write("installation", JSONEncoder().encode(id))
        return SOMA(installation: id)
    }
}

enum Panel: Identifiable {
    case login, account, preview(Preview)
    var id: String {
        switch self {
        case .login: return "login"
        case .account: return "account"
        case .preview(let preview): return preview.id.uuidString
        }
    }
}

@MainActor
final class AccountModel: ObservableObject {
    @Published private(set) var session: Session?
    @Published var panel: Panel?
    @Published var loading = true
    @Published var notice: String?
    private var requested: (record: ReviewDocument, shelf: Shelf)?

    func service() throws -> SOMA { try DeviceKeys.service() }

    func start() async {
        guard loading else { return }
        defer { loading = false }
        do {
            if let data = try DeviceKeys.read("active-session") {
                let saved = try JSONDecoder().decode(Session.self, from: data)
                try await service().check(saved)
                session = saved
                return
            }
        } catch {
            if error as? ServiceFailure == .expired { try? DeviceKeys.removeSession() }
            notice = userMessage(error)
        }
        panel = .login
    }

    func saveLogin(_ member: Session) throws {
        guard member.valid else { throw ServiceFailure.expired }
        try DeviceKeys.write("active-session", JSONEncoder().encode(member))
        session = member
        let pending = requested
        requested = nil
        if let pending {
            do { panel = .preview(try Preview(record: pending.record, shelf: pending.shelf, session: member)) }
            catch { panel = nil; notice = userMessage(error) }
        } else { panel = nil }
    }

    func cancelLogin() {
        requested = nil
        panel = nil
    }

    func update(_ member: Session, original: Session) throws {
        guard session == original, original.account == member.account else { throw ServiceFailure.expired }
        try DeviceKeys.write("active-session", JSONEncoder().encode(member))
        session = member
    }

    func preview(_ record: ReviewDocument, shelf: Shelf) throws {
        _ = try shelf.verified(record)
        if let session {
            panel = .preview(try Preview(record: record, shelf: shelf, session: session))
        } else {
            guard shelf.owner == nil else { throw ServiceFailure.expired }
            requested = (record, shelf)
            panel = .login
        }
    }

    func expire(_ member: Session) {
        guard session == member else { return }
        requested = nil
        session = nil
        try? DeviceKeys.removeSession()
        panel = .login
        notice = ServiceFailure.expired.message
    }

    func logout(_ member: Session, all: Bool) async {
        guard session == member else { return }
        var message = all ? "모든 기기에서 로그아웃했습니다." : "이 기기에서 로그아웃했습니다."
        do { try await service().check(member, logoutAll: all) }
        catch { message = "서버에서 로그아웃을 확인하지 못했습니다. 다시 로그인해 모든 기기에서 로그아웃하세요." }
        guard session == member else { return }
        do { try DeviceKeys.removeSession() }
        catch { message = "기기의 로그인 정보 삭제를 확인하지 못했습니다. 기기 잠금을 해제한 뒤 다시 시도하세요." }
        requested = nil
        session = nil
        panel = .login
        notice = message
    }
}

extension Color {
    static let parseInk = Color(UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 0.93, green: 0.94, blue: 0.93, alpha: 1)
        : UIColor(red: 0.125, green: 0.129, blue: 0.141, alpha: 1) })
    static let parseAccent = Color(UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 0.624, green: 0.784, blue: 0.878, alpha: 1)
        : UIColor(red: 0.192, green: 0.373, blue: 0.471, alpha: 1) })
    static let parsePaper = Color(UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 0.078, green: 0.086, blue: 0.094, alpha: 1)
        : UIColor(red: 0.957, green: 0.953, blue: 0.941, alpha: 1) })
}

struct MainButton: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.font(.headline).frame(maxWidth: .infinity, minHeight: 50)
            .foregroundStyle(Color.parsePaper).background(Color.parseInk, in: RoundedRectangle(cornerRadius: 14))
            .opacity(configuration.isPressed ? 0.65 : 1)
    }
}

struct Problem: View {
    let message: String
    init(_ message: String) { self.message = message }
    var body: some View {
        Label(message, systemImage: "exclamationmark.circle").font(.callout)
            .foregroundStyle(.red).fixedSize(horizontal: false, vertical: true)
    }
}

@main
struct ParsePhone: App {
    @StateObject private var account = AccountModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            Group {
                if account.loading { ProgressView("기기 기록 확인 중") }
                else { Workspace(owner: account.session?.account).id(account.session?.account) }
            }
            .sheet(item: $account.panel) { panel in
                Group {
                    switch panel {
                    case .login: LoginView().interactiveDismissDisabled()
                    case .account: AccountView()
                    case .preview(let item): PreviewView(preview: item)
                    }
                }
                .tint(.parseAccent)
                .privacyShield(active: phase == .background)
            }
            .tint(.parseAccent)
            .environmentObject(account)
            .task { await account.start() }
            .task(id: account.session?.token) {
                guard let member = account.session else { return }
                let seconds = max(0, min(86_400, member.expires.timeIntervalSinceNow))
                try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
                if !Task.isCancelled && !member.valid { account.expire(member) }
            }
            .onChange(of: phase) { _, next in
                if next == .active, let member = account.session, !member.valid { account.expire(member) }
            }
            .privacyShield(active: phase == .background)
        }
    }
}

extension View {
    func privacyShield(active: Bool) -> some View {
        overlay {
            if active {
                Color.parsePaper.ignoresSafeArea().overlay { Text("PARSE").font(.title.bold()).foregroundStyle(Color.parseInk) }
            }
        }
    }
}
