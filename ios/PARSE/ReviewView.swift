import SwiftUI
import UniformTypeIdentifiers

struct ReviewView: View {
    let shelf: Shelf
    let duplicate: Bool
    let refresh: () -> Void
    @EnvironmentObject private var account: AccountModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var document: ReviewDocument
    @State private var originals: [OriginalFile] = []
    @State private var inspected = false
    @State private var comparing = false
    @State private var loading = true
    @State private var recognitionFailed = false
    @State private var modified = false
    @State private var removed = false
    @State private var problem = ""
    @State private var storageError = ""
    @State private var feedback = ""
    @State private var export = false
    @State private var delete = false
    @State private var confirm = false

    init(document: ReviewDocument, shelf: Shelf, duplicate: Bool, refresh: @escaping () -> Void) {
        _document = State(initialValue: document)
        self.shelf = shelf
        self.duplicate = duplicate
        self.refresh = refresh
    }

    private func prepare() async {
        loading = true
        recognitionFailed = false
        problem = ""
        defer { loading = false }
        do {
            let record = document
            let inputs = try await Task.detached(priority: .userInitiated) { [shelf] in
                try shelf.checkedFiles(for: record)
            }.value
            guard !Task.isCancelled, !removed else { return }
            originals = inputs
            if document.recognized == nil {
                do {
                    let text = try await Task.detached(priority: .userInitiated) { try Intake.text(inputs) }.value
                    guard !Task.isCancelled, !removed else { return }
                    document.recognized = text
                    if document.corrected.isEmpty { document.corrected = text }
                    persist()
                } catch {
                    recognitionFailed = true
                    problem = "글자를 인식하지 못했습니다. 다시 시도하거나 원본과 대조해 직접 입력하세요."
                }
            }
        } catch { problem = Shelf.invalid.text }
    }

    private func persist() {
        guard !removed else { return }
        do {
            try shelf.replace(document)
            modified = false
            storageError = ""
        } catch {
            modified = true
            storageError = "변경 사항을 저장하지 못했습니다. 기기 저장 공간을 확인한 뒤 다시 시도하세요."
        }
    }

    private func approve() {
        do {
            guard inspected, !originals.isEmpty else { throw Notice("먼저 원본을 열어 내용을 대조하세요.") }
            var verified = document
            try verified.approve()
            try shelf.replace(verified)
            document = verified
            problem = ""
            storageError = ""
            modified = false
        } catch { problem = userMessage(error) }
    }

    private func remove() {
        do {
            try shelf.remove(document.id)
            removed = true
            refresh()
            dismiss()
        } catch { problem = "문서를 삭제하지 못했습니다. 기기 상태를 확인하세요." }
    }

    private var source: some View {
        Section {
            if duplicate { Text("같은 원본의 기존 문서를 열었습니다.").font(.callout).foregroundStyle(.secondary) }
            if loading { ProgressView(document.recognized == nil ? "기기에서 글자 인식 중" : "원본 확인 중") }
            if !problem.isEmpty { Problem(problem) }
            if !storageError.isEmpty {
                Problem(storageError)
                Button("다시 저장", action: persist)
            }
            if !originals.isEmpty {
                Button { comparing = true } label: {
                    Label(inspected ? "원본 다시 보기" : "원본 대조하기", systemImage: "doc.viewfinder")
                        .font(.headline).frame(minHeight: 36)
                }
                if recognitionFailed {
                    Button("다시 인식") { Task { await prepare() } }
                    Button("직접 입력") {
                        document.recognized = ""
                        recognitionFailed = false
                        problem = ""
                        persist()
                    }
                }
            }
            if document.recognized != nil && !loading {
                if document.recognized?.trimmed.isEmpty == true {
                    Text("인식한 글이 없습니다. 원본을 보며 직접 입력할 수 있습니다.")
                        .font(.callout).foregroundStyle(.secondary)
                }
                DisclosureGroup("인식한 글 확인 및 수정") {
                    TextEditor(text: $document.corrected)
                        .frame(minHeight: 190).accessibilityLabel("검수 본문")
                }
                if !feedback.isEmpty { Text(feedback).font(.callout) }
            }
        } header: {
            Text(document.approval == nil ? "검수 중" : "검수 완료")
        } footer: {
            if !modified && !loading && !originals.isEmpty {
                Text("변경 사항은 기기에 저장됩니다. 처음 인식한 글은 원본과 함께 남습니다.")
            }
        }
    }

    @ViewBuilder
    private var completion: some View {
        if let approval = document.approval, let result = try? document.exportText(), !modified {
            Section {
                Label("기기에 검수 결과를 저장했습니다.", systemImage: "checkmark.circle.fill")
                    .foregroundStyle(Color.parseAccent)
                if let date = SOMA.instant(approval.eventTime) {
                    Text(date.formatted(date: .long, time: .shortened)).font(.footnote).foregroundStyle(.secondary)
                }
                Button {
                    do { try account.preview(document, shelf: shelf) }
                    catch { problem = userMessage(error) }
                } label: {
                    Label(account.session == nil ? "로그인 후 요약 확인" : "SOMA에 검수 요약 보관", systemImage: "tray.and.arrow.down")
                }.buttonStyle(MainButton())
                Button { export = true } label: { Label("검수 요약을 파일로 저장", systemImage: "folder") }
                ShareLink(item: result) { Label("검수 요약 공유", systemImage: "square.and.arrow.up") }
            } footer: {
                Text("저장하거나 공유하는 요약에는 원본과 본문이 포함되지 않습니다. 수정하면 다시 확정해야 합니다.")
            }
            .fileExporter(isPresented: $export, document: ExportFile(text: result), contentType: .plainText,
                          defaultFilename: "PARSE 검수 요약") { outcome in
                switch outcome {
                case .success: feedback = "검수 요약을 저장했습니다."
                case .failure: problem = "파일을 저장하지 못했습니다. 저장 위치와 공간을 확인하세요."
                }
            }
        } else {
            Section {
                if let error = validationError { Text(error).font(.callout).foregroundStyle(.secondary) }
                if !inspected {
                    Button("원본 대조하기") { comparing = true }
                } else {
                    Button("검수 확정") { confirm = true }.buttonStyle(MainButton())
                        .disabled(validationError != nil || modified).opacity(validationError == nil && !modified ? 1 : 0.5)
                }
            } footer: {
                Text("확정한 결과는 기기에 남습니다. SOMA에 보관하려면 다음 단계에서 직접 선택하세요.")
            }
            .confirmationDialog("원본과 대조한 검수 결과를 이 기기에 저장할까요?", isPresented: $confirm,
                                titleVisibility: .visible) {
                Button("검수 확정", action: approve)
                Button("취소", role: .cancel) {}
            }
        }
    }

    private var validationError: String? {
        do { _ = try document.fields.summary(); return nil }
        catch { return userMessage(error) }
    }

    var body: some View {
        Form {
            source
            if !loading && !originals.isEmpty && document.recognized != nil {
                ReviewForm(fields: $document.fields)
                completion
                if document.approvals.count > 1 {
                    Section("이전 검수 이력") {
                        ForEach(document.approvals.indices.reversed(), id: \.self) { i in
                            let version = document.approvals[i]
                            if let date = SOMA.instant(version.eventTime), let facts = try? version.fields.summary() {
                                DisclosureGroup(date.formatted(date: .abbreviated, time: .shortened)) {
                                    ForEach(facts.details, id: \.self) { value in Text(value).font(.callout) }
                                    Text(version.corrected).font(.callout).textSelection(.enabled)
                                }
                            }
                        }
                    }
                }
            }
            Section {
                Button("이 기기에서 문서 삭제", role: .destructive) { delete = true }.disabled(loading)
            }
        }
        .navigationTitle("문서 검수").navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .navigationBarBackButtonHidden(modified)
        .toolbar {
            if !originals.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("원본 보기") { comparing = true }
                }
            }
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("완료") { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
            }
        }
        .sheet(isPresented: $comparing) {
            OriginalView(inputs: originals, recognized: document.recognized ?? "", inspected: $inspected)
        }
        .confirmationDialog("원본과 초안, 검수 이력을 이 기기에서 삭제할까요?", isPresented: $delete,
                            titleVisibility: .visible) {
            Button("기기 문서 삭제", role: .destructive, action: remove)
            Button("취소", role: .cancel) {}
        } message: {
            Text("삭제하면 되돌릴 수 없습니다. SOMA에 따로 보관한 요약은 유지됩니다.")
        }
        .task { await prepare() }
        .onChange(of: document) { _, _ in
            feedback = ""
            if !recognitionFailed { problem = "" }
            persist()
        }
        .onChange(of: phase) { _, next in if next != .active && modified { persist() } }
        .onDisappear {
            if modified { persist() }
            refresh()
        }
    }
}
