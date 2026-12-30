package com.pricetrace.receiptocr.soma

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

enum class AccountPage {
    CHECKING, WORKSPACE, LOGIN, EMAIL, INVITE, CODE, HELP, ACCOUNT, EXPIRED, OFFLINE, SAVE, REVIEWS,
}

data class SignupOptions(val email: Boolean, val invite: Boolean)

data class AccountState(
    val page: AccountPage = AccountPage.CHECKING,
    val member: Member? = null,
    val expired: Boolean = false,
    val offline: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val options: SignupOptions? = null,
    val codeAddress: String? = null,
    val codeExpires: Instant? = null,
    val draft: ReviewPreview? = null,
    val reviews: List<ReviewPreview> = emptyList(),
    val archived: Boolean = false,
    val more: Boolean = false,
) {
    val settingsTitle get() = if (member == null && !expired && !offline) "SOMA 로그인" else "SOMA 계정 관리"
    val settingsSubtitle get() = when {
        expired -> "세션 만료 · 다시 로그인해 주세요"
        offline -> "연결 확인 필요 · 기기 기록 사용 중"
        member != null -> "${member.identifier} · ${member.emailState}"
        else -> "아이디 없이 사용 중"
    }
}

/**
 * One owner per app installation. Commands originate on the UI dispatcher and are
 * serialized here. No credentials, drafts or server results live in saved UI state.
 */
class SomaAccount internal constructor(
    private val scope: CoroutineScope,
    private val vault: SomaVault,
    private val api: SomaApi,
    private val now: () -> Instant,
    private val io: CoroutineDispatcher,
) {
    companion object {
        // Public routing identifier only. Never attach Supabase service keys or legacy JWTs.
        const val PROJECT = "cpdcoomwikycgksnwwdo"

        fun create(
            scope: CoroutineScope,
            vault: SomaVault,
            installation: String,
            project: String = PROJECT,
        ): SomaAccount = SomaAccount(
            scope, vault, SomaApi(ProductHttp(project), installation, Instant::now), Instant::now, Dispatchers.IO,
        )
    }

    private val mutable = MutableStateFlow(AccountState())
    val state = mutable.asStateFlow()
    private var ui: AccountState
        get() = mutable.value
        set(value) { mutable.value = value }
    private var session: Session? = null
    private var challenge: Challenge? = null
    private var pending: VerifiedReview? = null
    private var cursor: String? = null
    private var request: Job? = null
    private var generation = 0L

    init { restore() }

    private fun switch(page: AccountPage, notice: String? = null) {
        challenge = null
        pending = null
        cursor = null
        ui = AccountState(page, session?.member, ui.expired, ui.offline, notice = notice)
    }

    private fun <T> submit(work: () -> T, accept: (T) -> Unit) {
        if (ui.busy) return
        val stamp = ++generation
        ui = ui.copy(busy = true, error = null, notice = null)
        request = scope.launch {
            try {
                val result = withContext(io) { work() }
                if (stamp == generation) accept(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (stamp == generation) failed((error as? SomaFailure)?.reason ?: "unavailable")
            } finally {
                if (stamp == generation) ui = ui.copy(busy = false)
            }
        }
    }

    private fun failed(reason: String) {
        when {
            reason == "expired" -> expire()
            ui.page == AccountPage.CHECKING -> {
                ui = AccountState(AccountPage.OFFLINE, offline = true, error = reason)
            }
            else -> ui = ui.copy(error = reason)
        }
    }

    private fun expire() {
        session = null
        challenge = null
        pending = null
        cursor = null
        ui = AccountState(AccountPage.EXPIRED, expired = true)
    }

    fun restore() {
        if (ui.busy || ui.page !in setOf(AccountPage.OFFLINE, AccountPage.CHECKING)) return
        ui = AccountState(AccountPage.CHECKING)
        submit({
            val raw = runCatching { vault.read() }.getOrElse { throw SomaFailure("storage") }
            raw?.let {
                val active = runCatching { Session.stored(it) }.getOrElse { throw SomaFailure("expired") }
                api.verify(active)
                active
            }
        }) {
            session = it
            switch(if (it == null) AccountPage.LOGIN else AccountPage.WORKSPACE)
        }
    }

    fun close() {
        if (ui.busy && ui.page != AccountPage.CHECKING) return
        if (ui.page == AccountPage.CHECKING) {
            ++generation
            request?.cancel()
            ui = AccountState(AccountPage.WORKSPACE, offline = true)
        }
        switch(AccountPage.WORKSPACE)
    }

    fun open() {
        if (ui.busy) return
        if (session?.member?.expires?.let { !now().isBefore(it) } == true) expire()
        switch(when {
            ui.expired -> AccountPage.EXPIRED
            ui.offline -> AccountPage.OFFLINE
            session != null -> AccountPage.ACCOUNT
            else -> AccountPage.LOGIN
        })
    }

    fun help() {
        if (!ui.busy && ui.page == AccountPage.LOGIN) switch(AccountPage.HELP)
    }

    fun back() {
        if (ui.busy) return
        when (ui.page) {
            AccountPage.CODE -> editEmail()
            AccountPage.EMAIL, AccountPage.INVITE, AccountPage.HELP -> switch(AccountPage.LOGIN)
            AccountPage.REVIEWS -> switch(AccountPage.ACCOUNT)
            AccountPage.ACCOUNT -> if (challenge != null) editEmail() else close()
            else -> close()
        }
    }

    fun signupOptions() {
        if (ui.page != AccountPage.LOGIN) return
        submit(api::options) { options ->
            switch(if (options.email) AccountPage.EMAIL else AccountPage.INVITE)
            ui = ui.copy(options = options)
        }
    }

    fun chooseEmail(email: Boolean) {
        val options = ui.options ?: return
        if (ui.busy || !options.email || !options.invite) return
        switch(if (email) AccountPage.EMAIL else AccountPage.INVITE)
        ui = ui.copy(options = options)
    }

    fun editEmail() {
        if (ui.busy) return
        challenge = null
        ui = ui.copy(
            page = if (session == null) AccountPage.EMAIL else AccountPage.ACCOUNT,
            codeAddress = null, codeExpires = null, error = null,
        )
    }

    fun requestCode(input: String) {
        if (ui.busy || ui.page !in setOf(AccountPage.ACCOUNT, AccountPage.EMAIL)) return
        val address = input.trim().lowercase()
        if (!AccountInput.email(address)) return failed("email")
        val active = session
        submit({ api.challenge(address, active) }) { result ->
            challenge = result
            ui = ui.copy(
                page = if (active == null) AccountPage.CODE else AccountPage.ACCOUNT,
                codeAddress = address, codeExpires = result.expires,
            )
        }
    }

    private fun saveSession(active: Session): Session {
        val stored = runCatching { vault.write(active.encode()) }.getOrDefault(false)
        if (!stored) {
            runCatching { api.logout(active, false) }
            throw SomaFailure("storage")
        }
        return active
    }

    fun authenticate(
        identifier: String,
        password: String,
        confirm: String = "",
        invitation: String = "",
        email: String = "",
        code: String = "",
    ) {
        if (ui.busy || ui.page !in setOf(AccountPage.LOGIN, AccountPage.INVITE, AccountPage.CODE)) return
        val enrolling = ui.page == AccountPage.INVITE
        val proof = challenge.takeIf { ui.page == AccountPage.CODE }
        if (ui.page == AccountPage.CODE && proof == null) return failed("code_expired")
        val login = proof?.email ?: identifier.trim().lowercase()
        val optional = email.trim().lowercase().takeIf { enrolling && it.isNotEmpty() }
        val invite = invitation.trim().takeIf { enrolling }
        when {
            enrolling && !AccountInput.id(login) -> return failed("id")
            !AccountInput.identifier(login) -> return failed("identifier")
            invite != null && !AccountInput.secret.matches(invite) -> return failed("invite")
            optional != null && !AccountInput.email(optional) -> return failed("email")
            proof != null && !now().isBefore(proof.expires) -> return failed("code_expired")
            proof != null && !AccountInput.code(code) -> return failed("code")
            !AccountInput.password(password) -> return failed("password")
            ui.page != AccountPage.LOGIN && password != confirm -> return failed("confirm")
        }
        submit({
            saveSession(api.login(login, password, invite, optional, proof, code))
        }) { active ->
            session = active
            val awaitingPreview = pending
            switch(AccountPage.WORKSPACE)
            awaitingPreview?.let(::review)
        }
    }

    fun confirmLink(code: String) {
        val active = session ?: return
        val proof = challenge ?: return
        if (!AccountInput.code(code)) return failed("code")
        if (!now().isBefore(proof.expires)) return failed("code_expired")
        submit({ saveSession(api.link(active, proof, code)) }) {
            session = it
            switch(AccountPage.ACCOUNT, "이메일 인증 완료")
        }
    }

    fun logout(all: Boolean) {
        if (ui.busy || ui.page !in setOf(AccountPage.ACCOUNT, AccountPage.EXPIRED, AccountPage.OFFLINE)) return
        val active = session
        if (all && active == null) return
        submit({
            val revoked = active != null && runCatching { api.logout(active, all) }.isSuccess
            if (!runCatching { vault.clear() }.getOrDefault(false)) throw SomaFailure("storage")
            revoked
        }) { revoked ->
            session = null
            ui = AccountState(AccountPage.LOGIN)
            switch(AccountPage.LOGIN, when {
                !revoked -> "이 기기의 로그인은 지웠습니다. 서버 철회를 확인하지 못했습니다. 다시 로그인해 전체 로그아웃을 실행하세요."
                all -> "모든 기기에서 로그아웃했습니다."
                else -> "이 기기에서 로그아웃했습니다."
            })
        }
    }

    fun review(candidate: VerifiedReview) {
        if (ui.busy || ui.page != AccountPage.WORKSPACE) return
        val active = session
        if (active == null) {
            open()
            // Only a successful sign-in from this sheet may resume this preview.
            // Switching screens discards it, and saving always takes another explicit action.
            if (ui.page == AccountPage.LOGIN) pending = candidate
            return
        }
        if (!now().isBefore(active.member.expires)) return expire()
        switch(AccountPage.SAVE)
        pending = candidate
        ui = ui.copy(draft = candidate.preview)
    }

    fun confirmSave() {
        if (ui.busy || ui.page != AccountPage.SAVE) return
        val candidate = pending ?: return
        val active = session ?: return
        submit({ api.save(active, candidate) }) { unchanged ->
            switch(AccountPage.ACCOUNT, if (unchanged) "이미 보관한 검수 요약입니다." else "검수 요약을 보관했습니다.")
        }
    }

    fun reviews(next: Boolean = false, archived: Boolean = ui.archived) {
        if (ui.busy || ui.page !in setOf(AccountPage.ACCOUNT, AccountPage.REVIEWS)) return
        if (next && ui.archived != archived) return
        val active = session ?: return
        val after = if (next) cursor ?: return else null
        submit({ api.reviews(active, after, archived) }) { result ->
            val previous = if (next) ui.reviews else emptyList()
            switch(AccountPage.REVIEWS)
            cursor = result.next
            ui = ui.copy(reviews = (previous + result.items).sortedByDescending { it.eventTime },
                archived = archived, more = cursor != null)
        }
    }
}
