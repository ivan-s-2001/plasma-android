package app.plasmatv.engine.embedded

import android.os.Bundle

internal fun Bundle.putEngineOptions(options: EmbeddedEngineOptions) {
    putInt("port", options.port)
    putBoolean("mapping", options.portMapping)
    putInt("memoryMiB", options.memoryCacheMiB)
    putBoolean("upload", options.upload)
    putInt("usbGiB", options.usbCacheGiB)
}

internal fun Bundle.engineOptions() = EmbeddedEngineOptions(
    port = getInt("port"),
    portMapping = getBoolean("mapping"),
    memoryCacheMiB = getInt("memoryMiB"),
    upload = getBoolean("upload"),
    usbCacheGiB = getInt("usbGiB", 0),
)
