package org.classicmac.app.catalog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MAX_POWERMAC_IMAGE_SIZE
import org.classicmac.app.data.MAX_IMAGE_SIZE
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.sha256Pattern

@Serializable
internal data class CatalogManifest(val version: Int, val entries: List<CatalogEntry>) {
    fun validated(): CatalogManifest {
        require(version == 1) { "Неподдерживаемая версия манифеста." }
        require(entries.size <= 2000 && entries.map { it.id }.toSet().size == entries.size) {
            "В манифесте слишком много записей или есть повторяющиеся ID."
        }
        entries.forEach { it.validate() }
        return this
    }
}

@Serializable
internal enum class CatalogType(val label: String) {
    @SerialName("system") SYSTEM("Система"),
    @SerialName("application") APPLICATION("Программы"),
    @SerialName("tour") TOUR("Обучение")
}

@Serializable
internal data class CatalogEntry(
    val id: String,
    val title: String,
    val systemVersion: String,
    val type: CatalogType,
    val format: DiskFormat,
    val models: List<MacModel>,
    val size: Long,
    val url: String,
    val sha256: String,
    val source: String,
    val tags: List<String>,
    val minimumRamKiB: Int = 0,
) {
    val available: Boolean get() = url != "TODO" && sha256 != "TODO"

    fun supports(profile: MachineProfile): Boolean =
        profile.model in models && profile.ram >= minimumRamKiB

    fun validate() {
        val maximum = when (format) {
            DiskFormat.CD, DiskFormat.HARD_DISK -> MAX_POWERMAC_IMAGE_SIZE
            else -> MAX_IMAGE_SIZE
        }
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]{0,79}")) && title.isNotBlank() && title.length <= 160 &&
            systemVersion.isNotBlank() && systemVersion.length <= 32 && models.isNotEmpty() &&
            models.distinct().size == models.size && models.all(format::supports) &&
            models.any { it.memory.last() >= minimumRamKiB } &&
            size in 1536..maximum && minimumRamKiB in 0..65536 &&
            tags.size <= 16 && tags.all { it.isNotBlank() && it.length <= 64 }
        ) { "Некорректные данные записи «$title»." }
        require((url == "TODO" || parseArchiveUrl(url) != null) &&
            (sha256 == "TODO" || sha256Pattern.matches(sha256)) && parseArchiveUrl(source) != null
        ) { "Проверьте адреса и SHA-256 записи «$title»." }
    }
}

internal fun isHttps(url: HttpUrl): Boolean =
    url.isHttps && url.username.isEmpty() && url.password.isEmpty()

internal fun isArchiveUrl(url: HttpUrl): Boolean =
    isHttps(url) && url.port == 443 && listOf("archive.org", "macintoshgarden.org").any { domain ->
        url.host == domain || url.host.endsWith(".$domain")
    }

internal fun parseArchiveUrl(url: String): HttpUrl? =
    url.takeIf { it.length <= 2000 }?.toHttpUrlOrNull()?.takeIf(::isArchiveUrl)
