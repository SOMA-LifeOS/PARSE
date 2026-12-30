package com.pricetrace.receiptocr.soma

import com.pricetrace.receiptscanner.domain.ReceiptStatus
import com.pricetrace.receiptscanner.domain.ReceiptV2
import com.pricetrace.receiptscanner.domain.StableIds
import com.pricetrace.receiptscanner.domain.TranscriptionStatus
import com.pricetrace.receiptscanner.ingestion.IngestionNutrition
import com.pricetrace.receiptscanner.ingestion.IngestionReviewStatus
import com.pricetrace.receiptscanner.ingestion.IngestionSession
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelope
import com.pricetrace.receiptscanner.ingestion.YeonsikOcrEnvelopeCodec
import com.pricetrace.receiptscanner.nutrition.NutritionDraftStatus
import com.pricetrace.receiptscanner.nutrition.NutritionField
import com.pricetrace.receiptscanner.nutrition.NutritionLabelDraft
import com.pricetrace.receiptscanner.nutrition.NutritionLabelValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.OffsetDateTime

private const val SCHEMA = "parse.review.v1"

/**
 * An explicitly reviewed projection, never an envelope, image, OCR output or delivery command.
 * Keep the local document id out of the wire format. Each account gets its own stable retry key.
 */
class VerifiedReview private constructor(
    private val source: String,
    val preview: ReviewPreview,
    internal val body: JsonObject,
) {
    internal fun key(account: String) = "review:" + StableIds.sha256("$SCHEMA|$account|$source")

    companion object {
        fun receipt(receipt: ReceiptV2?, reviewedAt: String?): VerifiedReview? {
            val doc = receipt?.document ?: return null
            if (doc.status != ReceiptStatus.FINAL ||
                doc.source.transcriptionStatus != TranscriptionStatus.USER_VERIFIED
            ) return null
            val source = doc.localDocumentId?.takeIf { it.isNotBlank() } ?: return null
            return create("receipt", source, reviewedAt) { receiptFacts(receipt) }
        }

        fun nutrition(draft: NutritionLabelDraft?): VerifiedReview? {
            if (draft == null || draft.status != NutritionDraftStatus.USER_VERIFIED ||
                !NutritionLabelValidator.validate(draft).isReadyForUpload
            ) return null
            return create("nutrition", draft.documentId, draft.confirmedAt) { labelFacts(draft) }
        }

        fun document(
            session: IngestionSession?,
            envelope: YeonsikOcrEnvelope?,
            hasPendingChanges: Boolean,
        ): VerifiedReview? {
            if (hasPendingChanges || session == null || envelope == null ||
                session.reviewStatus != IngestionReviewStatus.READY ||
                session.verifiedCanonicalFingerprint != session.canonicalFingerprint ||
                session.verifiedArtifactFingerprints.isEmpty() ||
                session.verifiedAt == null
            ) return null
            // Check the current envelope against the local approval, never a producer-supplied flag.
            val current = StableIds.sha256("ingestion|${YeonsikOcrEnvelopeCodec.canonicalize(envelope)}")
            if (session.canonicalFingerprint != current) return null
            return create("document", session.importFingerprint, session.verifiedAt) {
                envelope.receipt?.let { receiptFacts(it) }
                if (envelope.receipt == null && envelope.purchaseRecords.isEmpty()) {
                    label("merchant", envelope.merchantCandidate?.name)
                }
                if (envelope.nutrition.none { it is IngestionNutrition.ProductLabel }) {
                    label("productName", envelope.productCandidates.singleOrNull()?.productName)
                }
                envelope.purchaseRecords.singleOrNull()?.let { order ->
                    label("merchant", order.seller)
                    label("issuedOn", order.paidOn ?: order.orderedOn)
                    label("issuedAt", order.paidAt ?: order.orderedAt)
                    label("currency", order.currency)
                    order.totals.grandTotalAmountKrw?.let { put("totalMinor", it.toString()) }
                    put("lineCount", order.lineItems.size)
                }
                (envelope.nutrition.singleOrNull() as? IngestionNutrition.ProductLabel)?.let {
                    labelFacts(it.draft)
                }
                put("purchaseCount", envelope.purchaseRecords.size)
                put("nutritionCount", envelope.nutrition.size)
                put("productCount", envelope.productCandidates.size)
                put("consumptionCount", envelope.consumption.size)
                put("priceCount", envelope.priceObservations.size)
            }
        }

        private fun create(
            type: String,
            source: String,
            reviewedAt: String?,
            facts: JsonObjectBuilder.() -> Unit,
        ): VerifiedReview? {
            if (source.isBlank() || reviewedAt == null) return null
            val event = runCatching { OffsetDateTime.parse(reviewedAt).toInstant() }.getOrNull() ?: return null
            val body = buildJsonObject {
                put("schema", SCHEMA)
                put("type", type)
                put("verified", true)
                facts()
            }
            return VerifiedReview("$type|$source", ReviewPreview.read(event, body) ?: return null, body)
        }

        private fun JsonObjectBuilder.label(name: String, content: String?) {
            val value = content?.trim() ?: return
            if (value.length !in 1..240 || value.any { it.isISOControl() } ||
                unsafeLabel.containsMatchIn(value)
            ) return
            put(name, value)
        }

        private val unsafeLabel = Regex(
            "(?i)(https?://|file:|content:|data:|base64,|bearer\\s|sb_secret_|sb_publishable_|" +
                "password\\s*[:=]|(?:api[_ -]?key|token|secret)\\s*[:=]|[a-z0-9+/=_-]{48,})",
        )

        private fun JsonObjectBuilder.receiptFacts(receipt: ReceiptV2) {
            label("merchant", receipt.merchant.name)
            label("issuedOn", receipt.document.issuedOn)
            label("issuedAt", receipt.document.issuedAt)
            label("currency", receipt.document.currency)
            receipt.totals.grandTotalAmountMinor?.let { put("totalMinor", it.toString()) }
            put("lineCount", receipt.lineItems.size)
        }

        private fun JsonObjectBuilder.labelFacts(label: NutritionLabelDraft) {
            label("productName", label.productName)
            label("brand", label.brand)
            label.basisAmount?.let { put("basisAmount", it) }
            label("basisUnit", label.basisUnit)
            put("nutrients", buildJsonObject {
                NutritionField.entries.forEach { field ->
                    label.nutrients[field]?.let { put(field.wireKey, it) }
                }
            })
        }
    }
}

/** Only known summary fields are visible, for local previews as well as remote reads. */
class ReviewPreview private constructor(
    val eventTime: Instant,
    val title: String,
    val facts: List<String>,
) {
    companion object {
        internal fun archived(at: Instant, body: JsonObject): ReviewPreview? {
            if (body.value("schema") != "parse.archive.v1") return null
            val title = when (body.value("type")) {
                "restaurant" -> "음식점"
                "packaged_product" -> "포장 상품"
                "restaurant_purchase" -> "외식 내역"
                "purchase" -> "구매 내역"
                else -> return null
            }
            val counts = listOf(
                "evidenceCount" to "증빙", "revisionCount" to "문서 버전", "verificationCount" to "확인 이력",
            ).map { (key, label) ->
                val count = (body[key] as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
                "$label ${count}건"
            }
            return ReviewPreview(at, title, listOf(counts.joinToString(" · ")))
        }

        internal fun read(at: Instant, body: JsonObject): ReviewPreview? {
            if (body.value("schema") != SCHEMA ||
                (body["verified"] as? JsonPrimitive)?.booleanOrNull != true
            ) return null
            val title = when (body.value("type")) {
                "receipt" -> "영수증"
                "nutrition" -> "영양 라벨"
                "document" -> "검수 문서"
                else -> return null
            }
            val details = buildList {
                body.value("merchant")?.let { add("판매처 · $it") }
                val issued = listOfNotNull(body.value("issuedOn"), body.value("issuedAt")).joinToString(" ")
                if (issued.isNotBlank()) add("거래 일시 · $issued")
                body.value("totalMinor")?.let { amount ->
                    val unit = body.value("currency")
                    add(if (unit == "KRW") "합계 · ${amount}원" else "합계 · $amount ${unit.orEmpty()} (최소 단위)")
                }
                body.value("productName")?.let { add("상품 · $it") }
                body.value("brand")?.let { add("브랜드 · $it") }
                body["basisAmount"]?.let { add("기준량 · $it ${body.value("basisUnit").orEmpty()}") }
                val nutrients = body["nutrients"] as? JsonObject
                NutritionField.entries.forEach { field ->
                    val value = nutrients?.get(field.wireKey) as? JsonPrimitive
                    if (value != null && !value.isString) add("${field.koreanLabel} · $value ${field.canonicalUnit}")
                }
                val counts = mapOf(
                    "lineCount" to "품목", "purchaseCount" to "거래", "nutritionCount" to "영양 정보",
                    "productCount" to "상품 후보", "consumptionCount" to "섭취", "priceCount" to "관찰 가격",
                ).mapNotNull { (key, label) ->
                    val count = (body[key] as? JsonPrimitive)?.content?.toIntOrNull()
                    if (count != null && count > 0) "$label ${count}건" else null
                }
                if (counts.isNotEmpty()) add(counts.joinToString(" · "))
            }
            return ReviewPreview(at, title, details)
        }
    }
}
