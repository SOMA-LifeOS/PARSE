import SwiftUI
import UniformTypeIdentifiers

struct ExportFile: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText] }
    let text: String

    init(text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents,
              let value = String(data: data, encoding: .utf8) else { throw Intake.unsupported }
        text = value
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

struct ReviewForm: View {
    @Binding var fields: ReviewFields

    private func line(_ title: String, _ value: Binding<String>, _ hint: String = "선택 입력",
                      keyboard: UIKeyboardType = .default) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.subheadline.weight(.medium))
            TextField(title, text: value, prompt: Text(hint))
                .keyboardType(keyboard).autocorrectionDisabled().textInputAutocapitalization(.never)
        }.padding(.vertical, 3)
    }

    private var receipt: some View {
        Section {
            line("판매처", $fields.merchant, "가게 이름")
            line("거래 날짜", $fields.issuedOn, "2026-01-31", keyboard: .numbersAndPunctuation)
            line("거래 시각 · 한국 시간", $fields.issuedAt, "14:30 선택 입력", keyboard: .numbersAndPunctuation)
            line("합계 · 원", $fields.totalMinor, "결제한 금액", keyboard: .numbersAndPunctuation)
            line("품목 수", $fields.lineCount, keyboard: .numberPad)
        } header: {
            Text("영수증 요약")
        } footer: {
            Text("할인과 취소 금액을 확인하세요. 이 양식은 원화 영수증을 지원합니다.")
        }
    }

    private var nutrition: some View {
        Group {
            Section("상품과 기준량") {
                line("상품명", $fields.productName, "라벨에 적힌 이름")
                line("브랜드", $fields.brand)
                line("기준량", $fields.basisAmount, "0보다 큰 수", keyboard: .decimalPad)
                Picker("단위", selection: $fields.basisUnit) {
                    ForEach(ReviewFields.units, id: \.self) { unit in
                        let labels = ["serving": "회분", "portion": "인분", "pack": "팩"]
                        Text(labels[unit] ?? unit).tag(unit)
                    }
                }
            }
            Section("기준량당 영양성분") {
                ForEach(Nutrient.all) { field in
                    line("\(field.label) · \(field.unit)", Binding(
                        get: { fields.nutrients[field.id] ?? "" },
                        set: { fields.nutrients[field.id] = $0 }
                    ), field.required ? "필수 입력" : "선택 입력", keyboard: .decimalPad)
                }
            }
        }
    }

    private var general: some View {
        Section {
            line("판매처", $fields.merchant)
            line("상품명", $fields.productName)
            line("구매 수", $fields.purchaseCount, keyboard: .numberPad)
            line("상품 수", $fields.productCount, keyboard: .numberPad)
            line("영양 정보 수", $fields.nutritionCount, keyboard: .numberPad)
            line("섭취 수", $fields.consumptionCount, keyboard: .numberPad)
            line("가격 수", $fields.priceCount, keyboard: .numberPad)
        } header: {
            Text("확인한 정보")
        } footer: {
            Text("원본에서 확인한 항목만 입력하세요. 모르는 값은 비워 두세요.")
        }
    }

    var body: some View {
        Section {
            Picker("문서 종류", selection: $fields.kind) {
                ForEach(DocumentKind.allCases) { kind in Text(kind.label).tag(kind) }
            }.pickerStyle(.segmented)
        } footer: {
            Text("선택한 종류의 항목만 요약에 포함합니다.")
        }
        switch fields.kind {
        case .receipt: receipt
        case .nutrition: nutrition
        case .document: general
        }
    }
}
