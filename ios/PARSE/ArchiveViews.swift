import SwiftUI

struct PreviewView: View {
    @EnvironmentObject private var account: AccountModel
    let preview: Preview
    @State private var busy = false
    @State private var errorText = ""
    @State private var success: String?

    private func send() {
        guard !busy, success == nil, let member = account.session, member.account == preview.account else { return }
        busy = true
        errorText = ""
        Task { @MainActor in
            defer { busy = false }
            do {
                let unchanged = try await account.service().save(preview, session: member)
                guard account.session == member else { return }
                success = unchanged ? "같은 요약이 이미 보관돼 있습니다." : "검수 요약을 내 계정에 보관했습니다."
            } catch ServiceFailure.expired { account.expire(member) }
            catch { errorText = userMessage(error) }
        }
    }

    var body: some View {
        NavigationStack {
            List {
                Section("저장할 계정") {
                    Label(preview.login, systemImage: "person.crop.circle")
                }
                Section(preview.summary.title ?? "검수 요약") {
                    ForEach(preview.summary.details, id: \.self) { value in Text(value) }
                    if let date = SOMA.instant(preview.eventTime) {
                        LabeledContent("검수 시각", value: date.formatted(date: .abbreviated, time: .shortened))
                    }
                }
                Section {
                    Label("위 요약과 검수 시각만 저장합니다. 원본과 인식한 글, 수정한 본문은 기기에 남습니다.",
                          systemImage: "lock.shield").font(.callout).foregroundStyle(.secondary)
                    if preview.shelf.owner == nil {
                        Text("원본은 로그아웃한 뒤 기기 기록에서 다시 열 수 있습니다.").font(.footnote)
                    }
                    if let success {
                        Label(success, systemImage: "checkmark.circle.fill").foregroundStyle(Color.parseAccent)
                    } else {
                        if !errorText.isEmpty { Problem(errorText) }
                        if busy { ProgressView("저장 중") }
                        else { Button("내 계정에 보관", action: send).buttonStyle(MainButton()) }
                    }
                }
            }
            .navigationTitle("저장할 내용 확인")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) {
                Button(success == nil ? "취소" : "완료") { account.panel = nil }.disabled(busy)
            } }
        }
        .interactiveDismissDisabled(busy)
    }
}

struct CloudLibrary: View {
    @EnvironmentObject private var account: AccountModel
    @State private var group = RecordGroup.review
    @State private var items: [ArchiveItem] = []
    @State private var after: String?
    @State private var busy = false
    @State private var errorText = ""
    @State private var generation = UUID()

    private func load(next: Bool) async {
        guard let member = account.session else { return }
        let token = UUID()
        generation = token
        let selected = group
        let cursor = next ? after : nil
        busy = true
        errorText = ""
        if !next { items = []; after = nil }
        defer { if generation == token { busy = false } }
        do {
            let page = try await account.service().list(selected, after: cursor, session: member)
            guard !Task.isCancelled, generation == token, selected == group, account.session == member else { return }
            items.append(contentsOf: page.records)
            after = page.after
        } catch ServiceFailure.expired { account.expire(member) }
        catch {
            if generation == token && !Task.isCancelled { errorText = userMessage(error) }
        }
    }

    var body: some View {
        NavigationStack {
            Group {
                if let member = account.session {
                    List {
                        Section {
                            Picker("문서 종류", selection: $group) {
                                ForEach(RecordGroup.allCases) { kind in Text(kind.label).tag(kind) }
                            }.pickerStyle(.segmented)
                        } footer: {
                            Text("\(member.identifier) 계정의 기록입니다. 원본은 이 기기에서만 확인할 수 있습니다.")
                        }
                        if !errorText.isEmpty {
                            Section {
                                Problem(errorText)
                                Button("다시 불러오기") { Task { await load(next: after != nil) } }
                            }
                        }
                        if items.isEmpty && after == nil && !busy && errorText.isEmpty {
                            ContentUnavailableView(group == .review ? "보관한 요약이 없습니다" : "이전 문서가 없습니다",
                                                   systemImage: "tray")
                        }
                        ForEach(items) { item in
                            DisclosureGroup {
                                ForEach(item.facts, id: \.self) { fact in Text(fact).font(.callout).textSelection(.enabled) }
                            } label: {
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(item.title).font(.headline)
                                    Text(item.timestamp.formatted(date: .long, time: .shortened)).font(.subheadline)
                                        .foregroundStyle(.secondary)
                                }.padding(.vertical, 4)
                            }
                        }
                        if busy { ProgressView("기록 확인 중") }
                        else if after != nil && errorText.isEmpty {
                            Button("더 불러오기") { Task { await load(next: true) } }
                        }
                    }
                    .task(id: group) { await load(next: false) }
                    .refreshable { await load(next: false) }
                    .onDisappear { generation = UUID(); items = []; after = nil }
                } else {
                    ContentUnavailableView {
                        Label("내 계정의 보관함", systemImage: "tray")
                    } description: {
                        Text("로그인하면 직접 보관한 요약과 이전 문서를 확인할 수 있습니다.")
                    } actions: {
                        Button("SOMA 로그인") { account.panel = .login }.buttonStyle(.borderedProminent)
                    }
                }
            }
            .navigationTitle("SOMA 보관함")
        }
    }
}
