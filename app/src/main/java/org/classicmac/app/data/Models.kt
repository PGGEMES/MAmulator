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
    @SerialName("quadra") QUADRA("Macintosh Quadra 900", 5, listOf(16384, 32768, 65536), 6);

    val defaultRam: Int get() = if (this == QUADRA) 32768 else memory.last()
    val supportsSnapshots: Boolean get() = this != QUADRA
    val supportsLiveMedia: Boolean get() = this != QUADRA
}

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
        HARD_DISK, CD -> model == MacModel.QUADRA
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
)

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
