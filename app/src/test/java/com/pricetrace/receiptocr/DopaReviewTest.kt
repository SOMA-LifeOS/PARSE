package com.pricetrace.receiptocr

import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class DopaReviewTest {
    @Test fun parsesOnlyDurationCandidatesAndExportsConfirmedFields() {
        val rows = DopaReview.candidates("Safari 1시간 20분\nMail 3m\n메시지 7분\n날짜\n오류 25시간")
        assertEquals(listOf(80, 3, 7), rows.map { it.minutes })
        val device = UUID.randomUUID()
        val day = LocalDate.of(2027, 1, 1)
        fun encode(value: Int) = DopaReview.encode(device, day, 540, "Safari", "웹", value)
        val obj = Json.parseToJsonElement(encode(80)).jsonObject
        assertEquals(11, obj.size)
        assertEquals(4800000, obj.getValue("durationMs").jsonPrimitive.int)
        assertEquals(1798729200000L, obj.getValue("startMs").jsonPrimitive.long)
        assertEquals("aggregate", obj.getValue("kind").jsonPrimitive.content)
        assertEquals(obj["id"], Json.parseToJsonElement(encode(70)).jsonObject["id"])
        assertThrows(IllegalArgumentException::class.java) { encode(1441) }
    }
}
