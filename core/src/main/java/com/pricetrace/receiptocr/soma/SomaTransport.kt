package com.pricetrace.receiptocr.soma

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/** The public app is pinned to one product. No user-supplied URL, key, owner or role. */
internal enum class Endpoint(val path: String, val authenticated: Boolean = false) {
    OPTIONS("accounts/options"),
    REQUEST("accounts/request"),
    REGISTER("accounts"),
    INVITE("accounts/invite"),
    SIGN_IN("sessions"),
    VERIFY("me", true),
    LINK_REQUEST("me/email/request", true),
    LINK_CONFIRM("me/email/confirm", true),
    LOGOUT("sessions/end", true),
    REVOKE("sessions/revoke-all", true),
    REVIEWS("records/list", true),
    SAVE("records/save", true),
}

internal class SomaFailure(val reason: String) : Exception()
internal fun invalidResponse(): Nothing = throw SomaFailure("unavailable")
internal fun JsonObject.value(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun interface SomaTransport {
    fun post(endpoint: Endpoint, payload: JsonObject, bearer: String?): JsonObject
}

internal class ProductHttp(private val project: String) : SomaTransport {
    init {
        require(project.matches(Regex("[a-z0-9]{20}")))
    }

    override fun post(endpoint: Endpoint, payload: JsonObject, bearer: String?): JsonObject {
        check(endpoint.authenticated == (bearer != null))
        val bytes = payload.toString().encodeToByteArray()
        if (bytes.size > MAX_REQUEST) throw SomaFailure("too_large")
        val url = URI("https://$project.supabase.co/functions/v1/soma-parse/v1/${endpoint.path}").toURL()
        val connection = url.openConnection() as HttpsURLConnection
        try {
            connection.apply {
                connectTimeout = 8_000
                readTimeout = 18_000
                instanceFollowRedirects = false
                useCaches = false
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
                setFixedLengthStreamingMode(bytes.size)
            }
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            val input = if (code in 200..299) connection.inputStream else connection.errorStream
            val limit = if (endpoint == Endpoint.REVIEWS) 3_000_000 else 32_768
            val body = input?.use { stream ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    if (read + result.size() > limit) invalidResponse()
                    result.write(buffer, 0, read)
                }
                runCatching { Json.parseToJsonElement(result.toByteArray().decodeToString()).jsonObject }
                    .getOrNull()
            }
            if (code !in 200..299) throw SomaFailure(reason(code, body?.value("error"), endpoint))
            return body ?: invalidResponse()
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_REQUEST = 131072
        fun reason(status: Int, hint: String?, endpoint: Endpoint): String = when (status) {
            401 -> when {
                hint in setOf("credentials", "verification", "invitation") -> requireNotNull(hint)
                endpoint.authenticated -> "expired"
                endpoint == Endpoint.REGISTER -> "verification"
                else -> "credentials"
            }
            400 -> "invalid"
            413 -> "too_large"
            403 -> "signup_closed"
            409 -> when (hint) {
                "login_taken", "email_taken", "already_verified", "conflict" -> hint
                else -> "unavailable"
            }
            429 -> "slow_down"
            503 -> if (hint == "mail_unavailable") hint else "unavailable"
            else -> "unavailable"
        }
    }
}
