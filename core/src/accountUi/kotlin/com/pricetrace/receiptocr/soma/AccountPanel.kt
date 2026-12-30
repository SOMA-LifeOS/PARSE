package com.pricetrace.receiptocr.soma

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

val LocalParseAccount = staticCompositionLocalOf<SomaAccount?> { null }

/** First row in Android settings and first account control in the desktop workspace. */
@Composable
fun AccountEntry(modifier: Modifier = Modifier) {
    val account = LocalParseAccount.current ?: return
    val state by account.state.collectAsState()
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(14.dp), color = colors.surface, modifier = modifier) {
        Row(
            Modifier.testTag("settings-soma-account").clickable(role = Role.Button, onClick = account::open)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(state.settingsTitle, fontSize = 16.sp, color = colors.secondary, fontWeight = FontWeight.SemiBold)
                Text(state.settingsSubtitle, color = colors.onSurfaceVariant, fontSize = 14.sp)
            }
            AccountIcon(Symbol.NEXT)
        }
    }
}

@Composable
fun ReviewEntry(review: VerifiedReview?, modifier: Modifier = Modifier) {
    val account = LocalParseAccount.current ?: return
    if (review == null) return
    val state by account.state.collectAsState()
    OutlinedButton(
        onClick = { account.review(review) },
        enabled = !state.busy,
        modifier = modifier.heightIn(min = 48.dp).testTag("soma-review"),
    ) {
        Text(if (state.member != null) "SOMA에 검수 요약 보관" else "SOMA 로그인 후 검수 요약 보관")
    }
}

@Composable
fun AccountPanel(account: SomaAccount, modifier: Modifier = Modifier, desktop: Boolean = false) {
    val state by account.state.collectAsState()
    if (state.page == AccountPage.WORKSPACE) return
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier.fillMaxSize().background(colors.background)
            .semantics { paneTitle = "SOMA 계정 공간" }
            .onPreviewKeyEvent {
                if (it.key != Key.Escape) false else {
                    if (it.type == KeyEventType.KeyUp) account.back()
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val wide = maxWidth >= 600.dp
        val short = maxHeight <= 580.dp
        val horizontal = when {
            maxWidth < 375.dp -> 20.dp
            maxWidth < 480.dp -> 24.dp
            else -> 36.dp
        }
        Surface(
            Modifier.padding(vertical = if (wide && !short) 24.dp else 0.dp)
                .widthIn(max = 480.dp).fillMaxWidth()
                .then(if (wide) Modifier else Modifier.fillMaxHeight()),
            shape = if (wide) RoundedCornerShape(16.dp) else RectangleShape,
            color = colors.surface,
        ) {
            Column(Modifier.padding(horizontal = horizontal)) {
                AccountHeader(account, state, short)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = !wide)) {
                    val height = maxHeight
                    key(state.page, state.codeAddress, state.archived) {
                        val scrolling = rememberScrollState()
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(scrolling)
                                .heightIn(min = if (wide) 0.dp else height)
                                .padding(top = if (short) 12.dp else 24.dp, bottom = when {
                                    short -> 20.dp
                                    wide -> 36.dp
                                    else -> 32.dp
                                }).testTag("soma-form"),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            when (state.page) {
                                AccountPage.LOGIN, AccountPage.INVITE, AccountPage.EMAIL, AccountPage.CODE ->
                                    Credentials(account, state, desktop)
                                AccountPage.ACCOUNT -> AccountDetails(account, state, desktop)
                                AccountPage.SAVE, AccountPage.REVIEWS -> ReviewLibrary(account, state)
                                AccountPage.HELP -> LoginHelp(account)
                                AccountPage.CHECKING, AccountPage.EXPIRED, AccountPage.OFFLINE ->
                                    ConnectionStatus(account, state)
                                AccountPage.WORKSPACE -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountHeader(account: SomaAccount, state: AccountState, short: Boolean) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (short) 48.dp else 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.page in listOf(AccountPage.INVITE, AccountPage.EMAIL, AccountPage.CODE,
                AccountPage.REVIEWS, AccountPage.HELP) || state.codeAddress != null
        ) {
            IconButton(account::back, enabled = !state.busy,
                modifier = Modifier.semantics { contentDescription = "이전 화면" },
            ) { AccountIcon(Symbol.BACK) }
        }
        Text("SOMA", color = MaterialTheme.colorScheme.secondary, fontSize = 19.sp,
            letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
        VerticalDivider(Modifier.height(16.dp).padding(horizontal = 14.dp))
        Text("PARSE", fontSize = 14.sp, modifier = Modifier.weight(1f))
        IconButton(account::close, enabled = !state.busy || state.page == AccountPage.CHECKING,
            modifier = Modifier.testTag("soma-close").semantics { contentDescription = "기기 기록" },
        ) { AccountIcon(Symbol.CLOSE) }
    }
}

@Composable
private fun Title(name: String, description: String) {
    Text(name, Modifier.semantics { heading() }, fontSize = 28.sp, lineHeight = 37.sp,
        fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
    Text(description, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 15.sp, lineHeight = 24.sp)
    Spacer(Modifier.height(28.dp))
}

@Composable
private fun Feedback(state: AccountState) {
    val error = state.error?.takeIf { fieldFor(it) == null }
    val message = error?.let(::errorMessage) ?: state.notice ?: return
    Text(
        message,
        Modifier.padding(bottom = 12.dp).semantics {
            liveRegion = if (error == null) LiveRegionMode.Polite else LiveRegionMode.Assertive
        },
        color = if (error == null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
        fontSize = 14.sp, lineHeight = 21.sp,
    )
}

@Composable
private fun Credentials(account: SomaAccount, state: AccountState, desktop: Boolean) {
    val login = state.page == AccountPage.LOGIN
    val invite = state.page == AccountPage.INVITE
    val email = state.page == AccountPage.EMAIL
    val code = state.page == AccountPage.CODE
    var address by remember { mutableStateOf("") }
    var identifier by remember { mutableStateOf("") }
    var invitation by remember { mutableStateOf("") }
    var verification by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val submit = {
        if (email) account.requestCode(address)
        else account.authenticate(identifier, password, confirmation, invitation, address, verification)
    }
    when {
        login -> Title("SOMA 로그인", "다른 기기에서도 검수한 내용을 확인하세요.")
        code -> Title("이메일 인증", "받은 인증 코드를 입력하고 비밀번호를 설정하세요.")
        invite -> Title("계정 만들기", "아이디로 가입하고 이메일은 나중에 인증할 수 있습니다.")
        else -> Title("계정 만들기", "이메일로 받은 인증 코드를 확인하면 계정이 만들어집니다.")
    }
    if ((email || invite) && state.options?.let { it.email && it.invite } == true) {
        Row(Modifier.fillMaxWidth().padding(bottom = 18.dp).semantics { contentDescription = "가입 방식" }) {
            listOf("이메일로 가입", "초대 코드로 가입").forEachIndexed { index, name ->
                val isActive = (index == 0) == email
                Column(Modifier.weight(1f)) {
                    TextButton({ account.chooseEmail(index == 0) }, Modifier.fillMaxWidth().semantics { selected = isActive },
                        enabled = !state.busy,
                    ) { Text(name, fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal) }
                    HorizontalDivider(color = if (isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (login || invite) AccountText(
            if (invite) "아이디" else "이메일 또는 아이디",
            if (invite) "영문 소문자로 시작하는 4~32자" else "이메일 또는 아이디 입력",
            if (invite) "id" else "identifier", identifier, { identifier = it }, state, desktop, first = true,
        )
        if (invite) AccountText("초대 코드", "초대 코드 64자리 붙여넣기", "invite", invitation,
            { invitation = it }, state, desktop)
        if (email || invite) AccountText(if (invite) "이메일 (선택)" else "이메일", "name@example.com", "email",
            address, { address = it }, state, desktop, first = email, submit = submit.takeIf { email })
        if (code) VerificationField(state, desktop, verification, { verification = it })
        if (!email) {
            AccountText("비밀번호", if (login) "비밀번호 입력" else "12자 이상", "password",
                password, { password = it }, state, desktop, submit = submit.takeIf { login },
                helper = if (login) null else "12자 이상, UTF-8 기준 72바이트 이내")
            if (!login) AccountText("비밀번호 확인", "비밀번호를 한 번 더 입력하세요", "confirm", confirmation,
                { confirmation = it }, state, desktop, submit = submit)
        }
    }
    Spacer(Modifier.height(24.dp))
    Feedback(state)
    val label = when {
        login -> if (state.busy) "로그인 중…" else "로그인"
        email -> if (state.busy) "인증 메일 보내는 중…" else "인증 코드 받기"
        state.busy -> "가입 중…"
        invite -> "초대로 가입하기"
        else -> "인증하고 가입"
    }
    val expired = state.codeExpires?.let { !Instant.now().isBefore(it) } ?: false
    AccountAction(label, submit, !state.busy && !expired, "soma-submit")
    if (code) EditEmail(account, state)
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (login) Text("처음이신가요?", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(if (login) account::signupOptions else account::open, enabled = !state.busy,
            modifier = Modifier.testTag("soma-alternate"),
        ) { Text(if (login) "계정 만들기" else "이미 계정이 있어요", color = MaterialTheme.colorScheme.secondary) }
    }
    LocalOption(account, !state.busy, login)
}

@Composable
private fun VerificationField(
    state: AccountState,
    desktop: Boolean,
    code: String,
    change: (String) -> Unit,
    submit: (() -> Unit)? = null,
) {
    var seconds by remember { mutableLongStateOf(0) }
    LaunchedEffect(state.codeExpires) {
        val until = state.codeExpires ?: return@LaunchedEffect
        do {
            seconds = Duration.between(Instant.now(), until).seconds.coerceAtLeast(0)
            delay(1000)
        } while (seconds > 0)
    }
    Text(state.codeAddress.orEmpty(), fontWeight = FontWeight.Medium)
    val remaining = if (seconds <= 0) "새 코드를 요청하세요."
        else "코드 유효 시간 · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    AccountText("인증 코드", "숫자 6자리", "code", code,
        { change(it.filter { c -> c in '0'..'9' }.take(6)) }, state, desktop, first = true,
        helper = remaining, submit = submit)
}

@Composable
private fun EditEmail(account: SomaAccount, state: AccountState) {
    TextButton(account::editEmail, enabled = !state.busy) { Text("이메일 수정 또는 코드 다시 받기") }
}

@Composable
private fun LocalOption(account: SomaAccount, enabled: Boolean, withHelp: Boolean) {
    HorizontalDivider(Modifier.padding(top = 20.dp, bottom = 12.dp))
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(account::close, modifier = Modifier.testTag("soma-guest"), enabled = enabled,
            contentPadding = PaddingValues(vertical = 10.dp),
        ) {
            AccountIcon(Symbol.LOCAL)
            Text("아이디 없이 사용", Modifier.padding(start = 6.dp))
        }
        if (withHelp) TextButton(account::help, modifier = Modifier.testTag("soma-help"),
            enabled = enabled, contentPadding = PaddingValues(vertical = 10.dp),
        ) {
            AccountIcon(Symbol.HELP)
            Text("로그인 도움말", Modifier.padding(start = 6.dp))
        }
    }
    Text("아이디 없이 작성한 기록은 이 기기에만 저장됩니다.", color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp, lineHeight = 20.sp)
}

@Composable
private fun LoginHelp(account: SomaAccount) {
    Title("로그인 도움말", "기존 SOMA 계정을 PARSE에서도 사용할 수 있습니다.")
    listOf(
        "어떤 정보로 로그인하나요?" to "이메일로 가입했다면 인증한 주소를 입력하세요. 초대로 가입했다면 아이디나 인증한 이메일을 사용하세요.",
        "인증 메일이 도착하지 않나요?" to "주소와 스팸함을 확인하세요. 처음 요청한 뒤 1분이 지나면 새 코드를 요청할 수 있습니다.",
        "비밀번호를 잊으셨나요?" to "현재 비밀번호 재설정은 지원하지 않습니다. 기기 기록은 로그인 없이 열 수 있습니다.",
    ).forEach { (question, answer) ->
        Text(question, fontWeight = FontWeight.SemiBold)
        Text(answer, Modifier.padding(top = 6.dp, bottom = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LocalOption(account, true, false)
}

@Composable
private fun AccountDetails(account: SomaAccount, state: AccountState, desktop: Boolean) {
    val member = state.member ?: return
    Title("SOMA 계정 관리", member.identifier)
    var email by remember { mutableStateOf(member.email.orEmpty()) }
    var code by remember { mutableStateOf("") }
    Text(member.emailState, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.secondary)
    if (member.emailVerified) {
        if (member.email != member.identifier) Text(member.email.orEmpty())
    } else {
        Text("인증을 마치면 아이디와 이메일 모두 로그인에 사용할 수 있습니다.",
            Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        val send = { if (state.codeAddress == null) account.requestCode(email) else account.confirmLink(code) }
        if (state.codeAddress == null) {
            AccountText("이메일", "name@example.com", "email", email, { email = it }, state,
                desktop, first = true, submit = send)
        } else VerificationField(state, desktop, code, { code = it }, submit = send)
        Spacer(Modifier.height(12.dp))
        AccountAction(if (state.codeAddress == null) "인증 코드 받기" else "이메일 인증하기",
            send, !state.busy, "soma-link")
        if (state.codeAddress != null) EditEmail(account, state)
    }
    Text("로그인 만료 예정 · ${member.expires.localTime()}", Modifier.padding(vertical = 16.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    Feedback(state)
    HorizontalDivider()
    Text("내 검수 기록", Modifier.padding(top = 20.dp, bottom = 12.dp), fontWeight = FontWeight.SemiBold)
    AccountAction("검수 보관함", { account.reviews() }, !state.busy, "soma-reviews", primary = member.emailVerified)
    Spacer(Modifier.height(10.dp))
    AccountAction("이전 문서", { account.reviews(archived = true) }, !state.busy, "soma-archive", primary = false)
    Text("모든 기기에서 로그아웃하면 다른 SOMA 앱의 로그인도 종료됩니다.",
        Modifier.padding(top = 24.dp, bottom = 8.dp), fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    var ask by remember { mutableStateOf(false) }
    TextButton({ account.logout(false) }, enabled = !state.busy) { Text("이 기기에서 로그아웃") }
    TextButton({ ask = true }, enabled = !state.busy) {
        Text("모든 기기에서 로그아웃", color = MaterialTheme.colorScheme.error)
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("모든 기기에서 로그아웃할까요?") },
        text = { Text("다른 SOMA 앱도 다시 로그인해야 합니다. 기기 기록은 유지됩니다.") },
        confirmButton = { TextButton({ ask = false; account.logout(true) }) { Text("전체 로그아웃") } },
        dismissButton = { TextButton({ ask = false }) { Text("취소") } },
    )
    TextButton(account::close, enabled = !state.busy) { Text("기기 기록으로 돌아가기") }
}

@Composable
private fun ConnectionStatus(account: SomaAccount, state: AccountState) {
    val message = when (state.page) {
        AccountPage.EXPIRED -> "로그인 시간이 만료됐습니다. 다시 로그인하세요."
        AccountPage.OFFLINE -> "계정을 확인할 수 없습니다. 기기 기록은 계속 사용할 수 있습니다."
        else -> "계정을 확인하고 있습니다."
    }
    Title("SOMA 계정", message)
    Feedback(state)
    if (state.page == AccountPage.CHECKING) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (state.offline) AccountAction("다시 확인", account::restore, !state.busy, "soma-retry")
    if (state.page != AccountPage.CHECKING) {
        TextButton({ account.logout(false) }, enabled = !state.busy) { Text("이 기기에서 로그아웃") }
    }
    TextButton(account::close, enabled = !state.busy || state.page == AccountPage.CHECKING) {
        Text("기기 기록으로 돌아가기")
    }
}

@Composable
private fun ReviewLibrary(account: SomaAccount, state: AccountState) {
    val saving = state.page == AccountPage.SAVE
    val subtitle = when {
        saving -> "${state.member?.identifier.orEmpty()} 계정에 아래 항목만 보관합니다. 원본 이미지와 OCR 원문은 전송하지 않습니다."
        state.archived -> "이전 증빙의 등록 시각과 건수입니다. 원본은 여기에서 열 수 없습니다."
        else -> "직접 선택해 보관한 검수 요약입니다. 검수 시각을 기준으로 표시합니다."
    }
    Title(when { saving -> "검수 요약 보관"; state.archived -> "이전 문서"; else -> "검수 보관함" }, subtitle)
    val rows = if (saving) listOfNotNull(state.draft) else state.reviews
    if (rows.isEmpty() && !state.more) Text(if (state.archived) "이전 문서가 없습니다." else "아직 보관한 검수 요약이 없습니다.")
    rows.forEach { review ->
        Text(review.title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        Text(review.eventTime.localTime(), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        review.facts.forEach { Text(it, Modifier.padding(top = 6.dp)) }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
    }
    Feedback(state)
    if (saving) AccountAction(if (state.busy) "보관 중…" else "내 계정에 보관", account::confirmSave,
        !state.busy, "soma-confirm-review")
    if (state.more) AccountAction("더 보기", { account.reviews(next = true) }, !state.busy, "soma-more")
    TextButton(if (saving) account::close else account::back, enabled = !state.busy) {
        Text(if (saving) "취소" else "계정 관리로 돌아가기")
    }
}

private fun Instant.localTime(): String = DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm", Locale.KOREAN)
    .withZone(ZoneId.systemDefault()).format(this)
