import Foundation

struct OriginalFile {
    enum Kind: String, Codable { case image, pdf, text }
    let kind: Kind
    let bytes: Data
}

struct Evidence: Codable, Equatable {
    let kind: OriginalFile.Kind
    let length: Int
    let digest: String
}

struct Approval: Codable, Equatable {
    let fingerprint: String
    let eventTime: String
    let fields: ReviewFields
    let corrected: String
}

struct ReviewDocument: Identifiable, Codable, Equatable {
    let id: UUID
    let originals: [Evidence]
    let created: Date
    var recognized: String?
    var corrected = ""
    var fields = ReviewFields()
    var approvals: [Approval] = []

    var title: String {
        let name = fields.kind == .nutrition ? fields.productName : fields.merchant
        return name.trimmed.isEmpty ? fields.kind.label : name.trimmed
    }

    var signature: String {
        originals.map(\.digest).joined(separator: "|")
    }

    private struct Revision: Encodable {
        let evidence: [Evidence]
        let recognized: String?
        let corrected: String
        let fields: ReviewFields
    }

    func fingerprint() throws -> String {
        try Fingerprint.encoded(Revision(evidence: originals, recognized: recognized, corrected: corrected, fields: fields))
    }

    var approval: Approval? {
        guard let last = approvals.last, last.fields == fields, last.corrected == corrected,
              let current = try? fingerprint(), last.fingerprint == current else { return nil }
        return last
    }

    mutating func approve(at date: Date = Date()) throws {
        _ = try fields.summary()
        guard recognized != nil, !originals.isEmpty else { throw Notice("먼저 원본을 열어 인식 결과를 확인하세요.") }
        if approval != nil { return }
        approvals.append(Approval(fingerprint: try fingerprint(), eventTime: ISO8601DateFormatter().string(from: date),
                                  fields: fields, corrected: corrected))
    }

    func exportText() throws -> String {
        guard let approved = approval else { throw Notice("검수를 확정한 뒤 결과를 내보낼 수 있습니다.") }
        let summary = try approved.fields.summary()
        var lines = [fields.kind.label, "검수 시각  " + approved.eventTime] + summary.details
        if !corrected.trimmed.isEmpty { lines += ["", "검수한 내용", corrected] }
        return lines.joined(separator: "\n")
    }
}

struct Shelf {
    static let maxBytes = 30 * 1024 * 1024
    static let maxPages = 12
    static let invalid = Notice("원본을 확인할 수 없습니다. 기존 자료를 유지했습니다.")
    let owner: UUID?
    private let directory: URL
    private let files = FileManager.default

    init(base: URL, owner: UUID?) throws {
        self.owner = owner
        let root = base.appendingPathComponent("PARSE-v1", isDirectory: true)
        var destination = root.appendingPathComponent(owner?.uuidString.lowercased() ?? "guest", isDirectory: true)
        try files.createDirectory(at: destination, withIntermediateDirectories: true)
        #if os(iOS)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try destination.setResourceValues(values)
        try files.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: destination.path)
        #endif
        directory = destination
    }

    private func folder(_ id: UUID) -> URL {
        directory.appendingPathComponent(id.uuidString, isDirectory: true)
    }

    private func write(_ data: Data, to url: URL) throws {
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtection])
        #else
        try data.write(to: url, options: .atomic)
        #endif
    }

    private func metadata(_ id: UUID) -> URL { folder(id).appendingPathComponent("draft.json") }

    func load(_ id: UUID) throws -> ReviewDocument {
        let record = try JSONDecoder().decode(ReviewDocument.self, from: Data(contentsOf: metadata(id)))
        guard record.id == id, (1...Self.maxPages).contains(record.originals.count) else { throw Self.invalid }
        return record
    }

    func index() throws -> (documents: [ReviewDocument], unreadable: Int) {
        let folders = try files.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])
        let ids = folders.compactMap { UUID(uuidString: $0.lastPathComponent) }
        let docs = ids.compactMap { try? load($0) }.sorted { $0.created > $1.created }
        return (docs, ids.count - docs.count)
    }

    /// Install a complete folder at once. Failed imports never replace a previous document.
    func insert(_ inputs: [OriginalFile]) throws -> (record: ReviewDocument, existing: Bool) {
        guard (1...Self.maxPages).contains(inputs.count), inputs.allSatisfy({ !$0.bytes.isEmpty }),
              inputs.reduce(0, { $0 + $1.bytes.count }) <= Self.maxBytes else {
            throw Notice("원본은 한 번에 최대 12쪽, 30MB까지 보관할 수 있습니다.")
        }
        let originals = inputs.map { Evidence(kind: $0.kind, length: $0.bytes.count, digest: Fingerprint.digest($0.bytes)) }
        let doc = ReviewDocument(id: UUID(), originals: originals, created: Date())
        if let previous = try index().documents.first(where: { $0.signature == doc.signature }) {
            _ = try checkedFiles(for: previous)
            return (previous, true)
        }
        let staging = directory.appendingPathComponent(".import-" + doc.id.uuidString, isDirectory: true)
        try files.createDirectory(at: staging, withIntermediateDirectories: false)
        do {
            for (i, input) in inputs.enumerated() {
                try write(input.bytes, to: staging.appendingPathComponent("source-\(i)"))
            }
            try write(JSONEncoder().encode(doc), to: staging.appendingPathComponent("draft.json"))
            try files.moveItem(at: staging, to: folder(doc.id))
        } catch {
            try? files.removeItem(at: staging)
            throw error
        }
        return (doc, false)
    }

    func checkedFiles(for doc: ReviewDocument) throws -> [OriginalFile] {
        guard try load(doc.id).originals == doc.originals else { throw Self.invalid }
        return try doc.originals.enumerated().map { index, source in
            let url = folder(doc.id).appendingPathComponent("source-\(index)")
            let data = try Data(contentsOf: url, options: [.mappedIfSafe])
            guard data.count == source.length, Fingerprint.digest(data) == source.digest else { throw Self.invalid }
            return OriginalFile(kind: source.kind, bytes: data)
        }
    }

    /// Only user-owned edits and an append-only confirmation history may change.
    func replace(_ doc: ReviewDocument) throws {
        let old = try load(doc.id)
        guard old.originals == doc.originals, old.created == doc.created,
              (old.recognized == nil || old.recognized == doc.recognized),
              doc.approvals.starts(with: old.approvals) else { throw Self.invalid }
        if doc.approvals.count > old.approvals.count {
            guard doc.approval != nil, doc.approvals.count == old.approvals.count + 1 else { throw Self.invalid }
            _ = try checkedFiles(for: doc)
        }
        try write(JSONEncoder().encode(doc), to: metadata(doc.id))
    }

    func verified(_ doc: ReviewDocument) throws -> Approval {
        guard try load(doc.id) == doc, let approval = doc.approval else {
            throw Notice("내용이 바뀌었습니다. 검수를 다시 확정하세요.")
        }
        _ = try checkedFiles(for: doc)
        return approval
    }

    func remove(_ id: UUID) throws {
        _ = try load(id)
        try files.removeItem(at: folder(id))
    }
}
