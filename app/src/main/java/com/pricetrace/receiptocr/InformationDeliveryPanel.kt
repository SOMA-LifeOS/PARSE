package com.pricetrace.receiptocr

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pricetrace.receiptocr.information.InformationArchiveViewModel
import com.pricetrace.receiptscanner.information.InformationDeliveryState

@Composable
internal fun InformationDeliveryPanel(model: InformationArchiveViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("소유 앱 검토함으로 전송", style = MaterialTheme.typography.titleMedium)
        Text("구조화 내용과 발췌·참조만 전송합니다. 원본 파일은 OCR에 남습니다. 실제 기록·통계 반영은 수신 앱에서 따로 승인하세요.")
        if (model.hasDeliverySession) {
            Button(enabled = !model.busy, onClick = model::prepareDelivery,
                modifier = Modifier.fillMaxWidth().testTag("information_prepare_delivery")) { Text("수신 계정 확인") }
            TextButton(enabled = !model.busy, onClick = model::logoutDelivery) { Text("이전 전송 계정 연결 해제") }
        } else {
            Text("연결된 수신 계정이 없습니다. 기기에 저장한 기록은 파일로 내보낼 수 있습니다.",
                style = MaterialTheme.typography.bodySmall)
        }
        model.deliveryPrepared?.let { ready ->
            Text("${ready.target.owner.label} · ${ready.target.email}")
            Row {
                Checkbox(model.deliveryConfirmed, { model.deliveryConfirmed = it }, enabled = !model.busy, modifier = Modifier.testTag("information_delivery_confirm"))
                Text("확인한 계정의 검토함으로 이 기록을 전송합니다.", modifier = Modifier.weight(1f).padding(top = 12.dp))
            }
            Button(enabled = !model.busy && model.deliveryConfirmed, onClick = model::sendDelivery,
                modifier = Modifier.fillMaxWidth().testTag("information_send_delivery")) { Text("확인한 계정으로 전송") }
        }
        model.deliveryHistory.forEach { attempt ->
            Text("${if (attempt.state == InformationDeliveryState.DELIVERED) "검토함 도착" else "완료 확인 필요"} · ${attempt.target.email}", style = MaterialTheme.typography.bodySmall)
            Text("${attempt.attemptedAt}\n${reviewFeedback(attempt.message)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
