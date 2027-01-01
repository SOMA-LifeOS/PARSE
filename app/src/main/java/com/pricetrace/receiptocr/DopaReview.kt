package com.pricetrace.receiptocr

import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class DopaCandidate(val app: String, val minutes: Int)

internal object DopaReview {
    private val time = Regex("""^(.{1,160}?)\s+(?:(\d{1,2})\s*(?:시간|h)\s*)?(?:(\d{1,3})\s*(?:분|m))?$""")

    fun candidates(text: String) = text.lines().mapNotNull { line ->
        val (app, hours, mins) = time.matchEntire(line.trim())?.destructured ?: return@mapNotNull null
        if (hours.isEmpty() && mins.isEmpty()) return@mapNotNull null
        val minutes = (hours.toIntOrNull() ?: 0) * 60 + (mins.toIntOrNull() ?: 0)
        if (minutes !in 0..1440 || (hours.isNotEmpty() && (mins.toIntOrNull() ?: 0) >= 60)) return@mapNotNull null
        DopaCandidate(app.trim(), minutes)
    }.distinct()

    fun encode(device: UUID, day: LocalDate, offset: Int, app: String, category: String, minutes: Int): String {
        require(device != UUID(0, 0) && day.year in 1971..2099 && offset in -840..840 && minutes in 0..1440)
        require(listOf(app, category).all { it.isNotBlank() && it.length <= 160 && it.none(Char::isISOControl) })
        val start = day.atStartOfDay().toInstant(ZoneOffset.ofTotalSeconds(offset * 60)).toEpochMilli()
        val key = listOf("parse", device, day, app.trim().lowercase()).joinToString("/")
        return buildJsonObject {
            put("schema", "dopa.activity.v1")
            put("id", UUID.nameUUIDFromBytes(key.toByteArray()).toString())
            put("source", "parse")
            put("device", device.toString())
            put("kind", "aggregate")
            put("app", app.trim())
            put("category", category.trim())
            put("startMs", start)
            put("endMs", start + 86400000)
            put("offsetMinutes", offset)
            put("durationMs", minutes * 60000)
        }.toString()
    }
}
