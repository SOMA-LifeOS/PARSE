package com.pricetrace.receiptocr

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pricetrace.receiptscanner.domain.ReceiptPage
import com.pricetrace.receiptscanner.ocr.MlKitDocumentOcrEngine
import com.pricetrace.receiptscanner.ocr.OcrInputPage
import com.pricetrace.receiptscanner.ocr.OcrOutcome
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DopaReviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReceiptOcrTheme { Review() } }
    }

    // A screenshot is only read from the user picker. No OCR text is put in a delivery.
    private suspend fun extract(uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                require(buffer.size() + n <= 12 * 1024 * 1024)
                buffer.write(chunk, 0, n)
            }
            buffer.toByteArray()
        }
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        require(size.outWidth > 0 && size.outHeight > 0 && size.outWidth.toLong() * size.outHeight <= 16000000)
        val id = UUID.randomUUID().toString()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val page = ReceiptPage(id, id, "picker/$id", hash, size.outMimeType, size.outWidth, size.outHeight, 0, Instant.now().toString())
        MlKitDocumentOcrEngine().use {
            val result = it.recognize(id, listOf(OcrInputPage(page, bytes)))
            require(result is OcrOutcome.Success)
            result.document.rawText
        }
    }

    @Composable
    private fun Review() {
        val prefs = remember { getSharedPreferences("dopa-review", MODE_PRIVATE) }
        var device by remember { mutableStateOf(prefs.getString("device", null) ?: UUID.randomUUID().toString()) }
        var date by remember { mutableStateOf("") }
        var offset by remember { mutableStateOf("540") }
        var app by remember { mutableStateOf("") }
        var category by remember { mutableStateOf("미분류") }
        var minutes by remember { mutableStateOf("") }
        var ocr by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var output by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) scope.launch {
                busy = true
                ocr = ""
                app = ""
                date = ""
                minutes = ""
                category = "미분류"
                status = "문자를 읽고 있습니다."
                try {
                    ocr = extract(uri)
                    status = if (ocr.isBlank()) "문자를 찾지 못했습니다." else "원본과 후보를 비교하세요."
                } catch (_: Exception) {
                    status = "읽기에 실패했습니다. 이미지 크기와 한국어 인식 모델을 확인하세요."
                } finally { busy = false }
            }
        }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            val record = output
            output = null
            if (uri != null && record != null) scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                            it.write(record)
                            it.newLine()
                        }
                    }
                    prefs.edit().putString("device", device).apply()
                    status = "검수한 앱 한 건을 저장했습니다. DOPA에서 가져오세요."
                } catch (_: Exception) { status = "저장 위치를 확인하세요." }
            }
        }
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("DOPA · 스크린 타임", style = MaterialTheme.typography.headlineSmall)
            Text("기기 한 대의 일간 화면을 선택하세요. 주간 합계나 전체 기기 합계는 사용할 수 없습니다.")
            Button(onClick = { pick.launch("image/*") }, enabled = !busy) { Text("스크린샷 선택") }
            Text(status)
            if (ocr.isNotBlank()) {
                Text(ocr, style = MaterialTheme.typography.bodySmall)
                remember(ocr) { DopaReview.candidates(ocr) }.take(30).forEach { item ->
                    OutlinedButton(onClick = { app = item.app; minutes = item.minutes.toString() }) {
                        Text(item.app + " · " + item.minutes + "분")
                    }
                }
                Text("단축어와 같은 기기 UUID를 사용하세요. 다른 기기는 다른 UUID를 지정하세요.")
                OutlinedTextField(device, { device = it }, label = { Text("기기 UUID") }, singleLine = true)
                OutlinedTextField(date, { date = it }, label = { Text("관측일 yyyy-MM-dd") }, singleLine = true)
                OutlinedTextField(offset, { offset = it }, label = { Text("UTC 시차(분) · 한국 540") }, singleLine = true)
                OutlinedTextField(app, { app = it }, label = { Text("앱 이름") }, singleLine = true)
                OutlinedTextField(category, { category = it }, label = { Text("분류") }, singleLine = true)
                OutlinedTextField(minutes, { minutes = it }, label = { Text("일간 사용 시간(분)") }, singleLine = true)
                Text("위 값과 기록 ID만 파일에 담습니다. 사진과 인식 원문은 보내지 않습니다.")
                Button(onClick = {
                    try {
                        output = DopaReview.encode(UUID.fromString(device), LocalDate.parse(date), offset.toInt(), app, category, minutes.toInt())
                        save.launch("DOPA-$date.jsonl")
                    } catch (_: Exception) { status = "날짜, UUID, 시차, 앱 이름과 사용 시간을 확인하세요." }
                }) { Text("원본 대조 완료 · 파일 저장") }
            }
            TextButton(onClick = { finish() }) { Text("닫기") }
        }
    }
}
