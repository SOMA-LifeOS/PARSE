import SwiftUI

private struct MailChallenge: View {
    @Binding var email: String
    @Binding var proof: Verification?
    @Binding var code: String
    let request: () -> Void

    var body: some View {
        if let proof {
            Text(proof.email).font(.subheadline).foregroundStyle(.secondary)
            TextField("인증번호 6자리", text: $code)
                .textContentType(.oneTimeCode).keyboardType(.numberPad)
            Text("인증번호는 \(proof.expires.formatted(date: .omitted, time: .shortened))까지 유효합니다.")
                .font(.footnote).foregroundStyle(.secondary)
            Button("다른 이메일 사용 또는 다시 받기") {
                self.proof = nil
                code = ""
            }
        } else {
            TextField("이메일", text: $email).textContentType(.emailAddress).keyboardType(.emailAddress)
            Button("인증번호 받기", action: request).frame(minHeight: 44)
        }
    }
}

struct LoginView: View {
    @EnvironmentObject private var account: AccountModel
    private enum Stage { case login, mail, invite, help }
    @State private var stage = Stage.login
    @State private var options: MembershipOptions?
    @State private var identifier = ""
    @State private var password = ""
    @State private var confirmation = ""
    @State private var email = ""
    @State private var invitation = ""
    @State private var proof: Verification?
    @State private var code = ""
    @State private var busy = false
    @State private var errorText = ""

    private var heading: String {
        switch stage {
        case .login: return "SOMA 로그인"
        case .mail: return "이메일로 가입"
        case .invite: return "초대로 가입"
        case .help: return "로그인 도움말"
        }
    }

    private func go(_ newStage: Stage) {
        identifier = ""
        password = ""
        confirmation = ""
        email = ""
        invitation = ""
        code = ""
        proof = nil
        errorText = ""
        account.notice = nil
        stage = newStage
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        errorText = ""
        account.notice = nil
        Task { @MainActor in
            defer { busy = false }
            do { try await action() } catch { errorText = userMessage(error) }
        }
    }

    private func join() {
        run {
            let methods = try await account.service().options()
            options = methods
            if methods.email { go(.mail) }
            else if methods.invite { go(.invite) }
            else { throw ServiceFailure.rejected("signup_closed") }
        }
    }

    private func authenticate() {
        run {
            if stage != .login && password != confirmation { throw Notice("비밀번호 확인이 일치하지 않습니다.") }
            let method: SignInMethod
            switch stage {
            case .login: method = .login
            case .mail:
                guard let proof else { throw Notice("먼저 이메일 인증번호를 받으세요.") }
                method = .registration(proof, code: code)
            case .invite: method = .invitation(secret: invitation, email: email)
            case .help: return
            }
            let member = try await account.service().signIn(stage == .mail ? email : identifier,
                                                            password: password, method: method)
            password = ""
            confirmation = ""
            invitation = ""
            proof = nil
            code = ""
            try account.saveLogin(member)
        }
    }

    @ViewBuilder
    private var controls: some View {
        if stage == .help {
            Text("가입할 때 사용한 이메일이나 아이디로 로그인하세요. 초대 계정은 이메일을 인증한 뒤 이메일로도 로그인할 수 있습니다.")
            Text("현재 비밀번호 재설정은 지원하지 않습니다. 이 기기에 따로 보관한 기록은 로그인 없이 열 수 있습니다.")
                .foregroundStyle(.secondary)
        } else {
            if stage == .mail {
                MailChallenge(email: $email, proof: $proof, code: $code) {
                    run { proof = try await account.service().challenge(email) }
                }
            } else {
                TextField(stage == .login ? "아이디 또는 이메일" : "아이디", text: $identifier)
                    .textContentType(.username).keyboardType(.asciiCapable)
                if stage == .invite {
                    TextField("이메일 선택 입력", text: $email).textContentType(.emailAddress).keyboardType(.emailAddress)
                    SecureField("초대 코드", text: $invitation)
                }
            }
            if stage != .mail || proof != nil {
                SecureField("비밀번호", text: $password).textContentType(stage == .login ? .password : .newPassword)
                if stage != .login {
                    SecureField("비밀번호 확인", text: $confirmation).textContentType(.newPassword)
                    Text("12자 이상, 72바이트 이내").font(.footnote).foregroundStyle(.secondary)
                }
            }
            if !errorText.isEmpty { Problem(errorText) }
            if busy { ProgressView().frame(maxWidth: .infinity) }
            if stage != .mail || proof != nil {
                Button(stage == .login ? "로그인" : "계정 만들기", action: authenticate).buttonStyle(MainButton())
            }
            if stage == .login {
                HStack {
                    Button("계정 만들기", action: join)
                    Spacer()
                    Button("로그인 도움말") { go(.help) }
                }.frame(minHeight: 44)
            } else if options?.email == true && options?.invite == true {
                Button(stage == .mail ? "초대 코드로 가입" : "이메일로 가입") { go(stage == .mail ? .invite : .mail) }
                    .frame(minHeight: 44)
            }
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Label("PARSE", systemImage: "doc.viewfinder")
                        .font(.headline).foregroundStyle(Color.parseAccent)
                    Text(heading).font(.largeTitle.bold()).foregroundStyle(Color.parseInk)
                    if stage == .login {
                        Text("원본은 iPhone에 남습니다. 확인한 요약만 선택해 계정에 보관하세요.")
                            .foregroundStyle(.secondary)
                    }
                    if let notice = account.notice { Text(notice).font(.callout) }
                    controls
                }
                .textFieldStyle(.roundedBorder)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .padding(.horizontal, 24).padding(.vertical, 28)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(Color.parsePaper.ignoresSafeArea())
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if stage == .login {
                        Button("기기에서 계속") { account.notice = nil; account.cancelLogin() }.disabled(busy)
                    } else {
                        Button("뒤로") { go(.login) }.disabled(busy)
                    }
                }
            }
            .disabled(busy)
        }
    }
}

struct AccountView: View {
    @EnvironmentObject private var account: AccountModel
    @State private var email = ""
    @State private var proof: Verification?
    @State private var code = ""
    @State private var errorText = ""
    @State private var busy = false
    @State private var confirmAll = false

    private func confirm(_ member: Session) {
        guard !busy else { return }
        busy = true
        errorText = ""
        Task { @MainActor in
            defer { busy = false }
            do {
                let service = try account.service()
                if let proof {
                    let linked = try await service.link(member, challenge: proof, code: code)
                    try account.update(linked, original: member)
                    self.proof = nil
                    code = ""
                } else {
                    let challenge = try await service.challenge(email, session: member)
                    if account.session == member { proof = challenge }
                }
            } catch ServiceFailure.expired { account.expire(member) }
            catch { errorText = userMessage(error) }
        }
    }

    private func logout(_ member: Session, all: Bool) {
        guard !busy else { return }
        busy = true
        Task { await account.logout(member, all: all); busy = false }
    }

    var body: some View {
        NavigationStack {
            Form {
                if let member = account.session {
                    Section {
                        Label(member.identifier, systemImage: "person.crop.circle").font(.headline)
                        if let email = member.email, email != member.identifier { Text(email) }
                        Text(member.status).foregroundStyle(.secondary)
                    } footer: {
                        Text("로그아웃해도 기기 원본과 초안은 지워지지 않습니다. 같은 계정으로 다시 로그인하면 열 수 있습니다.")
                    }
                    if !member.emailVerified {
                        Section("이메일 인증") {
                            MailChallenge(email: $email, proof: $proof, code: $code) { confirm(member) }
                            if proof != nil { Button("이메일 연결") { confirm(member) } }
                            if !errorText.isEmpty { Problem(errorText) }
                        }
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .onAppear { email = member.email ?? "" }
                    }
                    if busy { ProgressView() }
                    Section {
                        Button("이 기기에서 로그아웃", role: .destructive) { logout(member, all: false) }
                        Button("모든 기기에서 로그아웃", role: .destructive) { confirmAll = true }
                    }
                    .confirmationDialog("다른 SOMA 앱과 모든 기기에서도 로그아웃합니다.", isPresented: $confirmAll,
                                        titleVisibility: .visible) {
                        Button("모두 로그아웃", role: .destructive) { logout(member, all: true) }
                        Button("취소", role: .cancel) {}
                    }
                }
            }
            .navigationTitle("SOMA 계정 관리")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("완료") { account.panel = nil } } }
            .disabled(busy)
        }
        .interactiveDismissDisabled(busy)
    }
}
