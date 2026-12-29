package com.pricetrace.receiptocr.soma

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class SomaAccountTest {
    private val time = Instant.parse("2026-12-14T10:15:30Z")
    private var now = time
    private val installation = "f3a778d6-3dfa-4834-ac82-4d9c55300c09"
    private val first = "cbf558ec-0217-4843-9e37-58858cb8f012"
    private val second = "17c520ec-2b52-43b5-95d6-51b8a17c2208"
    private val proof = "b".repeat(64)
    private val password = "only-a-fixture-pass"
    private val vault = InMemoryVault()
    private val calls = mutableListOf<Endpoint>()
    private var active = first
    private var error: String? = null
    private var responseOwner: String? = null
    private var last: JsonObject? = null

    private val fake = SomaTransport { endpoint, data, bearer ->
        assertEquals(installation, data.value("installation"))
        assertEquals(if (endpoint.authenticated) proof else null, bearer)
        assertFalse(data.containsKey("account"))
        calls += endpoint
        last = data
        error?.let { throw SomaFailure(it) }
        buildJsonObject {
            when (endpoint) {
                Endpoint.OPTIONS -> { put("email", true); put("invite", true) }
                Endpoint.REQUEST, Endpoint.LINK_REQUEST -> {
                    put("challenge", "9".repeat(64))
                    put("expiresIn", 600)
                }
                Endpoint.SIGN_IN, Endpoint.REGISTER, Endpoint.INVITE -> {
                    put("account", active)
                    put("token", proof)
                    put("email", data.value("email"))
                    put("emailVerified", data.value("email") != null && endpoint != Endpoint.INVITE)
                    put("expires", now.plusSeconds(3600).toString())
                }
                Endpoint.LINK_CONFIRM -> {
                    put("account", responseOwner ?: active)
                    put("email", data.value("email"))
                    put("emailVerified", true)
                }
                Endpoint.REVIEWS -> {
                    put("account", responseOwner ?: active)
                    put("records", buildJsonArray {
                        if (data.value("kind") == "document") {
                            val offset = if (data.value("after") == null) 0 else 16
                            for (index in offset until minOf(offset + 16, 19)) {
                                add(buildJsonObject {
                                    put("key", "legacy-" + index.toString().padStart(2, '0'))
                                    put("deleted", false)
                                    put("eventTime", time.plusSeconds(index.toLong()).toString())
                                    put("body", buildJsonObject {
                                        put("schema", "parse.archive.v1")
                                        put("type", "purchase")
                                        put("evidenceCount", 3)
                                        put("revisionCount", 2)
                                        put("verificationCount", 1)
                                        put("original", "not-for-display")
                                    })
                                })
                            }
                        } else listOf("a", "b").forEach { key ->
                            add(buildJsonObject {
                                put("key", "review:" + key.repeat(64))
                                put("deleted", key == "b")
                                put("eventTime", time.toString())
                                put("body", requireNotNull(VerifiedReviewTest.nutrition()).body)
                            })
                        }
                    })
                }
                Endpoint.SAVE -> {
                    put("account", responseOwner ?: active)
                    put("revision", 1)
                    put("unchanged", true)
                }
                else -> put("account", responseOwner ?: active)
            }
        }
    }

    private fun TestScope.controller(store: SomaVault = vault) = SomaAccount(
        this, store, SomaApi(fake, installation) { now }, { now }, StandardTestDispatcher(testScheduler),
    )

    @Test fun guestAndValidationNeverCreateAnAccountOrSendData() = runTest {
        val account = controller()
        assertEquals(AccountPage.CHECKING, account.state.value.page)
        advanceUntilIdle()
        assertEquals(AccountPage.LOGIN, account.state.value.page)
        account.authenticate("wrong!", password)
        assertEquals("identifier", account.state.value.error)
        account.authenticate("soma-test", "short")
        assertEquals("password", account.state.value.error)
        account.close()
        account.review(requireNotNull(VerifiedReviewTest.nutrition()))
        assertNull(account.state.value.draft)
        account.confirmSave()
        advanceUntilIdle()
        assertEquals(AccountPage.LOGIN, account.state.value.page)
        assertTrue(calls.isEmpty())
        assertNull(vault.read())
    }

    @Test fun guestReviewReturnsToPreviewAndStillRequiresExplicitSave() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.close()
        val review = requireNotNull(VerifiedReviewTest.nutrition())
        account.review(review)
        assertEquals(AccountPage.LOGIN, account.state.value.page)
        assertNull(account.state.value.draft)
        account.authenticate("first-owner", password)
        advanceUntilIdle()
        assertEquals(AccountPage.SAVE, account.state.value.page)
        assertEquals(review.preview, account.state.value.draft)
        assertEquals(listOf(Endpoint.SIGN_IN), calls)
        account.confirmSave()
        advanceUntilIdle()
        assertEquals(listOf(Endpoint.SIGN_IN, Endpoint.SAVE), calls)
    }

    @Test fun closingGuestLoginDiscardsHeldReview() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.close()
        account.review(requireNotNull(VerifiedReviewTest.nutrition()))
        account.close()
        account.open()
        account.authenticate("second-owner", password)
        advanceUntilIdle()
        assertEquals(AccountPage.WORKSPACE, account.state.value.page)
        assertNull(account.state.value.draft)
        assertEquals(listOf(Endpoint.SIGN_IN), calls)
    }

    @Test fun loginRestoreExplicitSaveAndLogoutProtectAnotherAccount() = runTest {
        val firstWindow = controller()
        advanceUntilIdle()
        firstWindow.authenticate("first-owner", password)
        firstWindow.authenticate("second-owner", password)
        advanceUntilIdle()
        assertEquals(listOf(Endpoint.SIGN_IN), calls)
        assertFalse(requireNotNull(vault.read()).contains(password))
        val account = controller()
        advanceUntilIdle()
        assertEquals(Endpoint.VERIFY, calls.last())
        assertEquals("first-owner", account.state.value.member?.identifier)
        val review = requireNotNull(VerifiedReviewTest.nutrition())
        account.review(review)
        assertFalse(Endpoint.SAVE in calls)
        account.confirmSave()
        account.confirmSave()
        advanceUntilIdle()
        assertEquals(1, calls.count { it == Endpoint.SAVE })
        val payload = requireNotNull(last)
        assertEquals("parse-private-v1", payload.value("consent"))
        assertEquals("review", payload.value("kind"))
        assertEquals(review.key(first), payload.value("key"))
        assertEquals(review.body, payload.getValue("body").jsonObject)
        assertEquals("0", payload.getValue("base").toString())
        assertTrue(account.state.value.notice.orEmpty().contains("이미"))
        account.reviews()
        advanceUntilIdle()
        assertEquals(1, account.state.value.reviews.size)
        account.back()
        account.logout(false)
        advanceUntilIdle()
        assertEquals(Endpoint.LOGOUT, calls.last())
        assertNull(vault.read())
        active = second
        account.authenticate("second-owner", password)
        advanceUntilIdle()
        assertEquals("second-owner", account.state.value.member?.identifier)
        assertTrue(account.state.value.reviews.isEmpty())
        assertNull(account.state.value.draft)
        assertNotEquals(review.key(first), review.key(second))
        account.open()
        account.logout(true)
        advanceUntilIdle()
        assertEquals(Endpoint.REVOKE, calls.last())
    }

    @Test fun mismatchedOwnerAndExpiredTokensNeverExposeRecords() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.authenticate("first-owner", password)
        advanceUntilIdle()
        responseOwner = second
        account.open()
        account.reviews()
        advanceUntilIdle()
        assertEquals(AccountPage.EXPIRED, account.state.value.page)
        assertNull(account.state.value.member)
        assertTrue(account.state.value.reviews.isEmpty())
        now = time.plusSeconds(3601)
        val restored = controller()
        advanceUntilIdle()
        assertEquals(AccountPage.EXPIRED, restored.state.value.page)
        assertFalse(Endpoint.VERIFY in calls)
        restored.logout(false)
        advanceUntilIdle()
        assertNull(vault.read())
    }

    @Test fun archivedDocumentsAreReadOnlyPaginatedAndNeverShowOriginals() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.authenticate("first-owner", password)
        advanceUntilIdle()
        account.open()
        account.reviews(archived = true)
        advanceUntilIdle()
        assertEquals(16, account.state.value.reviews.size)
        assertTrue(account.state.value.more)
        account.reviews(next = true)
        advanceUntilIdle()
        assertEquals("legacy-15", last?.value("after"))
        assertFalse(account.state.value.more)
        val summaries = account.state.value.reviews
        assertEquals(19, summaries.size)
        assertEquals(time.plusSeconds(18), summaries.first().eventTime)
        assertTrue(summaries.all { it.facts == listOf("증빙 3건 · 문서 버전 2건 · 확인 이력 1건") })
        account.confirmSave()
        advanceUntilIdle()
        assertFalse(Endpoint.SAVE in calls)
        account.back()
        account.reviews()
        advanceUntilIdle()
        assertFalse(account.state.value.archived)
        assertEquals(1, account.state.value.reviews.size)
    }

    @Test fun changedRecordDoesNotReplaceTheRemoteVersionOrRepeatWithoutConsent() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.authenticate("first-owner", password)
        advanceUntilIdle()
        account.review(requireNotNull(VerifiedReviewTest.nutrition()))
        error = "conflict"
        account.confirmSave()
        advanceUntilIdle()
        assertEquals("conflict", account.state.value.error)
        assertEquals(1, calls.count { it == Endpoint.SAVE })
        assertEquals("0", last?.get("base").toString())
        account.close()
        assertNull(account.state.value.draft)
    }

    @Test fun closingWhileCheckingDoesNotRevealAStoredIdentifier() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.authenticate("first-owner", password)
        advanceUntilIdle()
        val interrupted = controller()
        interrupted.close()
        advanceUntilIdle()
        assertEquals(AccountPage.WORKSPACE, interrupted.state.value.page)
        assertTrue(interrupted.state.value.offline)
        assertNull(interrupted.state.value.member)
        interrupted.open()
        interrupted.restore()
        advanceUntilIdle()
        assertEquals("first-owner", interrupted.state.value.member?.identifier)
        interrupted.open()
        error = "unavailable"
        interrupted.logout(false)
        advanceUntilIdle()
        assertNull(vault.read())
        assertTrue(interrupted.state.value.notice.orEmpty().contains("철회"))
    }

    @Test fun signupViaInviteAndVerifiedEmailChangeDoNotRetainSecrets() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.signupOptions()
        advanceUntilIdle()
        account.chooseEmail(false)
        account.authenticate("parse-user", password, password, "c".repeat(64), "first@example.test")
        advanceUntilIdle()
        assertEquals(Endpoint.INVITE, calls.last())
        assertEquals("이메일 미인증", account.state.value.member?.emailState)
        account.open()
        account.requestCode("second@example.test")
        advanceUntilIdle()
        assertEquals(Endpoint.LINK_REQUEST, calls.last())
        account.confirmLink("012345")
        advanceUntilIdle()
        assertEquals(Endpoint.LINK_CONFIRM, calls.last())
        assertEquals("이메일 인증 완료", account.state.value.member?.emailState)
        val content = requireNotNull(vault.read())
        listOf(password, "first@example.test", "c".repeat(64), "9".repeat(64), "012345").forEach {
            assertFalse(content.contains(it))
        }
    }

    @Test fun signupCodeCannotBeReusedAfterExpiryOrAddressChange() = runTest {
        val account = controller()
        advanceUntilIdle()
        account.signupOptions()
        advanceUntilIdle()
        account.requestCode("a@example.test")
        advanceUntilIdle()
        now = time.plusSeconds(601)
        account.authenticate("", password, password, code = "123456")
        assertEquals("code_expired", account.state.value.error)
        account.editEmail()
        assertNull(account.state.value.codeAddress)
        account.requestCode("b@example.test")
        advanceUntilIdle()
        account.authenticate("", password, "other", code = "123456")
        assertEquals("confirm", account.state.value.error)
        account.authenticate("", password, password, code = "123456")
        advanceUntilIdle()
        assertEquals(Endpoint.REGISTER, calls.last())
        assertEquals("b@example.test", account.state.value.member?.identifier)
    }

    @Test fun failedSecureWriteAttemptsServerRevocationAndDoesNotEnterWorkspace() = runTest {
        val broken = object : SomaVault {
            override fun read(): String? = null
            override fun write(value: String) = false
            override fun clear() = false
        }
        val account = controller(broken)
        advanceUntilIdle()
        account.authenticate("example", password)
        advanceUntilIdle()
        assertEquals(listOf(Endpoint.SIGN_IN, Endpoint.LOGOUT), calls)
        assertEquals("storage", account.state.value.error)
        assertNull(account.state.value.member)
    }

    @Test fun credentialsNeverGoToCustomHostsAndServerErrorsAreSanitized() {
        assertThrows(IllegalArgumentException::class.java) { ProductHttp("other.test/path") }
        assertEquals("expired", ProductHttp.reason(401, "anything", Endpoint.SAVE))
        assertEquals("verification", ProductHttp.reason(401, "verification", Endpoint.LINK_CONFIRM))
        assertEquals("unavailable", ProductHttp.reason(503, "private information", Endpoint.SIGN_IN))
        assertFalse(AccountInput.email("alias@id.soma.invalid"))
        assertFalse(AccountInput.password("한".repeat(25)))
        assertTrue(AccountInput.password("한".repeat(24)))
    }
}
