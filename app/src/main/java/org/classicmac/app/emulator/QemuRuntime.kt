package org.classicmac.app.emulator

import android.content.Context
import java.io.File

/** Stock QEMU executable (packaged as a native library) and its firmware (assets/qemu). */
internal class QemuRuntime(private val context: Context) {
    private val executable get() = File(context.applicationInfo.nativeLibraryDir, "libqemu-system-ppc.so")

    fun available(): Boolean =
        executable.canExecute() && context.assets.list(ASSET_DIR)?.contains(FIRMWARE) == true

    /** Copies the firmware out of the APK when the packaged version differs; returns its directory. */
    fun prepare(): File {
        check(available()) { "В этой сборке нет QEMU. Соберите APK через CI с шагом «Build QEMU»." }
        val target = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
        val marker = File(target, "VERSION")
        val version = context.assets.open("$ASSET_DIR/VERSION").bufferedReader().use { it.readText().trim() }
        if (!marker.isFile || marker.readText().trim() != version || !File(target, FIRMWARE).isFile) {
            for (name in context.assets.list(ASSET_DIR).orEmpty()) {
                if (name == "VERSION") continue
                val temporary = File(target, "$name.tmp")
                context.assets.open("$ASSET_DIR/$name").use { input ->
                    temporary.outputStream().use { input.copyTo(it) }
                }
                check(temporary.renameTo(File(target, name))) { "Не удалось распаковать прошивку QEMU." }
            }
            marker.writeText(version)
        }
        // QEMU refuses to start VNC without a keymap file; input here goes through QMP, so an empty one is enough.
        File(target, "keymaps").apply { mkdirs() }.let { dir ->
            val keymap = File(dir, "en-us")
            if (!keymap.isFile) keymap.writeText("# intentionally empty: keys are injected through QMP\n")
        }
        return target
    }

    /** Per-profile TCG settings, read by the core when it builds QEMU's command line. */
    fun writeOptions(threads: String?, cacheMib: Int) {
        val dir = File(context.filesDir, ASSET_DIR).apply { mkdirs() }
        val text = buildString {
            if (threads != null) append("threads=").append(threads).append('\n')
            if (cacheMib > 0) append("tb=").append(cacheMib).append('\n')
        }
        File(dir, "options.conf").writeText(text)
    }

    /** Last lines the QEMU process wrote before it stopped (empty after a normal guest shutdown). */
    fun logTail(): String? {
        val file = File(context.filesDir, "$ASSET_DIR/qemu.log")
        if (!file.isFile) return null
        val lines = file.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        // "qemu exited with status 0" alone is a normal power-off.
        if (lines.isEmpty() || lines == listOf("qemu exited with status 0")) return null
        return lines.takeLast(6).joinToString("\n").take(600)
    }

    private companion object {
        const val ASSET_DIR = "qemu"
        const val FIRMWARE = "openbios-ppc"
    }
}
