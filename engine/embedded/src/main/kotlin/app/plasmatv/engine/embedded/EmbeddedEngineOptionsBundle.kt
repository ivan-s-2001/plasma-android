package app.plasmatv.engine.embedded

import android.os.Bundle

internal fun Bundle.putEngineOptions(options: EmbeddedEngineOptions) {
    putInt("port", options.port)
    putBoolean("mapping", options.portMapping)
    putInt("memoryMiB", options.memoryCacheMiB)
    putString("profile", options.profile.name)
    putBoolean("upload", options.upload)
}

internal fun Bundle.engineOptions() = EmbeddedEngineOptions(
    port = getInt("port"),
    portMapping = getBoolean("mapping"),
    memoryCacheMiB = getInt("memoryMiB"),
    profile = EmbeddedTorrentProfile.valueOf(requireNotNull(getString("profile"))),
    upload = getBoolean("upload"),
)
