package com.pricetrace.receiptocr.soma

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Android supplies a Keystore-backed store. Desktop sessions are memory-only. */
interface SomaVault {
    fun read(): String?
    fun write(value: String): Boolean
    fun clear(): Boolean
}

class InMemoryVault : SomaVault {
    private var value: String? = null
    override fun read(): String? = value
    override fun write(value: String): Boolean {
        this.value = value
        return true
    }
    override fun clear(): Boolean {
        value = null
        return true
    }
}

class Member internal constructor(
    val identifier: String,
    val email: String?,
    val emailVerified: Boolean,
    val expires: Instant,
) {
    val emailState: String get() = when {
        emailVerified -> "이메일 인증 완료"
        email == null -> "이메일 미등록"
        else -> "이메일 미인증"
    }
}

internal class Session(
    val account: String,
    val token: String,
    val member: Member,
) {
    fun verifyOwner(response: JsonObject) {
        if (account != response.value("account")) throw SomaFailure("expired")
    }

    fun encode() = buildJsonObject {
        put("identifier", member.identifier)
        put("account", account)
        put("token", token)
        put("expires", member.expires.toString())
        put("email", member.email)
        put("emailVerified", member.emailVerified)
    }.toString()

    companion object {
        fun stored(raw: String): Session {
            val row = Json.parseToJsonElement(raw).jsonObject
            return from(row, row.value("identifier") ?: invalidResponse())
        }

        fun from(row: JsonObject, identifier: String): Session {
            val verified = (row["emailVerified"] as? JsonPrimitive)?.booleanOrNull ?: invalidResponse()
            val address = row.value("email")
            if (!AccountInput.identifier(identifier) ||
                (verified && address == null) ||
                (address != null && !AccountInput.email(address)) ||
                ('@' in identifier && identifier != address)
            ) invalidResponse()
            val member = Member(
                identifier = identifier,
                email = address,
                emailVerified = verified,
                expires = Instant.parse(row.value("expires") ?: invalidResponse()),
            )
            return Session(
                row.value("account")?.takeIf(AccountInput.uuid::matches) ?: invalidResponse(),
                row.value("token")?.takeIf(AccountInput.secret::matches) ?: invalidResponse(),
                member,
            )
        }
    }
}

internal class Challenge(val email: String, val proof: String, val expires: Instant)

internal object AccountInput {
    val uuid = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    val secret = Regex("[a-f0-9]{64}")
    private val login = Regex("[a-z][a-z0-9_-]{3,31}")
    private val localPart = Regex("[a-z0-9!#$%&'*+/=?^_\u0060{|}~-]+(\\.[a-z0-9!#$%&'*+/=?^_\u0060{|}~-]+)*")
    private val domain = Regex("([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")

    fun email(value: String): Boolean {
        val local = value.substringBefore('@')
        val host = value.substringAfter('@', "")
        return value.length <= 254 && local.length <= 64 &&
            localPart.matches(local) && domain.matches(host) && !host.endsWith(".invalid")
    }

    fun identifier(value: String) = login.matches(value) || email(value)
    fun id(value: String) = login.matches(value)
    fun password(value: String) = value.codePointCount(0, value.length) >= 12 &&
        value.encodeToByteArray().size <= 72 && '\u0000' !in value
    fun code(value: String) = value.matches(Regex("[0-9]{6}"))
}
