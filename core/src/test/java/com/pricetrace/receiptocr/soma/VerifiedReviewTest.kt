package com.pricetrace.receiptocr.soma

import com.pricetrace.receiptscanner.domain.*
import com.pricetrace.receiptscanner.ingestion.*
import com.pricetrace.receiptscanner.nutrition.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class VerifiedReviewTest {
    companion object {
        private const val reviewedAt = "2026-11-11T12:34:00+09:00"
        private fun draft() = NutritionLabelDraft(
            documentId = "local-id",
            productName = "테스트 식품",
            brand = "테스트 상표",
            basisAmount = 100.0,
            basisUnit = "g",
            nutrients = NutritionField.requiredFields.associateWith { 1.0 },
            evidence = mapOf("source" to listOf(NutritionFieldEvidence("line", "page", "private OCR", 1f))),
        )
        fun nutrition() = VerifiedReview.nutrition(draft().asUserVerified(reviewedAt))
    }

    @Test fun unconfirmedNutritionAndOriginalEvidenceStayLocal() {
        assertNull(VerifiedReview.nutrition(draft()))
        val record = requireNotNull(nutrition())
        assertEquals("2026-11-11T03:34:00Z", record.preview.eventTime.toString())
        assertEquals(
            setOf("schema", "type", "verified", "productName", "brand", "basisAmount", "basisUnit", "nutrients"),
            record.body.keys,
        )
        assertFalse(record.body.toString().contains("local-id"))
        assertFalse(record.body.toString().contains("private OCR"))
        assertNull(VerifiedReview.nutrition(draft().asUserVerified(reviewedAt).withNutrient(NutritionField.SODIUM_MG, 3.0)))
    }

    @Test fun receiptRequiresLocalReviewAndExcludesImagesPaymentIdentifiersAndArbitraryNoteText() {
        val receipt = ReceiptV2(
            document = ReceiptDocument("wire", "local", status = ReceiptStatus.FINAL, issuedOn = "2026-11-11",
                issuedAt = null, currency = "KRW", source = ReceiptSource(
                    originalDocumentId = "private-doc",
                    sourceImages = listOf("private-image"), transcriptionStatus = TranscriptionStatus.USER_VERIFIED,
                    rawText = "private OCR", notes = listOf("private correction"),
                )),
            merchant = ReceiptMerchant("판매처", "private branch", address = "private address", phone = "private phone"),
            lineItems = emptyList(),
            totals = ReceiptV2Totals(null, null, null, null, null, null, 5500),
            payments = listOf(ReceiptV2Payment("card", 5500, "paid", "private-payment-reference")),
        )
        assertNull(VerifiedReview.receipt(receipt, null))
        assertNull(VerifiedReview.receipt(receipt.copy(document = receipt.document.copy(status = ReceiptStatus.DRAFT)), reviewedAt))
        val record = requireNotNull(VerifiedReview.receipt(receipt, reviewedAt))
        assertFalse(record.body.toString().contains("private"))
        assertEquals("5500", record.body.value("totalMinor"))
        val sensitive = receipt.copy(merchant = receipt.merchant.copy(name = "data:image/png;base64,AAAA"))
        assertNull(requireNotNull(VerifiedReview.receipt(sensitive, reviewedAt)).body["merchant"])
    }

    @Test fun canonicalApprovalMustMatchPersistedRevisionAndExcludeSourcePaths() {
        val envelope = YeonsikOcrEnvelopeCodec.decode(
            File("../examples/yeonsik-ocr.v5.restaurant-purchase.example.json").readText(), "local-id",
        )
        val hash = StableIds.sha256("ingestion|${YeonsikOcrEnvelopeCodec.canonicalize(envelope)}")
        val session = IngestionSession(
            "internal", "local-id", "private-path", hash, IngestionReviewStatus.READY, reviewedAt, reviewedAt,
            emptyList(), verifiedCanonicalFingerprint = hash, verifiedAt = reviewedAt,
            verifiedArtifactFingerprints = mapOf("purchase" to "approved"),
        )
        assertNull(VerifiedReview.document(session, envelope, true))
        assertNull(VerifiedReview.document(session.copy(verifiedCanonicalFingerprint = null), envelope, false))
        assertNull(VerifiedReview.document(session.copy(verifiedAt = null), envelope, false))
        assertNull(VerifiedReview.document(session.copy(canonicalFingerprint = "stale"), envelope, false))
        assertNull(VerifiedReview.document(session.copy(verifiedArtifactFingerprints = emptyMap()), envelope, false))
        val record = requireNotNull(VerifiedReview.document(session, envelope, false))
        assertTrue(record.body.containsKey("purchaseCount"))
        assertFalse(record.body.toString().contains("private-path"))
        assertFalse(record.body.containsKey("evidence"))
        assertTrue(Regex("review:[a-f0-9]{64}").matches(record.key("first")))
    }
}
