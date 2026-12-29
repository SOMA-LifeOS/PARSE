package com.pricetrace.receiptocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewPresentationTest {
    @Test fun historicalErrorsAndSourceIdsStayOutOfLabels() {
        val generated = "android-ingestion-0f16c338-0d23-4dfd-846c-0a6c77e8dd36"
        assertEquals("자료 1", generated.reviewSourceName("자료 1"))
        assertEquals("검수 자료", "content://private/path/document".reviewSourceName())
        assertEquals("우리 식당", "우리 식당.yeonsik".reviewSourceName())
        assertTrue(reviewFeedback("Evidence credentials are missing").contains("기기"))
        assertTrue(reviewFeedback("accepted_receipt_source_revision_conflict").contains("보존"))
        assertFalse(reviewFeedback("오류 - $generated").contains(generated))
        assertFalse(reviewFeedback("오류 - https://internal.test").contains("internal"))
        assertFalse(reviewFeedback("Unexpected internal error").contains("internal"))
        assertEquals("필수 값을 확인하세요.", reviewFeedback("필수 값을 확인하세요."))
        assertEquals("직접 확인", "user_confirmed".reviewOptionLabel())
        assertEquals("김밥", "record-a / line-a · 김밥".reviewOptionLabel())
    }
}
