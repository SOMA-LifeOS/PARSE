package com.pricetrace.receiptscanner.ingestion

import com.pricetrace.receiptscanner.domain.ConfidenceLevel
import com.pricetrace.receiptscanner.domain.ReceiptV2
import com.pricetrace.receiptscanner.domain.TranscriptionStatus

/**
 * Projection-only authority translation. Call only after the orchestrator has matched the
 * persisted canonical fingerprint and verified receipt artifact. The canonical receipt is untouched.
 */
internal fun toVerifiedPriceTraceReceipt(receipt: ReceiptV2): ReceiptV2 = receipt.copy(
    document = receipt.document.copy(
        source = receipt.document.source.copy(transcriptionStatus = TranscriptionStatus.USER_VERIFIED),
    ),
    lineItems = receipt.lineItems.map { it.copy(confidence = ConfidenceLevel.USER_VERIFIED) },
)
