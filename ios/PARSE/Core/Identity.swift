import Foundation

struct Session: Codable, Equatable {
    let account: UUID
    let token: String
    let identifier: String
    let expires: Date
    var email: String?
    var emailVerified: Bool

    var valid: Bool {
        expires > Date() && token.matches("^[a-f0-9]{64}$") &&
        (SOMA.acceptsID(identifier) || SOMA.acceptsMail(identifier)) &&
        (!emailVerified || email != nil) && (email.map(SOMA.acceptsMail) ?? true) &&
        (!identifier.contains("@") || email == identifier)
    }

    var status: String {
        if emailVerified { return "이메일 인증 완료" }
        return email == nil ? "이메일 미등록" : "이메일 미인증"
    }
}

struct MembershipOptions: Decodable {
    let invite: Bool
    let email: Bool
}

struct Verification {
    let email: String
    let proof: String
    let expires: Date
    let owner: UUID?

    func check(_ code: String, owner: UUID?) throws {
        guard owner == self.owner, expires > Date(), code.matches("^[0-9]{6}$") else {
            throw ServiceFailure.rejected("verification")
        }
    }
}

enum SignInMethod {
    case login
    case invitation(secret: String, email: String)
    case registration(Verification, code: String)
}

private struct AuthRequest: Encodable {
    let installation: String
    var login: String?
    var email: String?
    var password: String?
    var invite: String?
    var challenge: String?
    var code: String?
}

extension SOMA {
    private var request: AuthRequest { AuthRequest(installation: installation.uuidString.lowercased()) }

    static func acceptsID(_ value: String) -> Bool {
        value.matches("^[a-z][a-z0-9_-]{3,31}$")
    }

    static func acceptsMail(_ value: String) -> Bool {
        value.utf8.count <= 254 && (value.split(separator: "@").first?.utf8.count ?? 0) <= 64 &&
        !value.hasSuffix(".invalid") && !value.contains("..") &&
        value.matches(#"^[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$"#)
    }

    func options() async throws -> MembershipOptions {
        try await submit(.options, request)
    }

    func challenge(_ supplied: String, session: Session? = nil) async throws -> Verification {
        let email = supplied.trimmed.lowercased()
        guard Self.acceptsMail(email) else { throw Notice("이메일 주소를 확인하세요.") }
        var input = request
        input.email = email
        struct Response: Decodable { let challenge: String; let expiresIn: Int }
        let reply: Response = try await submit(session == nil ? .request : .linkRequest, input, session: session)
        guard (1...3600).contains(reply.expiresIn), reply.challenge.matches("^[a-f0-9]{64}$") else { throw ServiceFailure.offline }
        return Verification(email: email, proof: reply.challenge, expires: Date().addingTimeInterval(Double(reply.expiresIn)),
                            owner: session?.account)
    }

    func signIn(_ supplied: String, password: String, method: SignInMethod = .login) async throws -> Session {
        guard password.unicodeScalars.count >= 12, password.utf8.count <= 72, !password.contains("\0") else {
            throw Notice("비밀번호는 12자 이상, 72바이트 이내로 입력하세요.")
        }
        let name = supplied.trimmed.lowercased()
        var input = request
        input.password = password
        let route: Route
        switch method {
        case .login:
            if Self.acceptsID(name) { input.login = name }
            else if Self.acceptsMail(name) { input.email = name }
            else { throw Notice("아이디 또는 이메일을 확인하세요.") }
            route = .login
        case .invitation(let secret, let address):
            guard Self.acceptsID(name) else { throw Notice("아이디는 영문자로 시작하는 영문 소문자, 숫자, - 또는 _ 조합 4~32자로 입력하세요.") }
            guard secret.trimmed.matches("^[a-f0-9]{64}$") else { throw Notice("초대 코드를 확인하세요.") }
            let email = address.trimmed.lowercased()
            if !email.isEmpty {
                guard Self.acceptsMail(email) else { throw Notice("이메일 주소를 확인하세요.") }
                input.email = email
            }
            input.login = name
            input.invite = secret.trimmed
            route = .invite
        case .registration(let challenge, let code):
            try challenge.check(code, owner: nil)
            guard name == challenge.email else { throw ServiceFailure.rejected("verification") }
            input.email = name
            input.challenge = challenge.proof
            input.code = code
            route = .register
        }
        struct Grant: Decodable {
            let account: UUID
            let token: String
            let expires: String
            let email: String?
            let emailVerified: Bool
        }
        let grant: Grant = try await submit(route, input)
        guard let expiry = Self.instant(grant.expires) else { throw ServiceFailure.offline }
        let session = Session(account: grant.account, token: grant.token, identifier: name, expires: expiry,
                              email: grant.email, emailVerified: grant.emailVerified)
        guard session.valid else { throw ServiceFailure.expired }
        return session
    }

    func link(_ session: Session, challenge: Verification, code: String) async throws -> Session {
        try challenge.check(code, owner: session.account)
        var input = request
        input.email = challenge.email
        input.challenge = challenge.proof
        input.code = code
        struct Result: Decodable { let account: UUID; let email: String; let emailVerified: Bool }
        let result: Result = try await submit(.link, input, session: session)
        guard result.account == session.account, result.email == challenge.email, result.emailVerified else {
            throw ServiceFailure.expired
        }
        var updated = session
        updated.email = result.email
        updated.emailVerified = true
        return updated
    }

    func check(_ session: Session, logoutAll: Bool? = nil) async throws {
        struct Result: Decodable { let account: UUID }
        let route: Route = logoutAll.map { $0 ? .revoke : .end } ?? .verify
        let reply: Result = try await submit(route, request, session: session)
        guard reply.account == session.account else { throw ServiceFailure.expired }
    }
}
