package com.pricetrace.receiptocr

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import com.pricetrace.receiptocr.security.EncryptedStringStore
import com.pricetrace.receiptocr.soma.AccountPage
import com.pricetrace.receiptocr.soma.AccountPanel
import com.pricetrace.receiptocr.soma.LocalParseAccount
import com.pricetrace.receiptocr.soma.SomaAccount
import com.pricetrace.receiptocr.soma.SomaVault
import kotlinx.coroutines.CoroutineScope
import java.util.UUID

internal fun androidAccount(context: Context, scope: CoroutineScope): SomaAccount {
    val project = BuildConfig.PARSE_SOMA_PROJECT_REF.ifEmpty { SomaAccount.PROJECT }
    val device = context.getSharedPreferences("parse_soma_v1", Context.MODE_PRIVATE)
    val installation = device.getString(project, null)
        ?: UUID.randomUUID().toString().also { id -> device.edit { putString(project, id) } }
    val encrypted = EncryptedStringStore(context, "parse_soma_$project", "parse_soma_session_$project")
    val vault = object : SomaVault {
        override fun read() = encrypted.read("session")
        override fun write(value: String) = encrypted.save("session", value)
        override fun clear() = encrypted.clear()
    }
    return SomaAccount.create(scope, vault, installation, project)
}

@Composable
internal fun ParseAccountBoundary(account: SomaAccount, workspace: @Composable () -> Unit) {
    val state by account.state.collectAsState()
    val saved = rememberSaveableStateHolder()
    if (state.page == AccountPage.WORKSPACE) {
        CompositionLocalProvider(LocalParseAccount provides account) {
            saved.SaveableStateProvider("parse-workspace", workspace)
        }
    } else {
        BackHandler {
            if (state.page == AccountPage.CHECKING) account.close() else account.back()
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            AccountPanel(account, modifier = Modifier.safeDrawingPadding().imePadding())
        }
    }
}
