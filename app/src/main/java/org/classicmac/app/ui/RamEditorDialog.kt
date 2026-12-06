
package org.classicmac.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.classicmac.core.MachineCore
import java.util.Locale

private data class RamRead(val offset: Int, val bytes: ByteArray)

@Composable
internal fun RamEditorDialog(ramBytes: Int, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var addressText by rememberSaveable { mutableStateOf("000000") }
    var patchText by rememberSaveable { mutableStateOf("") }
    var read by remember { mutableStateOf<RamRead?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Int?>(null) }
    val offset = ramOffset(addressText)?.takeIf { it in 0 until ramBytes }
    val snapshot = read?.takeIf { it.offset == offset }
    val patch = remember(patchText) { ramPatch(patchText) }
    val patchFits = patch != null && snapshot != null && patch.size <= snapshot.bytes.size

    fun load(address: Int) {
        val length = minOf(MachineCore.MAX_RAM_TRANSFER, ramBytes - address)
        busy = true
        scope.launch {
            try {
                val data = withContext(Dispatchers.IO) { MachineCore.readRam(address, length) }
                read = data?.let { RamRead(address, it) }
                result = if (data == null) MachineCore.RAM_UNAVAILABLE else null
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Гостевая RAM") },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    OutlinedTextField(
                        value = addressText,
                        onValueChange = {
                            addressText = it.take(12)
                            read = null
                            patchText = ""
                            result = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text("Адрес в HEX") },
                        supportingText = { Text("000000–${ramAddressLabel(ramBytes - 1)}") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        singleLine = true,
                        enabled = !busy,
                        isError = offset == null,
                    )
                    FilledTonalButton(
                        onClick = { offset?.let(::load) },
                        enabled = !busy && offset != null,
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Считать") }
                }

                if (snapshot != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        SelectionContainer {
                            Text(
                                remember(snapshot) { ramDump(snapshot) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            )
                        }
                    }
                    val next = snapshot.offset + snapshot.bytes.size
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(
                            onClick = {
                                val address = maxOf(0, snapshot.offset - MachineCore.MAX_RAM_TRANSFER)
                                addressText = ramAddressLabel(address)
                                load(address)
                            },
                            enabled = !busy && snapshot.offset > 0,
                        ) { Text("← Назад") }
                        TextButton(
                            onClick = {
                                addressText = ramAddressLabel(next)
                                load(next)
                            },
                            enabled = !busy && next < ramBytes,
                        ) { Text("Дальше →") }
                    }
                    OutlinedTextField(
                        value = patchText,
                        onValueChange = { patchText = it.take(256) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Новые байты в HEX") },
                        supportingText = { Text("Например, DE AD BE EF · до ${snapshot.bytes.size} байт") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        maxLines = 3,
                        enabled = !busy,
                        isError = patchText.isNotBlank() && (patch == null || !patchFits),
                    )
                }

                result?.let { outcome ->
                    val message = when (outcome) {
                        MachineCore.RAM_PATCHED -> "Байты записаны."
                        MachineCore.RAM_CHANGED -> "Байты изменились. Считайте адрес снова."
                        MachineCore.RAM_OUT_OF_RANGE -> "Запись выходит за пределы RAM."
                        else -> "Гостевая память сейчас недоступна."
                    }
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (outcome == MachineCore.RAM_PATCHED) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val original = snapshot ?: return@Button
                    val replacement = patch ?: return@Button
                    if (replacement.size > original.bytes.size) return@Button
                    busy = true
                    scope.launch {
                        try {
                            val outcome = withContext(Dispatchers.IO) {
                                MachineCore.patchRam(
                                    original.offset,
                                    original.bytes.copyOf(replacement.size),
                                    replacement,
                                )
                            }
                            result = outcome
                            read = if (outcome == MachineCore.RAM_PATCHED) {
                                patchText = ""
                                val updated = original.bytes.copyOf()
                                replacement.copyInto(updated)
                                original.copy(bytes = updated)
                            } else {
                                null
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && patchFits,
            ) { Text("Записать") }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Закрыть") } },
    )
}

private fun ramOffset(text: String): Int? {
    val trimmed = text.trim()
    val digits = if (trimmed.startsWith("0x", ignoreCase = true)) trimmed.drop(2) else trimmed
    if (digits.length !in 1..8 || digits.any { it.digitToIntOrNull(16) == null }) return null
    return digits.toIntOrNull(16)
}

private fun ramPatch(text: String): ByteArray? {
    val digits = text.filterNot(Char::isWhitespace)
    if (digits.length !in 2..(MachineCore.MAX_RAM_TRANSFER * 2) || digits.length % 2 != 0) return null
    return ByteArray(digits.length / 2) { index ->
        val high = digits[index * 2].digitToIntOrNull(16) ?: return null
        val low = digits[index * 2 + 1].digitToIntOrNull(16) ?: return null
        (high * 16 + low).toByte()
    }
}

private fun ramAddressLabel(offset: Int): String = "%06X".format(Locale.ROOT, offset)

private fun ramDump(read: RamRead): String =
    (read.bytes.indices step 8).joinToString("\n") { index ->
        val bytes = read.bytes.slice(index until minOf(index + 8, read.bytes.size))
        val hex = bytes.joinToString(" ") { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
        val text = bytes.map {
            val code = it.toInt() and 0xff
            if (code in 32..126) code.toChar() else '.'
        }.joinToString("")
        "${ramAddressLabel(read.offset + index)}  ${hex.padEnd(23)}  $text"
    }
