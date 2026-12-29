package com.yeonsik.ingestion.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.pricetrace.receiptocr.soma.*
import java.util.UUID

/** The desktop process already keeps credentials in memory; don't add a plaintext settings file. */
@Composable
internal fun DesktopAccount(
    controller: DesktopIngestionController,
    batch: DesktopBatchCoordinator,
    onOpenInformation: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val account = remember {
        val project = System.getenv("PARSE_SOMA_PROJECT_REF")?.takeIf { it.matches(Regex("[a-z0-9]{20}")) }
            ?: SomaAccount.PROJECT
        SomaAccount.create(scope, InMemoryVault(), UUID.randomUUID().toString(), project)
    }
    val accountState by account.state.collectAsState()
    var entered by remember { mutableStateOf(false) }
    if (!entered && accountState.page != AccountPage.WORKSPACE) {
        AccountPanel(account, desktop = true)
        return
    }
    SideEffect { entered = true }
    CompositionLocalProvider(LocalParseAccount provides account) {
        val state by controller.state.collectAsState()
        val batchState by batch.state.collectAsState()
        val summary = remember(state, batchState.busy) {
            VerifiedReview.document(state.session, state.envelope,
                hasPendingChanges = state.reviewDrafts.isNotEmpty() || state.reviewFieldErrors.isNotEmpty() ||
                    state.busy || batchState.busy || state.draftSaveError != null || state.error != null ||
                    state.bundleMetadata?.needsLocalRevision == true ||
                    state.bundleValidationStatus == DesktopBundleValidationStatus.INVALID)
        }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                AccountEntry(Modifier.weight(1f).widthIn(max = 360.dp))
                ReviewEntry(summary)
                TextButton(onOpenInformation) { Text("정보 보관함") }
            }
            Box(Modifier.weight(1f)) { YeonsikCollectorApp(controller, batch) }
        }
    }
    if (accountState.page != AccountPage.WORKSPACE) {
        // A modal protects unsaved desktop fields and keeps the editor out of the tab order.
        DialogWindow(
            onCloseRequest = account::close,
            title = "SOMA 계정 · PARSE",
            state = rememberDialogState(width = 540.dp, height = 650.dp),
        ) {
            CollectorTheme { AccountPanel(account, desktop = true) }
        }
    }
}
