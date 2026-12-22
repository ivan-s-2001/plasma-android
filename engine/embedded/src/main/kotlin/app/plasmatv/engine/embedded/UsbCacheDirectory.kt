package app.plasmatv.engine.embedded

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.IOException

private const val GIB = 1024L * 1024 * 1024
private const val USB_FOLDER = "plasma-cinema-torrent-cache"

/** Never choose the emulated/internal flash or an arbitrary user directory. */
private fun removableAppDirectory(context: Context): File? =
    context.getExternalFilesDirs(null).filterNotNull().filter { root ->
        runCatching {
            Environment.getExternalStorageState(root) == Environment.MEDIA_MOUNTED &&
                Environment.isExternalStorageRemovable(root) && !Environment.isExternalStorageEmulated(root) &&
                root.isDirectory && root.canWrite()
        }.getOrDefault(false)
    }.distinctBy { it.absolutePath }.singleOrNull() // Do not guess if two removable drives are mounted.

/** Read-only availability check. Null means zero or multiple usable removable app volumes. */
fun availableUsbCacheBytes(context: Context): Long? = runCatching { removableAppDirectory(context)?.usableSpace }.getOrNull()

internal fun enoughUsbSpace(usable: Long, quotaGiB: Int): Boolean =
    quotaGiB > 0 && usable >= (quotaGiB + 1L) * GIB

/** Own subdirectory only; validate the real path and never format or delete other user files. */
internal fun openUsbCacheDirectory(context: Context, quotaGiB: Int): File? {
    if (quotaGiB !in EmbeddedEngineOptions.USB_CHOICES_GIB || quotaGiB == 0) return null
    return try {
        val root = removableAppDirectory(context)?.canonicalFile ?: return null
        if (!enoughUsbSpace(root.usableSpace, quotaGiB)) return null
        val dir = File(root, USB_FOLDER)
        if (dir.canonicalFile.parentFile != root || dir.canonicalFile.name != USB_FOLDER) return null
        if (!dir.exists() && !dir.mkdir()) return null
        if (!dir.isDirectory || !dir.canWrite()) return null
        // A removed/read-only volume may still leave a directory entry. Check a tiny app-owned write.
        val probe = File.createTempFile("cache-check-", ".tmp", dir)
        if (!probe.delete()) return null
        dir
    } catch (_: IOException) { null } catch (_: SecurityException) { null }
}
