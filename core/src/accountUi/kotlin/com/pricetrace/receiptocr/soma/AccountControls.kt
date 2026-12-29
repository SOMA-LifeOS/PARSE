package com.pricetrace.receiptocr.soma

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class Symbol { BACK, CLOSE, EYE, HIDE, NEXT, LOCAL, HELP }

@Composable
internal fun AccountIcon(symbol: Symbol) {
    val ink = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val s = size.width / 24f
        val stroke = Stroke(1.8f * s, cap = StrokeCap.Round)
        fun point(x: Float, y: Float) = Offset(x * s, y * s)
        fun line(x: Float, y: Float, x2: Float, y2: Float) =
            drawLine(ink, point(x, y), point(x2, y2), stroke.width, StrokeCap.Round)
        when (symbol) {
            Symbol.BACK -> { line(15f, 5f, 8f, 12f); line(8f, 12f, 15f, 19f) }
            Symbol.NEXT -> { line(9f, 5f, 16f, 12f); line(16f, 12f, 9f, 19f) }
            Symbol.CLOSE -> { line(5f, 5f, 19f, 19f); line(19f, 5f, 5f, 19f) }
            Symbol.EYE, Symbol.HIDE -> {
                val eye = Path().apply {
                    moveTo(2 * s, 12 * s)
                    cubicTo(7 * s, 3 * s, 17 * s, 3 * s, 22 * s, 12 * s)
                    cubicTo(17 * s, 21 * s, 7 * s, 21 * s, 2 * s, 12 * s)
                    close()
                }
                drawPath(eye, ink, style = stroke)
                drawCircle(ink, 2.8f * s, style = stroke)
                if (symbol == Symbol.HIDE) line(4f, 4f, 20f, 20f)
            }
            Symbol.LOCAL -> {
                drawRoundRect(ink, point(4f, 2f), androidx.compose.ui.geometry.Size(16 * s, 20 * s),
                    androidx.compose.ui.geometry.CornerRadius(3 * s), style = stroke)
                line(10f, 18f, 14f, 18f)
            }
            Symbol.HELP -> {
                drawCircle(ink, 9.5f * s, style = stroke)
                drawPath(Path().apply {
                    moveTo(9 * s, 9 * s)
                    cubicTo(10 * s, 4 * s, 18 * s, 8 * s, 13 * s, 12 * s)
                    lineTo(12 * s, 13 * s)
                }, ink, style = stroke)
                drawCircle(ink, 1f * s, point(12f, 16.5f))
            }
        }
    }
}

@Composable
internal fun AccountAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    tag: String,
    primary: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
    val shape = RoundedCornerShape(10.dp)
    if (primary) {
        Button(onClick, modifier, enabled, shape,
            colors = ButtonDefaults.buttonColors(containerColor = colors.secondary, contentColor = colors.onSecondary),
        ) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
    } else {
        OutlinedButton(onClick, modifier, enabled, shape) { Text(text, fontSize = 15.sp) }
    }
}

@Composable
internal fun AccountText(
    label: String,
    hint: String,
    id: String,
    value: String,
    change: (String) -> Unit,
    state: AccountState,
    desktop: Boolean,
    first: Boolean = false,
    helper: String? = null,
    submit: (() -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val error = state.error?.takeIf { fieldFor(it) == id }?.let(::errorMessage)
    val secret = id == "password" || id == "confirm" || id == "invite"
    var revealed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val keyboard = when {
        secret -> KeyboardType.Password
        id == "code" -> KeyboardType.NumberPassword
        id == "id" -> KeyboardType.Ascii
        else -> KeyboardType.Email
    }
    val role = when (id) {
        "email" -> ContentType.EmailAddress
        "id", "identifier" -> ContentType.Username
        "password" -> if (state.page == AccountPage.LOGIN) ContentType.Password else ContentType.NewPassword
        "confirm" -> ContentType.NewPassword
        "code" -> ContentType.SmsOtpCode
        else -> null
    }
    LaunchedEffect(error) {
        if ((first && desktop) || error != null) focus.requestFocus()
    }
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        BasicTextField(
            value, change, enabled = !state.busy, singleLine = true, interactionSource = interactions,
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("soma-$id")
                .semantics {
                    contentDescription = label
                    if (role != null) contentType = role
                    if (error != null) error(error)
                    if (secret) password()
                },
            textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = colors.onSurface),
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboard,
                imeAction = if (submit != null) ImeAction.Done else ImeAction.Next,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(
                onDone = { if (!state.busy) submit?.invoke() },
                onNext = { manager.moveFocus(FocusDirection.Next) },
            ),
            visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
            cursorBrush = SolidColor(colors.secondary),
        ) { input ->
            val line = when {
                error != null -> colors.error
                focused -> colors.secondary
                else -> colors.outline
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .border(if (focused) 2.dp else 1.dp, line, RoundedCornerShape(10.dp))
                    .padding(start = 12.dp, end = if (secret) 0.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).padding(vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, color = colors.onSurfaceVariant, fontSize = 15.sp)
                    input()
                }
                if (secret) {
                    IconButton(onClick = { revealed = !revealed }, enabled = !state.busy,
                        modifier = Modifier.semantics {
                            contentDescription = label + if (revealed) " 숨기기" else " 표시"
                            stateDescription = if (revealed) "표시 중" else "숨김"
                        },
                    ) { AccountIcon(if (revealed) Symbol.HIDE else Symbol.EYE) }
                }
            }
        }
        if (error != null || helper != null) {
            Text(error ?: helper.orEmpty(), Modifier.padding(top = 6.dp).semantics {
                if (error != null) liveRegion = LiveRegionMode.Assertive
            }, fontSize = 14.sp, color = if (error == null) colors.onSurfaceVariant else colors.error)
        }
    }
}

internal fun fieldFor(reason: String) = when (reason) {
    "login_taken", "id" -> "id"
    "email_taken", "email" -> "email"
    "invitation", "invite" -> "invite"
    "verification", "code_expired", "code" -> "code"
    "password", "confirm", "identifier" -> reason
    else -> null
}

internal fun errorMessage(reason: String) = when (reason) {
    "identifier" -> "이메일 주소 또는 4~32자 아이디를 확인하세요."
    "id" -> "영문 소문자로 시작하는 4~32자 아이디를 입력하세요. 숫자, 밑줄, 붙임표도 쓸 수 있습니다."
    "email" -> "인증 메일을 받을 이메일 주소를 확인하세요."
    "invite" -> "초대 코드 64자리를 모두 붙여 넣으세요."
    "code" -> "메일의 인증 코드 6자리를 입력하세요."
    "code_expired" -> "인증 코드가 만료됐습니다. 새 코드를 요청하세요."
    "password" -> "비밀번호를 12자 이상, UTF-8 기준 72바이트 이내로 입력하세요."
    "confirm" -> "비밀번호가 일치하지 않습니다. 다시 입력하세요."
    "credentials" -> "이메일 또는 아이디와 비밀번호를 확인하고 다시 로그인하세요."
    "invitation" -> "초대 코드를 확인하세요. 이미 썼거나 만료됐다면 새 코드를 받으세요."
    "verification" -> "인증 코드를 확인하세요. 5번 틀렸거나 만료됐다면 새 코드를 받으세요."
    "signup_closed" -> "지금은 이 방법으로 가입할 수 없습니다. 기존 계정으로 로그인하세요."
    "login_taken" -> "이미 사용 중인 아이디입니다. 다른 아이디를 입력하세요."
    "email_taken" -> "다른 계정에서 인증한 이메일입니다. 다른 주소를 입력하세요."
    "already_verified" -> "이미 인증한 계정입니다. 다시 로그인해 등록한 주소를 확인하세요."
    "slow_down" -> "요청이 너무 많습니다. 잠시 기다린 뒤 다시 시도하세요."
    "mail_unavailable" -> "인증 메일을 보낼 수 없습니다. 잠시 후 다시 시도하세요."
    "invalid", "too_large" -> "입력 내용과 길이를 확인하세요."
    "conflict" -> "이미 보관한 내용과 달라 이번 요약은 전송하지 않았습니다. 기기 기록은 그대로 남습니다."
    "storage" -> "기기 저장 공간과 접근 권한을 확인한 뒤 다시 시도하세요."
    else -> "서버에 연결할 수 없습니다. 인터넷 연결을 확인하고 다시 시도하세요."
}
