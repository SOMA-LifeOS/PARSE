package com.pricetrace.receiptocr

import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelope
import com.pricetrace.receiptscanner.review.CanonicalEditableField

private val technicalValue = Regex(
    """(?i)://|(?:android-)?ingestion|(?:^|\W)(?:evidence|archive|supabase|projection|schema|http|idempotency|credential|bearer|exception|stacktrace|token|api[_-]?key)\b|[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9-]{16,}|[a-f0-9]{24,}|[a-z]+_[a-z]+|[A-Za-z0-9_-]{30,}|[/\\]data[/\\]""",
)
private val koreanText = Regex("[가-힣]")

/** Older checkpoints keep diagnostics verbatim. Never use them as customer-facing labels. */
fun reviewFeedback(detail: String): String = when {
    detail.contains("source_revision_conflict", ignoreCase = true) ->
        "이미 승인된 내용과 일치하는지 확인할 수 없습니다. 원본과 이전 기록을 모두 보존했습니다."
    detail.contains("Evidence credentials", ignoreCase = true) ->
        "이 자료는 기기에 남아 있습니다. 내용을 확인한 뒤 검수를 확정하세요."
    detail.contains("revision", ignoreCase = true) ->
        "수정 내용을 확인하지 못했습니다. 이전 수정본을 다시 열어 주세요."
    detail.contains("sha256", ignoreCase = true) || detail.contains("checksum", ignoreCase = true) ->
        "원본이 달라졌습니다. 처음 가져온 파일을 다시 선택하세요."
    detail.contains("timeout", ignoreCase = true) || detail.contains("network", ignoreCase = true) ->
        "연결을 확인하고 다시 시도하세요."
    technicalValue.containsMatchIn(detail) || !koreanText.containsMatchIn(detail) ||
        detail.contains('\n') || detail.length > 200 ->
        "처리하지 못했습니다. 내용을 확인하고 다시 시도하세요."
    else -> detail
}

fun String.reviewSourceName(fallback: String = "검수 자료"): String {
    val label = trim().removeSuffix(".yeonsik").removeSuffix(".json")
    return label.takeIf {
        it.isNotBlank() && !technicalValue.containsMatchIn(it) && it.none { c -> c == '/' || c == '\\' || c.isISOControl() }
    } ?: fallback
}

private val optionLabels = mapOf(
    "product" to "상품", "service" to "서비스", "discount" to "할인", "fee" to "수수료",
    "tax" to "세금", "tip" to "팁", "refund" to "환불", "rounding" to "반올림",
    "high" to "높음", "medium" to "보통", "low" to "낮음", "unknown" to "미확인", "other" to "기타",
    "retail" to "소매", "food_service" to "음식점", "restaurant" to "식당", "transport" to "교통",
    "accommodation" to "숙박", "healthcare" to "의료", "professional_service" to "전문 서비스",
    "utility" to "공공요금", "government" to "공공기관", "financial" to "금융", "marketplace" to "온라인 장터",
    "delivery" to "배달", "takeout" to "포장", "dine_in" to "매장 식사", "printed" to "영수증 표기",
    "user_confirmed" to "직접 확인", "main" to "주 메뉴", "option" to "옵션", "side" to "곁들임",
    "included" to "기본 포함", "complimentary" to "무료 제공", "review_event" to "리뷰 이벤트",
    "promotion" to "행사", "authorized" to "승인", "paid" to "결제 완료", "refunded" to "환불 완료",
    "voided" to "승인 취소", "ordered" to "주문 완료", "pending" to "대기", "shipped" to "배송 중",
    "delivered" to "배송 완료", "cancelled" to "취소", "cash" to "현금", "card" to "카드",
    "bank_transfer" to "계좌이체", "mobile_payment" to "간편 결제", "gift_card" to "상품권",
    "points" to "포인트", "mixed" to "복합 결제", "itemized" to "개별 가격", "ambiguous" to "불분명",
    "each" to "개", "serving" to "회분", "user_provided" to "직접 입력", "observed" to "관찰",
    "estimated" to "추정", "meat" to "육류", "poultry" to "가금류", "seafood" to "해산물",
    "egg" to "달걀", "grain" to "곡류", "vegetable" to "채소", "fruit" to "과일",
    "legume" to "콩류", "dairy" to "유제품", "nut_seed" to "견과류와 씨앗", "processed" to "가공식품",
    "beverage" to "음료", "recipe" to "조리 음식", "complimentary_side" to "기본 반찬", "sauce" to "소스",
    "purchase_line" to "구매 항목", "menu_component" to "메뉴 구성",
)

fun String.reviewOptionLabel(): String = optionLabels[this]
    ?: if (contains(" / ") && contains(" · ")) substringAfter(" · ").reviewSourceName("구매 항목") else this

private val internalFields = setOf(
    "source_namespace", "source_location_code", "seller_source_namespace", "seller_source_code",
    "purchase_record_client_key", "purchase_line_key", "platform_code",
)

/** Identifiers remain intact for edits and audit. Only visible names use the local document order. */
fun CanonicalEditableField.forReview(envelope: YeonsikOcrEnvelope): CanonicalEditableField? {
    if (path.substringAfterLast('.') in internalFields) return null
    val parent = path.substringBefore('[')
    val key = path.substringAfter('[', "").substringBefore(']')
    val prefix = when (parent) {
        "receipt.line_items" -> "항목 ${envelope.receipt?.lineItems.orEmpty().indexOfFirst { it.id == key } + 1}"
        "receipt.payments" -> "결제 ${(key.toIntOrNull() ?: 0) + 1}"
        "product_candidates" -> "상품 ${envelope.productCandidates.indexOfFirst { it.clientKey == key } + 1}"
        "nutrition" -> "영양 정보 ${envelope.nutrition.indexOfFirst { it.clientKey == key } + 1}"
        "links" -> "음식 ${envelope.nutrition.indexOfFirst { it.clientKey == key } + 1}"
        "consumption" -> "섭취 ${envelope.consumption.indexOfFirst { it.clientKey == key } + 1}"
        "purchase_records" -> "구매 ${envelope.purchaseRecords.indexOfFirst { it.clientKey == key } + 1}"
        else -> return this
    }
    val suffix = when {
        ".line_items[" in path -> {
            val line = path.substringAfter(".line_items[").substringBefore(']')
            val items = envelope.purchaseRecords.firstOrNull { it.clientKey == key }?.lineItems.orEmpty()
            val position = items.indices.indexOfFirst { (items[it].lineKey ?: it.toString()) == line } + 1
            "항목 $position · " + label.removePrefix("$line ")
        }
        ".items[" in path -> {
            val item = path.substringAfter(".items[").substringBefore(']')
            val position = envelope.nutrition.indexOfFirst { it.clientKey == item } + 1
            "음식 $position · " + label.removePrefix("$key/$item ")
        }
        else -> label.removePrefix("$key ")
    }
    return copy(label = "$prefix · $suffix".replace("판매자 override", "품목별 판매자")
        .replace("옵션 부모", "옵션이 포함된 메뉴").replace("행 유형", "항목 유형"))
}
