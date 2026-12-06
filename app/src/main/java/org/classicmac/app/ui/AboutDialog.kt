package org.classicmac.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.classicmac.app.BuildConfig
import org.classicmac.app.R
import org.classicmac.app.data.AppLog

internal const val REPO_URL = "https://github.com/PGGEMES/MAmulator"

internal enum class AppDocument(val title: String) {
    ABOUT("О приложении"),
    GPL("GNU GPL v2"),
    NOTICE("Уведомления о лицензиях"),
    LOG("Журнал приложения"),
    LOGCAT("Logcat"),
}

private fun readLogcat(): String = runCatching {
    val process = ProcessBuilder(
        "logcat", "-d", "-v", "threadtime", "-t", "400", "--pid=${android.os.Process.myPid()}",
    ).redirectErrorStream(true).start()
    val text = process.inputStream.bufferedReader().use { it.readText() }
    process.waitFor()
    text.trim().ifEmpty { "Logcat пуст." }
}.getOrElse { "Не удалось прочитать logcat: ${it.message}" }

@Composable
internal fun AboutDialog(page: AppDocument, log: AppLog, select: (AppDocument) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val assets = context.assets
    val uriHandler = LocalUriHandler.current
    val name = stringResource(R.string.app_name)
    val content by produceState("", page) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                when (page) {
                    AppDocument.ABOUT -> "$name ${BuildConfig.VERSION_NAME}\nMini vMac 37.03 · Basilisk II\nЛицензия: GNU GPL v2\n$REPO_URL"
                    AppDocument.GPL -> assets.open("licenses/LICENSE").bufferedReader().use { it.readText() }
                    AppDocument.NOTICE -> assets.open("licenses/NOTICE").bufferedReader().use { it.readText() }
                    AppDocument.LOG -> log.file.takeIf { it.isFile }?.readLines()?.takeLast(80)?.joinToString("\n")
                        ?: "В журнале пока нет записей."
                    AppDocument.LOGCAT -> readLogcat()
                }
            }.getOrElse { "Не удалось прочитать документ." }
        }
    }
    val isLog = page == AppDocument.LOG || page == AppDocument.LOGCAT
    AlertDialog(
        onDismissRequest = close,
        title = { Text(page.title) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SelectionContainer {
                    Text(
                        content,
                        style = if (isLog) MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp)
                        else MaterialTheme.typography.bodyMedium,
                        fontFamily = if (isLog) FontFamily.Monospace else FontFamily.Default,
                    )
                }
                when {
                    page == AppDocument.ABOUT -> {
                        TextButton(onClick = { uriHandler.openUri(REPO_URL) }) { Text("GitHub") }
                        TextButton(onClick = { select(AppDocument.GPL) }) { Text("GNU GPL v2") }
                        TextButton(onClick = { select(AppDocument.NOTICE) }) { Text("Уведомления о лицензиях") }
                        TextButton(onClick = { select(AppDocument.LOG) }) { Text("Журнал приложения") }
                        TextButton(onClick = { select(AppDocument.LOGCAT) }) { Text("Logcat") }
                    }
                    isLog -> Row {
                        TextButton(onClick = { copyText(context, page.title, content) }) { Text("Копировать") }
                        TextButton(onClick = { shareText(context, page.title, content) }) { Text("Поделиться") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Закрыть") } },
        dismissButton = {
            if (page != AppDocument.ABOUT) TextButton(onClick = { select(AppDocument.ABOUT) }) { Text("Назад") }
        },
    )
}

private fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun shareText(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
