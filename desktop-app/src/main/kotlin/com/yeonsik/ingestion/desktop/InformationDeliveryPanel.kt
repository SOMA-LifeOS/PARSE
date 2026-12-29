package com.yeonsik.ingestion.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pricetrace.receiptscanner.information.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun InformationDeliveryPanel(record: InformationRecord, store: DesktopInformationStore,
    delivery: DesktopInformationDelivery, journal: InformationDeliveryJournal, onBusy: (Boolean) -> Unit) {
    val recordId = record.id
    val scope = rememberCoroutineScope()
    var connected by remember(recordId) {
        val account = delivery.connections.read(record.owner)
        mutableStateOf(account.userId.isNotBlank() && account.accessToken.isNotBlank())
    }
    var prepared by remember(recordId) { mutableStateOf<PreparedInformationDelivery?>(null) }
    var confirmed by remember(recordId) { mutableStateOf(false) }
    var busy by remember(recordId) { mutableStateOf(false) }
    var message by remember(recordId) { mutableStateOf<String?>(null) }
    var history by remember(recordId) { mutableStateOf<List<InformationDeliveryAttempt>>(emptyList()) }
    LaunchedEffect(recordId) { runCatching { withContext(Dispatchers.IO) { journal.attempts(recordId) } }
        .onSuccess { history = it }.onFailure { message = "전송 이력을 읽지 못했습니다. 보관함 파일을 확인하세요." } }
    fun run(action: suspend () -> String) {
        if (busy) return
        busy = true; onBusy(true)
        scope.launch {
            try {
                message = try { action() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (error: Exception) { error.message ?: "처리하지 못했습니다." }
                runCatching { withContext(Dispatchers.IO) { journal.attempts(recordId) } }
                    .onSuccess { history = it }.onFailure { message = "전송 이력을 읽지 못했습니다. 같은 기록으로 수신 여부를 다시 확인하세요." }
            } finally { busy = false; onBusy(false) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${record.owner.label} 검토함으로 직접 전송", style = MaterialTheme.typography.titleMedium)
        Text("구조화 내용과 연결된 발췌·참조만 전송합니다. 원본 파일은 이 보관함에 남습니다. 실제 기록·통계 반영은 수신 앱에서 별도로 승인하세요.")
        if (connected) {
            Button(enabled = !busy, onClick = { confirmed = false; prepared = null; run {
                prepared = delivery.prepare(withContext(Dispatchers.IO) { store.reviewedRecord(recordId) })
                "아래 수신 계정과 전송 내용을 확인하세요."
            } }) { Text("수신 계정 확인") }
            TextButton(enabled = !busy, onClick = { run {
                withContext(Dispatchers.IO) { delivery.gateway.signOut(record.owner) }
                prepared = null
                confirmed = false
                connected = false
                "이전 전송 계정과의 연결을 해제했습니다."
            } }) { Text("이전 전송 계정 연결 해제") }
        } else Text("연결된 수신 계정이 없습니다. 기기에 저장한 기록은 파일로 내보낼 수 있습니다.",
            style = MaterialTheme.typography.bodySmall)
        prepared?.let { ready ->
            Text("${ready.target.owner.label} · ${ready.target.email}")
            Row { Checkbox(confirmed, { confirmed = it }, enabled = !busy)
                Text("이 계정의 검토함으로 현재 기록을 전송합니다.", modifier = Modifier.padding(top = 12.dp)) }
            Button(enabled = !busy && confirmed, onClick = { confirmed = false; run {
                val current = withContext(Dispatchers.IO) { store.reviewedRecord(recordId) }
                withContext(Dispatchers.IO) { journal.deliver(current, ready, delivery.gateway) }
                prepared = null; "검토함 도착을 확인했습니다. ${record.owner.label}에서 내용을 검토하고 실제 기록 반영을 승인하세요."
            } }) { Text("확인한 계정으로 전송") }
        }
        message?.let { Text(it) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        history.forEach { attempt ->
            Text("${if (attempt.state == InformationDeliveryState.DELIVERED) "검토함 도착" else "완료 확인 필요"} · ${attempt.target.email} · ${attempt.attemptedAt}", style = MaterialTheme.typography.bodySmall)
            Text(attempt.message, style = MaterialTheme.typography.bodySmall)
        }
    }
}
