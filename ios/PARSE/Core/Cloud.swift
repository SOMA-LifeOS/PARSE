import Foundation

enum ServiceFailure: Error, Equatable {
    case expired, conflict, offline, rejected(String)

    var message: String {
        switch self {
        case .expired: return "로그인이 만료됐습니다. 같은 계정으로 다시 로그인하면 기기에서 작업을 이어갈 수 있습니다."
        case .conflict: return "먼저 보관한 요약과 내용이 다릅니다. 두 기록을 그대로 두었습니다."
        case .offline: return "연결을 확인한 뒤 다시 시도하세요. 기기 기록은 그대로 남아 있습니다."
        case .rejected(let reason):
            switch reason {
            case "credentials": return "아이디 또는 이메일과 비밀번호를 확인하세요."
            case "verification": return "인증번호가 맞지 않거나 만료됐습니다. 새 번호를 요청하세요."
            case "invitation": return "초대 코드가 맞지 않거나 이미 사용됐습니다."
            case "login_taken": return "이미 사용 중인 아이디입니다."
            case "email_taken": return "이미 사용 중인 이메일입니다."
            case "already_verified": return "이미 인증된 이메일입니다."
            case "slow_down": return "잠시 후 다시 시도하세요."
            case "mail_unavailable": return "지금은 인증 메일을 보낼 수 없습니다."
            case "signup_closed": return "현재 이 방식으로는 가입할 수 없습니다."
            default: return "입력한 항목을 확인하세요. 문제가 계속되면 잠시 후 다시 시도하세요."
            }
        }
    }
}

func userMessage(_ error: Error) -> String {
    if let known = error as? ServiceFailure { return known.message }
    if let notice = error as? Notice { return notice.text }
    return "처리하지 못했습니다. 저장 공간과 원본을 확인한 뒤 다시 시도하세요."
}

enum Route: String {
    case options = "accounts/options", request = "accounts/request", register = "accounts"
    case invite = "accounts/invite", login = "sessions", verify = "me"
    case linkRequest = "me/email/request", link = "me/email/confirm"
    case end = "sessions/end", revoke = "sessions/revoke-all"
    case list = "records/list", save = "records/save"

    var authenticated: Bool {
        switch self {
        case .options, .request, .register, .invite, .login: return false
        default: return true
        }
    }
}

protocol Transport {
    func post(_ route: Route, data: Data, token: String?) async throws -> Data
}

private final class NoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

struct ProductNetwork: Transport {
    private let origin = "https://cpdcoomwikycgksnwwdo.supabase.co/functions/v1/soma-parse/v1/"

    func post(_ route: Route, data: Data, token: String?) async throws -> Data {
        guard route.authenticated == (token != nil), let url = URL(string: origin + route.rawValue),
              data.count <= 32_768 else { throw ServiceFailure.rejected("invalid") }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        configuration.urlCache = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForRequest = 18
        configuration.timeoutIntervalForResource = 30
        let client = URLSession(configuration: configuration, delegate: NoRedirects(), delegateQueue: nil)
        defer { client.finishTasksAndInvalidate() }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = data
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        let bytes: Data
        let response: URLResponse
        do { (bytes, response) = try await client.data(for: request) }
        catch { throw ServiceFailure.offline }
        guard let http = response as? HTTPURLResponse,
              bytes.count <= (route == .list ? 3_000_000 : 32_768) else { throw ServiceFailure.offline }
        if (200...299).contains(http.statusCode) { return bytes }
        struct Rejection: Decodable { let error: String }
        let reason = (try? JSONDecoder().decode(Rejection.self, from: bytes))?.error ?? "unavailable"
        switch http.statusCode {
        case 401 where route.authenticated && reason != "verification": throw ServiceFailure.expired
        case 409 where reason == "conflict": throw ServiceFailure.conflict
        case 403: throw ServiceFailure.rejected("signup_closed")
        case 429: throw ServiceFailure.rejected("slow_down")
        case 500...599 where reason != "mail_unavailable": throw ServiceFailure.offline
        default: throw ServiceFailure.rejected(reason)
        }
    }
}

enum RecordGroup: String, Identifiable, CaseIterable {
    case review, document
    var id: Self { self }
    var label: String { self == .review ? "검수 보관함" : "이전 문서" }
}

struct ArchiveItem: Identifiable {
    let id: String
    let title: String
    let timestamp: Date
    let facts: [String]
}

struct ArchivePage {
    let records: [ArchiveItem]
    let after: String?
}

private struct ListResponse: Decodable {
    let account: UUID
    let records: [Entry]

    struct Entry: Decodable {
        let key: String
        let eventTime: String?
        let deleted: Bool
        let review: Summary?
        let legacy: Legacy?

        enum CodingKeys: CodingKey { case key, eventTime, deleted, body }

        init(from decoder: Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            key = try values.decode(String.self, forKey: .key)
            eventTime = try values.decodeIfPresent(String.self, forKey: .eventTime)
            deleted = try values.decode(Bool.self, forKey: .deleted)
            review = try? values.decode(Summary.self, forKey: .body)
            legacy = try? values.decode(Legacy.self, forKey: .body)
        }

        func preview(_ group: RecordGroup) -> ArchiveItem? {
            guard !deleted, let eventTime, let date = SOMA.instant(eventTime) else { return nil }
            switch group {
            case .review:
                guard let review, let title = review.title else { return nil }
                return ArchiveItem(id: key, title: title, timestamp: date, facts: review.details)
            case .document:
                let labels = ["restaurant": "음식점", "packaged_product": "포장 상품",
                              "restaurant_purchase": "외식 내역", "purchase": "구매 내역"]
                guard let legacy, legacy.schema == "parse.archive.v1", let title = labels[legacy.type],
                      min(legacy.evidenceCount, legacy.revisionCount, legacy.verificationCount) >= 0 else { return nil }
                return ArchiveItem(id: key, title: title, timestamp: date, facts: [
                    "증빙 \(legacy.evidenceCount)건", "문서 버전 \(legacy.revisionCount)건", "확인 이력 \(legacy.verificationCount)건"
                ])
            }
        }
    }

    struct Legacy: Decodable {
        let schema: String
        let type: String
        let evidenceCount: Int
        let revisionCount: Int
        let verificationCount: Int
    }
}

/// The network accepts this allowlisted projection only after an explicit account preview.
struct Preview: Identifiable {
    let id = UUID()
    let account: UUID
    let login: String
    let summary: Summary
    let key: String
    let eventTime: String
    let source: ReviewDocument
    let shelf: Shelf

    init(record: ReviewDocument, shelf: Shelf, session: Session) throws {
        guard session.valid, shelf.owner == nil || shelf.owner == session.account else { throw ServiceFailure.expired }
        let approved = try shelf.verified(record)
        account = session.account
        login = session.identifier
        summary = try approved.fields.summary()
        eventTime = approved.eventTime
        let stable = "parse.review.v1|\(session.account.uuidString.lowercased())|\(summary.type)|\(record.id.uuidString.lowercased())"
        key = "review:" + Fingerprint.digest(Data(stable.utf8))
        source = record
        self.shelf = shelf
    }
}

struct SOMA {
    let installation: UUID
    let network: Transport

    init(installation: UUID, network: Transport = ProductNetwork()) {
        self.installation = installation
        self.network = network
    }

    static func instant(_ text: String) -> Date? {
        let iso = ISO8601DateFormatter()
        if let date = iso.date(from: text) { return date }
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return iso.date(from: text)
    }

    func submit<Request: Encodable, Response: Decodable>(_ route: Route, _ request: Request, session: Session? = nil) async throws -> Response {
        guard route.authenticated == (session != nil) else { throw ServiceFailure.expired }
        if let session, !session.valid { throw ServiceFailure.expired }
        let response = try await network.post(route, data: JSONEncoder().encode(request), token: session?.token)
        do { return try JSONDecoder().decode(Response.self, from: response) }
        catch { throw ServiceFailure.offline }
    }

    func list(_ group: RecordGroup, after: String?, session: Session) async throws -> ArchivePage {
        struct Query: Encodable { let installation: String; let kind: String; let after: String?; let limit: Int }
        let input = Query(installation: installation.uuidString.lowercased(), kind: group.rawValue, after: after, limit: 16)
        let result: ListResponse = try await submit(.list, input, session: session)
        guard result.account == session.account else { throw ServiceFailure.expired }
        guard result.records.count <= input.limit else { throw ServiceFailure.offline }
        var last = after ?? ""
        for record in result.records {
            guard record.key.matches(#"^[A-Za-z0-9_.:/-]{1,160}$"#), record.key > last else { throw ServiceFailure.offline }
            last = record.key
        }
        return ArchivePage(records: result.records.compactMap { $0.preview(group) },
                           after: result.records.count == input.limit ? last : nil)
    }

    func save(_ preview: Preview, session: Session) async throws -> Bool {
        guard session.account == preview.account else { throw ServiceFailure.expired }
        let checked = try preview.shelf.verified(preview.source)
        guard checked.eventTime == preview.eventTime, try checked.fields.summary() == preview.summary else { throw Shelf.invalid }
        struct Write: Encodable {
            let installation: String
            let consent = "parse-private-v1"
            let kind = "review"
            let key: String
            let base = 0
            let eventTime: String
            let body: Summary
            let deleted = false
        }
        struct Receipt: Decodable { let account: UUID; let revision: Int; let unchanged: Bool }
        let input = Write(installation: installation.uuidString.lowercased(), key: preview.key,
                          eventTime: preview.eventTime, body: preview.summary)
        let result: Receipt = try await submit(.save, input, session: session)
        guard result.account == session.account else { throw ServiceFailure.expired }
        guard result.revision > 0 else { throw ServiceFailure.offline }
        return result.unchanged
    }
}
