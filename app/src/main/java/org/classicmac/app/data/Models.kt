package org.classicmac.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

internal val appJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
}

@Serializable
enum class MacModel(val label: String, val nativeId: Int, val memory: List<Int>, val drives: Int) {
    @SerialName("mac128") MAC_128("Mac 128K", 0, listOf(128), 2),
    @SerialName("mac512") MAC_512("Mac 512K", 1, listOf(512), 2),
    @SerialName("mac512e") MAC_512E("Mac 512Ke", 2, listOf(512), 6),
    @SerialName("plus") PLUS("Mac Plus", 3, listOf(1024, 2048, 4096), 6),
    @SerialName("se") SE("Mac SE", 4, listOf(1024, 2048, 4096), 6),
    @SerialName("quadra") QUADRA("Macintosh Quadra 900", 5, listOf(16384, 32768, 65536), 6),
    @SerialName("powermac") POWERMAC("Power Macintosh (Mac OS 9.0, SheepShaver)", 6, listOf(65536, 131072, 262144, 524288), 6),
    @SerialName("powermac_qemu") POWERMAC_QEMU("Power Mac G4 (Mac OS 9.1+, QEMU)", 7, listOf(131072, 262144, 524288, 1048576), 4);

    val defaultRam: Int get() = when (this) {
        QUADRA -> 32768
        POWERMAC -> 131072
        POWERMAC_QEMU -> 262144
        else -> memory.last()
    }
    private val isNativeSnapshotless: Boolean get() = this == QUADRA || isPowerPc
    val supportsSnapshots: Boolean get() = !isNativeSnapshotless
    val supportsLiveMedia: Boolean get() = !isNativeSnapshotless

    /** PowerPC-модели: SheepShaver и QEMU. */
    val isPowerPc: Boolean get() = this == POWERMAC || this == POWERMAC_QEMU
    /** Моделям с жёсткими дисками и CD-ROM (Quadra, Power Mac). */
    val hasHardDrives: Boolean get() = this == QUADRA || isPowerPc
    /** PowerPC-ядра работают только на 64-битном ABI. */
    val requiresArm64: Boolean get() = isPowerPc
    /** QEMU использует собственную прошивку OpenBIOS: ROM Macintosh не нужен. */
    val needsRom: Boolean get() = this != POWERMAC_QEMU
}

fun deviceSupportsArm64(): Boolean = android.os.Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" }

@Serializable
enum class Speed(val label: String, val nativeValue: Int) {
    NORMAL("1×", 1), DOUBLE("2×", 2), MAX("Макс.", 0)
}

@Serializable
enum class DiskFormat(val label: String) {
    @SerialName("400K") FLOPPY_400("400K"),
    @SerialName("800K") FLOPPY_800("800K"),
    @SerialName("HFV") HFV("HFV"),
    @SerialName("HD") HARD_DISK("Жёсткий диск"),
    @SerialName("CD") CD("CD-ROM");

    fun supports(model: MacModel): Boolean = when (this) {
        HARD_DISK, CD -> model.hasHardDrives
        else -> true
    }
}

@Serializable
data class RomRef(
    val label: String,
    val size: Int,
    val sha256: String,
    val models: List<MacModel>,
)

@Serializable
data class DiskRef(
    val file: String,
    val label: String,
    val format: DiskFormat,
)

@Serializable
data class MachineProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val model: MacModel = MacModel.MAC_128,
    val ram: Int = model.defaultRam,
    val rom: RomRef? = null,
    val disks: List<DiskRef> = emptyList(),
    val speed: Speed = Speed.NORMAL,
    val qemuThreads: QemuThreads = QemuThreads.AUTO,
    /** QEMU translation-cache size in MiB; 0 keeps QEMU's own default. */
    val qemuCacheMib: Int = 0,
)

/** TCG threading mode of the QEMU model (`-accel tcg,thread=…`). */
@Serializable
enum class QemuThreads(val label: String, val arg: String?) {
    AUTO("По умолчанию QEMU", null),
    SINGLE("Один поток", "single"),
    MULTI("Несколько потоков (MTTCG)", "multi"),
}

val QEMU_CACHE_CHOICES_MIB = listOf(0, 128, 256, 512, 1024, 2048)

fun qemuCacheLabel(mib: Int): String = if (mib == 0) "По умолчанию QEMU" else "$mib МиБ"

@Serializable
enum class ThemeChoice(val label: String) {
    DARK("Тёмная"), LIGHT("Светлая"), SYSTEM("Как в системе")
}

@Serializable
enum class MouseMode(val label: String) {
    TRACKPAD("Трекпад"), DIRECT("Прямое касание")
}

@Serializable
enum class ScreenScale(val label: String) {
    INTEGER("Целые кратности"), WIDTH("По ширине")
}

@Serializable
data class AppSettings(
    val theme: ThemeChoice = ThemeChoice.DARK,
    val dynamicColor: Boolean = true,
    val linearFilter: Boolean = false,
    val sound: Boolean = true,
    val volumeKeysMouse: Boolean = false,
    val mouse: MouseMode = MouseMode.TRACKPAD,
    val scale: ScreenScale = ScreenScale.INTEGER,
    val manifestUrl: String = "",
    val onboarded: Boolean = false,
)
