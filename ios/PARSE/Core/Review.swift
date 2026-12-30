import Foundation
import CryptoKit

struct Notice: LocalizedError, Equatable {
    let text: String
    init(_ text: String) { self.text = text }
    var errorDescription: String? { text }
}

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }

    func matches(_ pattern: String) -> Bool {
        range(of: pattern, options: .regularExpression) != nil
    }

    func safeLabel(_ field: String, required: Bool = false) throws -> String? {
        let value = trimmed
        if value.isEmpty && !required { return nil }
        guard !value.isEmpty, value.utf16.count <= 240,
              value.rangeOfCharacter(from: .controlCharacters) == nil,
              !value.matches(#"(?i)(https?://|file:|content:|data:|base64,|bearer\s|sb_secret_|sb_publishable_|password\s*[:=]|(?:api[_ -]?key|token|secret)\s*[:=]|[a-z0-9+/=_-]{48,}|[\\/][^ ]+[\\/])"#)
        else { throw Notice("\(field) 항목에는 이름만 240자 이내로 입력하세요.") }
        return value
    }
}

enum Fingerprint {
    static func digest(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    static func encoded<T: Encodable>(_ value: T) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return digest(try encoder.encode(value))
    }
}

enum DocumentKind: String, Codable, Identifiable, CaseIterable {
    case receipt, nutrition, document
    var id: Self { self }
    var label: String {
        switch self {
        case .receipt: return "영수증"
        case .nutrition: return "영양 라벨"
        case .document: return "검수 문서"
        }
    }
    var icon: String {
        switch self {
        case .receipt: return "receipt"
        case .nutrition: return "leaf"
        case .document: return "doc.text"
        }
    }
}

struct Nutrient: Identifiable {
    let id: String
    let label: String
    let unit: String
    let required: Bool
    let parent: String?

    init(_ id: String, _ label: String, _ unit: String, required: Bool = true, partOf parent: String? = nil) {
        self.id = id
        self.label = label
        self.unit = unit
        self.required = required
        self.parent = parent
    }

    static let all = [
        Nutrient("calories_kcal", "열량", "kcal"), Nutrient("protein_grams", "단백질", "g"),
        Nutrient("carbs_grams", "탄수화물", "g"), Nutrient("fat_grams", "지방", "g"),
        Nutrient("sodium_mg", "나트륨", "mg"), Nutrient("saturated_fat_grams", "포화지방", "g", partOf: "fat_grams"),
        Nutrient("sugars_grams", "당류", "g", partOf: "carbs_grams"),
        Nutrient("fiber_grams", "식이섬유", "g", required: false),
        Nutrient("added_sugars_grams", "첨가당", "g", required: false, partOf: "sugars_grams"),
        Nutrient("trans_fat_grams", "트랜스지방", "g", required: false, partOf: "fat_grams"),
        Nutrient("cholesterol_mg", "콜레스테롤", "mg", required: false)
    ]
}

/// Local fields are editable even while incomplete. Never encode this type into a request.
struct ReviewFields: Codable, Equatable {
    var kind = DocumentKind.receipt
    var merchant = ""
    var issuedOn = ""
    var issuedAt = ""
    var totalMinor = ""
    var lineCount = ""
    var productName = ""
    var brand = ""
    var basisAmount = ""
    var basisUnit = "g"
    var nutrients: [String: String] = [:]
    var purchaseCount = ""
    var productCount = ""
    var nutritionCount = ""
    var consumptionCount = ""
    var priceCount = ""

    static let units = ["g", "mg", "kg", "ml", "L", "serving", "개", "portion", "pack"]

    func summary() throws -> Summary {
        var summary = Summary(schema: "parse.review.v1", type: kind.rawValue, verified: true)
        switch kind {
        case .receipt:
            summary.merchant = try merchant.safeLabel("판매처", required: true)
            let day = issuedOn.trimmed
            let calendar = DateFormatter()
            calendar.locale = Locale(identifier: "en_US_POSIX")
            calendar.calendar = Calendar(identifier: .gregorian)
            calendar.dateFormat = "yyyy-MM-dd"
            calendar.isLenient = false
            guard day.matches(#"^\d{4}-\d{2}-\d{2}$"#), let date = calendar.date(from: day),
                  calendar.string(from: date) == day else { throw Notice("거래 날짜를 2026-01-31 형식으로 확인하세요.") }
            summary.issuedOn = day
            if !issuedAt.trimmed.isEmpty {
                let time = issuedAt.trimmed
                guard time.matches(#"^(?:[01]\d|2[0-3]):[0-5]\d$"#) else { throw Notice("거래 시각을 14:30 형식으로 확인하세요.") }
                // This flow accepts Korean won receipts and local Korean trading time.
                summary.issuedAt = "\(day)T\(time):00+09:00"
            }
            guard totalMinor.trimmed.matches(#"^-?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)$"#) else {
                throw Notice("합계의 숫자와 천 단위 구분을 확인하세요.")
            }
            let amount = totalMinor.trimmed.replacingOccurrences(of: ",", with: "")
            guard amount.matches(#"^-?[0-9]{1,21}$"#) else { throw Notice("합계는 원 단위 정수로 입력하세요.") }
            summary.totalMinor = amount
            summary.currency = "KRW"
            summary.lineCount = try count(lineCount, "품목 수")
        case .nutrition:
            summary.productName = try productName.safeLabel("상품명", required: true)
            summary.brand = try brand.safeLabel("브랜드")
            guard let amount = Double(basisAmount.trimmed), amount.isFinite, amount > 0,
                  Self.units.contains(basisUnit) else { throw Notice("기준량과 단위를 확인하세요. 기준량은 0보다 커야 합니다.") }
            summary.basisAmount = amount
            summary.basisUnit = basisUnit
            var values: [String: Double] = [:]
            for field in Nutrient.all {
                let raw = nutrients[field.id]?.trimmed ?? ""
                if raw.isEmpty && !field.required { continue }
                guard let value = Double(raw), value.isFinite, value >= 0 else {
                    throw Notice("\(field.label) 항목을 0 이상의 숫자로 확인하세요.")
                }
                if let parent = field.parent, let total = values[parent], value > total {
                    let name = Nutrient.all.first { $0.id == parent }?.label ?? "상위 성분"
                    throw Notice("\(field.label) 값은 \(name) 값을 넘을 수 없습니다.")
                }
                values[field.id] = value
            }
            summary.nutrients = values
        case .document:
            summary.merchant = try merchant.safeLabel("판매처")
            summary.productName = try productName.safeLabel("상품명")
            summary.purchaseCount = try count(purchaseCount, "구매 수")
            summary.productCount = try count(productCount, "상품 수")
            summary.nutritionCount = try count(nutritionCount, "영양 정보 수")
            summary.consumptionCount = try count(consumptionCount, "섭취 수")
            summary.priceCount = try count(priceCount, "가격 수")
            guard !summary.details.isEmpty else { throw Notice("원본을 대조한 이름이나 항목 수를 한 가지 이상 입력하세요.") }
        }
        return summary
    }

    private func count(_ raw: String, _ label: String) throws -> Int? {
        if raw.trimmed.isEmpty { return nil }
        guard raw.trimmed.matches(#"^[0-9]{1,9}$"#), let value = Int(raw.trimmed) else {
            throw Notice("\(label) 항목은 0 이상의 정수로 입력하세요.")
        }
        return value
    }
}

/// All properties are explicit. Unknown server keys and unknown nutrient names never appear in the UI.
struct Summary: Codable, Equatable {
    let schema: String
    let type: String
    var verified: Bool?
    var merchant: String?
    var issuedOn: String?
    var issuedAt: String?
    var currency: String?
    var totalMinor: String?
    var lineCount: Int?
    var productName: String?
    var brand: String?
    var basisAmount: Double?
    var basisUnit: String?
    var nutrients: [String: Double]?
    var purchaseCount: Int?
    var productCount: Int?
    var nutritionCount: Int?
    var consumptionCount: Int?
    var priceCount: Int?

    var title: String? {
        guard schema == "parse.review.v1", verified == true else { return nil }
        return DocumentKind(rawValue: type)?.label
    }

    var details: [String] {
        var lines: [String] = []
        func add(_ key: String, _ value: String?) {
            if let value, (try? value.safeLabel(key)) != nil { lines.append("\(key)  \(value)") }
        }
        add("판매처", merchant)
        add("거래일", issuedOn)
        add("거래 시각", issuedAt)
        if let totalMinor { add("합계", "\(totalMinor) \(currency ?? "")") }
        if let lineCount { lines.append("품목  \(lineCount)개") }
        add("상품명", productName)
        add("브랜드", brand)
        if let basisAmount { add("기준량", "\(basisAmount.formatted()) \(basisUnit ?? "")") }
        for field in Nutrient.all {
            if let value = nutrients?[field.id] { lines.append("\(field.label)  \(value.formatted()) \(field.unit)") }
        }
        for (key, value) in [("구매", purchaseCount), ("상품", productCount), ("영양 정보", nutritionCount),
                             ("섭취", consumptionCount), ("가격", priceCount)] {
            if let value { lines.append("\(key)  \(value)건") }
        }
        return lines
    }
}
