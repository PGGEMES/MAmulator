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
        return target
    }

    private companion object {
        const val ASSET_DIR = "qemu"
        const val FIRMWARE = "openbios-ppc"
    }
}
