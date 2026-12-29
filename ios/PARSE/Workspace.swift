import SwiftUI
import PhotosUI
import VisionKit
import UniformTypeIdentifiers

struct Workspace: View {
    let owner: UUID?
    @EnvironmentObject private var account: AccountModel
    @State private var shelf: Shelf?
    @State private var issue = ""

    private func openShelf() {
        do {
            let base = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                                   appropriateFor: nil, create: true)
            shelf = try Shelf(base: base, owner: owner)
            issue = ""
        } catch { issue = userMessage(error) }
    }

    var body: some View {
        TabView {
            Group {
                if let shelf { LibraryView(shelf: shelf) }
                else if !issue.isEmpty {
                    VStack(spacing: 18) { Problem(issue); Button("다시 열기", action: openShelf) }.padding()
                } else { ProgressView("보관함 여는 중") }
            }
            .tabItem { Label("검수", systemImage: "doc.text.viewfinder") }
            CloudLibrary().tabItem { Label("보관함", systemImage: "tray") }
            NavigationStack {
                List {
                    Section {
                        Button { account.panel = account.session == nil ? .login : .account } label: {
                            HStack(spacing: 14) {
                                Image(systemName: "person.crop.circle").font(.title)
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(account.session == nil ? "SOMA 로그인" : "SOMA 계정 관리").font(.headline)
                                    Text(account.session?.identifier ?? "이 기기에서 사용 중")
                                        .font(.subheadline).foregroundStyle(.secondary)
                                }
                                Spacer()
                                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.tertiary)
                            }.frame(minHeight: 54)
                        }.foregroundStyle(Color.parseInk)
                    } footer: {
                        Text("로그인 전 기록과 계정별 기록은 따로 보관합니다. 이전 작업은 같은 계정으로 돌아가면 다시 열 수 있습니다.")
                    }
                    Section("보관 및 인식") {
                        Label("이 기기에서 글자 인식", systemImage: "text.viewfinder")
                        Text("원본, 인식한 글과 검수 이력은 iPhone에만 저장됩니다. 앱을 삭제하기 전에 필요한 검수 결과를 파일로 저장하세요.")
                            .font(.callout)
                        Text("계정에는 직접 선택한 요약만 저장됩니다. 이 기기의 문서를 삭제해도 보관한 요약은 남습니다.")
                            .font(.callout)
                    }
                }.navigationTitle("설정")
            }.tabItem { Label("설정", systemImage: "gearshape") }
        }
        .task { openShelf() }
    }
}

private struct LibraryView: View {
    let shelf: Shelf
    @EnvironmentObject private var account: AccountModel
    @State private var documents: [ReviewDocument] = []
    @State private var active: ReviewDocument?
    @State private var pick: [PhotosPickerItem] = []
    @State private var camera = false
    @State private var chooseFile = false
    @State private var busy = false
    @State private var errorText = ""
    @State private var unreadable = 0
    @State private var duplicate = false

    private func reload() {
        do {
            let index = try shelf.index()
            documents = index.documents
            unreadable = index.unreadable
        } catch { errorText = userMessage(error) }
    }

    private func receive(_ work: @escaping () async throws -> [OriginalFile]) {
        guard !busy else { return }
        busy = true
        errorText = ""
        Task { @MainActor in
            defer { busy = false }
            do {
                let files = try await work()
                guard shelf.owner == account.session?.account else { return }
                let result = try await Task.detached(priority: .userInitiated) { [shelf] in
                    try Intake.validate(files)
                    return try shelf.insert(files)
                }.value
                guard shelf.owner == account.session?.account else { return }
                reload()
                duplicate = result.existing
                active = result.record
            } catch { errorText = userMessage(error) }
        }
    }

    private var acquisition: some View {
        VStack(alignment: .leading, spacing: 16) {
            if VNDocumentCameraViewController.isSupported {
                Button { camera = true } label: {
                    Label("문서 스캔", systemImage: "doc.viewfinder")
                }.buttonStyle(MainButton())
            }
            HStack(spacing: 16) {
                PhotosPicker(selection: $pick, maxSelectionCount: Shelf.maxPages, selectionBehavior: .ordered,
                             matching: .images, preferredItemEncoding: .current) {
                    Label("사진 선택", systemImage: "photo.on.rectangle").frame(maxWidth: .infinity, minHeight: 44)
                }
                Divider().frame(height: 24)
                Button { chooseFile = true } label: {
                    Label("파일 열기", systemImage: "folder").frame(maxWidth: .infinity, minHeight: 44)
                }
            }.font(.callout.weight(.semibold)).buttonStyle(.borderless)
            if busy { ProgressView("원본 보관 중") }
            if !errorText.isEmpty { Problem(errorText) }
        }
        .disabled(busy)
        .padding(.vertical, 4)
        .onChange(of: pick) { _, items in
            guard !items.isEmpty else { return }
            pick = []
            receive {
                var files: [OriginalFile] = []
                var size = 0
                for item in items {
                    guard let bytes = try await item.loadTransferable(type: Data.self) else { throw Intake.unsupported }
                    size += bytes.count
                    guard size <= Shelf.maxBytes else { throw Intake.large }
                    files.append(OriginalFile(kind: .image, bytes: bytes))
                }
                return files
            }
        }
        .fileImporter(isPresented: $chooseFile, allowedContentTypes: [.pdf, .image, .plainText]) { result in
            receive {
                let url = try result.get()
                return try await Task.detached(priority: .userInitiated) { try Intake.read(url) }.value
            }
        }
        .fullScreenCover(isPresented: $camera) {
            CameraCapture { result in
                camera = false
                if let result { receive { try result.get() } }
            }.ignoresSafeArea()
        }
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    acquisition
                } footer: {
                    Text("이미지, PDF, 텍스트를 가져옵니다. 최대 12쪽, 30MB까지 이 기기에서 인식합니다.")
                }
                Section {
                    if unreadable > 0 { Problem("문서 \(unreadable)건을 열 수 없습니다. 기기의 원본은 유지됩니다.") }
                    if documents.isEmpty && unreadable == 0 {
                        ContentUnavailableView("아직 문서가 없습니다", systemImage: "doc.text",
                                               description: Text("원본을 가져오면 검수 중인 초안과 확정한 문서를 여기서 다시 열 수 있습니다."))
                    }
                    ForEach(documents) { document in
                        Button {
                            duplicate = false
                            active = document
                        } label: {
                            HStack(spacing: 12) {
                                Image(systemName: document.fields.kind.icon).font(.title3).foregroundStyle(Color.parseAccent)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(document.title).font(.headline).lineLimit(2)
                                    Text(document.created.formatted(date: .abbreviated, time: .shortened))
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer()
                                Text(document.approval == nil ? "검수 중" : "검수 완료")
                                    .font(.caption.weight(.medium)).foregroundStyle(Color.parseAccent)
                                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.tertiary)
                            }.frame(minHeight: 52)
                        }.buttonStyle(.plain).disabled(busy)
                    }
                } header: {
                    Text(account.session.map { "\($0.identifier) · 기기 문서" } ?? "이 기기의 문서")
                }
            }
            .scrollContentBackground(.hidden).background(Color.parsePaper)
            .navigationTitle("문서 검수")
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { account.panel = account.session == nil ? .login : .account } label: {
                        Label("SOMA 계정", systemImage: "person.crop.circle").font(.title3)
                    }.disabled(busy)
                }
            }
            .onAppear(perform: reload)
            .navigationDestination(item: $active) { doc in
                ReviewView(document: doc, shelf: shelf, duplicate: duplicate, refresh: reload)
            }
        }
    }
}
