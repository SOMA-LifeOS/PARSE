package com.pricetrace.receiptocr.soma

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.Instant

internal class ReviewPage(val items: List<ReviewPreview>, val next: String?)

internal class SomaApi(
    private val network: SomaTransport,
    private val installation: String,
    private val now: () -> Instant,
) {
    init {
        require(AccountInput.uuid.matches(installation))
    }

    private fun request(
        endpoint: Endpoint,
        session: Session? = null,
        block: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject {
        if (session != null && !now().isBefore(session.member.expires)) throw SomaFailure("expired")
        val payload = buildJsonObject {
            put("installation", installation)
            block()
        }
        val result = network.post(endpoint, payload, session?.token)
        if (endpoint != Endpoint.LINK_REQUEST) session?.verifyOwner(result)
        return result
    }

    fun verify(session: Session) {
        request(Endpoint.VERIFY, session)
    }

    fun options(): SignupOptions {
        val data = request(Endpoint.OPTIONS)
        val email = (data["email"] as? JsonPrimitive)?.booleanOrNull == true
        val invite = (data["invite"] as? JsonPrimitive)?.booleanOrNull == true
        if (!email && !invite) throw SomaFailure("signup_closed")
        return SignupOptions(email, invite)
    }

    fun challenge(email: String, session: Session?): Challenge {
        val route = if (session == null) Endpoint.REQUEST else Endpoint.LINK_REQUEST
        val row = request(route, session) { put("email", email) }
        val ttl = (row["expiresIn"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..3600 }
            ?: invalidResponse()
        val secret = row.value("challenge")?.takeIf(AccountInput.secret::matches) ?: invalidResponse()
        return Challenge(email, secret, now().plusSeconds(ttl.toLong()))
    }

    fun login(
        identifier: String,
        password: String,
        invitation: String? = null,
        optionalEmail: String? = null,
        challenge: Challenge? = null,
        code: String? = null,
    ): Session {
        val route = when {
            invitation != null -> Endpoint.INVITE
            challenge != null -> Endpoint.REGISTER
            else -> Endpoint.SIGN_IN
        }
        val response = request(route) {
            put(if ('@' in identifier) "email" else "login", identifier)
            put("password", password)
            if (invitation != null) {
                put("invite", invitation)
                if (optionalEmail != null) put("email", optionalEmail)
            }
            if (challenge != null) {
                put("challenge", challenge.proof)
                put("code", code)
            }
        }
        return Session.from(response, identifier).also {
            if (!now().isBefore(it.member.expires)) throw SomaFailure("expired")
        }
    }

    fun link(session: Session, challenge: Challenge, code: String): Session {
        val result = request(Endpoint.LINK_CONFIRM, session) {
            put("email", challenge.email)
            put("challenge", challenge.proof)
            put("code", code)
        }
        if (result.value("email") != challenge.email ||
            (result["emailVerified"] as? JsonPrimitive)?.booleanOrNull != true
        ) invalidResponse()
        return Session(
            session.account,
            session.token,
            Member(session.member.identifier, challenge.email, true, session.member.expires),
        )
    }

    fun logout(session: Session, all: Boolean) {
        request(if (all) Endpoint.REVOKE else Endpoint.LOGOUT, session)
    }

    fun save(session: Session, review: VerifiedReview): Boolean {
        val row = request(Endpoint.SAVE, session) {
            put("consent", "parse-private-v1")
            put("kind", "review")
            put("key", review.key(session.account))
            put("base", 0) // A changed review must never replace a saved summary automatically.
            put("eventTime", review.preview.eventTime.toString())
            put("body", review.body)
            put("deleted", false)
        }
        if (((row["revision"] as? JsonPrimitive)?.intOrNull ?: 0) < 1) invalidResponse()
        return (row["unchanged"] as? JsonPrimitive)?.booleanOrNull ?: invalidResponse()
    }

    fun reviews(session: Session, cursor: String?, archived: Boolean): ReviewPage {
        val response = request(Endpoint.REVIEWS, session) {
            put("kind", if (archived) "document" else "review")
            put("limit", PAGE_SIZE)
            if (cursor != null) put("after", cursor)
        }
        val rows = response["records"] as? JsonArray ?: invalidResponse()
        if (rows.size > PAGE_SIZE) invalidResponse()
        var lastKey = cursor.orEmpty()
        val items = rows.mapNotNull { item ->
            val row = item as? JsonObject ?: invalidResponse()
            val key = row.value("key") ?: invalidResponse()
            if (!key.matches(Regex("[A-Za-z0-9_.:/-]{1,160}")) || key <= lastKey) invalidResponse()
            lastKey = key
            if ((row["deleted"] as? JsonPrimitive)?.booleanOrNull != false) return@mapNotNull null
            val at = row.value("eventTime")?.let(Instant::parse) ?: return@mapNotNull null
            val body = row["body"] as? JsonObject ?: return@mapNotNull null
            if (archived) ReviewPreview.archived(at, body) else ReviewPreview.read(at, body)
        }
        return ReviewPage(items, lastKey.takeIf { rows.size == PAGE_SIZE })
    }

    companion object {
        private const val PAGE_SIZE = 16
    }
}
