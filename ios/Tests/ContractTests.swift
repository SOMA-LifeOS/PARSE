import Foundation

private func check(_ pass: Bool, line: Int = #line) {
    if !pass { fatalError("Synthetic check failed at line \(line)") }
}

private func rejects(_ action: () throws -> Void, line: Int = #line) {
    do { try action(); fatalError("Unexpected success at line \(line)") } catch {}
}

/// Runs in an isolated macOS process. No account keys or network requests are used.
private final class Stub: Transport {
    var requests: [(Route, Data)] = []
    var result: [String: Any] = [:]
    var error: ServiceFailure?
    func post(_ route: Route, data: Data, token: String?) async throws -> Data {
        check(route.authenticated == (token != nil))
        requests.append((route, data))
        if let error { throw error }
        return try JSONSerialization.data(withJSONObject: result)
    }
}

@main
struct ContractTests {
    static func main() async throws {
        try validation()
        try await account()
        try await storage()
        print("PASS PARSE synthetic identity, drafts, originals, consent, isolation, retry and archive checks")
    }

    static func validation() throws {
        var fields = ReviewFields()
        fields.merchant = "테스트 가게"
        fields.issuedOn = "2026-02-29"
        fields.totalMinor = "2,500"
        rejects { _ = try fields.summary() }
        fields.issuedOn = "2026-02-28"
        fields.issuedAt = "16:30"
        fields.lineCount = "2"
        check(try fields.summary().totalMinor == "2500")
        fields.merchant = "file:///private/source"
        rejects { _ = try fields.summary() }
        fields.merchant = "Bearer plaintext"
        rejects { _ = try fields.summary() }
        fields.kind = .nutrition
        fields.productName = "테스트 상품"
        fields.basisAmount = "100"
        rejects { _ = try fields.summary() }
        for element in Nutrient.all where element.required { fields.nutrients[element.id] = "2" }
        fields.nutrients["unexpected_ocr"] = "5353"
        check(try fields.summary().nutrients?.count == 7)
        fields.nutrients["sugars_grams"] = "3"
        rejects { _ = try fields.summary() }
        fields.nutrients["sugars_grams"] = "NaN"
        rejects { _ = try fields.summary() }
        fields = ReviewFields()
        fields.kind = .document
        rejects { _ = try fields.summary() }
        fields.purchaseCount = "1"
        check(try fields.summary().purchaseCount == 1)
    }

    static func account() async throws {
        let stub = Stub()
        let service = SOMA(installation: UUID(), network: stub)
        let id = UUID()
        let secret = String(repeating: "1", count: 64)
        let password = "only-synthetic"
        let email = "synthetic@example.org"
        stub.result = ["email": true, "invite": false]
        let methods = try await service.options()
        check(methods.email && !methods.invite)
        stub.result = ["challenge": secret, "expiresIn": 120]
        let proof = try await service.challenge(email)
        rejects { try proof.check("123456", owner: id) }
        rejects { try proof.check("100", owner: nil) }
        stub.result = ["account": id.uuidString, "token": secret, "email": email, "emailVerified": true,
                       "expires": "2099-01-02T01:02:03.123Z"]
        let member = try await service.signIn(email, password: password, method: .registration(proof, code: "001234"))
        check(member.valid && stub.requests.last?.0 == .register)
        _ = try await service.signIn("member", password: password, method: .invitation(secret: secret, email: email))
        check(stub.requests.last?.0 == .invite)
        stub.result = ["account": UUID().uuidString]
        do { try await service.check(member); fatalError("Accepted a replaced owner") }
        catch ServiceFailure.expired {}
        stub.result = ["account": id.uuidString]
        try await service.check(member, logoutAll: true)
        check(stub.requests.last?.0 == .revoke)
        try await service.check(member, logoutAll: false)
        check(stub.requests.last?.0 == .end)
    }

    static func storage() async throws {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: base) }
        let owner = UUID()
        let other = UUID()
        let shelf = try Shelf(base: base, owner: owner)
        let guest = try Shelf(base: base, owner: nil)
        let alternate = try Shelf(base: base, owner: other)
        let original = OriginalFile(kind: .text, bytes: Data("RAW_SECRET_INPUT".utf8))
        var draft = try shelf.insert([original]).record
        draft.recognized = "OCR_NEVER_SEND"
        draft.corrected = "EDIT_NEVER_SEND"
        draft.fields.kind = .document
        draft.fields.productName = "테스트 문서"
        try shelf.replace(draft)
        check(try Shelf(base: base, owner: owner).load(draft.id) == draft)
        check(try guest.index().documents.isEmpty && alternate.index().documents.isEmpty)
        check(try shelf.insert([original]).record.id == draft.id)
        let stub = Stub()
        let service = SOMA(installation: UUID(), network: stub)
        let member = Session(account: owner, token: String(repeating: "a", count: 64), identifier: "member",
                             expires: Date().addingTimeInterval(60), email: nil, emailVerified: false)
        let b = Session(account: other, token: member.token, identifier: "other", expires: member.expires,
                        email: nil, emailVerified: false)
        rejects { _ = try Preview(record: draft, shelf: shelf, session: member) }
        try draft.approve()
        try shelf.replace(draft)
        let first = try Preview(record: draft, shelf: shelf, session: member)
        check(try !draft.exportText().contains("EDIT_NEVER_SEND"))
        rejects { _ = try Preview(record: draft, shelf: shelf, session: b) }
        try draft.approve()
        let retry = try Preview(record: draft, shelf: shelf, session: member)
        check(first.key == retry.key && first.eventTime == retry.eventTime)
        check(stub.requests.isEmpty)
        do { _ = try await service.save(first, session: b); fatalError("Cross-account save") }
        catch ServiceFailure.expired {}
        check(stub.requests.isEmpty)
        stub.result = ["account": owner.uuidString, "revision": 1, "unchanged": true]
        let unchanged = try await service.save(retry, session: member)
        check(unchanged && stub.requests.count == 1 && stub.requests[0].0 == .save)
        let payload = try JSONSerialization.jsonObject(with: stub.requests[0].1) as! [String: Any]
        let json = String(decoding: stub.requests[0].1, as: UTF8.self)
        for value in ["OCR_NEVER_SEND", "RAW_SECRET_INPUT", "EDIT_NEVER_SEND", draft.id.uuidString.lowercased(), member.token] {
            check(!json.contains(value))
        }
        check(payload["consent"] as? String == "parse-private-v1" && payload["base"] as? Int == 0)
        check(Set((payload["body"] as! [String: Any]).keys) == Set(["schema", "type", "verified", "productName"]))
        stub.error = .conflict
        do { _ = try await service.save(first, session: member); fatalError("Unreported conflict") }
        catch ServiceFailure.conflict {}
        check(try shelf.load(draft.id) == draft)
        stub.error = nil
        stub.result = ["account": owner.uuidString, "records": [
            ["key": "archived:a", "deleted": false, "eventTime": first.eventTime, "body": [
                "schema": "parse.archive.v1", "type": "purchase", "evidenceCount": 2,
                "revisionCount": 4, "verificationCount": 1, "rawText": "DO_NOT_DISPLAY"
            ]],
            ["key": "archived:b", "deleted": true, "body": [:]]
        ]]
        let page = try await service.list(.document, after: nil, session: member)
        check(page.records.count == 1 && page.records[0].facts.count == 3)
        check(!page.records[0].facts.joined().contains("DO_NOT_DISPLAY"))
        draft.corrected = "수정 중"
        try shelf.replace(draft)
        rejects { _ = try shelf.verified(draft) }
        let before = stub.requests.count
        do { _ = try await service.save(first, session: member); fatalError("Stale preview") }
        catch is Notice {}
        check(stub.requests.count == before)
        try draft.approve()
        try shelf.replace(draft)
        let path = base.appendingPathComponent("PARSE-v1/\(owner.uuidString.lowercased())/\(draft.id.uuidString)/source-0")
        try Data("tampered".utf8).write(to: path, options: .atomic)
        rejects { _ = try shelf.verified(draft) }
        try shelf.remove(draft.id)
        check(try shelf.index().documents.isEmpty)
    }
}
