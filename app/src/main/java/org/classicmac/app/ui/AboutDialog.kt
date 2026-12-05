package org.classicmac.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.classicmac.app.BuildConfig
import org.classicmac.app.R
import org.classicmac.app.data.AppLog

internal enum class AppDocument(val title: String) {
    ABOUT("О приложении"), GPL("GNU GPL v2"), NOTICE("Уведомления о лицензиях"), LOG("Журнал")
}

@Composable
internal fun AboutDialog(page: AppDocument, log: AppLog, select: (AppDocument) -> Unit, close: () -> Unit) {
    val assets = LocalContext.current.assets
    val name = stringResource(R.string.app_name)
    val content by produceState("", page) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                when (page) {
                    AppDocument.ABOUT -> "$name ${BuildConfig.VERSION_NAME}\nMini vMac 37.03 · Basilisk II"
                    AppDocument.GPL -> assets.open("licenses/LICENSE").bufferedReader().use { it.readText() }
                    AppDocument.NOTICE -> assets.open("licenses/NOTICE").bufferedReader().use { it.readText() }
                    AppDocument.LOG -> log.file.takeIf { it.isFile }?.readLines()?.takeLast(80)?.joinToString("\n")
                        ?: "В журнале пока нет записей."
                }
            }.getOrElse { "Не удалось прочитать документ." }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(page.title) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                Text(
                    content,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = if (page == AppDocument.LOG) FontFamily.Monospace else FontFamily.Default,
                )
                if (page == AppDocument.ABOUT) {
                    TextButton(onClick = { select(AppDocument.GPL) }) { Text("GNU GPL v2") }
                    TextButton(onClick = { select(AppDocument.NOTICE) }) { Text("Уведомления о лицензиях") }
                    TextButton(onClick = { select(AppDocument.LOG) }) { Text("Журнал") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Закрыть") } },
        dismissButton = {
            if (page != AppDocument.ABOUT) TextButton(onClick = { select(AppDocument.ABOUT) }) { Text("Назад") }
        },
    )
}
