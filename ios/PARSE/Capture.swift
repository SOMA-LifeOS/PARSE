import SwiftUI
import UniformTypeIdentifiers
import Vision
import VisionKit
import PDFKit
import ImageIO

enum Intake {
    static let unsupported = Notice("원본을 열 수 없습니다. 사진이나 잠금이 없는 PDF, UTF-8 텍스트를 선택하세요.")
    static let large = Notice("한 문서는 최대 12쪽, 30MB까지 가져올 수 있습니다.")

    static func read(_ url: URL) throws -> [OriginalFile] {
        let securityScope = url.startAccessingSecurityScopedResource()
        defer { if securityScope { url.stopAccessingSecurityScopedResource() } }
        let info = try url.resourceValues(forKeys: [.contentTypeKey, .fileSizeKey])
        guard (info.fileSize ?? 0) <= Shelf.maxBytes else { throw large }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        guard let data = try handle.read(upToCount: Shelf.maxBytes + 1), !data.isEmpty else { throw unsupported }
        guard data.count <= Shelf.maxBytes else { throw large }
        let kind: OriginalFile.Kind
        if info.contentType?.conforms(to: .pdf) == true { kind = .pdf }
        else if info.contentType?.conforms(to: .plainText) == true { kind = .text }
        else { kind = .image }
        return [OriginalFile(kind: kind, bytes: data)]
    }

    static func validate(_ inputs: [OriginalFile]) throws {
        guard (1...Shelf.maxPages).contains(inputs.count),
              inputs.reduce(0, { $0 + $1.bytes.count }) <= Shelf.maxBytes else { throw large }
        for file in inputs {
            switch file.kind {
            case .text:
                guard file.bytes.count <= 512_000, let text = String(data: file.bytes, encoding: .utf8),
                      !text.trimmed.isEmpty else { throw Notice("비어 있지 않은 UTF-8 텍스트를 512KB 이내로 선택하세요.") }
            case .pdf:
                guard inputs.count == 1, let pdf = pdfDocument(file.bytes), !pdf.isEncrypted || pdf.isUnlocked,
                      pdf.numberOfPages > 0 else { throw unsupported }
                guard pdf.numberOfPages <= Shelf.maxPages else { throw large }
            case .image:
                guard let source = CGImageSourceCreateWithData(file.bytes as CFData, nil),
                      CGImageSourceGetCount(source) > 0 else { throw unsupported }
            }
        }
    }

    static func pdfDocument(_ data: Data) -> CGPDFDocument? {
        guard let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGPDFDocument(provider)
    }

    static func image(_ data: Data) throws -> CGImage {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { throw unsupported }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2800
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { throw unsupported }
        return image
    }

    private static func render(_ page: CGPDFPage) throws -> CGImage {
        let bounds = page.getBoxRect(.mediaBox)
        guard bounds.width.isFinite, bounds.height.isFinite, bounds.width > 0, bounds.height > 0 else { throw unsupported }
        let scale = 2400 / max(bounds.width, bounds.height)
        let size = CGSize(width: max(1, (bounds.width * scale).rounded()), height: max(1, (bounds.height * scale).rounded()))
        let rect = CGRect(origin: .zero, size: size)
        guard let canvas = CGContext(data: nil, width: Int(size.width), height: Int(size.height),
                                    bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                    bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { throw unsupported }
        canvas.setFillColor(gray: 1, alpha: 1)
        canvas.fill(rect)
        canvas.concatenate(page.getDrawingTransform(.mediaBox, rect: rect, rotate: 0, preserveAspectRatio: true))
        canvas.drawPDFPage(page)
        guard let image = canvas.makeImage() else { throw unsupported }
        return image
    }

    private static func recognize(_ image: CGImage) throws -> String {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true
        let languages = try request.supportedRecognitionLanguages()
        let supported = ["ko-KR", "en-US"].filter { languages.contains($0) }
        if !supported.isEmpty { request.recognitionLanguages = supported }
        try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
        return (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }.joined(separator: "\n")
    }

    static func text(_ inputs: [OriginalFile]) throws -> String {
        try validate(inputs)
        var pages: [String] = []
        for file in inputs {
            try Task.checkCancellation()
            switch file.kind {
            case .text:
                guard let text = String(data: file.bytes, encoding: .utf8) else { throw unsupported }
                pages.append(text)
            case .image:
                let part = try autoreleasepool { try recognize(image(file.bytes)) }
                pages.append(part)
            case .pdf:
                guard let pdf = pdfDocument(file.bytes) else { throw unsupported }
                for number in 1...pdf.numberOfPages {
                    try Task.checkCancellation()
                    guard let page = pdf.page(at: number) else { throw unsupported }
                    let part = try autoreleasepool { try recognize(render(page)) }
                    pages.append(part)
                }
            }
        }
        return pages.joined(separator: "\n\n")
    }
}

struct CameraCapture: UIViewControllerRepresentable {
    let finish: (Result<[OriginalFile], Error>?) -> Void

    func makeUIViewController(context: Context) -> VNDocumentCameraViewController {
        let scanner = VNDocumentCameraViewController()
        scanner.delegate = context.coordinator
        return scanner
    }
    func updateUIViewController(_ controller: VNDocumentCameraViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(finish: finish) }

    final class Coordinator: NSObject, VNDocumentCameraViewControllerDelegate {
        private let finish: (Result<[OriginalFile], Error>?) -> Void
        init(finish: @escaping (Result<[OriginalFile], Error>?) -> Void) { self.finish = finish }

        func documentCameraViewControllerDidCancel(_ controller: VNDocumentCameraViewController) { finish(nil) }
        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFailWithError error: Error) {
            finish(.failure(Notice("카메라를 열 수 없습니다. 설정에서 카메라 권한을 확인하거나 사진을 선택하세요.")))
        }
        func documentCameraViewController(_ controller: VNDocumentCameraViewController,
                                          didFinishWith scan: VNDocumentCameraScan) {
            guard (1...Shelf.maxPages).contains(scan.pageCount) else { finish(.failure(Intake.large)); return }
            var files: [OriginalFile] = []
            var size = 0
            for page in 0..<scan.pageCount {
                let data = autoreleasepool { scan.imageOfPage(at: page).jpegData(compressionQuality: 0.95) }
                guard let data else { finish(.failure(Intake.unsupported)); return }
                size += data.count
                guard size <= Shelf.maxBytes else { finish(.failure(Intake.large)); return }
                files.append(OriginalFile(kind: .image, bytes: data))
            }
            finish(.success(files))
        }
    }
}

private struct PageViewer: UIViewRepresentable {
    let file: OriginalFile

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.displayMode = .singlePageContinuous
        view.displayDirection = .vertical
        if file.kind == .pdf {
            view.document = PDFDocument(data: file.bytes)
        } else if let image = try? Intake.image(file.bytes), let page = PDFPage(image: UIImage(cgImage: image)) {
            let pdf = PDFDocument()
            pdf.insert(page, at: 0)
            view.document = pdf
        }
        return view
    }
    func updateUIView(_ view: PDFView, context: Context) {}
}

struct OriginalView: View {
    let inputs: [OriginalFile]
    let recognized: String
    @Binding var inspected: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var index = 0
    @State private var showRecognition = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 10) {
                Picker("대조할 자료", selection: $showRecognition) {
                    Text("원본").tag(false)
                    Text("처음 인식한 글").tag(true)
                }.pickerStyle(.segmented).padding(.horizontal)
                if showRecognition {
                    ScrollView {
                        Text(recognized.isEmpty ? "인식된 글이 없습니다." : recognized)
                            .textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding()
                    }
                } else if inputs.indices.contains(index) {
                    let file = inputs[index]
                    if file.kind == .text {
                        ScrollView {
                            Text(String(decoding: file.bytes, as: UTF8.self)).textSelection(.enabled)
                                .frame(maxWidth: .infinity, alignment: .leading).padding()
                        }
                    } else {
                        PageViewer(file: file).id(index)
                        if inputs.count > 1 {
                            Stepper("\(index + 1) / \(inputs.count)쪽", value: $index, in: 0...(inputs.count - 1))
                                .padding(.horizontal)
                        }
                    }
                }
                Button("원본 대조 완료") { inspected = true; dismiss() }.buttonStyle(MainButton()).padding(.horizontal)
            }
            .padding(.bottom)
            .navigationTitle("원본 대조").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("닫기") { dismiss() } } }
        }
    }
}
